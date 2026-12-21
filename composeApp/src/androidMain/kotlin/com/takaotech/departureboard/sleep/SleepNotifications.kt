package com.takaotech.departureboard.sleep

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.graphics.drawable.IconCompat
import com.takaotech.departureboard.watch.WatchPlan
import kotlin.math.roundToInt
import kotlin.time.Instant
import kotlinx.datetime.toLocalDateTime

/** Da dove arrivano i dati che la notifica mostra. */
enum class SleepReading {
    /** Questo dispositivo legge la posizione. */
    Here,

    /** La legge lo smartwatch, e il telefono ne mostra i dati. */
    FromWatch,

    /** Il telefono ha preso il posto dello smartwatch. */
    TookOver,
}

/** Le notifiche della sessione: quella pinnata con la barra, e l'invito a toccarla per partire. */
class SleepNotifications(context: Context, private val runtime: SleepRuntime) {

    private val app = context.applicationContext
    private val manager = app.getSystemService(NotificationManager::class.java)

    /** Il testo sotto il titolo, secondo lo stato della sessione. */
    private fun status(session: SleepSession, now: Long): String {
        val km = session.kmToAlarm()
        return when {
            session.ringing -> "Stai arrivando a ${session.targetName}"
            now < session.locationAt -> "Parte alle ${clock(session.scheduledAt)} · ${session.label}"
            session.locationMissing(now) -> "Posizione non disponibile"
            km == null -> "In attesa della posizione"
            km <= 0.0 -> "Sei quasi nell'area della sveglia"
            else -> "Mancano ${km.roundToInt()} km alla sveglia"
        }
    }

    private fun clock(millis: Long): String {
        val time = Instant.fromEpochMilliseconds(millis).toLocalDateTime(WatchPlan.ZONE).time
        return "${time.hour.toString().padStart(2, '0')}:${time.minute.toString().padStart(2, '0')}"
    }

    /** La notifica pinnata di [session]. */
    fun session(session: SleepSession, reading: SleepReading, now: Long): Notification {
        createChannels()
        val title = "Sveglia a ${session.targetName}"
        val status = status(session, now)
        val open = PendingIntent.getActivity(
            app,
            REQUEST_OPEN,
            // Riusa l'Activity se c'è già: un'altra sopra sarebbe un secondo tabellone, con i suoi annunci.
            Intent(app, runtime.openActivity)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(EXTRA_FROM_NOTIFICATION, true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = NotificationCompat.Builder(app, CHANNEL_SESSION)
            .setSmallIcon(runtime.smallIcon)
            .setContentTitle(title)
            .setContentText(status)
            .setContentIntent(open)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setLocalOnly(true)
        when (reading) {
            SleepReading.Here -> Unit
            SleepReading.FromWatch -> builder.setSubText("Posizione dallo smartwatch")
            SleepReading.TookOver -> builder.setSubText("Smartwatch non disponibile: posizione dal telefono")
        }
        if (!session.ringing) {
            builder.addAction(
                runtime.smallIcon,
                "Interrompi per oggi",
                SleepReceiver.pendingIntent(app, SleepReceiver.ACTION_INTERRUPT, session.id),
            )
        }
        applyProgress(builder, session)
        // La tacca di stato mostra la distanza; sul watch resta l'attività in corso.
        if (runtime.device == SleepDevice.Phone) {
            builder.setRequestPromotedOngoing(true)
            session.kmToAlarm()?.let { builder.setShortCriticalText("${it.roundToInt()} km") }
        }
        runtime.decorateNotification(builder, SESSION_ID, title, status, open)
        return builder.build()
    }

    private fun applyProgress(builder: NotificationCompat.Builder, session: SleepSession) {
        val progress = session.progress()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.BAKLAVA) {
            // Prima di Android 16 c'è solo la barra, senza il punto della sveglia.
            if (progress == null) builder.setProgress(0, 0, true)
            else builder.setProgress(progress.total, progress.current, false)
            return
        }
        val style = NotificationCompat.ProgressStyle()
            .setStyledByProgress(false)
            .setProgressTrackerIcon(IconCompat.createWithResource(app, runtime.smallIcon))
        if (progress == null) {
            style.setProgressIndeterminate(true)
        } else {
            // La lunghezza dei segmenti fa da massimo della barra.
            val inArea = progress.total - progress.alarmPoint
            style.setProgressSegments(
                listOfNotNull(
                    progress.alarmPoint.takeIf { it > 0 }
                        ?.let { NotificationCompat.ProgressStyle.Segment(it).setColor(COLOR_JOURNEY) },
                    inArea.takeIf { it > 0 }
                        ?.let { NotificationCompat.ProgressStyle.Segment(it).setColor(COLOR_AREA) },
                ),
            )
            style.setProgressPoints(
                listOf(NotificationCompat.ProgressStyle.Point(progress.alarmPoint).setColor(COLOR_POINT)),
            )
            style.setProgress(progress.current)
        }
        builder.setStyle(style)
    }

    /** Invito a toccare per partire: il sistema non lascia partire il servizio da solo. */
    fun showStartPrompt(session: SleepSession) {
        createChannels()
        val start = PendingIntent.getForegroundService(
            app,
            REQUEST_START,
            Intent(app, SleepService::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = NotificationCompat.Builder(app, CHANNEL_PROMPT)
            .setSmallIcon(runtime.smallIcon)
            .setContentTitle("Sleep Mode non è partita")
            .setContentText("Tocca per attivare la sveglia a ${session.targetName}")
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setLocalOnly(true)
            .setContentIntent(start)
            .build()
        if (manager.areNotificationsEnabled()) manager.notify(PROMPT_ID, notification)
    }

    fun cancelStartPrompt() = manager.cancel(PROMPT_ID)

    fun notifySession(notification: Notification) = manager.notify(SESSION_ID, notification)

    private fun createChannels() {
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_SESSION, "Viaggio con Sleep Mode", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Quanto manca alla sveglia, durante il viaggio"
                setSound(null, null)
                enableVibration(false)
            },
        )
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_PROMPT, "Avvio di Sleep Mode", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Quando la sveglia ha bisogno di un tocco per partire"
            },
        )
    }

    companion object {
        /** L'Activity è stata aperta dalla notifica della sessione. */
        const val EXTRA_FROM_NOTIFICATION = "com.takaotech.departureboard.sleep.FROM_NOTIFICATION"

        const val SESSION_ID = 2001
        private const val PROMPT_ID = 2003
        private const val CHANNEL_SESSION = "sleep_session"
        private const val CHANNEL_PROMPT = "sleep_prompt"
        private const val REQUEST_OPEN = 2001
        private const val REQUEST_START = 2003
        private val COLOR_JOURNEY = Color.parseColor("#1565C0")
        private val COLOR_AREA = Color.parseColor("#FFB300")
        private val COLOR_POINT = Color.parseColor("#E53935")
    }
}
