package com.autoreply.bot.domain

import com.autoreply.bot.domain.ConversationParser.Latest
import com.autoreply.bot.domain.ConversationParser.StyleMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationParserTest {

    // --- Deteccion de grupos ---

    @Test
    fun grupoPorMarcaDeAndroid() {
        assertTrue(ConversationParser.isGroup(true, null, listOf(null)))
    }

    @Test
    fun grupoDeWhatsAppSinMarcaSeReconocePorSuId() {
        // WhatsApp a veces no manda la marca de grupo (o la manda en false).
        assertTrue(ConversationParser.isGroup(null, null, listOf("120363012345678901@g.us")))
        assertTrue(ConversationParser.isGroup(false, null, listOf(null, "120363012345678901@g.us")))
    }

    @Test
    fun chatIndividualDeWhatsAppNoEsGrupo() {
        assertFalse(ConversationParser.isGroup(null, "Algo", listOf("5491122334455@s.whatsapp.net")))
        assertFalse(ConversationParser.isGroup(null, null, listOf("123456789@lid")))
        assertFalse(ConversationParser.isGroup(false, null, listOf("5491122334455@s.whatsapp.net")))
    }

    @Test
    fun tituloDeConversacionSinMarcaEsGrupo() {
        assertTrue(ConversationParser.isGroup(null, "Familia", listOf("tag-sin-id")))
    }

    @Test
    fun marcaFalseExplicitaYSinIdNoEsGrupo() {
        assertFalse(ConversationParser.isGroup(false, "Juan", listOf("tag")))
    }

    @Test
    fun chatNormalSinNadaNoEsGrupo() {
        assertFalse(ConversationParser.isGroup(null, null, listOf(null, null)))
    }

    // --- Nombre del grupo ---

    @Test
    fun nombreDelGrupoSinContador() {
        assertEquals("Familia", ConversationParser.groupName("Familia (3 mensajes)", "Familia (3 mensajes): Juan"))
        assertEquals("Ventas", ConversationParser.groupName(null, "Ventas: Pedro"))
        assertEquals("Ventas", ConversationParser.groupName("", "Ventas (12 messages): Pedro"))
        assertEquals("Amigos", ConversationParser.groupName(null, "Amigos"))
    }

    @Test
    fun limpiaCaracteresInvisibles() {
        assertEquals("Juan", ConversationParser.cleanName("‪Juan‬"))
    }

    // --- Ultimo mensaje entrante ---

    @Test
    fun sinListaDeMensajes() {
        assertEquals(Latest.NoStyle, ConversationParser.latestIncoming(emptyList(), null))
    }

    @Test
    fun tomaElUltimoMensajeEntrante() {
        val msgs = listOf(
            StyleMessage("hola", 1000, "Juan"),
            StyleMessage("precio?", 2000, "Pedro")
        )
        assertEquals(Latest.Incoming("precio?", 2000), ConversationParser.latestIncoming(msgs, "Tu"))
    }

    @Test
    fun siLoUltimoEsNuestraRespuestaNoHayNadaNuevo() {
        // Al enviar nuestra respuesta WhatsApp re-publica la notificacion con ella al final.
        val msgs = listOf(
            StyleMessage("hola", 1000, "Juan"),
            StyleMessage("Te respondo luego", 2000, null)
        )
        assertEquals(Latest.OwnMessageLast, ConversationParser.latestIncoming(msgs, null))
    }

    @Test
    fun nuestroMensajeConNombrePropioTambienSeIgnora() {
        val msgs = listOf(
            StyleMessage("hola", 1000, "Juan"),
            StyleMessage("respuesta", 2000, "Tú")
        )
        assertEquals(Latest.OwnMessageLast, ConversationParser.latestIncoming(msgs, "Tú"))
    }

    @Test
    fun mensajeNuevoDespuesDeNuestraRespuesta() {
        val msgs = listOf(
            StyleMessage("hola", 1000, "Juan"),
            StyleMessage("respuesta", 2000, null),
            StyleMessage("gracias", 3000, "Juan")
        )
        assertEquals(Latest.Incoming("gracias", 3000), ConversationParser.latestIncoming(msgs, null))
    }

    @Test
    fun appQueNoMarcaRemitentesUsaElUltimo() {
        val msgs = listOf(
            StyleMessage("uno", 1000, null),
            StyleMessage("dos", 2000, null)
        )
        assertEquals(Latest.Incoming("dos", 2000), ConversationParser.latestIncoming(msgs, null))
    }

    @Test
    fun identificadorPermanenteDelChat() {
        assertEquals(
            "120363041234567890@g.us",
            ConversationParser.chatId(listOf(null, "120363041234567890@G.us "))
        )
        // Toma el primero que sea un id de chat (el tag antes que el shortcutId).
        assertEquals("123@g.us", ConversationParser.chatId(listOf("123@g.us", "999@g.us")))
        // Sin id de chat: null (se usa la identificacion de la notificacion).
        assertNull(ConversationParser.chatId(listOf(null, "conversation_1")))
        assertNull(ConversationParser.chatId(emptyList()))
    }

    @Test
    fun nombreViejoDeGrupoCoincideConElNuevo() {
        // Asi lo guardaban las versiones viejas (captura del dueño).
        val viejo = "TRUEQUES APIA #2  (28 mensajes): ~ Héctor"
        assertEquals("trueques apia #2", ConversationParser.comparableGroupName(viejo))
        assertEquals(
            ConversationParser.comparableGroupName("TRUEQUES APIA #2"),
            ConversationParser.comparableGroupName(viejo)
        )
        assertTrue(
            ConversationParser.comparableGroupName("Ofertas Pamplona") !=
                ConversationParser.comparableGroupName("TRUEQUES APIA #2")
        )
    }

    @Test
    fun idPermanenteSoloSiEsElDeEseChatDeWhatsApp() {
        fun id(isGroup: Boolean, vararg ids: String?) = ConversationParser.permanentChatId(ids.toList(), isGroup)
        assertEquals("120363041234567890@g.us", id(true, "Ab3xYz==", " 120363041234567890@G.us"))
        assertEquals("5491122334455@s.whatsapp.net", id(false, null, "5491122334455@s.whatsapp.net"))
        assertEquals("98765@lid", id(false, "98765@lid", null))
        // El id de quien escribe no es el del grupo: juntaria el grupo con el chat de esa persona.
        assertNull(id(true, "tag", "5491122334455@s.whatsapp.net"))
        assertNull(id(false, "tag", "120363041234567890@g.us"))
        // Otra app: el correo de la cuenta puede ser el mismo en todos sus chats.
        assertNull(id(false, "cuenta@correo.com", "conversation_1"))
        assertNull(id(true, null, "", "@g.us"))
    }
}
