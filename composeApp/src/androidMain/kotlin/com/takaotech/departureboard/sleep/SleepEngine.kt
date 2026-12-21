package com.takaotech.departureboard.sleep

import android.app.AlarmManager
import android.content.Context
import android.os.BatteryManager
import android.os.PowerManager
import com.takaotech.departureboard.debuglog.DebugLog
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.datetime.LocalDate
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * Il motore di Sleep Mode, guidato dagli eventi: posizioni, messaggi dell'altro dispositivo, allarmi
 * e tocchi dell'utente. Dopo ognuno rivaluta da capo lo stato salvato ([evaluate]), così una chiusura
 * del processo non fa perdere nulla: si riparte da [SleepStore].
 *
 * Tutti gli eventi passano da un solo [Mutex]: uno alla volta e nell'ordine di arrivo.
 */
class SleepEngine(context: Context, private val runtime: SleepRuntime) {

    private val app = context.applicationContext
    private val store = runtime.store
    private val peer = runtime.peer
    private val alarm = runtime.alarm
    private val notifications = SleepNotifications(app, runtime)
    private val alarms = app.getSystemService(AlarmManager::class.java)
    private val power = app.getSystemService(PowerManager::class.java)
    private val mutex = Mutex()

    private val reader = SleepLocationReader(app) { fix -> post { onFix(fix) } }

    /** Il servizio in foreground, quando c'è. */
    private var service: SleepService? = null

    /** Ultimo stato ricevuto dal watch e quando, con l'orologio del telefono. */
    private var watchState: SleepWatchState? = null
    private var lastHeard = 0L

    /** Ultima volta che il watch ha dato notizie al telefono. */
    private var lastStateSent = 0L

    private val now: Long get() = System.currentTimeMillis()

