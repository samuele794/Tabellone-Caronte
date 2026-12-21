package com.takaotech.departureboard.sleep

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import androidx.annotation.DrawableRes
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.File

/** Su quale dispositivo si sta girando: telefono e watch hanno compiti diversi. */
enum class SleepDevice { Phone, Watch }

/** L'Application di telefono e watch, da cui servizi e receiver prendono il loro [SleepRuntime]. */
interface SleepRuntimeOwner {
    val sleepRuntime: SleepRuntime
}

val Context.sleepRuntime: SleepRuntime
    get() = (applicationContext as SleepRuntimeOwner).sleepRuntime

/**
 * Quello che Sleep Mode condivide nel processo, e le poche cose che cambiano tra telefono e watch.
 * Uno solo per processo: DataStore rifiuta due istanze sullo stesso file.
 */
class SleepRuntime(
    context: Context,
    val device: SleepDevice,
    @param:DrawableRes val smallIcon: Int,
    /** Schermata della sveglia. */
    val alarmActivity: Class<out Activity>,
    /** Cosa apre un tocco sulla notifica della sessione. */
    val openActivity: Class<out Activity>,
    /** Capability dell'altro dispositivo. */
    otherCapability: String,
    /** Ritardo del treno in minuti, dal monitor; null se non si riesce a saperlo. */
    val delayMinutes: suspend (SleepSession) -> Int?,
    /** Ritocchi della notifica della sessione: sul watch, l'attività in corso. */
    val decorateNotification: (
        builder: NotificationCompat.Builder,
        id: Int,
        title: String,
        status: String,
        open: PendingIntent,
    ) -> Unit = { _, _, _, _, _ -> },
) {
    private val app = context.applicationContext

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val store = SleepStore(File(app.filesDir, "datastore/sleep.json").absolutePath)
    val peer = SleepPeer(app, otherCapability)
    val alarm = SleepAlarm(app, this)
    val engine = SleepEngine(app, this)
}
