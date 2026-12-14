package com.autoreply.bot.service

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.service.notification.NotificationListenerService

/**
 * Utilidades para comprobar y abrir el permiso de "Acceso a las notificaciones".
 */
object NotificationAccess {

    fun isEnabled(context: Context): Boolean {
        val enabled = Settings.Secure.getString(
            context.contentResolver,
            "enabled_notification_listeners"
        ) ?: return false
        val component = ComponentName(context, AutoReplyNotificationListener::class.java)
        return enabled.split(":").any {
            val cn = ComponentName.unflattenFromString(it)
            cn != null && cn == component
        }
    }

    /**
     * Pide a Android que vuelva a conectar el lector de notificaciones. Apagar
     * y prender el componente obliga al sistema a soltarlo y conectarlo de
     * nuevo (sirve cuando el permiso esta concedido pero quedo desconectado).
     */
    fun forceRebind(context: Context) {
        val component = ComponentName(context, AutoReplyNotificationListener::class.java)
        val pm = context.packageManager
        try {
            pm.setComponentEnabledSetting(
                component,
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP
            )
            pm.setComponentEnabledSetting(
                component,
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP
            )
        } catch (_: Exception) {
            // Seguir con requestRebind.
        }
        try {
            NotificationListenerService.requestRebind(component)
        } catch (_: Exception) {
            // Si el sistema no lo permite, queda el boton de ajustes.
        }
    }

    /** Intent para abrir la pantalla de ajustes de acceso a notificaciones. */
    fun settingsIntent(): Intent =
        Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}
