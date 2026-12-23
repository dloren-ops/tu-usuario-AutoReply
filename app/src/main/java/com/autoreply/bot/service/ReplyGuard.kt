package com.autoreply.bot.service

import com.autoreply.bot.domain.ReplyEngine
import com.autoreply.bot.domain.model.AutoReplySettings
import com.autoreply.bot.domain.model.ReplyFrequency
import com.autoreply.bot.domain.model.Rule
import java.util.concurrent.ConcurrentHashMap

/**
 * Guarda de respuestas a nivel de PROCESO (estatico), compartida por todas las
 * instancias del NotificationListenerService.
 *
 * DE-DUPLICADO POR HUELLA DEL MENSAJE
 * -----------------------------------
 * El problema de los duplicados venia de que, cuando WhatsApp ENVIA finalmente
 * nuestra respuesta (a veces con retraso por la red), ACTUALIZA/re-publica la
 * notificacion del chat. Eso re-dispara onNotificationPosted con el MISMO
 * mensaje entrante, y respondiamos de nuevo.
 *
 * Solucion: guardamos una "huella" del ultimo mensaje al que YA respondimos en
 * cada conversacion (texto + hora del mensaje). Si llega otra notificacion con
 * la MISMA huella (re-publicacion del mismo mensaje), NO respondemos. Solo
 * respondemos cuando la huella cambia (mensaje realmente nuevo).
 *
 * FRECUENCIA
 * ----------
 * Toda respuesta (reglas Y mensaje de ausencia) tiene un limite por
 * conversacion: "una vez (hasta reactivar)" o "cada X horas". Ya no existe
 * responder a cada mensaje.
 */
object ReplyGuard {

    /** Limite de frecuencia de una respuesta concreta en una conversacion. */
    data class FrequencyLimit(
        /** Clave persistida: "rule:<id>|<conversacion>" o "away|<conversacion>". */
        val key: String,
        val frequency: ReplyFrequency,
        val everyHours: Int
    )

    /** Resultado detallado de [tryReserveFirstDetailed]. */
    sealed interface Reservation<out T> {
        /** Se puede responder: opcion elegida y su limite (ya reservado). */
        data class Reserved<T>(val choice: T, val limit: FrequencyLimit) : Reservation<T>

        /**
         * Es el mismo mensaje al que ya se respondio (o una re-publicacion de la
         * notificacion segundos despues): no es un mensaje nuevo.
         */
        data object Duplicate : Reservation<Nothing>

        /** Espera anti-spam entre respuestas al mismo chat. [waitMillis] lo que falta. */
        data class Cooldown(val waitMillis: Long) : Reservation<Nothing>

        /**
         * Todas las respuestas posibles ya se enviaron a este chat y estan en
         * espera por su frecuencia. [nextAllowedAt] = cuando vuelve a poder
         * responder, o null si es "una vez (hasta reactivar)".
         */
        data class Frequency(val nextAllowedAt: Long?) : Reservation<Nothing>
    }

    /** Huella del ultimo mensaje respondido, por conversacion. */
    private val lastRepliedSignature = ConcurrentHashMap<String, String>()

    /**
     * Huella del ultimo mensaje respondido por CADA respuesta (regla o ausencia)
     * en cada conversacion. Sirve al prender una regla: puede contestar un
     * mensaje que llego mientras estaba apagada (aunque otra respuesta ya lo
     * haya contestado), pero nunca dos veces el mismo mensaje con la misma regla.
     */
    private val repliedSignatureByLimit = ConcurrentHashMap<String, String>()

    /** Momento de la ultima respuesta, por conversacion (ventana dura de respaldo). */
    private val lastReplyTime = ConcurrentHashMap<String, Long>()

    /** Momento de la ultima respuesta, por contacto (cooldown configurable). */
    private val lastReplyByContact = ConcurrentHashMap<String, Long>()

    /** Estado de frecuencia por (regla o ausencia)+conversacion. */
    private val freqState = ConcurrentHashMap<String, Long>()

    /**
     * Ventana dura minima entre respuestas a la MISMA conversacion. Atrapa
     * cualquier doble disparo aunque la huella fallara por algun motivo.
     */
    private const val HARD_DEDUP_WINDOW_MS = 10_000L

    /** Prefijo de las claves de frecuencia del mensaje de ausencia. */
    const val AWAY_PREFIX = "away|"

