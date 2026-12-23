package com.autoreply.bot.domain

/**
 * Logica pura (sin Android) para entender una notificacion de chat:
 * - si es de un GRUPO o de un chat individual,
 * - el nombre limpio del grupo/contacto,
 * - cual es el ultimo mensaje ENTRANTE (no el nuestro).
 *
 * El servicio le pasa los datos crudos de la notificacion; al ser pura se puede
 * probar sin telefono (ver ConversationParserTest).
 */
object ConversationParser {

    /** Un mensaje de la notificacion (MessagingStyle). [sender] es null si lo mandamos nosotros. */
    data class StyleMessage(
        val text: String,
        val time: Long,
        val sender: String?
    )

    /** Resultado de buscar el ultimo mensaje entrante. */
    sealed interface Latest {
        /** La notificacion no trae lista de mensajes: usar el texto general. */
        data object NoStyle : Latest

        /**
         * Lo ultimo del chat es un mensaje NUESTRO (p. ej. la notificacion se
         * re-publico al enviar nuestra respuesta): no hay nada nuevo que responder.
         */
        data object OwnMessageLast : Latest

        /** Ultimo mensaje entrante: su texto y su hora real. */
        data class Incoming(val text: String, val time: Long) : Latest
    }

    /**
     * Decide si la conversacion es un grupo.
     *
     * Antes solo se miraba la marca "es grupo" de Android; WhatsApp no siempre la
     * pone, y esos grupos no se reconocian. Ahora tambien se usa:
     * - el identificador interno del chat de WhatsApp (termina en "@g.us" en los
     *   grupos y en "@s.whatsapp.net" / "@lid" en los chats individuales),
     * - el "titulo de conversacion", que las apps solo ponen en los grupos cuando
     *   no mandan la marca.
     *
     * @param groupFlag la marca de Android, o null si la app no la mando
     * @param conversationTitle titulo de conversacion (MessagingStyle), si hay
     * @param ids identificadores del chat (tag de la notificacion, shortcutId...)
     */
    fun isGroup(groupFlag: Boolean?, conversationTitle: String?, ids: List<String?>): Boolean {
        if (groupFlag == true) return true
        val cleanIds = ids.filterNotNull().map { it.lowercase() }
        if (cleanIds.any { it.contains("@g.us") }) return true
        if (cleanIds.any { it.contains("@s.whatsapp.net") || it.contains("@lid") }) return false
        if (groupFlag == null && !conversationTitle.isNullOrBlank()) return true
        return false
    }

    /**
     * Identificador PERMANENTE del chat de WhatsApp ("1203...@g.us" en grupos),
     * tomado del tag o del shortcutId de la notificacion. No cambia nunca, a
     * diferencia del numero interno de la notificacion. Null si no viene.
     */
    fun chatId(ids: List<String?>): String? =
        ids.asSequence()
            .filterNotNull()
            .map { it.trim().lowercase() }
            .firstOrNull { it.contains("@") && !it.contains(" ") }

    private val GROUP_ID = Regex("""[^@\s]+@g\.us""")
    private val PERSON_ID = Regex("""[^@\s]+@(s\.whatsapp\.net|lid)""")

    /**
     * Como [chatId], pero solo si con seguridad es el identificador de ESTE chat
     * de WhatsApp. Lo usa la cuenta de cuando respondio cada regla, donde
     * confundir dos chats dejaria a uno sin respuesta: no vale el id de una
     * persona en la notificacion de un grupo, ni un "@" de otra app (que podria
     * ser el correo de la cuenta, igual en todos sus chats).
     */
    fun permanentChatId(ids: List<String?>, isGroup: Boolean): String? {
        val valid = if (isGroup) GROUP_ID else PERSON_ID
        return ids.filterNotNull().map { it.trim().lowercase() }.firstOrNull { valid.matches(it) }
    }

    /**
     * Nombre limpio del grupo: el titulo de conversacion si existe; si no, el
     * titulo de la notificacion sin el "Remitente" (WhatsApp a veces pone
     * "Grupo: Remitente"). Siempre sin el contador "(3 mensajes)".
     */
    fun groupName(conversationTitle: String?, title: String): String {
        val conv = conversationTitle?.let { cleanName(it) }.orEmpty()
        if (conv.isNotBlank()) return conv
        val cleanTitle = cleanName(title)
        val idx = cleanTitle.indexOf(": ")
        return if (idx > 0) cleanTitle.substring(0, idx).trim() else cleanTitle
    }

    /**
     * Nombre de grupo para COMPARAR: sin "(N mensajes)", sin ": Remitente", sin
     * espacios dobles ni mayusculas. Las versiones viejas guardaban nombres como
     * "Grupo  (28 mensajes): ~ Persona", que asi coinciden con "Grupo".
     */
    fun comparableGroupName(name: String): String =
        groupName(null, name).replace(spacesRegex, " ").trim().lowercase()

    private val spacesRegex = Regex("\\s+")

    private val counterRegex = Regex(
        """\s*\(\s*\d+\s+(mensajes?|messages?|mensagens?|nuevos?|new)[^)]*\)""",
        RegexOption.IGNORE_CASE
    )

    // Caracteres invisibles que WhatsApp mete en nombres y numeros.
    private val invisibleRegex = Regex("[\\u200B-\\u200F\\u202A-\\u202E\\u2066-\\u2069\\uFEFF]")

    /** Quita el contador "(N mensajes)" y caracteres invisibles. */
    fun cleanName(raw: String): String =
        raw.replace(invisibleRegex, "").replace(counterRegex, "").trim()

    /**
     * Busca el ultimo mensaje ENTRANTE de la lista.
     *
     * Si la app marca quien manda cada mensaje, se ignoran los nuestros (sender
     * nulo o igual a nuestro nombre). Si la app no marca a nadie, se toma el
     * ultimo mensaje tal cual (comportamiento anterior).
     */
    fun latestIncoming(messages: List<StyleMessage>, selfName: String?): Latest {
        val withText = messages.filter { it.text.isNotBlank() }
        if (withText.isEmpty()) return Latest.NoStyle

        val appMarksSenders = withText.any { !it.sender.isNullOrBlank() }
        if (!appMarksSenders) {
            val last = newest(withText)
            return Latest.Incoming(last.text, last.time)
        }

        val self = selfName?.trim()?.takeIf { it.isNotEmpty() }
        fun isOwn(m: StyleMessage): Boolean =
            m.sender.isNullOrBlank() || (self != null && m.sender.trim() == self)

        if (isOwn(newest(withText))) return Latest.OwnMessageLast

        val last = newest(withText.filterNot { isOwn(it) })
        return Latest.Incoming(last.text, last.time)
    }

    /** El mensaje mas nuevo; con la misma hora gana el que esta mas abajo en la lista. */
    private fun newest(list: List<StyleMessage>): StyleMessage =
        list.withIndex().maxWith(compareBy({ it.value.time }, { it.index })).value
}
