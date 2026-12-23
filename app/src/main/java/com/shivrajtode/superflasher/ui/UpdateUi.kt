package com.shivrajtode.superflasher.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.shivrajtode.superflasher.core.Updater
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Lets Settings / About ask the update checker to run again. */
object UpdateUiState {
    var manualCheckTick by mutableIntStateOf(0)
    /** Smoke-test only: sample release injected via intent extra. */
    var demoRelease by mutableStateOf<Updater.Release?>(null)
    fun requestManualCheck() { manualCheckTick++ }
}

private fun mb(bytes: Long): String =
    if (bytes <= 0) "0 MB" else String.format("%.1f MB", bytes / 1_000_000.0)

/**
 * Checks for updates (raw update.json, Releases API fallback) on launch (and on manual request from
 * Settings). A newer version shows the update popup: version,
 * changelog, Update / Later. Update downloads the APK in-app with
 * progress, then opens the system installer. If the "Install unknown
 * apps" permission is missing, it is requested first.
 */
@Composable
fun UpdateChecker(showMessage: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var release by remember { mutableStateOf<Updater.Release?>(null) }
    var downloading by remember { mutableStateOf(false) }
    var downloaded by remember { mutableLongStateOf(0L) }
    var total by remember { mutableLongStateOf(0L) }
    var error by remember { mutableStateOf<String?>(null) }
    val manualTick = UpdateUiState.manualCheckTick

    LaunchedEffect(UpdateUiState.demoRelease) {
        UpdateUiState.demoRelease?.let { release = it }
    }
    LaunchedEffect(manualTick) {
        val manual = manualTick > 0
        // vc57: auto check waits until startup has settled (network +
        // JSON on IO still competes with first frames on low-end).
        // Manual check from Settings stays instant.
        if (!manual) kotlinx.coroutines.delay(3_000)
        when (val result = withContext(Dispatchers.IO) { Updater.checkForUpdate(context) }) {
            is Updater.CheckResult.UpdateAvailable -> {
                error = null
                release = result.release
            }
            Updater.CheckResult.UpToDate -> if (manual) {
                showMessage("You are on the latest version (${Updater.currentVersion(context)})")
            }
            // Offline / rate-limited: never claim "latest version".
            Updater.CheckResult.Failed -> if (manual) {
                showMessage("Could not check for updates. Check your connection and try again.")
            }
        }
    }

    val rel = release ?: return
    AlertDialog(
        onDismissRequest = { if (!downloading) release = null },
        title = { Text("Update available") },
        text = {
            Column {
                Text(
                    "Super Flasher Advanced v${rel.version} is available " +
                        "(you have v${Updater.currentVersion(context)}).",
                    fontWeight = FontWeight.SemiBold,
                )
                if (rel.notes.isNotBlank()) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        rel.notes,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.heightIn(max = 220.dp)
                            .verticalScroll(rememberTopScrollState()),
                    )
                }
                if (downloading) {
                    Spacer(Modifier.height(14.dp))
                    LinearProgressIndicator(
                        progress = {
                            if (total > 0) (downloaded.toFloat() / total).coerceIn(0f, 1f) else 0f
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Downloading update… ${mb(downloaded)} / ${mb(total)}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                error?.let {
                    Spacer(Modifier.height(10.dp))
                    Text(it, color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !downloading,
                onClick = {
                    if (!Updater.canInstallPackages(context)) {
                        showMessage("Allow \"Install unknown apps\" so the update can install")
                        Updater.requestInstallPermission(context)
                        return@TextButton
                    }
                    downloading = true
                    error = null
                    downloaded = 0L
                    total = rel.apkSize
                    scope.launch {
                        try {
                            val apk = withContext(Dispatchers.IO) {
                                Updater.downloadApk(context, rel) { done, tot ->
                                    downloaded = done
                                    if (tot > 0) total = tot
                                }
                            }
                            downloading = false
                            release = null
                            Updater.installApk(context, apk)
                        } catch (e: Exception) {
                            downloading = false
                            error = "Update failed: ${e.message ?: "download error"}"
                        }
                    }
                },
            ) { Text(if (downloading) "Downloading…" else "Update") }
        },
        dismissButton = {
            TextButton(enabled = !downloading, onClick = { release = null }) {
                Text("Later")
            }
        },
    )
}
