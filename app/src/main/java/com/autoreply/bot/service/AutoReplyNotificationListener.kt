package com.autoreply.bot.service

import android.app.Notification
import android.app.PendingIntent
import android.app.Person
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import com.autoreply.bot.AutoReplyApp
import com.autoreply.bot.data.repository.KnownGroupRepository
import com.autoreply.bot.domain.ConversationParser
import com.autoreply.bot.domain.ReplyEngine
import com.autoreply.bot.domain.model.AutoReplySettings
import com.autoreply.bot.domain.model.KnownGroup
import com.autoreply.bot.domain.model.LicenseStatus
import com.autoreply.bot.domain.model.ReplyLog
import com.autoreply.bot.domain.model.Rule
import com.autoreply.bot.license.LicenseManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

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

    // Lo que habia antes del ultimo cambio, para saber que se acaba de PRENDER.
    // Null = aun no se leyo (al conectar el servicio no se revisa nada).
    @Volatile
    private var previousSettings: AutoReplySettings? = null

    @Volatile
    private var previousEnabledRuleIds: Set<Long>? = null

    /** Que respuestas se acaban de prender (ver [requestPendingScan]). */
    private sealed interface PendingScan {
        /** Se prendio la app o "Responder en grupos": todas las respuestas. */
        data object All : PendingScan

        /** Se prendieron estas reglas: solo ellas. */
        data class Rules(val ids: Set<Long>) : PendingScan

        /** Se prendio el mensaje de ausencia: solo el. */
        data object Away : PendingScan

        /**
         * La app estuvo dormida (el telefono la congelo o la cerro): se revisan
         * los mensajes que llegaron desde [since] y no se pudieron ver.
         */
        data class CatchUp(val since: Long) : PendingScan

        /**
         * A un chat ya contestado le faltan otras reglas que tambien tocan
         * (ajuste "Enviar todas las reglas activas", ver [followUpLater]).
         */
        data object FollowUp : PendingScan
    }

    /**
     * Lo que falta contestar en un chat. Se guarda la notificacion entera para
     * poder usar su boton "Responder" aunque WhatsApp ya la haya quitado de la
     * barra al contestar la primera vez.
     */
    private class FollowUps {
        /** Ultimo mensaje por cada grupo de reglas que activa; el mas nuevo, al final. */
        val messages = LinkedHashMap<List<Long?>, StatusBarNotification>()

        /** Turno que esta esperando su hora (null = ninguno). */
        var timer: Job? = null
    }

    /** Respuestas que faltan, por chat. Solo se usa desde el hilo principal. */
    private val followUps = HashMap<String, FollowUps>()

    /** Las respuestas que faltan salen de una en una, aunque sean de varios chats. */
    private val followUpGate = Mutex()

    private val wakeLock by lazy {
        (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AutoReply:respuestas")
    }

    /** Carga del estado de frecuencia guardado (se espera a que termine; ver [loadState]). */
    @Volatile
    private var frequencyPreload: Job? = null

    /** Ya se leyo todo lo guardado: se puede decidir que responder. */
    @Volatile
    private var stateLoaded = false

    private val heartbeatPrefs by lazy { getSharedPreferences(HEARTBEAT_PREFS, MODE_PRIVATE) }

    override fun onListenerConnected() {
        super.onListenerConnected()
        ListenerStatus.setConnected(true)
        // Cada vez que Android (re)conecta el servicio: si estuvo un rato sin
        // funcionar, ponerse al dia con lo que llego mientras tanto.
        checkForSleepGap()
        if (observersStarted) return
        observersStarted = true
        // Observar ajustes y reglas mientras el servicio este vivo.
        // Ademas de guardar los ajustes y reglas, se detecta cuando el usuario
        // PRENDE algo (una regla, la app, el mensaje de ausencia o las respuestas
        // en grupos): en ese momento se contestan, una vez, los mensajes que ya
        // habian llegado y siguen en la barra de notificaciones.
        app.container.settingsRepository.settings
            .onEach { new ->
                val old = previousSettings
                settings = new
                previousSettings = new
                if (old == null) return@onEach
                when {
                    !old.masterEnabled && new.masterEnabled -> requestPendingScan(PendingScan.All)
                    !old.replyToGroups && new.replyToGroups -> requestPendingScan(PendingScan.All)
                    !old.awayMessageEnabled && new.awayMessageEnabled -> requestPendingScan(PendingScan.Away)
                }
            }
            .launchIn(scope)

        app.container.ruleRepository.rules
            .onEach { list ->
                rules = list
                val enabledNow = list.filter { it.enabled }.map { it.id }.toSet()
                val before = previousEnabledRuleIds
                previousEnabledRuleIds = enabledNow
                if (before == null) return@onEach
                // Reglas recien prendidas (o recien creadas ya prendidas).
                val turnedOn = enabledNow - before
                if (turnedOn.isNotEmpty()) requestPendingScan(PendingScan.Rules(turnedOn))
            }
            .launchIn(scope)

        // Precargar el estado de frecuencia persistido en el guard estatico.
        frequencyPreload = scope.launch {
            val map = app.container.replyStateRepository.getAll()
                .associate { it.key to it.lastReplyAt }
            ReplyGuard.preloadFrequency(map)
        }

        observeLicense()

        // Latido: cada minuto anota que la app esta funcionando. Si entre dos
        // latidos paso mucho mas tiempo, el telefono la tuvo congelada.
        scope.launch {
            while (isActive) {
                delay(HEARTBEAT_INTERVAL_MS)
                checkForSleepGap()
            }
        }
    }

    /**
     * Compara la hora con el ultimo latido. Si la app estuvo sin funcionar mas
     * de [SLEEP_GAP_MS], revisa los mensajes que llegaron en ese tiempo (los que
     * siguen en la barra de notificaciones). Siempre anota el latido nuevo.
     */
    @Synchronized
    private fun checkForSleepGap() {
        val now = System.currentTimeMillis()
        val last = heartbeatPrefs.getLong(KEY_LAST_ALIVE, 0L)
        heartbeatPrefs.edit().putLong(KEY_LAST_ALIVE, now).apply()
        if (last > 0L && now - last > SLEEP_GAP_MS) {
            // Un minuto de margen: lo que llego justo antes de dormirse tambien.
            requestPendingScan(PendingScan.CatchUp(since = last - HEARTBEAT_INTERVAL_MS))
        }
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

    /**
     * Revisa los mensajes que YA estaban en la barra de notificaciones y los
     * contesta (una vez) con lo que se acaba de prender. Solo se puede con los
     * que siguen ahi: si el chat ya se abrio o se borro la notificacion, WhatsApp
     * no deja responder desde fuera.
     */
    private fun requestPendingScan(scan: PendingScan) {
        scope.launch(Dispatchers.Main) {
            // Esperar a que terminen de guardarse los cambios (p. ej. el reinicio
            // de la frecuencia al reactivar una regla).
            delay(PENDING_SCAN_DELAY_MS)
            try {
                loadState()
            } catch (t: Throwable) {
                Log.w(TAG, "No se pudieron cargar los ajustes para el repaso", t)
                return@launch
            }
            val pending = try {
                activeNotifications?.toList().orEmpty()
            } catch (t: Throwable) {
                Log.w(TAG, "No se pudieron leer las notificaciones actuales", t)
                emptyList()
            }
            for (sbn in pending) {
                val replied = try {
                    handleNotification(sbn, scan)
                } catch (t: Throwable) {
                    Log.w(TAG, "Error revisando notificacion pendiente", t)
                    false
                }
                // Un respiro entre envios para no saturar WhatsApp.
                if (replied) delay(PENDING_SCAN_GAP_MS)
            }
        }
    }

    /**
     * Si la app recien arranca, carga ya los ajustes, reglas, licencia y
     * frecuencias (si no, se decidiria con valores vacios).
     */
    private suspend fun loadState() {
        if (previousSettings == null) settings = app.container.settingsRepository.settings.first()
        if (previousEnabledRuleIds == null) rules = app.container.ruleRepository.rules.first()
        val record = app.container.licenseRepository.record.first()
        licenseActive = LicenseManager.computeStatus(applicationContext, record) is LicenseStatus.Active
        frequencyPreload?.join()
        stateLoaded = true
    }

    /**
     * "Enviar todas las reglas activas": deja anotado que a este mensaje aun le
     * faltan respuestas y prepara el turno de la siguiente para dentro de
     * [waitMillis]. Asi cada regla sale por su cuenta, sin esperar a que llegue
     * otro mensaje. Si WhatsApp no la acepta, esa regla sale con el proximo.
     */
    private fun followUpLater(chat: String, rules: List<Long?>, sbn: StatusBarNotification, waitMillis: Long) {
        val queue = followUps.getOrPut(chat) { FollowUps() }
        // De los mensajes que activan las mismas reglas basta con el mas nuevo.
        queue.messages.entries.removeAll { it.key == rules || it.value === sbn }
        queue.messages[rules] = sbn
        scheduleFollowUp(chat, queue, waitMillis)
    }

    private fun scheduleFollowUp(chat: String, queue: FollowUps, waitMillis: Long) {
        // Un solo turno por chat: al llegar su hora revisa todo lo que falte.
        if (queue.timer != null) return
        keepAwake(waitMillis)
        queue.timer = scope.launch(Dispatchers.Main) {
            delay(waitMillis)
            followUpGate.withLock {
                queue.timer = null
                if (runFollowUp(chat, queue)) delay(PENDING_SCAN_GAP_MS)
            }
        }
    }

    /** Envia la siguiente respuesta que falte en ese chat. Devuelve true si envio una. */
    private fun runFollowUp(chat: String, queue: FollowUps): Boolean {
        var replied = false
        // Lo mas nuevo primero. Si al mensaje le siguen faltando respuestas,
        // handleNotification lo vuelve a anotar con su proximo turno.
        while (!replied && queue.timer == null && queue.messages.isNotEmpty()) {
            val sbn = queue.messages.remove(queue.messages.keys.last()) ?: break
            replied = try {
                handleNotification(sbn, PendingScan.FollowUp)
            } catch (t: Throwable) {
                Log.w(TAG, "Error enviando las respuestas que faltan", t)
                false
            }
        }
        if (queue.messages.isEmpty()) {
            followUps.remove(chat)
        } else {
            scheduleFollowUp(chat, queue, ReplyGuard.followUpPause(settings.cooldownSeconds * 1000L))
        }
        return replied
    }

    /**
     * Evita que el telefono se duerma (con la pantalla apagada) antes del turno
     * siguiente; dormido, la pausa se alargaria hasta que algo lo despierte. Se
     * suelta solo al pasar ese tiempo.
     */
    private fun keepAwake(waitMillis: Long) {
        try {
            wakeLock.acquire(waitMillis.coerceAtMost(MAX_AWAKE_MS) + AWAKE_MARGIN_MS)
        } catch (t: Throwable) {
            Log.w(TAG, "No se pudo mantener despierto el telefono", t)
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        ListenerStatus.notificationReceived(System.currentTimeMillis())
        if (stateLoaded) {
            processPosted(sbn)
            return
        }
        // La app acaba de arrancar. Contestar antes de saber cuando respondio cada
        // regla haria que un mensaje que llega justo ahora la repitiera antes de
        // tiempo: se espera a leer lo guardado (es un instante).
        scope.launch(Dispatchers.Main) {
            try {
                loadState()
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Log.w(TAG, "No se pudo leer todo lo guardado al arrancar", t)
            }
            processPosted(sbn)
        }
    }

    private fun processPosted(sbn: StatusBarNotification) {
        try {
            handleNotification(sbn)
        } catch (t: Throwable) {
            Log.w(TAG, "Error procesando notificacion", t)
        }
    }

    /**
     * Procesa una notificacion. [scan] no es null cuando se revisan los mensajes
     * que ya esperaban porque el usuario acaba de prender algo.
     * Devuelve true si se envio una respuesta.
     */
    private fun handleNotification(sbn: StatusBarNotification, scan: PendingScan? = null): Boolean {
        // Ignorar nuestras propias notificaciones para evitar bucles.
        if (sbn.packageName == packageName) return false

        val s = settings
        // Se apago "Enviar todas las reglas activas": no se sigue.
        if (scan == PendingScan.FollowUp && !s.sendAllMatching) return false

        val notification = sbn.notification ?: return false

        // Al ponerse al dia, solo cuenta lo que llego mientras la app dormia
        // (lo anterior ya se habia visto).
        if (scan is PendingScan.CatchUp && sbn.postTime < scan.since) return false

        val extras = notification.extras ?: return false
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

        // Solo se puede contestar a los chats con boton "Responder" en la notificacion.
        val replyAction = findReplyAction(notification)
        val isSummary = notification.flags and Notification.FLAG_GROUP_SUMMARY != 0

        // Diagnostico (Registro > Notificaciones): que llego y que se hizo.
        // Solo las que llegan de verdad, no los repasos.
        val diagId: Long? = if (scan == null) {
            NotificationDiagnostics.add(
                NotificationDiagnostics.Entry(
                    id = 0,
                    time = System.currentTimeMillis(),
                    packageName = sbn.packageName,
                    title = rawTitle,
                    conversationTitle = conversationTitle,
                    groupFlag = groupFlag,
                    isGroup = isGroup,
                    ids = listOfNotNull(sbn.tag, shortcutId).distinct().joinToString(" / ").ifBlank { "(sin id)" },
                    hasReplyAction = replyAction != null,
                    isSummary = isSummary,
                    result = "Revisada"
                )
            )
        } else {
            null
        }
        fun diag(result: String) {
            diagId?.let { NotificationDiagnostics.setResult(it, result) }
        }

        if (sbn.packageName in s.excludedPackages) {
            diag("Esta app esta excluida en Ajustes.")
            return false
        }
        // Filtro por apps: si esta activo el modo restringido, solo respondemos
        // a las apps que el usuario eligio explicitamente.
        if (s.restrictToApps && sbn.packageName !in s.allowedPackages) {
            diag("Esta app no esta elegida en \"Apps a las que responder\" (Ajustes).")
            return false
        }

        // Saltar resumenes de grupo: en grupos, WhatsApp publica una notificacion
        // "resumen" ademas de la del mensaje. Si respondieramos a ambas saldria
        // duplicado. Solo procesamos la notificacion concreta del mensaje.
        if (isSummary) {
            diag("Resumen de la app (se ignora; se usa la notificacion de cada chat).")
            return false
        }

        val now = System.currentTimeMillis()

        // Claves de la CONVERSACION, independientes del texto del mensaje: la
        // permanente de WhatsApp si viene y la de la notificacion (ver ReplyGuard,
        // "Como se reconoce un chat").
        val notificationKey = notificationKey(sbn)
        val permanentKey = permanentKey(sbn, shortcutId, isGroup)
        val conversationKey = permanentKey ?: notificationKey
        val otherKey = notificationKey.takeIf { permanentKey != null }
        val chatName = if (isGroup) {
            ConversationParser.groupName(conversationTitle, rawTitle)
        } else {
            ConversationParser.cleanName(rawTitle)
        }
        // En grupos, el anti-spam va por grupo (su clave) y no por nombre:
        // dos grupos con el mismo nombre (p. ej. "Avisos" de dos comunidades)
        // se bloqueaban entre si.
        val contactKey = if (isGroup) conversationKey else sbn.packageName + "|" + chatName

        // Auto-descubrimiento de grupos: se registra el grupo SIEMPRE que llega
        // un mensaje suyo (aunque las respuestas en grupos esten apagadas o la
        // app este en pausa), asi aparece en la lista para elegirlo en las reglas.
        // Upsert + lectura del ID van juntos en runBlocking para evitar que se
        // lea antes de guardar. Estamos en el hilo binder del sistema (no el
        // principal) y la operacion de Room es de milisegundos.
        //
        // Una notificacion SIN boton "Responder" solo actualiza un grupo que ya
        // conocemos (asi el usuario ve por que no se respondio); no crea grupos
        // nuevos, porque puede no ser un mensaje (llamada perdida, etc.).
        //
        // El grupo se guarda con el identificador PERMANENTE del chat de WhatsApp
        // ("...@g.us") cuando viene; el numero interno de la notificacion puede
        // cambiar y entonces el grupo marcado en la regla dejaba de reconocerse.
        var group: KnownGroup? = null
        if (isGroup) {
            val communityParent = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim()
            val groupKey = ConversationParser.chatId(listOf(sbn.tag, shortcutId))
                ?.let { KnownGroupRepository.stableKey(sbn.packageName, it) }
                ?: notificationKey
            group = runBlocking {
                val repo = app.container.knownGroupRepository
                if (replyAction == null &&
                    repo.getByConversationKey(groupKey) == null &&
                    repo.getByConversationKey(notificationKey) == null
                ) {
                    return@runBlocking null
                }
                repo.register(
                    KnownGroup(
                        packageName = sbn.packageName,
                        groupName = chatName.ifBlank { rawTitle },
                        conversationKey = groupKey,
                        // Hora real del mensaje (no la hora en que se reviso).
                        lastSeenAt = sbn.postTime.takeIf { it > 0L } ?: now,
                        communityParent = communityParent?.ifBlank { null }
                    ),
                    legacyKey = notificationKey
                )
            }
        }
        val groupId = group?.id
        val groupCategory = group?.category

        // Guarda en el grupo que paso con este mensaje (pestaña "Grupos"). Al
        // seguir con las reglas que faltan solo se anota lo importante: "ya no
        // queda ninguna" taparia el "Respondido" de la anterior.
        fun groupStatus(text: String, important: Boolean = false) {
            diag(text)
            if (groupId == null || (scan == PendingScan.FollowUp && !important)) return
            scope.launch { app.container.knownGroupRepository.setStatus(groupId, text, now) }
        }

        if (replyAction == null) {
            groupStatus(
                "No se respondio: esta notificacion no trae la opcion \"Responder\" " +
                    "(por ejemplo, en el grupo solo pueden escribir los administradores)."
            )
            return false
        }
        if (!licenseActive) {
            groupStatus("No se respondio: la licencia no esta activa.")
            return false
        }
        if (!s.masterEnabled) {
            groupStatus("No se respondio: las respuestas automaticas estaban apagadas.")
            return false
        }
        if (!ReplyEngine.isWithinSchedule(s, now)) {
            groupStatus("No se respondio: fuera del horario de actividad.")
            return false
        }
        // Filtro global de grupos (ajuste general). Las reglas tienen ademas su
        // propio alcance (todos/solo grupos/solo individuales).
        if (isGroup && !s.replyToGroups) {
            groupStatus("No se respondio: \"Responder en grupos\" esta apagado.")
            return false
        }

        // Ultimo mensaje ENTRANTE (no el nuestro) y su hora real.
        val messageAndStamp = when (val latest = ConversationParser.latestIncoming(readStyleMessages(extras), selfName(extras))) {
            // Lo ultimo del chat es nuestra propia respuesta: nada nuevo.
            ConversationParser.Latest.OwnMessageLast -> {
                diag("Lo ultimo del chat es un mensaje tuyo: nada nuevo que responder.")
                return false
            }
            is ConversationParser.Latest.Incoming -> latest.text to latest.time
            ConversationParser.Latest.NoStyle -> extractMessage(extras) to fallbackTimestamp(sbn)
        }
        val message = messageAndStamp.first
        val messageStamp = messageAndStamp.second
        if (message.isBlank()) {
            diag("La notificacion no trae texto de mensaje.")
            return false
        }

        // HUELLA del mensaje entrante = texto + hora real del mensaje. Es estable:
        // si WhatsApp re-publica la notificacion (p. ej. al enviarse nuestra
        // respuesta), el ultimo mensaje entrante sigue siendo el mismo y la huella
        // no cambia -> no respondemos de nuevo. Solo cambia con un mensaje nuevo.
        val signature = message + "|" + messageStamp

        // Respuestas posibles segun reglas + alcance (grupo/individual) + filtro
        // de grupo. Se prueban en orden: si la primera ya respondio a este chat
        // (frecuencia), se intenta la siguiente regla que coincide.
        // Los grupos "No enviar" no reciben nada (ReplyEngine devuelve lista vacia).
        val currentRules = rules
        val allCandidates = ReplyEngine.candidates(message, currentRules, s, isGroup, groupId, groupCategory)
        if (allCandidates.isEmpty()) {
            groupStatus(ReplyEngine.explainNoCandidates(message, currentRules, isGroup, groupId, groupCategory))
            return false
        }
        // Al revisar mensajes que ya esperaban, solo cuenta lo que se acaba de prender.
        val candidates = when (scan) {
            null, PendingScan.All, PendingScan.FollowUp, is PendingScan.CatchUp -> allCandidates
            is PendingScan.Rules -> allCandidates.filter { d -> d.rule?.let { it.id in scan.ids } == true }
            PendingScan.Away -> allCandidates.filter { it.rule == null }
        }
        // Lo recien prendido no aplica a este chat: no se toca nada.
        if (candidates.isEmpty()) return false

        // Reservar el turno de forma atomica y compartida entre instancias.
        // Si no se autoriza (duplicado, cooldown o frecuencia), salimos.
        val reservation = ReplyGuard.tryReserveFirstDetailed(
            conversationKey = conversationKey,
            contactKey = contactKey,
            signature = signature,
            options = candidates.map { it to ReplyGuard.limitFor(it, s, conversationKey, otherKey) },
            cooldownMillis = s.cooldownSeconds * 1000L,
            now = now,
            justActivated = scan is PendingScan.Rules || scan == PendingScan.Away || scan == PendingScan.FollowUp,
            messageTime = if (scan == PendingScan.FollowUp) messageStamp else null,
            otherConversationKey = otherKey
        ) ?: return false

        // "Enviar todas las reglas activas": si a este mensaje aun le falta otra
        // regla que ya toca, se anota para enviarla cuando pase la pausa.
        fun followUpIfNeeded(): Boolean {
            // Al prender una regla, puede que se esten prendiendo mas: se vuelve a
            // mirar tras la pausa, porque WhatsApp ya habra cerrado la notificacion
            // y las que se prendan ahora no la encontrarian en la barra.
            val wait = reservation.nextInMillis
                ?: if (scan is PendingScan.Rules && reservation is ReplyGuard.Reservation.Reserved) {
                    ReplyGuard.followUpPause(s.cooldownSeconds * 1000L)
                } else {
                    null
                }
            if (!s.sendAllMatching || wait == null) return false
            followUpLater(conversationKey, allCandidates.map { it.rule?.id }, sbn, wait)
            return true
        }

        val (decision, limit) = when (reservation) {
            is ReplyGuard.Reservation.Reserved -> reservation.choice to reservation.limit
            // Mismo mensaje que ya se respondio (re-publicacion): no cambia el estado.
            ReplyGuard.Reservation.Duplicate -> {
                diag("Mismo mensaje que ya se respondio (WhatsApp actualizo la notificacion).")
                return false
            }
            // Segundos despues de responder: casi siempre es la misma notificacion.
            is ReplyGuard.Reservation.JustReplied -> {
                diag(
                    if (followUpIfNeeded()) {
                        WAITING_TURN
                    } else {
                        "Mismo mensaje que ya se respondio (WhatsApp actualizo la notificacion)."
                    }
                )
                return false
            }
            is ReplyGuard.Reservation.Cooldown -> {
                if (followUpIfNeeded()) {
                    diag(WAITING_TURN)
                } else {
                    groupStatus(
                        "No se respondio: ya se habia respondido en este grupo hace menos de " +
                            "${s.cooldownSeconds} s (tiempo minimo entre respuestas, en Ajustes)."
                    )
                }
                return false
            }
            is ReplyGuard.Reservation.Frequency -> {
                // A la regla que sigue le faltan unos minutos: se la espera.
                if (scan == PendingScan.FollowUp) followUpIfNeeded()
                groupStatus(frequencyStatus(candidates, reservation.nextAllowedAt))
                return false
            }
        }

        val sent = sendReply(replyAction, decision.text) ||
            // El boton guardado ya no sirve: probar con el que tenga ahora ese chat.
            (scan == PendingScan.FollowUp && currentReplyAction(sbn)?.let { sendReply(it, decision.text) } == true)
        if (!sent) {
            ReplyGuard.rollback(conversationKey, contactKey, limit, otherKey)
            groupStatus(
                if (scan == PendingScan.FollowUp) {
                    "Respondido en parte: WhatsApp no acepto mas respuestas a ese mensaje. " +
                        "Las reglas que faltan salen con el proximo."
                } else {
                    "No se respondio: WhatsApp no acepto la respuesta (se intentara con el proximo mensaje)."
                },
                important = true
            )
            return false
        }
        followUpIfNeeded()
        groupStatus(
            "Respondido" + (decision.rule?.let { " con la regla \"${ReplyEngine.ruleName(it)}\"" }
                ?: " con el mensaje de ausencia") + ".",
            important = true
        )

        // Persistir el estado de frecuencia (regla o ausencia) + conversacion.
        scope.launch { limit.keys.forEach { app.container.replyStateRepository.markReplied(it, now) } }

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
        return true
    }

    /** Motivo legible cuando lo que toca ya respondio en este grupo y esta en espera. */
    private fun frequencyStatus(candidates: List<ReplyEngine.Decision>, nextAllowedAt: Long?): String {
        val since = nextAllowedAt?.let {
            java.text.SimpleDateFormat("dd/MM HH:mm", java.util.Locale.getDefault()).format(java.util.Date(it))
        }
        if (candidates.size > 1) {
            return "No se respondio: las ${candidates.size} reglas que tocan ya respondieron en este grupo" +
                if (since == null) {
                    " una vez. Para que vuelvan a enviar, apagalas y prendelas."
                } else {
                    "; la siguiente sale desde el $since."
                }
        }
        val what = candidates.first().rule?.let { "la regla \"${ReplyEngine.ruleName(it)}\"" }
            ?: "el mensaje de ausencia"
        return if (since == null) {
            "No se respondio: $what ya respondio una vez en este grupo. " +
                "Para que vuelva a enviar, apagala y prendela."
        } else {
            "No se respondio: $what ya respondio en este grupo; vuelve a responder desde el $since."
        }
    }

    /**
     * Clave de la notificacion de un chat.
     *
     * Usa [StatusBarNotification.getKey], el identificador interno y UNICO que
     * Android asigna a cada notificacion/chat. NO cambia aunque el titulo muestre
     * "(N mensajes)" ni cuando la app re-publica la notificacion, y cada
     * grupo/persona tiene la suya; pero depende de como la numere WhatsApp, y eso
     * si puede cambiar (p. ej. al reinstalarlo).
     */
    private fun notificationKey(sbn: StatusBarNotification): String {
        return sbn.packageName + "|" + sbn.key
    }

    /**
     * Clave permanente de un chat de WhatsApp (ver
     * [ConversationParser.permanentChatId]), o null si la notificacion no la trae.
     * Lleva el usuario de Android con el que empieza la clave de la notificacion:
     * en un telefono con WhatsApp duplicado, cada copia lleva su propia cuenta.
     */
    private fun permanentKey(sbn: StatusBarNotification, shortcutId: String?, isGroup: Boolean): String? {
        val chatId = ConversationParser.permanentChatId(listOf(sbn.tag, shortcutId), isGroup) ?: return null
        return KnownGroupRepository.stableKey(sbn.packageName + "|" + sbn.key.substringBefore('|'), chatId)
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

    /**
     * Boton "Responder" de la notificacion que ese mismo chat tiene AHORA en la
     * barra, si hay una. Se comprueba tambien el nombre y el id del chat: nunca
     * se debe mandar a un chat la respuesta de otro.
     */
    private fun currentReplyAction(sbn: StatusBarNotification): Notification.Action? {
        val current = try {
            activeNotifications?.firstOrNull { it.key == sbn.key }?.notification
        } catch (t: Throwable) {
            Log.w(TAG, "No se pudo leer la notificacion actual del chat", t)
            null
        } ?: return null
        val sameChat = current.shortcutId == sbn.notification.shortcutId && chatTitle(current) == chatTitle(sbn.notification)
        return if (sameChat) findReplyAction(current) else null
    }

    private fun chatTitle(notification: Notification): String {
        val conversation = notification.extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()
        val title = notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        return ConversationParser.cleanName(conversation?.ifBlank { null } ?: title)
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
        ListenerStatus.setConnected(false)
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
        ListenerStatus.setConnected(false)
        scope.cancel()
    }

    companion object {
        private const val TAG = "AutoReplyListener"
        private const val LICENSE_RECHECK_INTERVAL_MS = 15 * 60 * 1000L
        private const val PENDING_SCAN_DELAY_MS = 1_500L
        private const val PENDING_SCAN_GAP_MS = 400L
        private const val HEARTBEAT_PREFS = "listener_heartbeat"
        private const val KEY_LAST_ALIVE = "last_alive"
        private const val HEARTBEAT_INTERVAL_MS = 60_000L
        /** Si entre dos latidos pasan mas de 3 min, la app estuvo dormida. */
        private const val SLEEP_GAP_MS = 3 * 60_000L

        /** Tope y margen de [keepAwake] (la pausa mas larga en Ajustes es de 10 min). */
        private const val MAX_AWAKE_MS = 15 * 60_000L
        private const val AWAKE_MARGIN_MS = 30_000L
        private const val WAITING_TURN =
            "En espera: se contesta cuando pase el tiempo minimo entre respuestas (Ajustes)."
    }
}
