package com.autoreply.bot.service

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicLong

/**
 * Diagnostico: las ultimas notificaciones que recibio la app y que hizo con
 * cada una (pestaña Registro > "Notificaciones"). Sirve para ver, por ejemplo,
 * si de un grupo NO llega ninguna notificacion o si llega pero sin la opcion
 * "Responder". Vive solo en memoria (se borra al cerrar la app).
 */
object NotificationDiagnostics {

    data class Entry(
        val id: Long,
        val time: Long,
        val packageName: String,
        /** Titulo de la notificacion (nombre del chat o "Grupo: Persona"). */
        val title: String,
        /** Titulo de conversacion (en grupos suele ser el nombre del grupo). */
        val conversationTitle: String?,
        /** Marca "es grupo" que manda la app de chat (null = no la manda). */
        val groupFlag: Boolean?,
        val isGroup: Boolean,
        /** Identificadores del chat (tag y shortcutId de la notificacion). */
        val ids: String,
        val hasReplyAction: Boolean,
        val isSummary: Boolean,
        /** Que hizo la app con ella. */
        val result: String
    )

    private const val MAX_ENTRIES = 80
    private val nextId = AtomicLong(1)
    private val _entries = MutableStateFlow<List<Entry>>(emptyList())
    val entries: StateFlow<List<Entry>> = _entries.asStateFlow()

    /** Agrega una notificacion recibida y devuelve su id (para [setResult]). */
    fun add(entry: Entry): Long {
        val id = nextId.getAndIncrement()
        _entries.update { (listOf(entry.copy(id = id)) + it).take(MAX_ENTRIES) }
        return id
    }

    fun setResult(id: Long, result: String) {
        _entries.update { list -> list.map { if (it.id == id) it.copy(result = result) else it } }
    }

    fun clear() {
        _entries.value = emptyList()
    }
}
