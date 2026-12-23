package com.autoreply.bot.domain

import com.autoreply.bot.domain.model.AutoReplySettings
import com.autoreply.bot.domain.model.GroupCategory
import com.autoreply.bot.domain.model.MatchType
import com.autoreply.bot.domain.model.ReplyScope
import com.autoreply.bot.domain.model.Rule
import java.util.Calendar

/**
 * Logica pura (sin dependencias de Android) para decidir que responder.
 * Al ser pura, es facil de probar y reutilizar.
 */
object ReplyEngine {

    /** Resultado de evaluar un mensaje: que texto enviar y por que regla. */
    data class Decision(
        val text: String,
        /** Regla que coincidio, o null si es el mensaje de ausencia global. */
        val rule: Rule?
    )

    /**
     * Decide la respuesta para un mensaje entrante.
     *
     * @param message texto recibido
     * @param rules reglas habilitadas, ya ordenadas por prioridad
     * @param settings ajustes actuales
     * @param isGroup si la conversacion es un grupo
     * @param groupId ID del grupo en la base de datos local (null si no se conoce aun)
     * @return la decision (texto + regla), o null si no se debe responder
     */
    fun decideReply(
        message: String,
        rules: List<Rule>,
        settings: AutoReplySettings,
        isGroup: Boolean,
        groupId: Long? = null,
        groupCategory: GroupCategory? = null
    ): Decision? = candidates(message, rules, settings, isGroup, groupId, groupCategory).firstOrNull()

    /**
     * Todas las respuestas posibles para un mensaje, en orden de preferencia:
     * cada regla que coincide (en orden de prioridad) y, SOLO si ninguna regla
     * coincide, el mensaje de ausencia.
     *
     * Se devuelven todas (y no solo la primera) porque la primera puede estar
     * en espera por su frecuencia ("una vez" / "cada X horas"): en ese caso se
     * prueba la siguiente regla que coincide, en vez de no responder nada.
     */
    fun candidates(
        message: String,
        rules: List<Rule>,
        settings: AutoReplySettings,
        isGroup: Boolean,
        groupId: Long? = null,
        groupCategory: GroupCategory? = null
    ): List<Decision> {
        val trimmed = message.trim()
        if (trimmed.isEmpty()) return emptyList()

        // Grupos marcados "No enviar": nunca se responde nada (ni reglas ni ausencia).
        if (isGroup && groupCategory == GroupCategory.DO_NOT_SEND) return emptyList()

        // 1) Reglas que coinciden en texto, alcance (grupo/individual) y filtro de grupo.
        val matched = rules.filter {
            it.enabled && scopeMatches(it.scope, isGroup) && groupAllowed(it, isGroup, groupId, groupCategory) && matches(trimmed, it)
        }
        if (matched.isNotEmpty()) return matched.map { Decision(it.response, it) }

        // 2) Mensaje de ausencia global (si esta activo).
        if (settings.awayMessageEnabled && settings.awayMessage.isNotBlank()) {
            return listOf(Decision(settings.awayMessage, null))
        }

        return emptyList()
    }

    /**
     * Explica, en palabras simples, por que [candidates] no dio ninguna respuesta
     * para este mensaje. Se muestra en la pestaña "Grupos" para que el usuario
     * sepa por que un grupo no recibio el mensaje.
     */
    fun explainNoCandidates(
        message: String,
        rules: List<Rule>,
        isGroup: Boolean,
        groupId: Long? = null,
        groupCategory: GroupCategory? = null
    ): String {
        val trimmed = message.trim()
        if (isGroup && groupCategory == GroupCategory.DO_NOT_SEND) {
            return "No se respondio: el grupo esta en \"No enviar\"."
        }
        val active = rules.filter { it.enabled && scopeMatches(it.scope, isGroup) }
        if (active.isEmpty()) {
            return if (isGroup) {
                "No se respondio: ninguna regla encendida responde en grupos."
            } else {
                "No se respondio: ninguna regla encendida responde en chats individuales."
            }
        }
        // La palabra coincide, pero el grupo no esta elegido en la regla.
        val blockedByGroup = active.firstOrNull {
            matches(trimmed, it) && !groupAllowed(it, isGroup, groupId, groupCategory)
        }
        if (blockedByGroup != null) {
            return "No se respondio: este grupo no esta marcado en la regla " +
                "\"${ruleName(blockedByGroup)}\" (ni por grupo ni por categoria)."
        }
        return "No se respondio: el mensaje no tiene la palabra clave de ninguna regla " +
            "para este grupo, y el mensaje de ausencia esta apagado."
    }

    /** Nombre corto de una regla para mostrarlo al usuario. */
    fun ruleName(rule: Rule): String =
        rule.title.trim().ifBlank { rule.keyword.trim().ifBlank { "Cualquier mensaje" } }

    /**
     * Comprueba si el grupo esta permitido por la regla.
     * - Si no es grupo, no se filtra (el scope ya controla eso).
     * - Si la regla no elige grupos NI categorias, aplica a todos (comportamiento anterior).
     * - Si elige grupos y/o categorias, aplica al grupo si esta en los grupos
     *   elegidos O su categoria esta entre las elegidas.
     * - Si groupId es null (grupo no esta aun en la BD), se permite (no bloquear en primer contacto).
     */
    fun groupAllowed(
        rule: Rule,
        isGroup: Boolean,
        groupId: Long?,
        groupCategory: GroupCategory? = null
    ): Boolean {
        if (!isGroup) return true
        if (rule.allowedGroupIds.isEmpty() && rule.allowedCategories.isEmpty()) return true
        if (groupId == null) return true
        return groupId in rule.allowedGroupIds ||
            (groupCategory != null && groupCategory in rule.allowedCategories)
    }

    /** Comprueba si el alcance de la regla aplica a este tipo de conversacion. */
    fun scopeMatches(scope: ReplyScope, isGroup: Boolean): Boolean = when (scope) {
        ReplyScope.ALL -> true
        ReplyScope.GROUPS_ONLY -> isGroup
        ReplyScope.INDIVIDUAL_ONLY -> !isGroup
    }

    /** Comprueba si un mensaje coincide con una regla, ignorando mayusculas. */
    fun matches(message: String, rule: Rule): Boolean {
        val msg = message.trim().lowercase()
        val key = rule.keyword.trim().lowercase()
        return when (rule.matchType) {
            MatchType.ANY -> true
            MatchType.CONTAINS -> key.isNotEmpty() && msg.contains(key)
            MatchType.EXACT -> msg == key
            MatchType.STARTS_WITH -> key.isNotEmpty() && msg.startsWith(key)
        }
    }

    /**
     * Indica si en el instante [timeMillis] esta dentro de la ventana de actividad
     * configurada. Si el horario esta desactivado, siempre es true.
     * Soporta ventanas que cruzan la medianoche (ej. 22:00 a 06:00).
     */
    fun isWithinSchedule(settings: AutoReplySettings, timeMillis: Long): Boolean {
        if (!settings.scheduleEnabled) return true

        val cal = Calendar.getInstance().apply { timeInMillis = timeMillis }
        // Convertir Calendar.DAY_OF_WEEK (Dom=1..Sab=7) a ISO (Lun=1..Dom=7).
        val isoDay = ((cal.get(Calendar.DAY_OF_WEEK) + 5) % 7) + 1
        if (isoDay !in settings.activeDays) return false

        val minutesNow = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        val start = settings.startMinutes
        val end = settings.endMinutes

        return if (start <= end) {
            minutesNow in start..end
        } else {
            // Ventana que cruza medianoche.
            minutesNow >= start || minutesNow <= end
        }
    }
}
