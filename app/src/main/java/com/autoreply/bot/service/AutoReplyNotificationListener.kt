package com.autoreply.bot.service

import android.app.Notification
import android.app.PendingIntent
import android.app.Person
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import com.autoreply.bot.AutoReplyApp
import com.autoreply.bot.domain.ConversationParser
import com.autoreply.bot.domain.ReplyEngine
import com.autoreply.bot.domain.model.AutoReplySettings
import com.autoreply.bot.domain.model.KnownGroup
import com.autoreply.bot.domain.model.LicenseStatus
import com.autoreply.bot.domain.model.ReplyLog
import com.autoreply.bot.domain.model.Rule
import com.autoreply.bot.license.LicenseManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/**
 * Servicio que escucha las notificaciones de otras apps y responde
 * automaticamente usando la accion de respuesta directa (RemoteInput).
 *
 * IMPORTANTE: el estado anti-duplicado vive en [ReplyGuard] (singleton estatico)
 * y NO en campos de esta clase. Android puede tener mas de una instancia de este
 * servicio viva a la vez (sobre todo tras actualizar la app); si el estado fuera
 * por-instancia, ambas responderian y se enviarian mensajes duplicados.
 */
class AutoReplyNotificationListener : NotificationListenerService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Cache en memoria de ajustes y reglas, actualizado de forma reactiva.
    @Volatile
    private var settings: AutoReplySettings = AutoReplySettings()

    @Volatile
    private var rules: List<Rule> = emptyList()

    // Licencia: sin ella, el servicio no responde. Se recalcula tambien de forma
    // periodica (no solo al cambiar el registro) porque el vencimiento depende
    // de la fecha actual, no de un evento.
    @Volatile
    private var licenseActive: Boolean = false

    private val app: AutoReplyApp
        get() = application as AutoReplyApp

    // Evita duplicar los observadores si Android reconecta el servicio varias veces.
    private var observersStarted = false

    override fun onListenerConnected() {
        super.onListenerConnected()
        if (observersStarted) return
        observersStarted = true
        // Observar ajustes y reglas mientras el servicio este vivo.
        app.container.settingsRepository.settings
            .onEach { settings = it }
            .launchIn(scope)

        app.container.ruleRepository.rules
            .onEach { rules = it }
            .launchIn(scope)

        // Precargar el estado de frecuencia persistido en el guard estatico.
        scope.launch {
            val map = app.container.replyStateRepository.getAll()
                .associate { it.key to it.lastReplyAt }
            ReplyGuard.preloadFrequency(map)
        }

        observeLicense()
    }

    private fun observeLicense() {
        app.container.licenseRepository.record
            .onEach { record ->
                licenseActive = LicenseManager.computeStatus(applicationContext, record) is LicenseStatus.Active
            }
            .launchIn(scope)

        // Reevalua el vencimiento aunque el registro no cambie (el tiempo si).
        scope.launch {
            while (isActive) {
                LicenseManager.refreshLastSeen(app.container.licenseRepository)
                val record = app.container.licenseRepository.record.first()
                licenseActive = LicenseManager.computeStatus(applicationContext, record) is LicenseStatus.Active
                delay(LICENSE_RECHECK_INTERVAL_MS)
            }
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        try {
            handleNotification(sbn)
        } catch (t: Throwable) {
            Log.w(TAG, "Error procesando notificacion", t)
        }
    }

    private fun handleNotification(sbn: StatusBarNotification) {
        // Ignorar nuestras propias notificaciones para evitar bucles.
        if (sbn.packageName == packageName) return

        val s = settings
        if (sbn.packageName in s.excludedPackages) return
        // Filtro por apps: si esta activo el modo restringido, solo respondemos
        // a las apps que el usuario eligio explicitamente.
        if (s.restrictToApps && sbn.packageName !in s.allowedPackages) return

        val notification = sbn.notification ?: return

        // Saltar resumenes de grupo: en grupos, WhatsApp publica una notificacion
        // "resumen" ademas de la del mensaje. Si respondieramos a ambas saldria
        // duplicado. Solo procesamos la notificacion concreta del mensaje.
        if (notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return

        val extras = notification.extras ?: return
        val rawTitle = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()

        // Detectar conversacion de grupo (marca de Android + id del chat de
        // WhatsApp + titulo de conversacion; ver ConversationParser.isGroup).
        val conversationTitle = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()
        val groupFlag = if (extras.containsKey(Notification.EXTRA_IS_GROUP_CONVERSATION)) {
            extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false)
        } else {
            null
        }
        val shortcutId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) notification.shortcutId else null
        val isGroup = ConversationParser.isGroup(groupFlag, conversationTitle, listOf(sbn.tag, shortcutId))

        // Solo nos interesan los chats a los que se puede responder directo.
        val replyAction = findReplyAction(notification) ?: return

        val now = System.currentTimeMillis()

        // Clave de CONVERSACION estable e independiente del texto del mensaje.
        val conversationKey = conversationKey(sbn)
        val chatName = if (isGroup) {
            ConversationParser.groupName(conversationTitle, rawTitle)
        } else {
            ConversationParser.cleanName(rawTitle)
        }
        val contactKey = sbn.packageName + "|" + chatName

        // Auto-descubrimiento de grupos: se registra el grupo SIEMPRE que llega
        // un mensaje suyo (aunque las respuestas en grupos esten apagadas o la
        // app este en pausa), asi aparece en la lista para elegirlo en las reglas.
        // Upsert + lectura del ID van juntos en runBlocking para evitar que se
        // lea antes de guardar. Estamos en el hilo binder del sistema (no el
        // principal) y la operacion de Room es de milisegundos.
        var group: KnownGroup? = null
        if (isGroup) {
            val communityParent = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim()
            group = runBlocking {
                app.container.knownGroupRepository.upsert(
                    KnownGroup(
                        packageName = sbn.packageName,
                        groupName = chatName.ifBlank { rawTitle },
                        conversationKey = conversationKey,
                        lastSeenAt = now,
                        communityParent = communityParent?.ifBlank { null }
                    )
                )
                app.container.knownGroupRepository.getByConversationKey(conversationKey)
            }
        }
        val groupId = group?.id
        val groupCategory = group?.category

        if (!licenseActive) return
        if (!s.masterEnabled) return
        if (!ReplyEngine.isWithinSchedule(s, now)) return
        // Filtro global de grupos (ajuste general). Las reglas tienen ademas su
        // propio alcance (todos/solo grupos/solo individuales).
        if (isGroup && !s.replyToGroups) return

        // Ultimo mensaje ENTRANTE (no el nuestro) y su hora real.
        val messageAndStamp = when (val latest = ConversationParser.latestIncoming(readStyleMessages(extras), selfName(extras))) {
            // Lo ultimo del chat es nuestra propia respuesta: nada nuevo.
            ConversationParser.Latest.OwnMessageLast -> return
            is ConversationParser.Latest.Incoming -> latest.text to latest.time
            ConversationParser.Latest.NoStyle -> extractMessage(extras) to fallbackTimestamp(sbn)
        }
        val message = messageAndStamp.first
        val messageStamp = messageAndStamp.second
        if (message.isBlank()) return

        // HUELLA del mensaje entrante = texto + hora real del mensaje. Es estable:
        // si WhatsApp re-publica la notificacion (p. ej. al enviarse nuestra
        // respuesta), el ultimo mensaje entrante sigue siendo el mismo y la huella
        // no cambia -> no respondemos de nuevo. Solo cambia con un mensaje nuevo.
        val signature = message + "|" + messageStamp

        // Respuestas posibles segun reglas + alcance (grupo/individual) + filtro
        // de grupo. Se prueban en orden: si la primera ya respondio a este chat
        // (frecuencia), se intenta la siguiente regla que coincide.
        // Los grupos "No enviar" no reciben nada (ReplyEngine devuelve lista vacia).
        val candidates = ReplyEngine.candidates(message, rules, s, isGroup, groupId, groupCategory)
        if (candidates.isEmpty()) return

        // Reservar el turno de forma atomica y compartida entre instancias.
        // Si no se autoriza (duplicado, cooldown o frecuencia), salimos.
        val (decision, limit) = ReplyGuard.tryReserveFirst(
            conversationKey = conversationKey,
            contactKey = contactKey,
            signature = signature,
            options = candidates.map { it to ReplyGuard.limitFor(it, s, conversationKey) },
            cooldownMillis = s.cooldownSeconds * 1000L,
            now = now
        ) ?: return

        val sent = sendReply(replyAction, decision.text)
        if (!sent) {
            ReplyGuard.rollback(conversationKey, contactKey, limit)
            return
        }

        // Persistir el estado de frecuencia (regla o ausencia) + conversacion.
        scope.launch { app.container.replyStateRepository.markReplied(limit.key, now) }

        // Registrar la respuesta enviada.
        val appLabel = loadAppLabel(sbn.packageName)
        scope.launch {
            app.container.logRepository.add(
                ReplyLog(
                    appPackage = sbn.packageName,
                    appLabel = appLabel,
                    sender = chatName.ifBlank { rawTitle },
                    incomingMessage = message,
                    replyText = decision.text,
                    timestamp = now
                )
            )
        }
    }

    /**
     * Identificador estable de una conversacion.
     *
     * Usa [StatusBarNotification.getKey], el identificador interno y UNICO que
     * Android asigna a cada notificacion/chat. Es el mismo mientras la
     * conversacion exista y NO cambia aunque el titulo muestre "(N mensajes)"
     * ni cuando la app re-publica la notificacion. Asi distinguimos de forma
     * fiable "este chat" de "otro chat" (cada grupo/persona tiene su propia key).
     */
    private fun conversationKey(sbn: StatusBarNotification): String {
        return sbn.packageName + "|" + sbn.key
    }

    /** Extrae el texto del mensaje de los distintos campos posibles. */
    private fun extractMessage(extras: Bundle): String {
        extras.getCharSequence(Notification.EXTRA_TEXT)?.let { if (it.isNotBlank()) return it.toString() }
        extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.let { if (it.isNotBlank()) return it.toString() }
        val lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
        if (!lines.isNullOrEmpty()) return lines.last().toString()
        return ""
    }

    /** Lee la lista de mensajes de la notificacion (MessagingStyle), si la hay. */
    private fun readStyleMessages(extras: Bundle): List<ConversationParser.StyleMessage> {
        @Suppress("DEPRECATION")
        val items = extras.getParcelableArray(Notification.EXTRA_MESSAGES) ?: return emptyList()
        return items.mapNotNull { item ->
            val bundle = item as? Bundle ?: return@mapNotNull null
            val text = bundle.getCharSequence("text")?.toString() ?: return@mapNotNull null
            val sender = bundle.getCharSequence("sender")?.toString()
                ?: senderFromPerson(bundle)
            ConversationParser.StyleMessage(text = text, time = bundle.getLong("time", 0L), sender = sender)
        }
    }

    /** En Android 9+ el remitente puede venir solo como objeto Person. */
    private fun senderFromPerson(bundle: Bundle): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return null
        @Suppress("DEPRECATION")
        val person = bundle.getParcelable<android.os.Parcelable>("sender_person") as? Person
        return person?.name?.toString()
    }

    /** Nombre con el que la app de chat nos muestra a nosotros mismos ("Tu", "You"...). */
    private fun selfName(extras: Bundle): String? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            @Suppress("DEPRECATION")
            val person = extras.getParcelable<android.os.Parcelable>(Notification.EXTRA_MESSAGING_PERSON) as? Person
            person?.name?.toString()?.let { if (it.isNotBlank()) return it }
        }
        @Suppress("DEPRECATION")
        val legacySelf = extras.getCharSequence(Notification.EXTRA_SELF_DISPLAY_NAME)?.toString()
        return legacySelf
    }

    /**
     * Hora del mensaje cuando la notificacion no trae lista de mensajes:
     * "when" de la notificacion y, si no, la hora en que se publico.
     */
    private fun fallbackTimestamp(sbn: StatusBarNotification): Long {
        val whenTime = sbn.notification.`when`
        if (whenTime > 0L) return whenTime
        return sbn.postTime
    }

    /** Localiza la primera accion que tenga una entrada de texto (RemoteInput). */
    private fun findReplyAction(notification: Notification): Notification.Action? {
        val actions = notification.actions ?: return null
        return actions.firstOrNull { action ->
            action.remoteInputs?.any { it.resultKey != null } == true
        }
    }

    /** Envia el texto usando el PendingIntent y RemoteInput de la accion. */
    private fun sendReply(action: Notification.Action, text: String): Boolean {
        val remoteInputs = action.remoteInputs ?: return false
        val intent = Intent()
        val results = Bundle()
        for (remoteInput in remoteInputs) {
            results.putCharSequence(remoteInput.resultKey, text)
        }
        RemoteInput.addResultsToIntent(remoteInputs, intent, results)
        return try {
            action.actionIntent.send(this, 0, intent)
            true
        } catch (e: PendingIntent.CanceledException) {
            Log.w(TAG, "PendingIntent cancelado, no se pudo responder", e)
            false
        }
    }

    private fun loadAppLabel(pkg: String): String = try {
        val pm = packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    } catch (_: Exception) {
        pkg
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        // Algunos telefonos desconectan el servicio y no lo vuelven a conectar
        // solos (deja de responder "de la nada"). Pedimos que lo reconecten.
        try {
            NotificationListenerService.requestRebind(
                ComponentName(this, AutoReplyNotificationListener::class.java)
            )
        } catch (t: Throwable) {
            Log.w(TAG, "No se pudo pedir la reconexion del servicio", t)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
    }

    companion object {
        private const val TAG = "AutoReplyListener"
        private const val LICENSE_RECHECK_INTERVAL_MS = 15 * 60 * 1000L
    }
}
