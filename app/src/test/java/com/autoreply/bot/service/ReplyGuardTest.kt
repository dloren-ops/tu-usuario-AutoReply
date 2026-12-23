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
}