    /** Esegue [block] tenendo sveglia la CPU: gli eventi arrivano anche a schermo spento. */
    private fun post(block: suspend () -> Unit): Job {
        val wake = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "tabellone:sleepmode")
        wake.acquire(WAKE_TIMEOUT.inWholeMilliseconds)
        return runtime.scope.launch {
            try {
                mutex.withLock { block() }
            } finally {
                if (wake.isHeld) wake.release()
            }
        }
    }

    /** Qualcosa è cambiato: si rivaluta tutto. */
    fun refresh() = post { evaluate() }

    fun attach(service: SleepService) = post {
        this.service = service
        evaluate()
    }

    fun detach(service: SleepService) {
        if (this.service === service) this.service = null
        reader.stop()
    }

    /** Sul telefono: la configurazione è cambiata. Si salva e si manda al watch. */
    fun configChanged(config: SleepConfig) = post {
        store.update { it.copy(config = config) }
        peer.publishConfig(config)
        evaluate()
    }

    /** Sul watch: è arrivata la configurazione dal telefono. */
    fun configReceived(config: SleepConfig) = post {
        store.update { it.copy(config = config) }
        evaluate()
    }

    /** L'utente ha spento la sveglia. */
    fun dismiss(sessionId: String?) = post {
        val id = sessionId ?: alarm.ringing.value?.sessionId ?: store.load().active?.id
        alarm.silence()
        if (id != null) {
            finish(id)
            peer.send(SleepPaths.STOP, SleepStopMessage(id).encode())
        }
        evaluate()
    }

    /** L'utente ha interrotto Sleep Mode per il resto della giornata. */
    fun interrupt(sessionId: String) = post {
        finishDay(sessionId)
        alarm.silence()
        peer.send(SleepPaths.STOP, SleepStopMessage(sessionId, wholeDay = true).encode())
        evaluate()
    }

    /** Un messaggio dall'altro dispositivo. */
    fun onMessage(path: String, text: String) = post {
        when (path) {
            SleepPaths.ALARM -> SleepAlarmMessage.decode(text)?.let { message ->
                store.update { state ->
                    val active = state.active?.takeIf { it.id == message.sessionId }
                    state.copy(active = active?.copy(ringingAt = active.ringingAt.takeIf { it > 0 } ?: now) ?: state.active)
                }
                alarm.ring(message.sessionId, message.targetName)
            }

            SleepPaths.STOP -> SleepStopMessage.decode(text)?.let { message ->
                if (alarm.ringing.value?.sessionId == message.sessionId || message.wholeDay) alarm.silence()
                if (message.wholeDay) finishDay(message.sessionId) else finish(message.sessionId)
            }

            SleepPaths.STATE -> SleepWatchState.decode(text)?.let { state ->
                val active = store.load().active
                if (active?.id == state.sessionId) {
                    watchState = state
                    lastHeard = now
                    store.update { it.copy(active = active.withWatchState(state)) }
                }
            }

            // Il telefono legge lui la posizione: il watch si ferma, la sveglia gli arriverà.
            SleepPaths.TAKEOVER -> finish(text)
        }
        evaluate()
    }

    private suspend fun finish(id: String) {
        store.update { state ->
            state.copy(
                done = SleepPlanner.pruned(state.done + id, instant(now)),
                active = state.active?.takeIf { it.id != id },
                tookOver = state.tookOver && state.active?.id != id,
            )
        }
    }

    private suspend fun finishDay(id: String) {
        store.update { state ->
            val legs = SleepItinerary.legs(state.config.trains, state.config.settings)
            val ofDay = SleepPlanner.idsOfDay(legs, LocalDate.parse(SleepPlanner.dayOf(id)))
            state.copy(
                done = SleepPlanner.pruned(state.done + ofDay + id, instant(now)),
                active = state.active?.takeIf { it.id != id && it.id !in ofDay },
                tookOver = false,
            )
        }
    }

    private suspend fun onFix(fix: SleepFix) {
        val saved = store.load().active ?: return
        val updated = saved.onFix(fix)
        store.update { it.copy(active = updated) }
        if (updated.ringing && !saved.ringing) {
            alarm.ring(updated.id, updated.targetName)
            peer.send(SleepPaths.ALARM, SleepAlarmMessage(updated.id, updated.targetName).encode())
        }
        evaluate()
    }

    /** Il cuore del motore: decide cosa deve succedere adesso, dato lo stato salvato. */
    private suspend fun evaluate() {
        val time = now
        val at = instant(time)
        val saved = store.load()
        val settings = saved.config.settings
        // Il watch segue il viaggio solo se è lui a leggere la posizione.
        val participates = settings.active &&
                (runtime.device == SleepDevice.Phone || settings.locationSource == SleepLocationSource.Watch)
        val legs = if (participates) SleepItinerary.legs(saved.config.trains, settings) else emptyList()
        var active = saved.active?.let { session -> resync(session, legs) }
        // Sleep Mode spenta o treno tolto mentre suonava.
        if (active == null && saved.active?.ringing == true) alarm.silence()
        var done = saved.done
        var tookOver = saved.tookOver && active != null

        // Chiude quello che è finito e apre il tratto dopo, se è già ora.
        var next: SleepPlanned? = null
        while (true) {
            val session = active
            if (session != null) {
                val readerHere = isReader(settings, tookOver)
                val reason = closeReason(session, readerHere, time)
                if (reason == null) break
                DebugLog.d(SleepStore.TAG) { "Sessione ${session.id} chiusa: $reason" }
                if (session.ringing) alarm.silence()
                if (readerHere) peer.send(SleepPaths.STOP, SleepStopMessage(session.id).encode())
                done = done + session.id
                active = null
                tookOver = false
            }
            next = SleepPlanner.next(legs, done.toSet(), at)
            val planned = next
            if (planned == null || planned.openAt > at) break
            active = SleepSession.of(planned)
            lastHeard = time
            watchState = null
            // Se il watch dovrebbe leggere ma non si trova, si comincia subito da qui.
            tookOver = runtime.device == SleepDevice.Phone &&
                    settings.locationSource == SleepLocationSource.Watch && !peer.reachable()
            DebugLog.d(SleepStore.TAG) { "Sessione aperta: ${planned.id} verso ${planned.leg.target.name}" }
        }

        var session = active
        if (session == null) {
            store.update {
                it.copy(active = null, tookOver = false, done = SleepPlanner.pruned(done, at))
            }
            shutdown(next)
            return
        }

        val readerHere = isReader(settings, tookOver)
        if (readerHere && session.needsDelayCheck(time)) {
            val delay = withTimeoutOrNull(DELAY_TIMEOUT) { runtime.delayMinutes(session!!) }
            session = session.delayChecked(delay)
        }
        // Il telefono in attesa controlla che il watch ci sia ancora. Dopo un riavvio del processo
        // non si sa quando ha parlato l'ultima volta: gli si concede il tempo da adesso.
        if (lastHeard == 0L) lastHeard = time
        if (!readerHere && runtime.device == SleepDevice.Phone && !session.ringing &&
            SleepHandover.shouldTakeOver(watchState, lastHeard, time)
        ) {
            DebugLog.d(SleepStore.TAG) { "Il telefono prende il posto dello smartwatch" }
            tookOver = true
            peer.send(SleepPaths.TAKEOVER, session.id)
        }
        val reading = isReader(settings, tookOver)
        if (reading && session.wantsLocation(time)) session = session.trackingStarted(time)

        store.update {
            it.copy(active = session, tookOver = tookOver, done = SleepPlanner.pruned(done, at))
        }
        if (session.ringing) alarm.ring(session.id, session.targetName)

        val running = service
        if (running == null) {
            // Tocca al servizio: appena parte chiama attach, e si torna qui.
            startService(session)
            scheduleTick(session, reading, time)
            return
        }
        notifications.cancelStartPrompt()
        if (reading && session.wantsLocation(time)) {
            val minimum = if (runtime.device == SleepDevice.Watch) WATCH_MIN_INTERVAL else PHONE_MIN_INTERVAL
            reader.update(session.locationIntervalMillis(minimum.inWholeMilliseconds), session.wantsHighAccuracy())
        } else {
            reader.stop()
        }
        notifications.notifySession(notifications.session(session, readingKind(settings, tookOver), time))
        if (runtime.device == SleepDevice.Watch && time - lastStateSent >= STATE_MIN_GAP.inWholeMilliseconds) {
            lastStateSent = time
            peer.send(SleepPaths.STATE, session.watchState(batteryPercent(), time).encode())
        }
        scheduleTick(session, reading, time)
    }

    /** La sessione salvata, allineata alla configurazione; null se il suo tratto non c'è più. */
    private fun resync(session: SleepSession, legs: List<SleepLeg>): SleepSession? {
        val leg = legs.firstOrNull { it.train.key == session.trainKey } ?: return null
        return session.copy(
            targetName = leg.target.name,
            target = leg.targetPosition,
            radiusKm = leg.effectiveRadiusKm,
            label = leg.train.label,
        )
    }

    private fun isReader(settings: SleepSettings, tookOver: Boolean): Boolean = when (runtime.device) {
        SleepDevice.Watch -> true
        SleepDevice.Phone -> settings.locationSource == SleepLocationSource.Phone || tookOver
    }

    private fun readingKind(settings: SleepSettings, tookOver: Boolean): SleepReading = when {
        runtime.device == SleepDevice.Watch || settings.locationSource == SleepLocationSource.Phone -> SleepReading.Here
        tookOver -> SleepReading.TookOver
        else -> SleepReading.FromWatch
    }

    /**
     * Chi è in attesa non ha le posizioni: non può dire che l'utente non è salito. Lo saprà da chi
     * legge, con un messaggio [SleepPaths.STOP].
     */
    private fun closeReason(session: SleepSession, reader: Boolean, time: Long): SleepClose? =
        session.closeReason(time)?.takeIf { reader || it != SleepClose.NotBoarded }

    private fun startService(session: SleepSession) {
        if (!SleepService.start(app)) notifications.showStartPrompt(session)
    }

    private fun shutdown(next: SleepPlanned?) {
        reader.stop()
        notifications.cancelStartPrompt()
        alarms.cancel(SleepReceiver.pendingIntent(app, SleepReceiver.ACTION_TICK, null))
        service?.finish()
        service = null
        val open = SleepReceiver.pendingIntent(app, SleepReceiver.ACTION_OPEN, null)
        if (next == null) {
            alarms.cancel(open)
        } else {
            DebugLog.d(SleepStore.TAG) { "Prossima sessione: ${next.id} alle ${next.openAt}" }
            schedule(next.openAt.toEpochMilliseconds(), open)
        }
    }

    /** Il prossimo risveglio, per quello che non arriva da solo con una posizione o un messaggio. */
    private fun scheduleTick(session: SleepSession, reader: Boolean, time: Long) {
        val every = when {
            runtime.device == SleepDevice.Watch -> SleepHandover.HEARTBEAT
            reader -> SleepSession.MAX_INTERVAL
            else -> SleepHandover.HEARTBEAT
        }
        schedule(
            minOf(session.nextDeadline(time), time + every.inWholeMilliseconds),
            SleepReceiver.pendingIntent(app, SleepReceiver.ACTION_TICK, null),
        )
    }

    private fun schedule(at: Long, intent: android.app.PendingIntent) {
        if (SleepPermissionsReader.canScheduleExact(app)) {
            alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
        } else {
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
        }
    }

    private fun batteryPercent(): Int? = app.getSystemService(BatteryManager::class.java)
        .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        .takeIf { it in 0..100 }

    private fun instant(millis: Long) = Instant.fromEpochMilliseconds(millis)

    private companion object {
        val WAKE_TIMEOUT = 30.seconds
        val DELAY_TIMEOUT = 15.seconds
        val PHONE_MIN_INTERVAL = 30.seconds
        val WATCH_MIN_INTERVAL = 60.seconds

        /** Sul watch il Bluetooth costa: non più di un messaggio ogni tanto, anche con più eventi. */
        val STATE_MIN_GAP = 1.minutes
    }
}
