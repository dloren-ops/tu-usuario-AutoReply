package com.autoreply.bot.domain.model

/**
 * Categoria en la que el usuario organiza cada grupo (pestaña "Grupos").
 * Las reglas pueden aplicarse solo a ciertas categorias, y los grupos
 * [DO_NOT_SEND] nunca reciben respuestas (ni reglas ni mensaje de ausencia).
 */
enum class GroupCategory {
    /** Todavia sin clasificar: se comporta como antes. */
    NONE,

    /** Clientes finales. */
    FINAL_CLIENT,

    /** Mayoristas / revendedores. */
    WHOLESALE,

    /** Grupos a los que NUNCA se les envia nada. */
    DO_NOT_SEND;

    val label: String
        get() = when (this) {
            NONE -> "Sin clasificar"
            FINAL_CLIENT -> "Clientes finales"
            WHOLESALE -> "Mayoristas"
            DO_NOT_SEND -> "No enviar"
        }

    companion object {
        /** Categorias que se pueden elegir en una regla (las que si reciben mensajes). */
        val forRules: List<GroupCategory> = listOf(FINAL_CLIENT, WHOLESALE)

        fun fromStored(value: String?): GroupCategory =
            entries.firstOrNull { it.name == value } ?: NONE
    }
}
