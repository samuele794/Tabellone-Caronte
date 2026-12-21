package com.takaotech.departureboard.android

import android.app.Application
import android.content.Context
import android.content.pm.ApplicationInfo
import com.takaotech.departureboard.android.sleep.PhoneSleepControl
import com.takaotech.departureboard.android.sleep.SleepAlarmActivity
import com.takaotech.departureboard.android.watch.PhoneWatchSync
import com.takaotech.departureboard.cache.StationCache
import com.takaotech.departureboard.debuglog.DebugLog
import com.takaotech.departureboard.fnm.FnmBoardSource
import com.takaotech.departureboard.fnm.FnmClient
import com.takaotech.departureboard.fnm.FnmKeyStore
import com.takaotech.departureboard.live.SettingsStore
import com.takaotech.departureboard.rfi.RfiBoardSource
import com.takaotech.departureboard.rfi.RfiClient
import com.takaotech.departureboard.sleep.SleepDevice
import com.takaotech.departureboard.sleep.SleepRuntime
import com.takaotech.departureboard.sleep.SleepRuntimeOwner
import com.takaotech.departureboard.sleep.SleepSession
import com.takaotech.departureboard.sleep.SleepStore
import com.takaotech.departureboard.viaggiatreno.ViaggiaTrenoClient
import com.takaotech.departureboard.watch.TrainTracker
import com.takaotech.departureboard.watch.WatchPaths
import kotlinx.coroutines.CancellationException
import java.io.File

class DepartureBoardApp : Application(), SleepRuntimeOwner {
    /** Creati al primo uso e tenuti per tutta la vita del processo. */
    val services by lazy { AppServices(this) }

    override val sleepRuntime: SleepRuntime by lazy {
        SleepRuntime(
            this,
            SleepDevice.Phone,
            smallIcon = R.drawable.ic_train_e464,
            alarmActivity = SleepAlarmActivity::class.java,
            openActivity = MainActivity::class.java,
            otherCapability = WatchPaths.WATCH_CAPABILITY,
            delayMinutes = { session -> services.delayMinutes(session) },
        )
    }

    override fun onCreate() {
        super.onCreate()
        // Il log di debug serve solo nelle build di sviluppo.
        DebugLog.enabled = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
    }
}

val Context.services: AppServices get() = (applicationContext as DepartureBoardApp).services

/**
 * Quello che tabellone e smartwatch condividono nel processo. DataStore rifiuta due istanze sullo
 * stesso file, e il servizio che risponde al watch può girare insieme all'Activity: cache,
 * impostazioni e chiave FNM esistono quindi una volta sola e non si chiudono mai.
 */
class AppServices(private val app: Application) {
    val stationCache = StationCache(File(app.filesDir, "datastore/stations.json").absolutePath)
    val settingsStore = SettingsStore(File(app.filesDir, "datastore/settings.json").absolutePath)
    private val fnmClient = FnmClient()
    private val fnmKeys = FnmKeyStore(
        File(app.filesDir, "datastore/fnm-key.json").absolutePath,
        fnmClient::webComponentsJs,
    )

    /** Fornitori del tabellone. */
    val sources = listOf(
        RfiBoardSource(RfiClient()),
        FnmBoardSource(fnmClient, fnmKeys),
    ).associateBy { it.source }

    /** Posizioni delle stazioni, per la mappa. */
    val viaggiaTreno = ViaggiaTrenoClient()

    /** Fornitori a parte per lo smartwatch: vedi [TrainTracker]. */
    private val trainTracker = TrainTracker(
        listOf(
            RfiBoardSource(RfiClient()),
            FnmBoardSource(fnmClient, fnmKeys),
        ).associateBy { it.source }
    )

    val sleepControl: PhoneSleepControl by lazy { PhoneSleepControl(app) }

    val watchSync = PhoneWatchSync(app, trainTracker, settingsStore) { trains, settings ->
        sleepControl.configChanged(trains, settings)
    }

    private val sleepStore get() = (app as DepartureBoardApp).sleepRuntime.store

    /**
     * Ritardo del treno di [session] sul monitor, per capire se l'utente non è salito o il treno è
     * solo in ritardo. null se il treno non c'è più o il monitor non si legge.
     */
    suspend fun delayMinutes(session: SleepSession): Int? {
        val train = sleepStore.load().config.trains.firstOrNull { it.key == session.trainKey } ?: return null
        return try {
            trainTracker.candidates(train.source, train.station)
                .firstOrNull { it.number == train.trainNumber }
                ?.let { (it.delayMinutes ?: 0).coerceAtLeast(0) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DebugLog.d(SleepStore.TAG) { "Ritardo non letto (${e.message})" }
            null
        }
    }
}
