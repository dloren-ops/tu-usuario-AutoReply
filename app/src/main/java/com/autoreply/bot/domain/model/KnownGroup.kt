package com.autoreply.bot.domain.model

/**
 * Grupo descubierto automaticamente a partir de notificaciones recibidas.
 * Se usa para mostrar al usuario una lista de grupos donde puede aplicar cada regla.
 */
data class KnownGroup(
    val id: Long = 0,
    val packageName: String,
    val groupName: String,
    val conversationKey: String,
    val lastSeenAt: Long,
    val communityParent: String? = null,
    /** Categoria elegida por el usuario en la pestaña "Grupos". */
    val category: GroupCategory = GroupCategory.NONE,
    /**
     * Que paso con el ultimo mensaje de este grupo: "Respondido con ..." o el
     * motivo por el que NO se respondio. Se muestra en la pestaña "Grupos" para
     * saber por que un grupo no recibio la respuesta. Null = aun sin datos.
     */
    val lastStatus: String? = null,
    /** Cuando se guardo [lastStatus] (0 = nunca). */
    val lastStatusAt: Long = 0L
)
