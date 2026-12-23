package com.autoreply.bot.service

import com.autoreply.bot.domain.ReplyEngine
import com.autoreply.bot.domain.model.AutoReplySettings
import com.autoreply.bot.domain.model.MatchType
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
 *
 * VARIAS REGLAS PARA EL MISMO CHAT
 * --------------------------------
 * Cada regla lleva su propia cuenta en cada chat. Las que se activan con lo
 * mismo (p. ej. cinco reglas de "Cualquier mensaje") se TURNAN: sale primero la
 * que lleva mas tiempo sin enviarse. Antes salia siempre la primera de la lista
 * y, en los chats con pocos mensajes, las ultimas no se enviaban nunca.
 *
 * COMO SE RECONOCE UN CHAT
 * ------------------------
 * Por dos claves: la de su notificacion, que viene siempre pero puede cambiar, y
 * la permanente de WhatsApp, que no cambia pero puede no venir. Todo se anota con
 * las dos y basta con que coincida UNA: si solo se mirara una, el dia que cambiara
 * o faltara, el chat pareceria nuevo y las reglas se repetirian antes de tiempo.
 */
object ReplyGuard {

    /** Limite de frecuencia de una respuesta concreta en una conversacion. */
    data class FrequencyLimit(
        /** Clave persistida: "rule:<id>|<conversacion>" o "away|<conversacion>". */
        val key: String,
        val frequency: ReplyFrequency,
        val everyHours: Int,
        /**
         * Con que se activa la regla (tipo + palabra). Las que tienen el mismo
         * valor se turnan entre si; null = no se turna con ninguna.
         */
        val trigger: String? = null,
        /** Esta misma cuenta con la otra clave del chat; null = solo tiene una. */
        val otherKey: String? = null
    ) {
        /** Todas las claves con las que se guarda esta cuenta. */
        val keys: List<String> get() = listOfNotNull(key, otherKey)
    }

    /** Resultado detallado de [tryReserveFirstDetailed]. */
    sealed interface Reservation<out T> {
        /**
         * Si a este mismo mensaje aun le falta otra respuesta, cuanto esperar para
         * intentarla; null = no le falta ninguna. Lo usa el ajuste "Enviar todas
         * las reglas activas".
         */
        val nextInMillis: Long? get() = null

        /** Se puede responder: opcion elegida y su limite (ya reservado). */
        data class Reserved<T>(
            val choice: T,
            val limit: FrequencyLimit,
            override val nextInMillis: Long? = null
        ) : Reservation<T>

        /** Es el mismo mensaje al que ya se respondio: no es un mensaje nuevo. */
        data object Duplicate : Reservation<Nothing>

        /**
         * Se acaba de responder a este chat hace unos segundos: casi siempre es
         * WhatsApp actualizando la notificacion, no un mensaje nuevo.
         */
        data class JustReplied(override val nextInMillis: Long? = null) : Reservation<Nothing>

        /** Espera anti-spam entre respuestas al mismo chat. [waitMillis] lo que falta. */
        data class Cooldown(
            val waitMillis: Long,
            override val nextInMillis: Long? = null
        ) : Reservation<Nothing>

        /**
         * Todas las respuestas posibles ya se enviaron a este chat y estan en
         * espera por su frecuencia. [nextAllowedAt] = cuando vuelve a poder
         * responder, o null si es "una vez (hasta reactivar)".
         */
        data class Frequency(
            val nextAllowedAt: Long?,
            override val nextInMillis: Long? = null
        ) : Reservation<Nothing>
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

    /**
     * Al enviar varias reglas seguidas, si a la que sigue le faltan como mucho
     * estos minutos para que le toque, se la espera en vez de dejarla para el
     * proximo mensaje.
     */
    private const val FOLLOW_UP_PATIENCE_MS = 5 * 60_000L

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

    /**
     * Pausa entre dos respuestas seguidas al mismo chat ("Enviar todas las reglas
     * activas"): el tiempo minimo que eligio el usuario y nunca menos que la
     * ventana dura.
     */
    fun followUpPause(cooldownMillis: Long): Long = maxOf(cooldownMillis, HARD_DEDUP_WINDOW_MS)

