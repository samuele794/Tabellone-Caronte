package com.takaotech.departureboard.sleep

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Allarmi e azioni delle notifiche, più il riavvio del dispositivo e l'aggiornamento dell'app (dopo
 * i quali gli allarmi vanno riprogrammati). Tutto finisce nel motore.
 */
class SleepReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val engine = context.sleepRuntime.engine
        val sessionId = intent.getStringExtra(EXTRA_SESSION)
        val work = when (intent.action) {
            ACTION_DISMISS -> engine.dismiss(sessionId)
            ACTION_INTERRUPT -> sessionId?.let(engine::interrupt)
            // Allarme, riavvio, aggiornamento.
            else -> engine.refresh()
        } ?: return
        // Il sistema non chiude il processo finché il motore non ha finito: è qui che può avviare
        // il servizio, e il permesso per farlo dopo un allarme dura pochi secondi.
        val pending = goAsync()
        work.invokeOnCompletion { pending.finish() }
    }

    companion object {
        const val ACTION_OPEN = "com.takaotech.departureboard.sleep.OPEN"
        const val ACTION_TICK = "com.takaotech.departureboard.sleep.TICK"
        const val ACTION_DISMISS = "com.takaotech.departureboard.sleep.DISMISS"
        const val ACTION_INTERRUPT = "com.takaotech.departureboard.sleep.INTERRUPT"
        private const val EXTRA_SESSION = "session"

        fun pendingIntent(context: Context, action: String, sessionId: String?): PendingIntent =
            PendingIntent.getBroadcast(
                context,
                action.hashCode(),
                Intent(context, SleepReceiver::class.java)
                    .setAction(action)
                    .putExtra(EXTRA_SESSION, sessionId),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
    }
}
