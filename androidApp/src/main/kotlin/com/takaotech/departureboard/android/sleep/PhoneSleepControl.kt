package com.takaotech.departureboard.android.sleep

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.takaotech.departureboard.android.services
import com.takaotech.departureboard.sleep.SleepConfig
import com.takaotech.departureboard.sleep.SleepControl
import com.takaotech.departureboard.sleep.SleepPermissions
import com.takaotech.departureboard.sleep.SleepPermissionsReader
import com.takaotech.departureboard.sleep.SleepSettings
import com.takaotech.departureboard.sleep.sleepRuntime
import com.takaotech.departureboard.watch.WatchSelection
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.TimeUnit

/** Sleep Mode vista dalle impostazioni del telefono. */
class PhoneSleepControl(context: Context) : SleepControl {

    private val app = context.applicationContext

    private val permissionsState = MutableStateFlow(SleepPermissionsReader.current(app))
    override val permissions = permissionsState.asStateFlow()

    private val requests = MutableSharedFlow<Unit>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /** Le richieste di permessi: le esegue l'Activity, l'unica che può mostrarle. */
    val permissionRequests = requests.asSharedFlow()

    override fun configChanged(trains: List<WatchSelection>, settings: SleepSettings) {
        app.sleepRuntime.engine.configChanged(SleepConfig(settings, trains))
        val work = WorkManager.getInstance(app)
        if (settings.active && trains.any { it.awaitingDetails }) {
            work.enqueueUniquePeriodicWork(
                WORK,
                ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<SleepDetailsWorker>(30, TimeUnit.MINUTES).build(),
            )
        } else {
            work.cancelUniqueWork(WORK)
        }
    }

    override fun requestPermissions() {
        requests.tryEmit(Unit)
    }

    override fun refreshPermissions() {
        permissionsState.value = SleepPermissionsReader.current(app)
        app.sleepRuntime.engine.refresh()
    }

    private companion object {
        const val WORK = "sleep-details"
    }
}

/**
 * Finché un treno è stato scelto solo per numero Sleep Mode non sa quando partire: lo si cerca sul
 * monitor ogni 30 minuti, come fa il watch per gli orari ignoti. Trovato, il lavoro si cancella da
 * solo con il cambio di configurazione.
 */
class SleepDetailsWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        applicationContext.services.watchSync.completeAwaiting()
        return Result.success()
    }
}
