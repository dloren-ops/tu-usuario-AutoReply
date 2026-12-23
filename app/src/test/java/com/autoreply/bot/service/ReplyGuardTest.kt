package com.autoreply.bot.service

import com.autoreply.bot.domain.ReplyEngine
import com.autoreply.bot.domain.model.AutoReplySettings
import com.autoreply.bot.domain.model.MatchType
import com.autoreply.bot.domain.model.ReplyFrequency
import com.autoreply.bot.domain.model.Rule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ReplyGuardTest {

    private val hour = 3_600_000L
    private val conv = "com.whatsapp|grupo1"
    private val contact = "com.whatsapp|Grupo 1"

    @Before
    fun setUp() = ReplyGuard.clearAllForTests()

    private fun reserve(
        decisions: List<ReplyEngine.Decision>,
        settings: AutoReplySettings,
        signature: String,
        now: Long,
        conversation: String = conv,
        cooldownMillis: Long = 0
    ) = ReplyGuard.tryReserveFirst(
        conversationKey = conversation,
        contactKey = conversation,
        signature = signature,
        options = decisions.map { it to ReplyGuard.limitFor(it, settings, conversation) },
        cooldownMillis = cooldownMillis,
        now = now
    )

    @Test
    fun ausenciaEnGrupoNoRespondeACadaMensaje() {
        // Antes: el mensaje de ausencia respondia a cada mensaje del grupo.
        val s = AutoReplySettings(awayFrequency = ReplyFrequency.EVERY_HOURS, awayEveryHours = 3)
        val away = listOf(ReplyEngine.Decision("Ausente", null))
        var t = 1_000_000L
        assertNotNull(reserve(away, s, "m1|1", t))
        // 20 mensajes mas en el grupo durante la siguiente hora: ninguno se responde.
        repeat(20) { i ->
            t += 3 * 60_000L
            assertNull("mensaje $i", reserve(away, s, "m${i + 2}|$t", t))
        }
        // Pasadas las 3 horas, vuelve a responder una vez.
        t = 1_000_000L + 3 * hour
        assertNotNull(reserve(away, s, "tarde|$t", t))
        assertNull(reserve(away, s, "tarde2|${t + 60_000}", t + 60_000))
    }

    @Test
    fun unaVezHastaReactivar() {
        val rule = Rule(id = 7, keyword = "", response = "R", matchType = MatchType.ANY, frequency = ReplyFrequency.ONCE)
        val s = AutoReplySettings()
        val d = listOf(ReplyEngine.Decision("R", rule))
        assertNotNull(reserve(d, s, "a|1", 1_000_000))
        assertNull(reserve(d, s, "b|2", 1_000_000 + 100 * hour))
        // Al reactivar la regla, vuelve a responder.
        ReplyGuard.resetRule(7)
        assertNotNull(reserve(d, s, "c|3", 1_000_000 + 101 * hour))
    }

    @Test
    fun siLaPrimeraReglaYaRespondioSePruebaLaSiguiente() {
        val general = Rule(id = 1, keyword = "", response = "General", matchType = MatchType.ANY, frequency = ReplyFrequency.ONCE)
        val precio = Rule(id = 2, keyword = "precio", response = "Precio", frequency = ReplyFrequency.EVERY_HOURS, everyHours = 1)
        val s = AutoReplySettings()
        val first = reserve(listOf(ReplyEngine.Decision("General", general)), s, "hola|1", 1_000_000)
        assertEquals("General", first!!.first.text)
        // Llega "precio": la regla general ya respondio (una vez), pero la de precio si debe responder.
        val second = reserve(
            listOf(ReplyEngine.Decision("General", general), ReplyEngine.Decision("Precio", precio)),
            s, "precio|2", 1_000_000 + 60_000
        )
        assertEquals("Precio", second!!.first.text)
    }

    @Test
    fun mismoMensajeRepublicadoNoSeRespondeDosVeces() {
        val s = AutoReplySettings(awayEveryHours = 1)
        val away = listOf(ReplyEngine.Decision("Ausente", null))
        assertNotNull(reserve(away, s, "hola|1", 1_000_000))
        assertNull(reserve(away, s, "hola|1", 1_000_000 + 2 * hour))
    }

    @Test
    fun cadaGrupoLlevaSuPropiaCuenta() {
        val s = AutoReplySettings(awayEveryHours = 24)
        val away = listOf(ReplyEngine.Decision("Ausente", null))
        assertNotNull(reserve(away, s, "a|1", 1_000_000, conversation = "g1"))
        assertNotNull(reserve(away, s, "a|1", 1_000_000, conversation = "g2"))
        assertNull(reserve(away, s, "b|2", 1_000_000 + 60_000, conversation = "g1"))
    }

    @Test
    fun reactivarAusenciaVuelveAEnviar() {
        val s = AutoReplySettings(awayFrequency = ReplyFrequency.ONCE)
        val away = listOf(ReplyEngine.Decision("Ausente", null))
        assertNotNull(reserve(away, s, "a|1", 1_000_000))
        assertNull(reserve(away, s, "b|2", 1_000_000 + hour))
        ReplyGuard.resetAway()
        assertNotNull(reserve(away, s, "c|3", 1_000_000 + 2 * hour))
    }

    @Test
    fun dicePorQueNoResponde() {
        val s = AutoReplySettings()
        val rule = Rule(id = 9, keyword = "", response = "R", matchType = MatchType.ANY,
            frequency = ReplyFrequency.EVERY_HOURS, everyHours = 2)
        val options = listOf(ReplyEngine.Decision("R", rule)).map { it to ReplyGuard.limitFor(it, s, conv) }
        fun detailed(signature: String, now: Long, cooldown: Long = 0) = ReplyGuard.tryReserveFirstDetailed(
            conv, conv, signature, options, cooldown, now
        )

        val t0 = 1_000_000L
        assertTrue(detailed("a|1", t0) is ReplyGuard.Reservation.Reserved)
        // Mismo mensaje otra vez: duplicado (no es un mensaje nuevo).
        assertEquals(ReplyGuard.Reservation.Duplicate, detailed("a|1", t0 + 60_000))
        // Mensaje nuevo con anti-spam de 5 min: espera.
        assertTrue(detailed("b|2", t0 + 60_000, cooldown = 300_000) is ReplyGuard.Reservation.Cooldown)
        // Mensaje nuevo sin anti-spam: la regla espera 2 horas desde t0.
        val freq = detailed("c|3", t0 + hour)
        assertEquals(ReplyGuard.Reservation.Frequency(t0 + 2 * hour), freq)
        // Pasadas las 2 horas vuelve a responder.
        assertTrue(detailed("d|4", t0 + 2 * hour) is ReplyGuard.Reservation.Reserved)
    }

    @Test
    fun unaVezNoTieneFechaDeVuelta() {
        val s = AutoReplySettings()
        val rule = Rule(id = 10, keyword = "", response = "R", matchType = MatchType.ANY,
            frequency = ReplyFrequency.ONCE)
        val options = listOf(ReplyEngine.Decision("R", rule)).map { it to ReplyGuard.limitFor(it, s, conv) }
        assertTrue(ReplyGuard.tryReserveFirstDetailed(conv, conv, "a|1", options, 0, 1_000_000) is ReplyGuard.Reservation.Reserved)
        assertEquals(
            ReplyGuard.Reservation.Frequency(null),
            ReplyGuard.tryReserveFirstDetailed(conv, conv, "b|2", options, 0, 1_000_000 + 100 * hour)
        )
    }

    @Test
    fun alPrenderUnaReglaContestaUnaVezElMensajeQueYaEsperaba() {
        val s = AutoReplySettings(awayFrequency = ReplyFrequency.ONCE)
        val away = ReplyEngine.Decision("Ausente", null)
        val rule = Rule(id = 20, keyword = "", response = "Lista de precios", matchType = MatchType.ANY,
            frequency = ReplyFrequency.ONCE)
        val awayOpt = listOf(away to ReplyGuard.limitFor(away, s, conv))
        val ruleOpt = listOf(ReplyEngine.Decision("Lista de precios", rule))
            .map { it to ReplyGuard.limitFor(it, s, conv) }
        val t0 = 1_000_000L

        // Llega "hola" con la regla apagada: contesta la ausencia.
        assertTrue(ReplyGuard.tryReserveFirstDetailed(conv, conv, "hola|1", awayOpt, 0, t0) is ReplyGuard.Reservation.Reserved)
        // Re-publicacion normal del mismo mensaje con la regla ya prendida: no repite.
        assertEquals(ReplyGuard.Reservation.Duplicate,
            ReplyGuard.tryReserveFirstDetailed(conv, conv, "hola|1", ruleOpt, 0, t0 + 60_000))

        // Se PRENDE la regla: el mismo mensaje que esperaba recibe la regla, una vez.
        assertTrue(ReplyGuard.tryReserveFirstDetailed(conv, conv, "hola|1", ruleOpt, 0, t0 + 60_000, justActivated = true)
            is ReplyGuard.Reservation.Reserved)

        // Apagar y prender otra vez no la manda de nuevo al MISMO mensaje...
        ReplyGuard.resetRule(20)
        assertEquals(ReplyGuard.Reservation.Duplicate,
            ReplyGuard.tryReserveFirstDetailed(conv, conv, "hola|1", ruleOpt, 0, t0 + 120_000, justActivated = true))
        // ...pero si a un mensaje nuevo.
        assertTrue(ReplyGuard.tryReserveFirstDetailed(conv, conv, "otro|2", ruleOpt, 0, t0 + 180_000)
            is ReplyGuard.Reservation.Reserved)
    }

    // --- Varias reglas para el mismo chat ---

    private val anyRules = (1L..5L).map {
        Rule(id = it, keyword = "", response = "M$it", matchType = MatchType.ANY,
            frequency = ReplyFrequency.EVERY_HOURS, everyHours = 12)
    }

    private fun options(rules: List<Rule>) = rules.map {
        val decision = ReplyEngine.Decision(it.response, it)
        decision to ReplyGuard.limitFor(decision, AutoReplySettings(), conv)
    }

    /** Un intento con pausa de 60 s; [followUp] = seguir con el mismo mensaje. */
    private fun attempt(rules: List<Rule>, signature: String, now: Long, followUp: Boolean = false, messageTime: Long = now) =
        ReplyGuard.tryReserveFirstDetailed(
            conv, conv, signature, options(rules), 60_000, now,
            justActivated = followUp, messageTime = if (followUp) messageTime else null
        )!!

    private fun sentText(r: ReplyGuard.Reservation<ReplyEngine.Decision>) =
        (r as? ReplyGuard.Reservation.Reserved)?.choice?.text

    @Test
    fun lasReglasQueSeActivanConLoMismoSeTurnan() {
        // Un solo mensaje cada 12 horas: antes salia siempre M1 y las demas nunca.
        val sent = (0..6).map { sentText(attempt(anyRules, "m$it", 1_000_000 + it * 12 * hour)) }
        assertEquals(listOf("M1", "M2", "M3", "M4", "M5", "M1", "M2"), sent)
    }

    @Test
    fun losTurnosNoLeQuitanSuLugarAUnaPalabraClave() {
        val precio = Rule(id = 9, keyword = "precio", response = "P", everyHours = 1)
        val rules = listOf(precio) + anyRules
        assertEquals("P", sentText(attempt(rules, "precio|1", 1_000_000)))
        assertEquals("M1", sentText(attempt(rules, "precio|2", 1_000_000 + 60_000)))
        // "precio" ya se envio y M2 nunca, pero va primero en la lista.
        assertEquals("P", sentText(attempt(rules, "precio|3", 1_000_000 + 2 * hour)))
    }

    @Test
    fun unMensajePuedeHacerSalirTodasLasQueTocanUnaPorUna() {
        val t0 = 1_000_000L
        var r = attempt(anyRules, "hola", t0)
        val sent = mutableListOf(sentText(r))
        var now = t0
        while (true) {
            // Tras cada envio dice cuanto esperar para la siguiente, o null si ya no queda.
            val wait = r.nextInMillis ?: break
            assertEquals(60_000L, wait)
            now += wait
            r = attempt(anyRules, "hola", now, followUp = true, messageTime = t0)
            sent += sentText(r)
        }
        assertEquals(listOf<String?>("M1", "M2", "M3", "M4", "M5"), sent)
        // Ninguna se repite con ese mismo mensaje.
        assertEquals(ReplyGuard.Reservation.Duplicate, attempt(anyRules, "hola", now + hour, followUp = true, messageTime = t0))
        // Cada una cuenta sus 12 horas desde que salio ella, no desde la primera.
        assertEquals("M1", sentText(attempt(anyRules, "otro|1", t0 + 12 * hour)))
        val second = attempt(anyRules, "otro|2", t0 + 12 * hour + 60_000 - 1, followUp = true)
        assertTrue(second is ReplyGuard.Reservation.Cooldown)
        assertEquals("M2", sentText(attempt(anyRules, "otro|2", t0 + 12 * hour + 60_000)))
    }

    @Test
    fun unMensajeEnPlenaPausaSabeCuantoEsperar() {
        val t0 = 1_000_000L
        attempt(anyRules, "a", t0)
        // A los 4 s (ventana dura) y a los 40 s (tiempo minimo): faltan 56 y 20 s.
        assertEquals(ReplyGuard.Reservation.JustReplied(56_000L), attempt(anyRules, "b", t0 + 4_000))
        assertEquals(ReplyGuard.Reservation.Cooldown(20_000L, 20_000L), attempt(anyRules, "b", t0 + 40_000))
        // Si a ninguna le toca pronto, no hay nada que esperar.
        val soloM1 = anyRules.take(1)
        assertEquals(ReplyGuard.Reservation.JustReplied(null), attempt(soloM1, "b", t0 + 4_000))
        assertEquals(ReplyGuard.Reservation.Cooldown(20_000L, null), attempt(soloM1, "b", t0 + 40_000))
    }

    @Test
    fun esperaUnosMinutosALaSiguientePeroNoHoras() {
        val dos = anyRules.take(2)
        val t0 = 1_000_000L
        attempt(dos, "a", t0)
        attempt(dos, "b", t0 + 4 * 60_000)
        // M1 vuelve a tocar a las 12 h; a M2 le faltan entonces 4 minutos: se la espera.
        assertEquals(4 * 60_000L, attempt(dos, "c", t0 + 12 * hour).nextInMillis)

        ReplyGuard.clearAllForTests()
        attempt(dos, "a", t0)
        attempt(dos, "b", t0 + hour)
        // Si le falta una hora, saldra con un mensaje posterior.
        assertNull(attempt(dos, "c", t0 + 12 * hour).nextInMillis)
    }

    @Test
    fun trasReiniciarLaAppNoRepiteUnaReglaAlMismoMensaje() {
        val uno = anyRules.take(1)
        val messageTime = 1_000_000L
        val key = options(uno).single().second.key
        // La app se reinicio: solo queda lo guardado en la base de datos.
        ReplyGuard.preloadFrequency(mapOf(key to messageTime + 5_000))
        val later = messageTime + 13 * hour
        assertEquals(ReplyGuard.Reservation.Duplicate, attempt(uno, "viejo", later, followUp = true, messageTime = messageTime))
        // A un mensaje nuevo si le contesta: ya pasaron sus 12 horas.
        assertEquals("M1", sentText(attempt(uno, "nuevo", later, followUp = true, messageTime = later - 1_000)))
    }

    // --- Las dos claves de un chat: la de su notificacion y la permanente ---

    private val permanent = "com.whatsapp|0|chat:1203@g.us"

    /** Un intento con M1 en el chat que se reconoce por [key] y, si tiene dos claves, por [other]. */
    private fun attemptAs(key: String, other: String?, signature: String, now: Long): ReplyGuard.Reservation<ReplyEngine.Decision> {
        val decision = ReplyEngine.Decision("M1", anyRules.first())
        val limit = ReplyGuard.limitFor(decision, AutoReplySettings(), key, other)
        return ReplyGuard.tryReserveFirstDetailed(
            key, key, signature, listOf(decision to limit), 60_000, now, otherConversationKey = other
        )!!
    }

    @Test
    fun siCambiaElNumeroDeLaNotificacionLaReglaNoSeRepite() {
        val t0 = 1_000_000L
        assertEquals("M1", sentText(attemptAs(permanent, "numero1", "a", t0)))
        // Antes aqui salia M1 otra vez: con otro numero parecia un chat nuevo.
        assertEquals(
            ReplyGuard.Reservation.Frequency(t0 + 12 * hour),
            attemptAs(permanent, "numero2", "b", t0 + 2 * hour)
        )
        assertEquals("M1", sentText(attemptAs(permanent, "numero3", "c", t0 + 12 * hour)))
    }

    @Test
    fun siFaltaElIdPermanenteValeElNumeroDeLaNotificacion() {
        val t0 = 1_000_000L
        assertEquals("M1", sentText(attemptAs(permanent, "numero1", "a", t0)))
        // Lo siguiente llega sin el id permanente: sigue siendo el mismo chat.
        assertEquals(ReplyGuard.Reservation.Duplicate, attemptAs("numero1", null, "a", t0 + 2_000))
        assertTrue(attemptAs("numero1", null, "b", t0 + 5_000) is ReplyGuard.Reservation.JustReplied)
        assertTrue(attemptAs("numero1", null, "b", t0 + 40_000) is ReplyGuard.Reservation.Cooldown)
        assertTrue(attemptAs("numero1", null, "c", t0 + hour) is ReplyGuard.Reservation.Frequency)
        // Y al reves: se envio sin el id, y el mismo mensaje y el siguiente si lo traen.
        assertEquals("M1", sentText(attemptAs("numero1", null, "d", t0 + 12 * hour)))
        assertEquals(
            ReplyGuard.Reservation.Duplicate,
            attemptAs(permanent, "numero1", "d", t0 + 12 * hour + 90_000)
        )
        assertTrue(attemptAs(permanent, "numero1", "e", t0 + 13 * hour) is ReplyGuard.Reservation.Frequency)
    }

    @Test
    fun lasEsperasGuardadasPorVersionesAnterioresSiguenValiendo() {
        val t0 = 1_000_000L
        // Asi se guardaban hasta la 2.4: solo con el numero de la notificacion.
        ReplyGuard.preloadFrequency(mapOf("rule:1|numero1" to t0))
        assertEquals(
            ReplyGuard.Reservation.Frequency(t0 + 12 * hour),
            attemptAs(permanent, "numero1", "a", t0 + hour)
        )
        assertEquals("M1", sentText(attemptAs(permanent, "numero1", "b", t0 + 12 * hour)))
    }

    @Test
    fun siElEnvioFallaOSeReactivaLaReglaSeLiberanLasDosClaves() {
        val t0 = 1_000_000L
        val failed = attemptAs(permanent, "numero1", "a", t0) as ReplyGuard.Reservation.Reserved
        assertEquals(listOf("rule:1|$permanent", "rule:1|numero1"), failed.limit.keys)
        ReplyGuard.rollback(permanent, permanent, failed.limit, "numero1")
        assertEquals("M1", sentText(attemptAs("numero1", null, "b", t0 + 1_000)))
        // Apagar y prender la regla: vuelve a salir, venga el chat con la clave que venga.
        ReplyGuard.resetRule(1)
        assertEquals("M1", sentText(attemptAs(permanent, "numero1", "c", t0 + hour)))
        ReplyGuard.resetRule(1)
        assertEquals("M1", sentText(attemptAs("numero1", null, "d", t0 + 2 * hour)))
    }
}