    /** Precarga el estado de frecuencia persistido (al conectar el servicio). */
    fun preloadFrequency(entries: Map<String, Long>) {
        // Si el servicio se reconecta, quedarse con la marca mas reciente (memoria o BD).
        entries.forEach { (k, v) -> freqState.merge(k, v) { a, b -> maxOf(a, b) } }
    }

    /**
     * Reinicia SOLO el estado de frecuencia de una regla (los contadores de
     * "una vez" / "cada X horas") para que vuelva a responder tras reactivarla.
     *
     * IMPORTANTE: NO tocamos el anti-duplicados (lastRepliedSignature /
     * lastReplyTime). Esa memoria es la que evita responder 2 veces al MISMO
     * mensaje; si la borraramos, volverian los duplicados. Como esa proteccion
     * solo bloquea el mensaje identico mas reciente, no impide responder a
     * mensajes nuevos tras el reinicio.
     */
    @Synchronized
    fun resetRule(ruleId: Long) {
        val prefix = rulePrefix(ruleId)
        freqState.keys.removeAll { it.startsWith(prefix) }
    }

    /** Igual que [resetRule] pero para el mensaje de ausencia. */
    @Synchronized
    fun resetAway() {
        freqState.keys.removeAll { it.startsWith(AWAY_PREFIX) }
    }

    fun rulePrefix(ruleId: Long): String = "rule:$ruleId|"

    /** Limite de frecuencia que aplica a una decision en una conversacion. */
    fun limitFor(
        decision: ReplyEngine.Decision,
        settings: AutoReplySettings,
        conversationKey: String
    ): FrequencyLimit {
        val rule = decision.rule
        return if (rule != null) {
            FrequencyLimit(rulePrefix(rule.id) + conversationKey, rule.frequency, rule.everyHours)
        } else {
            FrequencyLimit(AWAY_PREFIX + conversationKey, settings.awayFrequency, settings.awayEveryHours)
        }
    }

    /**
     * Decide si se debe responder AHORA y, si si, reserva el turno de inmediato.
     * Version de una sola opcion (se mantiene por compatibilidad).
     */
    @Synchronized
    fun tryReserve(
        conversationKey: String,
        contactKey: String,
        signature: String,
        limit: FrequencyLimit,
        cooldownMillis: Long,
        now: Long
    ): Boolean = tryReserveFirst(
        conversationKey, contactKey, signature, listOf(Unit to limit), cooldownMillis, now
    ) != null

    /**
     * Recorre [options] en orden y reserva la PRIMERA cuya frecuencia lo
     * permita. Devuelve la opcion elegida, o null si no se debe responder
     * (mensaje repetido, cooldown, o todas en espera por su frecuencia).
     *
     * @param signature huella estable del mensaje entrante (texto + hora)
     */
    @Synchronized
    fun <T> tryReserveFirst(
        conversationKey: String,
        contactKey: String,
        signature: String,
        options: List<Pair<T, FrequencyLimit>>,
        cooldownMillis: Long,
        now: Long
    ): Pair<T, FrequencyLimit>? {
        val result = tryReserveFirstDetailed(conversationKey, contactKey, signature, options, cooldownMillis, now)
        return (result as? Reservation.Reserved)?.let { it.choice to it.limit }
    }

