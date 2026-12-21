package com.takaotech.departureboard.wear

import android.app.Application
import android.content.Context
import android.content.pm.ApplicationInfo
import androidx.wear.ongoing.OngoingActivity
import androidx.wear.ongoing.Status
import com.takaotech.departureboard.debuglog.DebugLog
import com.takaotech.departureboard.sleep.SleepDevice
import com.takaotech.departureboard.sleep.SleepRuntime
import com.takaotech.departureboard.sleep.SleepRuntimeOwner
import com.takaotech.departureboard.watch.WatchPaths
import com.takaotech.departureboard.watch.WatchSnapshot
import com.takaotech.departureboard.watch.WatchStatus
import com.takaotech.departureboard.watch.WatchStore
import com.takaotech.departureboard.wear.data.ActiveSurfaces
import com.takaotech.departureboard.wear.data.WatchRefresher
import com.takaotech.departureboard.wear.sleep.SleepAlarmActivity
import com.takaotech.departureboard.wear.ui.TrainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.File

class WearApp : Application(), SleepRuntimeOwner {
    /**
     * Uno solo per processo, condiviso da app, tile, complication e servizio del Data Layer:
     * DataStore rifiuta due istanze sullo stesso file.
     */
    val refresher by lazy {
        WatchRefresher(this, WatchStore(File(filesDir, "datastore/watch.json").absolutePath))
    }

    /** Tile e complication presenti, che chiedono l'aggiornamento in background. */
    val surfaces by lazy { ActiveSurfaces(this) }

    override val sleepRuntime: SleepRuntime by lazy {
        SleepRuntime(
            this,
            SleepDevice.Watch,
            smallIcon = R.drawable.ic_train_e464,
            alarmActivity = SleepAlarmActivity::class.java,
            openActivity = TrainActivity::class.java,
            otherCapability = WatchPaths.PHONE_CAPABILITY,
            delayMinutes = { session -> refresher.store.load().delayOf(session.trainKey) },
            decorateNotification = { builder, id, title, status, open ->
                // Va applicata prima di costruire la notifica: ne scrive gli extra.
                OngoingActivity.Builder(this, id, builder)
                    .setStaticIcon(R.drawable.ic_train_e464)
                    .setTouchIntent(open)
                    .setTitle(title)
                    .setStatus(Status.Builder().addTemplate(status).build())
                    .build()
                    .apply(this)
            },
        )
    }

    /** Lavori che devono finire anche se chi li ha chiesti (un servizio) se ne va. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        // Il log di debug serve solo nelle build di sviluppo.
        DebugLog.enabled = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
    }
}

val Context.wearApp: WearApp get() = applicationContext as WearApp

/** Il ritardo noto del treno [trainKey], se è quello mostrato ed è ancora in tabellone. */
private fun WatchSnapshot.delayOf(trainKey: String): Int? =
    if (selection?.key == trainKey && status == WatchStatus.OnBoard) {
        (train?.delayMinutes ?: 0).coerceAtLeast(0)
    } else {
        null
    }
