package com.takaotech.departureboard.wear.sleep

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.takaotech.departureboard.sleep.sleepRuntime

/** La sveglia sul watch: stazione e pulsante per spegnere la vibrazione. */
class SleepAlarmActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val runtime = sleepRuntime
        setContent {
            val ringing by runtime.alarm.ringing.collectAsState()
            // Spenta altrove (dal telefono, dall'azione della notifica o scaduta): ci si chiude.
            LaunchedEffect(ringing) { if (ringing == null) finish() }
            MaterialTheme {
                Column(
                    Modifier.fillMaxSize().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text("Stai arrivando a", style = MaterialTheme.typography.bodySmall)
                    Text(
                        ringing?.targetName.orEmpty(),
                        style = MaterialTheme.typography.titleMedium,
                        textAlign = TextAlign.Center,
                        maxLines = 3,
                    )
                    Button(onClick = { runtime.engine.dismiss(ringing?.sessionId) }) {
                        Text("Spegni")
                    }
                }
            }
        }
    }
}