    /**
     * Limite de frecuencia que aplica a una decision en una conversacion.
     * [otherConversationKey] es la otra clave del mismo chat, si tiene dos.
     */
    fun limitFor(
        decision: ReplyEngine.Decision,
        settings: AutoReplySettings,
        conversationKey: String,
        otherConversationKey: String? = null
    ): FrequencyLimit {
        val rule = decision.rule
        val prefix = if (rule != null) rulePrefix(rule.id) else AWAY_PREFIX
        return FrequencyLimit(
            key = prefix + conversationKey,
            frequency = rule?.frequency ?: settings.awayFrequency,
            everyHours = rule?.everyHours ?: settings.awayEveryHours,
            trigger = rule?.let { triggerOf(it) },
            otherKey = otherConversationKey?.let { prefix + it }
        )
    }

    private fun triggerOf(rule: Rule): String =
        if (rule.matchType == MatchType.ANY) {
            MatchType.ANY.name
        } else {
            rule.matchType.name + "|" + rule.keyword.trim().lowercase()
        }

    /**
     * Ordena por turnos las opciones que se activan con lo mismo: primero las que
     * nunca se enviaron a este chat y luego la que lleva mas tiempo sin enviarse.
     * Las demas conservan su lugar (una regla con palabra clave no pierde su
     * puesto frente a una de "Cualquier mensaje").
     */
    private fun <T> takeTurns(options: List<Pair<T, FrequencyLimit>>): List<Pair<T, FrequencyLimit>> {
        val result = options.toMutableList()
        options.indices
            .filter { options[it].second.trigger != null }
            .groupBy { options[it].second.trigger }
            .values
            .filter { it.size > 1 }
            .forEach { places ->
                val sorted = places.map { options[it] }
                    .sortedBy { (_, limit) -> lastSentAt(limit) ?: Long.MIN_VALUE }
                places.forEachIndexed { i, place -> result[place] = sorted[i] }
            }
        return result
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
     *
     * @param justActivated permite contestar un mensaje que ya contesto OTRA
     *   respuesta (nunca dos veces la misma). Se usa al prender una regla y al
     *   enviar, una tras otra, todas las que tocan en el chat.
     * @param messageTime hora del mensaje. Con [justActivated], la respuesta que
     *   ya se envio a este chat despues de esa hora tampoco se repite: vale
     *   aunque la app se haya reiniciado y no recuerde la huella.
     * @param otherConversationKey la otra clave del mismo chat, si tiene dos.
     */
    @Synchronized
    fun <T> tryReserveFirstDetailed(
        conversationKey: String,
        contactKey: String,
        signature: String,
        options: List<Pair<T, FrequencyLimit>>,
        cooldownMillis: Long,
        now: Long,
        justActivated: Boolean = false,
        messageTime: Long? = null,
        otherConversationKey: String? = null
    ): Reservation<T>? {
        if (options.isEmpty()) return null
        val chatKeys = listOfNotNull(conversationKey, otherConversationKey)

        // 1) De-duplicado por HUELLA: si ya respondimos a este mismo mensaje
        // (misma huella) en esta conversacion, no repetir. Esto mata el
        // duplicado por re-publicacion al enviarse nuestra respuesta.
        //
        // [justActivated]: se acaba de prender esta respuesta y se revisan los
        // mensajes que ya estaban esperando. Ahi el mensaje pudo haberlo
        // contestado OTRA respuesta (p. ej. la ausencia); lo que no se permite es
        // que la MISMA respuesta conteste dos veces el mismo mensaje.
        val pending = if (justActivated) {
            options.filter { (_, limit) ->
                limit.keys.none { repliedSignatureByLimit[it] == signature } &&
                    (messageTime == null || (lastSentAt(limit) ?: Long.MIN_VALUE) < messageTime)
            }.ifEmpty { return Reservation.Duplicate }
        } else {
            if (chatKeys.any { lastRepliedSignature[it] == signature }) return Reservation.Duplicate
            options
        }

        // 2) Ventana dura por conversacion: ademas, nunca respondemos dos veces
        // a la misma conversacion en menos de HARD_DEDUP_WINDOW_MS (respaldo).
        val lastReply = chatKeys.mapNotNull { lastReplyTime[it] }.maxOrNull()
        val hardWait = waitLeft(lastReply, HARD_DEDUP_WINDOW_MS, now)
        val cooldownWait = maxOf(
            waitLeft(lastReplyByContact[contactKey], cooldownMillis, now),
            waitLeft(lastReply, cooldownMillis, now)
        )
        if (hardWait > 0L) {
            return Reservation.JustReplied(nextTurnIn(pending, now, maxOf(hardWait, cooldownWait)))
        }

        // 3) Cooldown configurable por contacto (anti-spam del usuario).
        if (cooldownWait > 0L) {
            return Reservation.Cooldown(cooldownWait, nextTurnIn(pending, now, cooldownWait))
        }

        // 4) Frecuencia (una vez / cada X horas) por conversacion: la primera
        // opcion que no este en espera, respetando los turnos.
        val chosen = takeTurns(pending).firstOrNull { (_, limit) -> dueAt(limit)?.let { now >= it } == true }
        if (chosen == null) {
            // Cuando vuelve a poder responder: la opcion que se libere antes.
            // Si alguna es "una vez" y ninguna "cada X horas", no hay fecha.
            val next = pending.mapNotNull { (_, limit) -> dueAt(limit) }.minOrNull()
            return Reservation.Frequency(next, nextTurnIn(pending, now, 0L))
        }

        // Reservar el turno YA (antes de enviar).
        chatKeys.forEach {
            lastRepliedSignature[it] = signature
            lastReplyTime[it] = now
        }
        lastReplyByContact[contactKey] = now
        chosen.second.keys.forEach {
            repliedSignatureByLimit[it] = signature
            freqState[it] = now
        }

        pruneIfNeeded(now)
        val others = pending.filter { (_, limit) -> limit.key != chosen.second.key }
        return Reservation.Reserved(
            chosen.first, chosen.second, nextTurnIn(others, now, followUpPause(cooldownMillis))
        )
    }

    /** Lo que falta para que pasen [window] milisegundos desde [lastReply] (0 = ya pasaron). */
    private fun waitLeft(lastReply: Long?, window: Long, now: Long): Long =
        if (lastReply == null) 0L else (window - (now - lastReply)).coerceAtLeast(0L)

    /** Ultima vez que esta respuesta salio hacia su chat, con cualquiera de sus claves. */
    private fun lastSentAt(limit: FrequencyLimit): Long? = limit.keys.mapNotNull { freqState[it] }.maxOrNull()

    /**
     * Desde cuando le toca salir a esta respuesta en su chat: 0 si nunca se
     * envio, null si es "una vez" y ya se envio.
     */
    private fun dueAt(limit: FrequencyLimit): Long? {
        val last = lastSentAt(limit) ?: return 0L
        return when (limit.frequency) {
            ReplyFrequency.ONCE -> null
            ReplyFrequency.EVERY_HOURS -> last + limit.everyHours.coerceAtLeast(1) * 3_600_000L
        }
    }

    /**
     * Cuanto falta para que alguna de estas respuestas pueda salir hacia el chat:
     * como minimo [pause] y, si le faltan unos minutos, hasta que le toque. Null
     * si ninguna toca pronto.
     */
    private fun nextTurnIn(options: List<Pair<*, FrequencyLimit>>, now: Long, pause: Long): Long? {
        val soonest = options.mapNotNull { (_, limit) -> dueAt(limit) }.minOrNull() ?: return null
        return maxOf(pause, soonest - now).takeIf { it <= pause + FOLLOW_UP_PATIENCE_MS }
    }

    /**
     * Revierte la reserva si el envio fallo. No revertimos la huella a proposito:
     * si fallo por red, no queremos spamear reintentos del mismo mensaje.
     */
    @Synchronized
    fun rollback(
        conversationKey: String,
        contactKey: String,
        limit: FrequencyLimit,
        otherConversationKey: String? = null
    ) {
        listOfNotNull(conversationKey, otherConversationKey).forEach { lastReplyTime.remove(it) }
        lastReplyByContact.remove(contactKey)
        limit.keys.forEach { freqState.remove(it) }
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
        // Cada chat puede ocupar dos lugares (sus dos claves).
        if (lastReplyTime.size > 600) {
            lastReplyTime.entries.removeAll { now - it.value > 3_600_000L }
        }
        if (lastReplyByContact.size > 300) {
            lastReplyByContact.entries.removeAll { now - it.value > 3_600_000L }
        }
        if (repliedSignatureByLimit.size > 4000) {
            // Memoria acotada: solo hace falta para los mensajes que siguen en la
            // barra de notificaciones, que son pocos.
            repliedSignatureByLimit.clear()
        }
        if (lastRepliedSignature.size > 1000) {
            val cutoff = lastReplyTime.values.sortedDescending().getOrNull(500) ?: return
            lastRepliedSignature.keys.retainAll { (lastReplyTime[it] ?: 0L) >= cutoff }
        }
    }
}
