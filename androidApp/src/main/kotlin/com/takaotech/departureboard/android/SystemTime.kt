package com.takaotech.departureboard.android

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleStartEffect
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock

/**
 * Ora locale del dispositivo al minuto, come l'orologio della barra di stato: la aggiorna il
 * sistema a ogni cambio di minuto (ACTION_TIME_TICK) e quando cambiano ora o fuso orario.
 * Mentre l'app non è visibile il receiver è staccato; al ritorno l'ora si rilegge subito.
 */
@Composable
fun rememberSystemTime(): LocalDateTime {
    val context = LocalContext.current
    var now by remember { mutableStateOf(currentMinute()) }
    LifecycleStartEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                now = currentMinute()
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        // I broadcast di sistema arrivano anche a un receiver non esportato.
        ContextCompat.registerReceiver(
            context,
            receiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        // Il minuto può essere cambiato mentre l'app era in background.
        now = currentMinute()
        onStopOrDispose { context.unregisterReceiver(receiver) }
    }
    return now
}

private fun currentMinute(): LocalDateTime {
    val t = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault())
    return LocalDateTime(t.date, LocalTime(t.hour, t.minute))
}
