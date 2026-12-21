package com.shivrajtode.superflasher.ui

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.shivrajtode.superflasher.MainActivity
import com.shivrajtode.superflasher.core.JobManager
import com.shivrajtode.superflasher.core.JobStatus

/**
 * Telegram-style bubble content: live job progress, log tail and Cancel.
 * Shown when the user taps the floating bubble; dismissible by the system.
 */
class BubbleActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val jobs = JobManager.get(applicationContext)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    val state by jobs.state.collectAsState()
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            state.title.ifBlank { "Super Flasher Advanced" },
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Spacer(Modifier.height(4.dp))
                        val pct = if (state.progressTotal > 0) {
                            "${(state.fraction * 100).toInt()}% · ${state.progressLabel}"
                        } else state.status.name
                        Text(pct, style = MaterialTheme.typography.bodyMedium)
                        Spacer(Modifier.height(10.dp))
                        if (state.progressTotal > 0) {
                            LinearWavyProgressIndicator(
                                progress = { state.fraction },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        } else if (state.status == JobStatus.RUNNING) {
                            LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                        Spacer(Modifier.height(12.dp))
                        Text(
                            state.log.takeLast(30).joinToString("\n"),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier
                                .weight(1f)
                                .verticalScroll(rememberTopScrollState()),
                        )
                        Spacer(Modifier.height(12.dp))
                        Row {
                            if (state.status == JobStatus.RUNNING) {
                                Button(onClick = { jobs.cancel() }) { Text("Cancel") }
                                Spacer(Modifier.padding(horizontal = 6.dp))
                            }
                            OutlinedButton(onClick = {
                                startActivity(
                                    Intent(this@BubbleActivity, MainActivity::class.java)
                                        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                                )
                            }) { Text("Open app") }
                        }
                    }
                }
            }
        }
    }
}
