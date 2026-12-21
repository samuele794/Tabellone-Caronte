package com.takaotech.departureboard.android.sleep

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.takaotech.departureboard.AppTheme
import com.takaotech.departureboard.sleep.sleepRuntime

/**
 * La sveglia a schermo intero, anche sopra il blocco schermo. Niente blocco dell'orientamento: il
 * telefono potrebbe essere in tasca in qualunque posizione.
 */
class SleepAlarmActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val runtime = sleepRuntime
        setContent {
            val ringing by runtime.alarm.ringing.collectAsState()
            // Spenta altrove (dal watch, dall'azione della notifica o scaduta): ci si chiude.
            LaunchedEffect(ringing) { if (ringing == null) finish() }
            AppTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Column(
                        Modifier.fillMaxSize().padding(32.dp),
                        verticalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterVertically),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text("Stai arrivando a", style = MaterialTheme.typography.titleLarge)
                        Text(
                            ringing?.targetName.orEmpty(),
                            style = MaterialTheme.typography.displaySmall,
                            textAlign = TextAlign.Center,
                        )
                        Button(
                            onClick = { runtime.engine.dismiss(ringing?.sessionId) },
                            modifier = Modifier.fillMaxWidth().height(72.dp),
                        ) {
                            Text("Spegni", style = MaterialTheme.typography.titleLarge)
                        }
                    }
                }
            }
        }
    }
}
