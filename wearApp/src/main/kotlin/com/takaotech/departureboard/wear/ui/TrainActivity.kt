package com.takaotech.departureboard.wear.ui

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.concurrent.futures.await
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.wear.ambient.AmbientLifecycleObserver
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.remote.interactions.RemoteActivityHelper
import androidx.lifecycle.lifecycleScope
import com.takaotech.departureboard.debuglog.DebugLog
import com.takaotech.departureboard.sleep.SleepLocationSource
import com.takaotech.departureboard.sleep.SleepPermissionStep
import com.takaotech.departureboard.sleep.SleepPermissionsReader
import com.takaotech.departureboard.sleep.sleepRuntime
import com.takaotech.departureboard.watch.WatchSnapshot
import com.takaotech.departureboard.wear.data.RefreshPolicy
import com.takaotech.departureboard.wear.data.RefreshTrigger
import com.takaotech.departureboard.wear.data.WatchRefresher
import com.takaotech.departureboard.wear.ongoing.OngoingTrain
import com.takaotech.departureboard.wear.wearApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.milliseconds

class TrainActivity : ComponentActivity() {

    private var ambient by mutableStateOf(false)

    /** Ora dell'orologio del monitor: avanza a ogni minuto, anche in ambient. */
    private var now by mutableLongStateOf(System.currentTimeMillis())

    private val ambientObserver = AmbientLifecycleObserver(
        this,
        object : AmbientLifecycleObserver.AmbientLifecycleCallback {
            override fun onEnterAmbient(ambientDetails: AmbientLifecycleObserver.AmbientDetails) {
                ambient = true
            }

            override fun onExitAmbient() {
                ambient = false
                now = System.currentTimeMillis()
            }

            override fun onUpdateAmbient() {
                now = System.currentTimeMillis()
            }
        },
    )

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) wearApp.scope.launch { OngoingTrain.update(applicationContext) }
        }

    /** Sleep Mode, se la posizione la legge il watch: dopo ogni risposta si chiede il prossimo. */
    private val sleepPermissions =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
            sleepRuntime.engine.refresh()
            // Se l'utente rifiuta non si insiste: da qui si riparte alla prossima apertura.
            if (results.values.all { it }) askSleepPermissions()
        }

    /** Chiede i permessi di Sleep Mode; le pagine di sistema si aprono dal telefono, se servono. */
    private fun askSleepPermissions() {
        (SleepPermissionsReader.nextStep(this) as? SleepPermissionStep.Ask)
            ?.let { sleepPermissions.launch(it.permissions.toTypedArray()) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycle.addObserver(ambientObserver)
        lifecycleScope.launch {
            val runtime = sleepRuntime
            runtime.peer.loadConfig()?.let(runtime.engine::configReceived)
            runtime.store.state.map {
                it.config.settings.active && it.config.settings.locationSource == SleepLocationSource.Watch
            }.distinctUntilChanged().collect { reads -> if (reads) askSleepPermissions() }
        }
        val refresher = wearApp.refresher
        setContent {
            val snapshot by refresher.store.snapshot.collectAsState(WatchSnapshot())
            val refreshing by refresher.refreshingNow.collectAsState()
            val scope = rememberCoroutineScope()
            val lifecycle = LocalLifecycleOwner.current.lifecycle
            LaunchedEffect(Unit) {
                refresher.syncFromPhone()
                OngoingTrain.update(applicationContext)
            }
            val following = snapshot.selection != null
            LaunchedEffect(following) { if (following) askNotifications() }
            // Mentre si guarda (e non in ambient) si aggiorna nei tempi di RefreshPolicy, contati
            // dall'ultimo aggiornamento: alzare il polso non ne fa partire uno se il dato è fresco.
            LaunchedEffect(ambient, lifecycle) {
                if (ambient) return@LaunchedEffect
                lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                    refresher.store.snapshot.collectLatest { latest ->
                        val start = System.currentTimeMillis()
                        val at = RefreshPolicy.nextRefreshAt(latest, start, foreground = true)
                            ?: return@collectLatest
                        delay((at - start).coerceAtLeast(0).milliseconds)
                        // Un dato nuovo riavvia il giro; senza (telefono e rete assenti) si riprova.
                        while (true) {
                            refresher.refresh(RefreshTrigger.Foreground)
                            delay(RefreshPolicy.NEAR_FOREGROUND)
                        }
                    }
                }
            }
            // L'orologio del monitor segue quello di sistema: lo aggiornano i broadcast di ogni
            // minuto e dei cambi di ora o fuso; in ambient lo fa avanzare onUpdateAmbient.
            LifecycleStartEffect(Unit) {
                val receiver = object : BroadcastReceiver() {
                    override fun onReceive(context: Context, intent: Intent) {
                        now = System.currentTimeMillis()
                    }
                }
                val filter = IntentFilter().apply {
                    addAction(Intent.ACTION_TIME_TICK)
                    addAction(Intent.ACTION_TIME_CHANGED)
                    addAction(Intent.ACTION_TIMEZONE_CHANGED)
                }
                // I broadcast di sistema arrivano anche a un receiver non esportato.
                ContextCompat.registerReceiver(
                    this@TrainActivity,
                    receiver,
                    filter,
                    ContextCompat.RECEIVER_NOT_EXPORTED
                )
                // Il minuto può essere cambiato mentre l'app non era visibile.
                now = System.currentTimeMillis()
                onStopOrDispose { unregisterReceiver(receiver) }
            }
            MaterialTheme {
                // L'ora la dà l'orologio del monitor, non serve quella di sistema in alto.
                AppScaffold(timeText = {}) {
                    TrainScreen(
                        snapshot = snapshot,
                        nowMillis = now,
                        ambient = ambient,
                        refreshing = refreshing,
                        onRefresh = { scope.launch { refresher.refresh(RefreshTrigger.Manual) } },
                        onOpenPhone = { scope.launch { openOnPhone() } },
                    )
                }
            }
        }
    }

    /**
     * Il permesso delle notifiche serve all'attività in corso (OngoingTrain). Si chiede una volta
     * sola, quando c'è un treno da seguire; poi si cambia dalle impostazioni del watch.
     */
    private fun askNotifications() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val permission = Manifest.permission.POST_NOTIFICATIONS
        if (checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) return
        val prefs = getSharedPreferences(PERMISSIONS, MODE_PRIVATE)
        if (prefs.getBoolean(permission, false)) return
        prefs.edit { putBoolean(permission, true) }
        notificationPermission.launch(permission)
    }

    /** Apre l'app sul telefono abbinato, dove si sceglie il treno. */
    private suspend fun openOnPhone() {
        val intent = Intent(Intent.ACTION_VIEW, PHONE_URI.toUri())
            .addCategory(Intent.CATEGORY_BROWSABLE)
        try {
            RemoteActivityHelper(this).startRemoteActivity(intent).await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DebugLog.d(WatchRefresher.TAG) { "App telefono non aperta (${e.message})" }
        }
    }

    private companion object {
        /** Permessi già chiesti, per non richiederli a ogni apertura. */
        const val PERMISSIONS = "permissions"

        /** Intent filter di MainActivity nell'app telefono. */
        const val PHONE_URI = "tabellone://smartwatch"
    }
}
