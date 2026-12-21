package com.takaotech.departureboard.sleep

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.takaotech.departureboard.debuglog.DebugLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Una sveglia che sta suonando. */
data class SleepRinging(val sessionId: String, val targetName: String)

/**
 * La sveglia: una notifica di categoria alarm con la schermata intera e la vibrazione ripetuta,
 * senza alcun suono. Si ferma con [silence], o da sola dopo [SleepSession.ALARM_MAX].
 *
 * Senza il permesso per la schermata intera resta una notifica in evidenza con l'azione "Spegni".
 */
class SleepAlarm(context: Context, private val runtime: SleepRuntime) {

    private val app = context.applicationContext
    private val manager = NotificationManagerCompat.from(app)

    private val ringingState = MutableStateFlow<SleepRinging?>(null)

    /** La sveglia in corso: la schermata si chiude quando torna null. */
    val ringing = ringingState.asStateFlow()

    private val vibrator: Vibrator by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            app.getSystemService(VibratorManager::class.java).defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            app.getSystemService(Vibrator::class.java)
        }
    }

    /** Fa suonare la sveglia [sessionId]; se suona già non fa nulla. */
    fun ring(sessionId: String, targetName: String) {
        if (ringingState.value?.sessionId == sessionId) return
        DebugLog.d(SleepStore.TAG) { "Sveglia: $targetName" }
        ringingState.value = SleepRinging(sessionId, targetName)
        createChannel()
        post(sessionId, targetName)
        startVibration()
    }

    /** Ferma la vibrazione e toglie schermata e notifica. */
    fun silence() {
        ringingState.value = null
        vibrator.cancel()
        manager.cancel(NOTIFICATION_ID)
    }

    private fun post(sessionId: String, targetName: String) {
        val screen = PendingIntent.getActivity(
            app,
            REQUEST_SCREEN,
            Intent(app, runtime.alarmActivity).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = NotificationCompat.Builder(app, CHANNEL)
            .setSmallIcon(runtime.smallIcon)
            .setContentTitle("Sveglia: stai arrivando")
            .setContentText(targetName)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setContentIntent(screen)
            .setFullScreenIntent(screen, true)
            .setTimeoutAfter(SleepSession.ALARM_MAX.inWholeMilliseconds)
            .setVibrate(PATTERN)
            .setSound(null)
            .setLocalOnly(true)
            .addAction(
                runtime.smallIcon,
                "Spegni",
                SleepReceiver.pendingIntent(app, SleepReceiver.ACTION_DISMISS, sessionId),
            )
            .build()
        // Ripete la vibrazione del canale finché non si interviene.
        notification.flags = notification.flags or Notification.FLAG_INSISTENT
        if (manager.areNotificationsEnabled()) {
            try {
                manager.notify(NOTIFICATION_ID, notification)
            } catch (e: SecurityException) {
                DebugLog.d(SleepStore.TAG) { "Notifica della sveglia rifiutata (${e.message})" }
            }
        }
    }

    private fun startVibration() {
        if (!vibrator.hasVibrator()) return
        val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()
        vibrator.vibrate(VibrationEffect.createWaveform(PATTERN, 0), attributes)
    }

    private fun createChannel() {
        val channel = NotificationChannel(CHANNEL, "Sveglia di Sleep Mode", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Vibra quando entri nel raggio della stazione"
            setSound(null, null)
            enableVibration(true)
            vibrationPattern = PATTERN
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        app.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private companion object {
        const val CHANNEL = "sleep_alarm"
        const val NOTIFICATION_ID = 2002
        const val REQUEST_SCREEN = 2002

        /** Attesa e vibrazione alternate, in millisecondi: la vibrazione deve svegliare. */
        val PATTERN = longArrayOf(0, 800, 400, 800, 400, 1200, 800)
    }
}
