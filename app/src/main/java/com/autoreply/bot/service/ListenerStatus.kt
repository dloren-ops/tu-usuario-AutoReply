package com.autoreply.bot.service

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Estado del lector de notificaciones, para mostrarlo en Inicio.
 *
 * Que el permiso este concedido NO garantiza que Android tenga conectado el
 * servicio: algunos telefonos, tras actualizar la app o para ahorrar bateria,
 * lo dejan desconectado y la app deja de ver mensajes sin avisar.
 */
object ListenerStatus {
    private val _connected = MutableStateFlow(false)
    /** true mientras Android tiene conectado el servicio. */
    val connected: StateFlow<Boolean> = _connected.asStateFlow()

    private val _lastReceivedAt = MutableStateFlow(0L)
    /** Cuando llego la ultima notificacion (de cualquier app); 0 = ninguna aun. */
    val lastReceivedAt: StateFlow<Long> = _lastReceivedAt.asStateFlow()

    fun setConnected(value: Boolean) {
        _connected.value = value
    }

    fun notificationReceived(at: Long) {
        _lastReceivedAt.value = at
    }
}
