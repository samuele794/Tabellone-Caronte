package com.takaotech.departureboard.android

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.takaotech.departureboard.AppTheme
import com.takaotech.departureboard.intro.IntroHost
import com.takaotech.departureboard.live.LiveBoard
import com.takaotech.departureboard.live.rememberNow
import com.takaotech.departureboard.sleep.SleepNotifications
import com.takaotech.departureboard.sleep.SleepPermissionStep
import com.takaotech.departureboard.sleep.SleepPermissionsReader
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val board: BoardViewModel by viewModels()

    private val sleepPermissions =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            services.sleepControl.refreshPermissions()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        skipIntroIfFromNotification(intent)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                services.sleepControl.permissionRequests.collect { askNextSleepPermission() }
            }
        }
        // L'app è solo scura: icone chiare anche quando le barre si vedono (impostazioni).
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        // Tabellone a tutto schermo: le barre di sistema ricompaiono con uno swipe dal bordo, e
        // restano nelle impostazioni (SystemBarsShown).
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        setContent {
            val eco = board.state.ecoMode
            LaunchedEffect(eco) { applyEcoMode(eco) }
            AppTheme {
                IntroHost(
                    board.state,
                    board.introPlayer,
                    session = board.intro,
                    // Quello dell'Activity si ferma a ogni rotazione, e l'intro finirebbe lì.
                    lifecycle = ProcessLifecycleOwner.get().lifecycle,
                ) {
                    LiveBoard(board.state, now = rememberNow(), charging = rememberIsCharging())
                }
            }
        }
    }

    /** L'app era già aperta, magari con l'intro in corso: il tocco arriva qui. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        skipIntroIfFromNotification(intent)
    }

    /**
     * Dalla notifica di Sleep Mode si vuole subito il tabellone. Riaprendo poi l'app dalle recenti il
     * sistema ripropone lo stesso intent: quella non è più un'apertura dalla notifica.
     */
    private fun skipIntroIfFromNotification(intent: Intent) {
        val fromRecents = intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        if (!fromRecents && intent.getBooleanExtra(SleepNotifications.EXTRA_FROM_NOTIFICATION, false)) {
            board.intro.skip()
        }
    }

    /** Sleep Mode: chiede il prossimo permesso che manca, uno alla volta. */
    private fun askNextSleepPermission() {
        when (val step = SleepPermissionsReader.nextStep(this)) {
            is SleepPermissionStep.Ask -> sleepPermissions.launch(step.permissions.toTypedArray())
            is SleepPermissionStep.OpenSettings -> startActivity(step.intent)
            null -> Unit
        }
    }

    /**
     * Modalità risparmio della finestra: luminosità al più [ECO_BRIGHTNESS] (mai più alta di
     * quella scelta dall'utente) e il refresh più basso del display, che per 5 scatti al secondo
     * basta e avanza. Spenta, decide di nuovo il sistema.
     */
    private fun applyEcoMode(eco: Boolean) {
        window.attributes = window.attributes.apply {
            screenBrightness = if (eco) {
                minOf(ECO_BRIGHTNESS, systemBrightness())
            } else {
                WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            }
            preferredDisplayModeId = if (eco) lowestRefreshMode() else 0
        }
    }

    /** Luminosità impostata dall'utente, 0..1 (con quella automatica, il valore del cursore). */
    private fun systemBrightness(): Float =
        Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, 255)
            .coerceIn(1, 255) / 255f

    /** Modalità del display con il refresh più basso alla risoluzione attuale; 0 = nessuna preferenza. */
    private fun lowestRefreshMode(): Int {
        val display = ContextCompat.getDisplayOrDefault(this)
        val current = display.mode
        return display.supportedModes
            .filter { it.physicalWidth == current.physicalWidth && it.physicalHeight == current.physicalHeight }
            .minByOrNull { it.refreshRate }?.modeId ?: 0
    }

    private companion object {
        const val ECO_BRIGHTNESS = 0.3f
    }
}
