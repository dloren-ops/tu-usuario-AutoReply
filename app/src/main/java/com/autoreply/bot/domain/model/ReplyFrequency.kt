package com.autoreply.bot.domain.model

/**
 * Con que frecuencia responde una regla (o el mensaje de ausencia) a una misma
 * conversacion.
 *
 * Ya NO existe la opcion "Siempre" (responder a cada mensaje): en los grupos
 * mandaba una respuesta por cada mensaje del chat. Las reglas que la tenian
 * guardada se leen como [EVERY_HOURS] (ver [fromStored]).
 */
enum class ReplyFrequency {
    /**
     * Responde UNA sola vez por conversacion, aunque sigan llegando mensajes.
     * Vuelve a responder cuando el usuario reactiva la regla (o el mensaje de
     * ausencia).
     */
    ONCE,

    /** Responde como mucho una vez cada cierto numero de horas por conversacion. */
    EVERY_HOURS;

    val label: String
        get() = when (this) {
            ONCE -> "Una vez (hasta reactivar)"
            EVERY_HOURS -> "Cada ciertas horas"
        }

    companion object {
        /** Frecuencia por defecto para reglas nuevas y para el mensaje de ausencia. */
        val DEFAULT = EVERY_HOURS

        /**
         * Convierte el valor guardado (base de datos / ajustes) a una frecuencia.
         * "ALWAYS" (la opcion vieja "Siempre") o cualquier valor desconocido pasa
         * a ser [EVERY_HOURS], asi nunca se vuelve a responder a cada mensaje.
         */
        fun fromStored(value: String?): ReplyFrequency =
            entries.firstOrNull { it.name == value } ?: EVERY_HOURS
    }
}