    /**
     * Igual que [tryReserveFirst], pero si NO se debe responder dice el motivo
     * (para mostrarlo en la pestaña "Grupos"). Devuelve null solo si no hay
     * ninguna opcion.
     */
    @Synchronized
    fun <T> tryReserveFirstDetailed(
        conversationKey: String,
        contactKey: String,
        signature: String,
        options: List<Pair<T, FrequencyLimit>>,
        cooldownMillis: Long,
        now: Long,
        justActivated: Boolean = false
    ): Reservation<T>? {
        if (options.isEmpty()) return null

        // 1) De-duplicado por HUELLA: si ya respondimos a este mismo mensaje
        // (misma huella) en esta conversacion, no repetir. Esto mata el
        // duplicado por re-publicacion al enviarse nuestra respuesta.
        //
        // [justActivated]: se acaba de prender esta respuesta y se revisan los
        // mensajes que ya estaban esperando. Ahi el mensaje pudo haberlo
        // contestado OTRA respuesta (p. ej. la ausencia); lo que no se permite es
        // que la MISMA respuesta conteste dos veces el mismo mensaje.
        val pending = if (justActivated) {
            options.filter { (_, limit) -> repliedSignatureByLimit[limit.key] != signature }
                .ifEmpty { return Reservation.Duplicate }
        } else {
            if (lastRepliedSignature[conversationKey] == signature) return Reservation.Duplicate
            options
        }

        // 2) Ventana dura por conversacion: ademas, nunca respondemos dos veces
        // a la misma conversacion en menos de HARD_DEDUP_WINDOW_MS (respaldo).
        val lastConv = lastReplyTime[conversationKey]
        if (lastConv != null && now - lastConv < HARD_DEDUP_WINDOW_MS) return Reservation.Duplicate

        // 3) Cooldown configurable por contacto (anti-spam del usuario).
        val lastContact = lastReplyByContact[contactKey]
        if (lastContact != null && now - lastContact < cooldownMillis) {
            return Reservation.Cooldown(cooldownMillis - (now - lastContact))
        }

        // 4) Frecuencia (una vez / cada X horas) por conversacion: la primera
        // opcion que no este en espera.
        val chosen = pending.firstOrNull { (_, limit) -> frequencyAllows(limit, now) }
        if (chosen == null) {
            // Cuando vuelve a poder responder: la opcion que se libere antes.
            // Si alguna es "una vez" y ninguna "cada X horas", no hay fecha.
            val next = pending.mapNotNull { (_, limit) -> nextAllowedAt(limit) }.minOrNull()
            return Reservation.Frequency(next)
        }

        // Reservar el turno YA (antes de enviar).
        lastRepliedSignature[conversationKey] = signature
        repliedSignatureByLimit[chosen.second.key] = signature
        lastReplyTime[conversationKey] = now
        lastReplyByContact[contactKey] = now
        freqState[chosen.second.key] = now

        pruneIfNeeded(now)
        return Reservation.Reserved(chosen.first, chosen.second)
    }

    /** Cuando vuelve a poder responder esta opcion; null si es "una vez" o nunca respondio. */
    private fun nextAllowedAt(limit: FrequencyLimit): Long? {
        val last = freqState[limit.key] ?: return null
        return when (limit.frequency) {
            ReplyFrequency.ONCE -> null
            ReplyFrequency.EVERY_HOURS -> last + limit.everyHours.coerceAtLeast(1) * 3_600_000L
        }
    }

    private fun frequencyAllows(limit: FrequencyLimit, now: Long): Boolean {
        val last = freqState[limit.key] ?: return true
        return when (limit.frequency) {
            ReplyFrequency.ONCE -> false
            ReplyFrequency.EVERY_HOURS -> now - last >= limit.everyHours.coerceAtLeast(1) * 3_600_000L
        }
    }

    /**
     * Revierte la reserva si el envio fallo. No revertimos la huella a proposito:
     * si fallo por red, no queremos spamear reintentos del mismo mensaje.
     */
    @Synchronized
    fun rollback(conversationKey: String, contactKey: String, limit: FrequencyLimit) {
        lastReplyTime.remove(conversationKey)
        lastReplyByContact.remove(contactKey)
        freqState.remove(limit.key)
    }

    /** Solo para pruebas: deja la guarda vacia. */
    @Synchronized
    internal fun clearAllForTests() {
        lastRepliedSignature.clear()
        repliedSignatureByLimit.clear()
        lastReplyTime.clear()
        lastReplyByContact.clear()
        freqState.clear()
    }

    private fun pruneIfNeeded(now: Long) {
        if (lastReplyTime.size > 300) {
            lastReplyTime.entries.removeAll { now - it.value > 3_600_000L }
        }
        if (lastReplyByContact.size > 300) {
            lastReplyByContact.entries.removeAll { now - it.value > 3_600_000L }
        }
        if (repliedSignatureByLimit.size > 2000) {
            // Memoria acotada: solo hace falta para los mensajes que siguen en la
            // barra de notificaciones, que son pocos.
            repliedSignatureByLimit.clear()
        }
        if (lastRepliedSignature.size > 500) {
            val cutoff = lastReplyTime.values.sortedDescending().getOrNull(250) ?: return
            lastRepliedSignature.keys.retainAll { (lastReplyTime[it] ?: 0L) >= cutoff }
        }
    }
}
