package com.autoreply.bot.service

import com.autoreply.bot.domain.ReplyEngine
import com.autoreply.bot.domain.model.AutoReplySettings
import com.autoreply.bot.domain.model.MatchType
import com.autoreply.bot.domain.model.ReplyFrequency
import com.autoreply.bot.domain.model.Rule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
}
