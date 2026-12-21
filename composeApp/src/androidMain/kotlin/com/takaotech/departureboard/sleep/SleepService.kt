package com.takaotech.departureboard.sleep

import android.app.ActivityManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.takaotech.departureboard.debuglog.DebugLog
import com.takaotech.departureboard.rfi.LatLng
import kotlinx.coroutines.runBlocking

/**
 * Tiene vivo il processo durante una sessione, con la notifica pinnata: il lavoro lo fa
 * [SleepEngine]. Se il sistema lo chiude lo fa ripartire, e il motore riprende dallo stato salvato.
 */
class SleepService : Service() {

    private val runtime get() = sleepRuntime

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Va chiamato subito: il sistema concede pochi secondi dopo startForegroundService.
        val session = runBlocking { runtime.store.load().active }
        val now = System.currentTimeMillis()
        val notifications = SleepNotifications(this, runtime)
        val notification = if (session != null) {
            notifications.session(session, SleepReading.Here, now)
        } else {
            placeholder(notifications, now)
        }
        try {
            ServiceCompat.startForeground(
                this,
                SleepNotifications.SESSION_ID,
                notification,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                } else {
                    0
                },
            )
        } catch (e: RuntimeException) {
            // Permessi mancanti o avvio non consentito: il motore, senza servizio, chiede un tocco.
            DebugLog.d(SleepStore.TAG) { "Servizio non avviato (${e.message})" }
            session?.let(notifications::showStartPrompt)
            stopSelf()
            return START_NOT_STICKY
        }
        runtime.engine.attach(this)
        return START_STICKY
    }

    /** Per i pochi istanti prima che il motore apra la sessione. */
    private fun placeholder(notifications: SleepNotifications, now: Long) =
        notifications.session(
            SleepSession(
                id = "",
                trainKey = "",
                label = "",
                targetName = "destinazione",
                target = LatLng(0.0, 0.0),
                radiusKm = 0.0,
                scheduledAt = now,
                locationAt = now,
                endAt = now,
            ),
            SleepReading.Here,
            now,
        )

    /** La sessione è finita e non ce n'è un'altra subito dopo. */
    fun finish() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        runtime.engine.detach(this)
        super.onDestroy()
    }

    companion object {
        /**
         * Avvia il servizio; false se il sistema non lo consente adesso. Controlla prima i permessi:
         * se il servizio partisse e poi non potesse andare in foreground, l'app andrebbe in crash.
         */
        fun start(context: Context): Boolean {
            val permissions = SleepPermissionsReader.current(context)
            val visible = ActivityManager.RunningAppProcessInfo().also(ActivityManager::getMyMemoryState)
                .importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
            if (!permissions.location || (!permissions.backgroundLocation && !visible)) return false
            return try {
                ContextCompat.startForegroundService(context, Intent(context, SleepService::class.java))
                true
            } catch (e: RuntimeException) {
                // ForegroundServiceStartNotAllowedException (dall'API 31) e BackgroundServiceStart…
                DebugLog.d(SleepStore.TAG) { "Avvio del servizio rifiutato (${e.message})" }
                false
            }
        }
    }
}
