package com.shivrajtode.superflasher.ui

import android.content.Intent
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Environment
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.shivrajtode.superflasher.R
import com.shivrajtode.superflasher.core.JobContext
import com.shivrajtode.superflasher.core.Payload
import com.shivrajtode.superflasher.core.Rescue
import com.shivrajtode.superflasher.core.RescueVerdict
import com.shivrajtode.superflasher.engine.FlashEngine
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import com.shivrajtode.superflasher.core.TargetScreenGate
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext

// ---------- Pre-flash safety gate ----------

@Composable
fun SafetyGateDialog(
    deps: AppDeps,
    action: String,
    file: File?,
    partition: String?,
    backupDefault: Boolean,
    onDismiss: () -> Unit,
    onProceed: (withBackup: Boolean) -> Unit,
) {
    var withBackup by remember { mutableStateOf(backupDefault) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(action) },
        text = {
            Column(Modifier.verticalScroll(rememberTopScrollState())) {
                if (file != null) {
                    Text("${file.name} (${fmtSize(file.length())})")
                }
                if (partition != null) {
                    Text("Partition: $partition")
                }
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(withBackup, { withBackup = it })
                    Column {
                        Text("Auto-backup boot / dtbo / vbmeta first", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Saved in Download/SuperFlasher/backups. If this device cannot back up, you will be told clearly — never a fake backup.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = { onProceed(withBackup) }) { Text("Proceed") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

// ---------- Rescue Doctor ----------

@Composable
fun RescueDoctorScreen(deps: AppDeps, onBack: () -> Unit, onOpenAction: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var verdict by remember { mutableStateOf<RescueVerdict?>(null) }
    var probing by remember { mutableStateOf(false) }
    fun probe() {
        probing = true
        verdict = null
        scope.launch(Dispatchers.IO) {
            val (kind, detail) = try {
                deps.engine.rescueProbe(JobContext(deps.jobs))
            } catch (e: Exception) {
                null to (e.message ?: "")
            }
            withContext(Dispatchers.Main) {
                verdict = Rescue.verdict(kind, detail)
                probing = false
            }
        }
    }
    LaunchedEffect(Unit) { probe() }
    FastScrollColumn(Modifier.fillMaxSize()) { Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 130.dp)) {
        ScreenHeader("Rescue Doctor", onBack)
        Text(
            "One tap checks what state the target is in and tells you the rescue path in plain words.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(14.dp))
        Button(onClick = { probe() }, modifier = Modifier.fillMaxWidth().height(52.dp)) {
            Icon(Icons.Filled.Refresh, null)
            Spacer(Modifier.width(8.dp))
            Text(if (probing) "Diagnosing…" else "Diagnose target")
        }
        Spacer(Modifier.height(14.dp))
        if (probing) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(24.dp))
                Spacer(Modifier.width(10.dp))
                Text("Asking the target what state it is in…")
            }
        }
        verdict?.let { v ->
            Card(
                Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.extraLarge,
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
            
                elevation = CardDefaults.cardElevation(defaultElevation = appCardElevation()),
                border = appCardBorder(),
            ) {
                Column(Modifier.padding(18.dp)) {
                    Text(v.state, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(6.dp))
                    Text(v.explanation, style = MaterialTheme.typography.bodyMedium)
                }
            }
            Spacer(Modifier.height(14.dp))
            Text("Rescue path", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            v.steps.forEachIndexed { i, step ->
                Row(Modifier.padding(vertical = 6.dp)) {
                    Text("${i + 1}.", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(10.dp))
                    Text(step, style = MaterialTheme.typography.bodyMedium)
                }
            }
            v.suggestedAction?.let { action ->
                Spacer(Modifier.height(14.dp))
                Button(onClick = { onOpenAction(action) }, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        when (action) {
                            "sideload" -> "Go to Sideload ROM"
                            "flash" -> "Go to Flash image"
                            else -> "Open suggested action"
                        },
                    )
                }
            }
        }
    } }
}

// ---------- Payload / OTA Inspector ----------

@Composable
fun PayloadScreen(deps: AppDeps, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showPicker by remember { mutableStateOf(false) }
    var sourceFile by remember { mutableStateOf<File?>(null) }
    var manifest by remember { mutableStateOf<Payload.Manifest?>(null) }
    var payloadTemp by remember { mutableStateOf<File?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }

    fun inspect(file: File) {
        sourceFile = file
        manifest = null
        error = null
        loading = true
        selected = emptySet()
        scope.launch(Dispatchers.IO) {
            try {
                val payloadFile = when {
                    Payload.isPayloadFile(file) -> file
                    Payload.zipHasPayload(file) -> {
                        val tmp = File(context.cacheDir, "payload-${file.name}.bin")
                        java.util.zip.ZipFile(file).use { zip ->
                            val entry = zip.getEntry("payload.bin")
                                ?: throw IllegalStateException("payload.bin not in zip")
                            zip.getInputStream(entry).use { input ->
                                tmp.outputStream().use { out -> input.copyTo(out, 256 * 1024) }
                            }
                        }
                        tmp
                    }
                    else -> throw IllegalStateException(
                        "No payload.bin found. Pick an A/B OTA zip or a payload.bin file.",
                    )
                }
                val parsed = Payload.parse(payloadFile)
                withContext(Dispatchers.Main) {
                    payloadTemp = payloadFile
                    manifest = parsed
                    loading = false
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    error = e.message
                    loading = false
                }
            }
        }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp).padding(bottom = 130.dp)) {
        ScreenHeader("Payload / OTA Inspector", onBack)
        Text(
            "Open a ROM OTA zip, see partitions inside payload.bin, extract only the ones you need.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(12.dp))
        Button(onClick = { showPicker = true }, modifier = Modifier.fillMaxWidth()) {
            Text(sourceFile?.let { "Change file (${it.name})" } ?: "Browse storage for OTA zip / payload.bin")
        }
        Spacer(Modifier.height(12.dp))
        when {
            loading -> Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(24.dp))
                Spacer(Modifier.width(10.dp))
                Text("Reading payload manifest…")
            }
            error != null -> Text(error!!, color = MaterialTheme.colorScheme.error)
            manifest != null -> {
                val m = manifest!!
                Text(
                    "${m.partitions.size} partitions · block ${m.blockSize} · minor v${m.minorVersion}",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.height(8.dp))
                FastScrollLazy(Modifier.weight(1f), resetKey = sourceFile?.absolutePath) { fsState -> LazyColumn(state = fsState, modifier = Modifier.fillMaxSize()) {
                    items(m.partitions, key = { it.name }) { part ->
                        ListItem(
                            leadingContent = {
                                Checkbox(
                                    checked = part.name in selected,
                                    onCheckedChange = { checked ->
                                        selected = if (checked) selected + part.name else selected - part.name
                                    },
                                    enabled = part.supported,
                                )
                            },
                            headlineContent = { Text(part.name, fontWeight = FontWeight.SemiBold) },
                            supportingContent = {
                                Text(
                                    "${fmtSize(part.sizeBytes)} · ${part.operations.size} ops" +
                                        if (part.supported) "" else " · unsupported: ${part.unsupportedOps.joinToString()}",
                                    color = if (part.supported) {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    } else {
                                        MaterialTheme.colorScheme.error
                                    },
                                )
                            },
                            modifier = Modifier.appClickable(enabled = part.supported) {
                                selected = if (part.name in selected) selected - part.name else selected + part.name
                            },
                        )
                    }
                } }
                Button(
                    enabled = selected.isNotEmpty() && payloadTemp != null,
                    onClick = {
                        val parts = m.partitions.filter { it.name in selected }
                        val src = payloadTemp!!
                        deps.jobs.run("Extract ${parts.size} partition(s)") { ctx ->
                            val destDir = File(
                                Environment.getExternalStorageDirectory(),
                                "Download/SuperFlasher/payload",
                            ).apply { mkdirs() }
                            val done = mutableListOf<String>()
                            for (part in parts) {
                                val dest = File(destDir, "${part.name}.img")
                                dest.outputStream().use { out ->
                                    Payload.extractPartition(
                                        src, m, part, out,
                                        progress = { d, t -> ctx.progress(d, t, "Extracting ${part.name}") },
                                        cancelled = { ctx.cancelled() },
                                    )
                                }
                                ctx.log("${part.name}.img (${dest.length()} bytes) -> ${dest.absolutePath}")
                                done += part.name
                            }
                            "Extracted ${done.joinToString()} to ${destDir.absolutePath}"
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Extract selected (${selected.size})") }
            }
            else -> Text(
                "No file opened yet.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 16.dp),
            )
        }
    }
    if (showPicker) {
        InAppFilePicker("Pick OTA zip or payload.bin", listOf(".zip", ".bin"), onDismiss = { showPicker = false }) { file ->
            showPicker = false
            inspect(file)
        }
    }
}

// ---------- Wireless ADB (connect on Wi-Fi, no cable) ----------

/** QR bitmap for pairing payload; null on any failure (never crash). */
private fun qrBitmap(payload: String, sizePx: Int = 720): android.graphics.Bitmap? =
    try {
        val matrix = com.google.zxing.qrcode.QRCodeWriter().encode(
            payload, com.google.zxing.BarcodeFormat.QR_CODE, sizePx, sizePx,
            mapOf(com.google.zxing.EncodeHintType.MARGIN to 2),
        )
        val bmp = android.graphics.Bitmap.createBitmap(
            sizePx, sizePx, android.graphics.Bitmap.Config.ARGB_8888)
        for (x in 0 until sizePx) for (y in 0 until sizePx) {
            bmp.setPixel(x, y,
                if (matrix[x, y]) android.graphics.Color.BLACK
                else android.graphics.Color.WHITE)
        }
        bmp
    } catch (_: Throwable) { null }

private data class PanelAction(
    val title: String,
    val subtitle: String,
    val iconRes: Int,
    val id: String,
)


/**
 * One clean arrow section: tap title, only this section opens.
 * vc52: header ripple is clipped to the card shape (no transparent
 * rectangle), chevron rotates, content expands/collapses smoothly.
 */
@Composable
fun ArrowSection(
    title: String, subtitle: String, expanded: Boolean,
    onToggle: () -> Unit, iconRes: Int? = null,
    content: @Composable () -> Unit,
) {
    val shape = MaterialTheme.shapes.large
    val chevron by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(220), label = "chevron",
    )
    Card(
        Modifier.fillMaxWidth().padding(bottom = 10.dp)
            .animateContentSize(tween(240)),
        shape = shape,
        colors = CardDefaults.cardColors(
            containerColor = if (expanded) MaterialTheme.colorScheme.surfaceContainerHigh
            else MaterialTheme.colorScheme.surfaceContainerLow),
        elevation = CardDefaults.cardElevation(defaultElevation = appCardElevation()),
        border = appCardBorder(),
    ) {
        Column(Modifier.clip(shape)) {
            Row(
                Modifier.fillMaxWidth().clip(shape).appClickable { onToggle() }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (iconRes != null) {
                    Box(
                        Modifier.size(40.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(
                                if (expanded) MaterialTheme.colorScheme.primaryContainer
                                else MaterialTheme.colorScheme.surfaceContainerHighest),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painterResource(iconRes), contentDescription = null,
                            Modifier.size(21.dp),
                            tint = if (expanded) MaterialTheme.colorScheme.onPrimaryContainer
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(title, fontWeight = if (expanded) FontWeight.Bold else FontWeight.SemiBold,
                        style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(2.dp))
                    Text(subtitle, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Icon(
                    Icons.Filled.KeyboardArrowDown,
                    contentDescription = if (expanded) "Close section" else "Open section",
                    modifier = Modifier.rotate(chevron),
                    tint = if (expanded) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                )
            }
            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(tween(240)) + fadeIn(tween(200)),
                exit = shrinkVertically(tween(200)) + fadeOut(tween(140)),
            ) {
                Column(Modifier.padding(horizontal = 14.dp).padding(bottom = 14.dp)) {
                    content()
                }
            }
        }
    }
}

@Composable
fun WirelessScreen(
    deps: AppDeps,
    onBack: () -> Unit,
    onOpenTool: (String) -> Unit = {},
    onOpenTab: (Int) -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val saved = remember { deps.engine.savedWirelessEndpoint() }
    val pairedHost = remember { deps.engine.pairedWirelessHost() }
    var host by remember { mutableStateOf(saved?.first ?: pairedHost ?: "") }
    var port by remember { mutableStateOf(saved?.second?.toString() ?: "") }
    var pairHost by remember { mutableStateOf(saved?.first ?: pairedHost ?: "") }
    var pairPort by remember { mutableStateOf("") }
    var pairCode by remember { mutableStateOf("") }
    var discovered by remember { mutableStateOf<List<String>>(emptyList()) }
    // vc50: search flow NEVER asks QR. Unpaired tap -> inline 6-digit
    // code right in the Search section; pairing port auto-found.
    var searchPairHost by remember { mutableStateOf<String?>(null) }
    var searchPairWaiting by remember { mutableStateOf(false) }
    var pairingEndpoints by remember { mutableStateOf<Map<String, Int>>(emptyMap()) }
    val wirelessScroll = rememberTopScrollState() // vc46: fresh entry = top
    var discovering by remember { mutableStateOf(false) }

    // Connected state is live: pairing/connect/disconnect and the
    // control panel all read this, refreshed every 2 seconds.
    var connected by remember { mutableStateOf(deps.engine.wirelessConnected) }
    var connectedLabel by remember { mutableStateOf(deps.engine.wirelessLabel()) }
    fun refreshConnected() {
        connected = deps.engine.wirelessConnected
        connectedLabel = deps.engine.wirelessLabel()
        if (connected) {
            deps.engine.savedWirelessEndpoint()?.let { (h, p) ->
                host = h; port = p.toString(); pairHost = h
            }
        } else {
            deps.engine.pairedWirelessHost()?.let { h ->
                if (host.isBlank()) host = h
                if (pairHost.isBlank()) pairHost = h
            }
        }
    }
    var wasConnected by remember { mutableStateOf(deps.engine.wirelessConnected) }
    LaunchedEffect(connected) {
        // vc45: panel must start from the TOP when phone connects.
        if (connected && !wasConnected) {
            UiMemory.scroll["wireless"] = 0
            runCatching { wirelessScroll.animateScrollTo(0) }
        }
        wasConnected = connected
    }
    LaunchedEffect(Unit) {
        while (true) {
            refreshConnected()
            kotlinx.coroutines.delay(2_000)
        }
    }

    // QR pairing: this app shows the QR, the other phone scans it.
    // Cancel is a real flag + coroutine cancel: the engine kills the
    // adb process and stops waiting immediately (vc42 stuck loading).
    var qrPairing by remember {
        mutableStateOf(com.shivrajtode.superflasher.core.WirelessPairing.newQrPairing())
    }
    var qrStatus by remember { mutableStateOf<String?>(null) }
    var qrWaiting by remember { mutableStateOf(false) }
    var qrJob by remember { mutableStateOf<Job?>(null) }
    val qrCancel = remember { java.util.concurrent.atomic.AtomicBoolean(false) }
    val qrImage = remember(qrPairing) { qrBitmap(qrPairing.payload) }

    // Pairing-code flow also runs here (not a job popup) so Cancel
    // works and the IP pre-fills for the connect step.
    var codeStatus by remember { mutableStateOf<String?>(null) }
    var codeWaiting by remember { mutableStateOf(false) }
    var codeJob by remember { mutableStateOf<Job?>(null) }
    val codeCancel = remember { java.util.concurrent.atomic.AtomicBoolean(false) }

    var connectStatus by remember { mutableStateOf<String?>(null) }
    var connecting by remember { mutableStateOf(false) }
    var connectJob by remember { mutableStateOf<Job?>(null) }
    val connectCancel = remember { java.util.concurrent.atomic.AtomicBoolean(false) }

    var showPairing by remember { mutableStateOf(!deps.engine.wirelessConnected) }
    LaunchedEffect(Unit) {
        // Auto-reconnect saved phone on open: no QR, no code again.
        if (!deps.engine.wirelessConnected) {
            deps.engine.savedWirelessEndpoint()?.let { (h, p) ->
                connectStatus = "Reconnecting to your saved phone…"
                scope.launch(Dispatchers.IO) {
                    runCatching {
                        deps.engine.wirelessConnect(JobContext(deps.jobs), h, p)
                    }
                    withContext(Dispatchers.Main) {
                        refreshConnected()
                        if (deps.engine.wirelessConnected) {
                            showPairing = false
                            connectStatus = null
                        } else {
                            connectStatus = "Saved phone not reached. " +
                                "Tap Search for phones below."
                        }
                    }
                }
            }
        }
    }
    var openSection by remember { mutableStateOf<String?>(null) } // vc52: user taps, nothing auto-opens
    var panelSection by remember { mutableStateOf<String?>(null) }
    fun toggleSection(id: String) {
        openSection = if (openSection == id) null else id
        UiMemory.wirelessOpenSection = openSection
    }
    fun togglePanel(id: String) {
        panelSection = if (panelSection == id) null else id
        UiMemory.wirelessPanelSection = panelSection
    }
    var showScreen by remember { mutableStateOf(false) }
    var pickerFor by remember { mutableStateOf<String?>(null) } // push / install
    var pullPath by remember { mutableStateOf("/sdcard/Download/") }
    var showPull by remember { mutableStateOf(false) }
    var confirmReboot by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose {
            qrCancel.set(true); qrJob?.cancel()
            codeCancel.set(true); codeJob?.cancel()
            connectCancel.set(true); connectJob?.cancel()
        }
    }

    fun startQrPairing() {
        if (qrWaiting) return
        qrCancel.set(false)
        qrWaiting = true
        qrStatus = "Waiting for the other phone to scan the QR code…"
        val pairing = qrPairing
        qrJob = scope.launch(Dispatchers.IO) {
            try {
                val result = deps.engine.wirelessPairWithQr(
                    JobContext(deps.jobs), pairing,
                    cancelled = { qrCancel.get() || !isActive },
                    onStatus = { msg -> scope.launch(Dispatchers.Main) { qrStatus = msg } },
                )
                withContext(Dispatchers.Main) {
                    qrWaiting = false
                    qrStatus = result
                    refreshConnected()
                    if (deps.engine.wirelessConnected) {
                        showPairing = false
                        deps.showMessage("Phone connected on Wi-Fi")
                    } else {
                        // Paired but connect did not finish: pre-fill IP
                        // and open manual connect (Search also works,
                        // no pairing again).
                        deps.engine.pairedWirelessHost()?.let { h ->
                            host = h; pairHost = h
                        }
                        openSection = "manual"
                        UiMemory.wirelessOpenSection = "manual"
                        connectStatus = result
                    }
                }
            } catch (e: Throwable) {
                withContext(Dispatchers.Main) {
                    qrWaiting = false
                    qrStatus = if (qrCancel.get() ||
                        e is kotlinx.coroutines.CancellationException ||
                        e is com.shivrajtode.superflasher.core.JobCancelledException) {
                        "Cancelled. Tap \"Start QR pairing\" to try again."
                    } else {
                        e.message ?: "QR pairing did not work. Try the 6-digit code below."
                    }
                    qrPairing =
                        com.shivrajtode.superflasher.core.WirelessPairing.newQrPairing()
                    if (!qrCancel.get()) {
                        // Fallback ready: IP pre-filled, code section open.
                        deps.engine.pairedWirelessHost()?.let { h ->
                            host = h; pairHost = h
                        }
                        openSection = "code"
                        UiMemory.wirelessOpenSection = "code"
                    }
                    refreshConnected()
                }
            }
        }
    }

    fun startCodePairing() {
        if (codeWaiting) return
        codeCancel.set(false)
        codeWaiting = true
        codeStatus = "Pairing… keep the pairing screen open on the other phone."
        val h = pairHost; val p = pairPort.toIntOrNull() ?: 0; val c = pairCode
        codeJob = scope.launch(Dispatchers.IO) {
            try {
                val result = deps.engine.wirelessPairWithCode(
                    JobContext(deps.jobs), h, p, c,
                    cancelled = { codeCancel.get() || !isActive },
                    onStatus = { msg -> scope.launch(Dispatchers.Main) { codeStatus = msg } },
                )
                withContext(Dispatchers.Main) {
                    codeWaiting = false
                    codeStatus = result
                    refreshConnected()
                    if (deps.engine.wirelessConnected) {
                        showPairing = false
                        deps.showMessage("Phone connected on Wi-Fi")
                    } else {
                        // Paired, connect port still needed: IP is filled.
                        host = deps.engine.pairedWirelessHost() ?: h
                        connectStatus =
                            "Paired! Now type the connect port from the other " +
                                "phone's Wireless debugging screen and tap Connect."
                    }
                }
            } catch (e: Throwable) {
                withContext(Dispatchers.Main) {
                    codeWaiting = false
                    codeStatus = if (codeCancel.get() ||
                        e is kotlinx.coroutines.CancellationException ||
                        e is com.shivrajtode.superflasher.core.JobCancelledException) {
                        "Cancelled. You can try again."
                    } else {
                        e.message ?: "Pairing did not work. Get a fresh code and try again."
                    }
                    refreshConnected()
                }
            }
        }
    }

    fun startConnect() {
        if (connecting) return
        connectCancel.set(false)
        connecting = true
        connectStatus = "Connecting…"
        val h = host; val p = port.toIntOrNull() ?: 0
        connectJob = scope.launch(Dispatchers.IO) {
            try {
                val result = deps.engine.wirelessConnect(
                    JobContext(deps.jobs), h, p,
                    cancelled = { connectCancel.get() || !isActive },
                )
                withContext(Dispatchers.Main) {
                    connecting = false
                    connectStatus = result
                    refreshConnected()
                    if (deps.engine.wirelessConnected) {
                        showPairing = false
                        deps.showMessage("Phone connected on Wi-Fi")
                    }
                }
            } catch (e: Throwable) {
                withContext(Dispatchers.Main) {
                    connecting = false
                    connectStatus = if (connectCancel.get() ||
                        e is kotlinx.coroutines.CancellationException ||
                        e is com.shivrajtode.superflasher.core.JobCancelledException) {
                        "Cancelled. You can tap Connect again."
                    } else {
                        e.message ?: "Could not connect. Check the IP and port."
                    }
                    refreshConnected()
                }
            }
        }
    }

    fun startConnectTo(h: String, p: Int) {
        host = h; port = p.toString(); pairHost = h
        if (connecting) return
        connectCancel.set(false); connecting = true
        connectStatus = "Connecting to $h…"
        connectJob = scope.launch(Dispatchers.IO) {
            try {
                val result = deps.engine.wirelessConnect(
                    JobContext(deps.jobs), h, p,
                    cancelled = { connectCancel.get() || !isActive })
                withContext(Dispatchers.Main) {
                    connecting = false; connectStatus = result; refreshConnected()
                    if (deps.engine.wirelessConnected) {
                        showPairing = false
                        deps.showMessage("Phone connected on Wi-Fi")
                    }
                }
            } catch (e: Throwable) {
                // vc50: NEVER ask QR in search flow. Unpaired -> inline
                // 6-digit code in THIS section. Pairing service only
                // appears while the other phone shows the pairing-code
                // screen, so watch for it and fill the port by itself;
                // user types only the code. Pairing is remembered.
                val knownPort = pairingEndpoints[h]
                withContext(Dispatchers.Main) {
                    connecting = false
                    if (!connectCancel.get()) {
                        pairHost = h
                        if (knownPort != null) pairPort = knownPort.toString()
                        searchPairHost = h
                        openSection = "search"; UiMemory.wirelessOpenSection = "search"
                        connectStatus = "First time pairing — no QR scan. " +
                            "On the other phone: Wireless debugging > " +
                            "Pair device with pairing code. Then type " +
                            "only the 6-digit code below."
                    } else connectStatus = "Cancelled."
                    refreshConnected()
                }
                if (!connectCancel.get() && knownPort == null) {
                    withContext(Dispatchers.Main) { searchPairWaiting = true }
                    val deadline = System.currentTimeMillis() + 120_000
                    while (System.currentTimeMillis() < deadline &&
                        !connectCancel.get()) {
                        val found = runCatching {
                            deps.engine.discoverPairingEndpoint(h)?.second
                        }.getOrNull()
                        if (found != null) {
                            withContext(Dispatchers.Main) {
                                pairPort = found.toString()
                                searchPairWaiting = false
                                connectStatus = "Phone found. Type only " +
                                    "the 6-digit code below, then tap Pair."
                            }
                            break
                        }
                    }
                    withContext(Dispatchers.Main) { searchPairWaiting = false }
                }
            }
        }
    }

    fun discover() {
        discovering = true
        discovered = emptyList()
        val nsd = context.getSystemService(android.content.Context.NSD_SERVICE) as? NsdManager
        if (nsd == null) {
            discovering = false
            deps.showMessage("Phone search is not available on this phone")
            return
        }
        val found = mutableSetOf<String>()
        val pairFound = mutableMapOf<String, Int>()
        val pairListener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) {}
            override fun onDiscoveryStopped(type: String) {}
            override fun onStartDiscoveryFailed(type: String, errorCode: Int) {}
            override fun onStopDiscoveryFailed(type: String, errorCode: Int) {}
            override fun onServiceLost(info: NsdServiceInfo) {}
            override fun onServiceFound(info: NsdServiceInfo) {
                @Suppress("DEPRECATION")
                nsd.resolveService(info, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {}
                    override fun onServiceResolved(resolved: NsdServiceInfo) {
                        val addr = resolved.host?.hostAddress ?: return
                        pairFound[addr] = resolved.port
                        pairingEndpoints = pairFound.toMap()
                    }
                })
            }
        }
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) {}
            override fun onDiscoveryStopped(type: String) {}
            override fun onStartDiscoveryFailed(type: String, errorCode: Int) {
                discovering = false
            }
            override fun onStopDiscoveryFailed(type: String, errorCode: Int) {}
            override fun onServiceLost(info: NsdServiceInfo) {}
            override fun onServiceFound(info: NsdServiceInfo) {
                @Suppress("DEPRECATION")
                nsd.resolveService(info, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {}
                    override fun onServiceResolved(resolved: NsdServiceInfo) {
                        val addr = resolved.host?.hostAddress ?: return
                        found += "$addr:${resolved.port}"
                        discovered = found.toList()
                    }
                })
            }
        }
        try {
            nsd.discoverServices("_adb-tls-connect._tcp", NsdManager.PROTOCOL_DNS_SD, listener)
            runCatching { nsd.discoverServices("_adb-tls-pairing._tcp",
                NsdManager.PROTOCOL_DNS_SD, pairListener) }
        } catch (e: Exception) {
            discovering = false
            deps.showMessage("Search failed: ${e.message}")
        }
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            try { nsd.stopServiceDiscovery(listener) } catch (e: Exception) { /* ignore */ }
            try { nsd.stopServiceDiscovery(pairListener) } catch (e: Exception) { /* ignore */ }
            discovering = false
        }, 8000)
    }

    fun panelAction(id: String) {
        try {
            when (id) {
                "screen" -> showScreen = !showScreen
                "files" -> onOpenTab(1)
                "logs" -> onOpenTool("logcat")
                "console" -> onOpenTab(4)
                "push" -> pickerFor = "push"
                "install" -> pickerFor = "install"
                "pull" -> showPull = true
                "screenshot" -> deps.jobs.run("Take screenshot") { ctx ->
                    val file = deps.engine.targetScreenshot(ctx)
                    "Screenshot saved in Download/SuperFlasher/screenshots " +
                        "(${file.name}) on this phone."
                }
                "reboot" -> confirmReboot = true
            }
        } catch (e: Throwable) {
            deps.showMessage("Could not open: ${e.message}")
        }
    }

    FastScrollColumn(Modifier.fillMaxSize(), state = wirelessScroll) { Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 130.dp)) {
        ScreenHeader("Connect phone on Wi-Fi", onBack)
        Text(
            "Use the other phone without a cable. Both phones must be on " +
                "the same Wi-Fi. Installing a ROM still needs a USB cable.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(12.dp))
        Card(
            Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.large,
            colors = CardDefaults.cardColors(
                containerColor = if (connected) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainerLow
                },
            ),
        
            elevation = CardDefaults.cardElevation(defaultElevation = appCardElevation()),
            border = appCardBorder(),
        ) {
            Column(Modifier.padding(16.dp)) {
                Text(
                    if (connected) connectedLabel else "No phone connected on Wi-Fi yet.",
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    if (connected) {
                        "Use the options below to control the phone."
                    } else {
                        "Pair once below. After that, just tap Connect."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (connected) {
                    Spacer(Modifier.height(10.dp))
                    OutlinedButton(
                        onClick = {
                            deps.showMessage(deps.engine.wirelessDisconnect())
                            showScreen = false
                            showPairing = true
                            refreshConnected()
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Disconnect this phone") }
                }
            }
        }

        // ---- Control panel: clean arrow sections, one open ----
        if (connected) {
            Spacer(Modifier.height(20.dp))
            Text("What do you want to do?",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold)
            Text("Tap an option. Only that one opens.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(10.dp))
            val actions = listOf(
                PanelAction("See phone screen", "Watch, tap, swipe and press-and-hold",
                    R.drawable.ic_phone, "screen"),
                PanelAction("Buttons on the other phone", "Volume, power, back, home",
                    R.drawable.ic_phone, "keys"),
                PanelAction("Files on phone", "Open, copy and delete files",
                    R.drawable.ic_folder, "files"),
                PanelAction("Send file to phone", "Copy a file from here to there",
                    R.drawable.ic_storage, "push"),
                PanelAction("Take file from phone", "Copy a file from there to here",
                    R.drawable.ic_storage, "pull"),
                PanelAction("Install app", "APK file, or apps installed on this tablet",
                    R.drawable.ic_apk, "install"),
                PanelAction("Take screenshot", "Save a picture of its screen",
                    R.drawable.ic_image, "screenshot"),
                PanelAction("See phone logs", "Live messages from the phone",
                    R.drawable.ic_text, "logs"),
                PanelAction("Type commands", "Advanced: adb commands",
                    R.drawable.ic_terminal, "console"),
                PanelAction("Restart phone", "Turn it off and on again",
                    R.drawable.ic_usb, "reboot"),
            )
            actions.forEach { action ->
                ArrowSection(action.title, action.subtitle,
                    expanded = panelSection == action.id, iconRes = action.iconRes,
                    onToggle = { togglePanel(action.id) }) {
                    when (action.id) {
                        "screen" -> {
                            if (!showScreen) {
                                Button(onClick = { showScreen = true },
                                    modifier = Modifier.fillMaxWidth().height(52.dp)) {
                                    Text("Start screen view")
                                }
                                Text("Tap, swipe and press-and-hold on the picture control the phone.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            } else {
                                WirelessScreenView(deps) { showScreen = false }
                            }
                        }
                        "keys" -> WirelessKeyRow(deps)
                        "install" -> {
                            Button(onClick = { pickerFor = "install" },
                                modifier = Modifier.fillMaxWidth().height(52.dp)) {
                                Text("Install APK file")
                            }
                            Spacer(Modifier.height(8.dp))
                            OutlinedButton(onClick = { pickerFor = "installed" },
                                modifier = Modifier.fillMaxWidth().height(52.dp)) {
                                Text("From apps installed on this tablet")
                            }
                        }
                        else -> Button(onClick = { panelAction(action.id) },
                            modifier = Modifier.fillMaxWidth().height(52.dp)) {
                            Text("Open: " + action.title)
                        }
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            OutlinedButton(
                onClick = { showPairing = !showPairing },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (showPairing) "Hide pairing options"
                     else "Pair a different phone")
            }
        }

        if (!connected || showPairing) {
            Spacer(Modifier.height(20.dp))
            Text("Connect without QR scan",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold)
            Text("Search is easiest. QR scan is optional, at the end.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(10.dp))

            // 1) Search for phones FIRST (user order, proven route)
            ArrowSection("1. Search for phones (easiest)",
                "Find the phone on this Wi-Fi and tap it",
                expanded = openSection == "search",
                onToggle = { toggleSection("search") }) {
                Text(
                    "Steps:\n" +
                    "1. Other phone: Developer options > Wireless debugging ON.\n" +
                    "2. Both phones on the same Wi-Fi.\n" +
                    "3. Tap Search below.\n" +
                    "4. Tap your phone in the list. It connects by itself.\n" +
                    "First time only: if it asks, type the 6-digit code " +
                    "shown on the other phone. No QR scan needed. " +
                    "After pairing once, it connects by itself.",
                    style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(10.dp))
                Button(onClick = { discover() }, enabled = !discovering,
                    modifier = Modifier.fillMaxWidth().height(52.dp)) {
                    Text(if (discovering) "Searching…" else "Search for phones")
                }
                if (connecting) {
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                        Text(connectStatus ?: "Connecting…")
                    }
                } else connectStatus?.let {
                    Spacer(Modifier.height(8.dp)); Text(it)
                }
                discovered.forEach { endpoint ->
                    ListItem(
                        headlineContent = { Text(endpoint, fontFamily = FontFamily.Monospace) },
                        supportingContent = { Text("Tap to connect to this phone") },
                        modifier = Modifier.appClickable {
                            startConnectTo(
                                endpoint.substringBeforeLast(':'),
                                endpoint.substringAfterLast(':').toIntOrNull() ?: 0)
                        },
                    )
                }
                if (searchPairHost != null && !connected) {
                    Spacer(Modifier.height(12.dp))
                    Text("Pair this phone (first time only)",
                        fontWeight = FontWeight.SemiBold)
                    Text(
                        if (pairPort.isNotBlank())
                            "Type only the 6-digit code shown on the other phone."
                        else if (searchPairWaiting)
                            "Waiting… open Pair device with pairing code " +
                                "on the other phone. I will find it by myself."
                        else "Open Pair device with pairing code on the " +
                            "other phone, then tap the phone above again.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        pairCode, { pairCode = it.filter { c -> c.isDigit() }.take(6) },
                        label = { Text("6-digit code") },
                        placeholder = { Text("Example: 123456") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    codeStatus?.let {
                        Spacer(Modifier.height(6.dp)); Text(it)
                    }
                    Spacer(Modifier.height(8.dp))
                    Button(
                        enabled = !codeWaiting && pairPort.isNotBlank() &&
                            pairCode.length == 6,
                        onClick = { startCodePairing() },
                        modifier = Modifier.fillMaxWidth().height(52.dp),
                    ) { Text(if (codeWaiting) "Pairing…" else "Pair and connect") }
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = {
                            WirelessPairNotification.show(context, searchPairHost)
                            connectStatus = "Notification sent. Now on the " +
                                "other phone open Pair device with pairing " +
                                "code, pull down the notification and enter " +
                                "the 6-digit code there."
                        },
                        modifier = Modifier.fillMaxWidth().height(52.dp),
                    ) { Text("Pair with notification (like Shizuku)") }
                }
                if (!discovering && discovered.isEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    Text("No phone found yet. Check Wireless debugging is ON " +
                        "on the other phone and both are on the same Wi-Fi.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            ArrowSection("2. Pair with 6-digit code (no QR needed)",
                "Type the code shown on the other phone",
                expanded = openSection == "code",
                onToggle = { toggleSection("code") }) {
            Text(
                "Easy way (like Shizuku):\n" +
                    "1. Tap \"Pair with notification\" below.\n" +
                    "2. Other phone: Wireless debugging > Pair device " +
                    "with pairing code.\n" +
                    "3. Pull down the notification and enter the " +
                    "6-digit code there.\n" +
                    "Pairing + connect happens by itself. No QR scan. " +
                    "After once, no code again.\n\n" +
                    "Or type IP, pairing port and code here:",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                pairHost, { pairHost = it.trim() },
                label = { Text("IP address of the other phone") },
                placeholder = { Text("Example: 192.168.1.10") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    pairPort, { pairPort = it.filter { c -> c.isDigit() } },
                    label = { Text("Pairing port") },
                    placeholder = { Text("Example: 40349") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                OutlinedTextField(
                    pairCode, { pairCode = it.filter { c -> c.isDigit() }.take(6) },
                    label = { Text("6-digit code") },
                    placeholder = { Text("Example: 123456") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
            }
            codeStatus?.let {
                Spacer(Modifier.height(8.dp))
                Text(it, style = MaterialTheme.typography.bodyMedium)
            }
            Spacer(Modifier.height(12.dp))
            OutlinedButton(
                onClick = {
                    WirelessPairNotification.show(context,
                        pairHost.ifBlank { host.ifBlank { null } })
                    codeStatus = "Notification sent. Open Pair device " +
                        "with pairing code on the other phone, then " +
                        "enter the 6-digit code in the notification."
                },
                modifier = Modifier.fillMaxWidth().height(52.dp),
            ) { Text("Pair with notification (like Shizuku)") }
            Spacer(Modifier.height(8.dp))
            if (codeWaiting) {
                Button(
                    onClick = {
                        codeCancel.set(true)
                        codeJob?.cancel()
                        codeWaiting = false
                        codeStatus = "Cancelled. You can try again."
                    },
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                ) { Text("Cancel") }
            } else {
                Button(
                    enabled = pairHost.isNotBlank() && pairPort.isNotBlank() &&
                        pairCode.length == 6,
                    onClick = { startCodePairing() },
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                ) { Text("Pair") }
            }

            }

            ArrowSection("3. Connect by typing IP and port",
                "After pairing once, just connect",
                expanded = openSection == "manual",
                onToggle = { toggleSection("manual") }) {
            Text(
                "After pairing once, just connect. Type the IP address and " +
                    "connect port shown on the other phone's Wireless " +
                    "debugging screen. The connect port is different from " +
                    "the pairing port.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                host, { host = it.trim() },
                label = { Text("IP address of the other phone") },
                placeholder = { Text("Example: 192.168.1.10") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                port, { port = it.filter { c -> c.isDigit() } },
                label = { Text("Connect port") },
                placeholder = { Text("Port from Wireless debugging screen") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            connectStatus?.let {
                Spacer(Modifier.height(8.dp))
                Text(it, style = MaterialTheme.typography.bodyMedium)
            }
            Spacer(Modifier.height(12.dp))
            if (connecting) {
                Button(
                    onClick = {
                        connectCancel.set(true)
                        connectJob?.cancel()
                        connecting = false
                        connectStatus = "Cancelled. You can tap Connect again."
                    },
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                ) { Text("Cancel") }
            } else {
                Button(
                    enabled = host.isNotBlank() && port.isNotBlank(),
                    onClick = { startConnect() },
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                ) { Text(if (saved != null) "Connect (saved phone)" else "Connect") }
            }
            }
            ArrowSection("4. Pair with QR code (optional)",
                "Other phone scans the QR on this screen",
                expanded = openSection == "qr",
                onToggle = { toggleSection("qr") }) {
            Text(
                "On the other phone: Developer options > Wireless debugging ON > " +
                    "Pair device with QR code. Then scan the QR code below with " +
                    "that phone. Tap \"Start QR pairing\" first.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(10.dp))
            if (qrImage != null) {
                Card(
                    Modifier.align(Alignment.CenterHorizontally),
                    shape = MaterialTheme.shapes.large,
                    colors = CardDefaults.cardColors(
                        containerColor = androidx.compose.ui.graphics.Color.White),
                
                    elevation = CardDefaults.cardElevation(defaultElevation = appCardElevation()),
                    border = appCardBorder(),
                ) {
                    Image(
                        bitmap = qrImage.asImageBitmap(),
                        contentDescription = "QR code for pairing",
                        modifier = Modifier.size(240.dp).padding(12.dp),
                        contentScale = ContentScale.Fit,
                    )
                }
            }
            qrStatus?.let {
                Spacer(Modifier.height(8.dp))
                Text(it, style = MaterialTheme.typography.bodyMedium)
            }
            Spacer(Modifier.height(10.dp))
            if (qrWaiting) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                    Text(qrStatus ?: "Waiting…",
                        style = MaterialTheme.typography.bodyMedium)
                }
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = {
                        // Immediate feedback + real cancel of the wait.
                        qrCancel.set(true)
                        qrJob?.cancel()
                        qrWaiting = false
                        qrStatus = "Cancelled. Tap \"Start QR pairing\" to try again."
                        qrPairing = com.shivrajtode.superflasher.core.WirelessPairing
                            .newQrPairing()
                    },
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                ) { Text("Cancel") }
            } else {
                Button(
                    onClick = { startQrPairing() },
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                ) { Text("Start QR pairing") }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = {
                        qrPairing =
                            com.shivrajtode.superflasher.core.WirelessPairing.newQrPairing()
                        qrStatus = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("New QR code") }
            }

            }

            Spacer(Modifier.height(8.dp))
            Text(
                "Pairing is saved in this app, so next time only Search " +
                    "or Connect is needed. If the other phone forgets this " +
                    "app, pair again with QR or the 6-digit code.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    } }

    // Send file / install app pickers (real jobs on the connected phone).
    if (pickerFor == "push") {
        InAppFilePicker("Pick a file to send", emptyList(),
            onDismiss = { pickerFor = null }) { file ->
            pickerFor = null
            deps.jobs.run("Send file to phone") { ctx ->
                deps.engine.targetPush(ctx, file, "/sdcard/Download") +
                    "\nThe file is now in the Download folder of the other phone."
            }
        }
    }
    if (pickerFor == "installed") {
        InstalledAppsPicker(
            onDismiss = { pickerFor = null },
            onInstall = { apps ->
                pickerFor = null
                deps.jobs.run(
                    if (apps.size == 1) "Install ${apps[0].name}"
                    else "Install ${apps.size} apps") { ctx ->
                    val done = mutableListOf<String>()
                    val failed = mutableListOf<Pair<String, String>>()
                    apps.forEach { app ->
                        ctx.checkCancelled()
                        try {
                            val files = com.shivrajtode.superflasher.core.InstalledApps
                                .extractToCache(context, app,
                                    progress = { d, t -> ctx.progress(d, t, "Extracting ${app.name}") },
                                    cancelled = { ctx.cancelled() })
                            deps.engine.installApks(ctx, files, "-r", app.name)
                            done += app.name
                        } catch (e: com.shivrajtode.superflasher.core.JobCancelledException) {
                            throw e
                        } catch (e: Exception) {
                            failed += app.name to (e.message ?: "failed")
                        }
                    }
                    val summary = com.shivrajtode.superflasher.core.MultiInstall
                        .summary(done, failed)
                    if (failed.isNotEmpty()) throw IllegalStateException(summary)
                    summary
                }
            },
        )
    }
    if (pickerFor == "install") {
        InAppFilePicker("Pick an APK file to install", listOf(".apk"),
            onDismiss = { pickerFor = null }) { file ->
            pickerFor = null
            deps.jobs.run("Install app on phone") { ctx ->
                deps.engine.installApk(ctx, file)
            }
        }
    }
    if (showPull) {
        AlertDialog(
            onDismissRequest = { showPull = false },
            title = { Text("Take a file from the phone") },
            text = {
                Column {
                    Text(
                        "Type the file's place on the other phone. " +
                            "Example: /sdcard/Download/photo.jpg\n" +
                            "Tip: \"Files on phone\" is easier — open the " +
                            "folder and copy from there.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        pullPath, { pullPath = it },
                        label = { Text("File place on the other phone") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = pullPath.trim().length > 1 && !pullPath.trim().endsWith("/"),
                    onClick = {
                        val remote = pullPath.trim()
                        showPull = false
                        deps.jobs.run("Take file from phone") { ctx ->
                            val name = remote.substringAfterLast('/')
                            val dest = java.io.File(
                                android.os.Environment.getExternalStorageDirectory(),
                                "Download/SuperFlasher/$name",
                            )
                            deps.engine.targetPull(ctx, remote, dest) +
                                "\nSaved in Download/SuperFlasher on this phone."
                        }
                    },
                ) { Text("Copy here") }
            },
            dismissButton = {
                TextButton(onClick = { showPull = false }) { Text("Cancel") }
            },
        )
    }
    if (confirmReboot) {
        AlertDialog(
            onDismissRequest = { confirmReboot = false },
            title = { Text("Restart the other phone?") },
            text = {
                Text("The other phone will turn off and on again. " +
                    "Wi-Fi connection will stop; connect again after it starts.")
            },
            confirmButton = {
                Button(onClick = {
                    confirmReboot = false
                    deps.jobs.run("Restart phone") { ctx ->
                        deps.engine.rebootTarget(ctx, "system")
                    }
                }) { Text("Restart") }
            },
            dismissButton = {
                TextButton(onClick = { confirmReboot = false }) { Text("Cancel") }
            },
        )
    }
}

/** Volume / power / back / home / recent-apps buttons for the other phone. */
@Composable
fun WirelessKeyRow(deps: AppDeps) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    fun press(name: String, label: String) {
        if (busy) return
        busy = true
        scope.launch(Dispatchers.IO) {
            val error = try {
                deps.engine.wirelessKey(name)
                null
            } catch (e: Throwable) {
                e.message ?: "Button did not work"
            }
            withContext(Dispatchers.Main) {
                busy = false
                if (error != null) deps.showMessage(error)
                else deps.showMessage("$label pressed on the other phone")
            }
        }
    }
    val keys = listOf(
        "volume_down" to "Volume −",
        "volume_up" to "Volume +",
        "power" to "Power",
        "back" to "Back",
        "home" to "Home",
        "recents" to "Recent apps",
    )
    keys.chunked(2).forEach { rowKeys ->
        Row(
            Modifier.fillMaxWidth().padding(bottom = 8.dp),
            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
        ) {
            rowKeys.forEach { (name, label) ->
                OutlinedButton(
                    onClick = { press(name, label) },
                    enabled = !busy,
                    modifier = Modifier.weight(1f).height(48.dp),
                ) { Text(label, maxLines = 1, softWrap = false,
                        style = MaterialTheme.typography.labelLarge) }
            }
        }
    }
}

/** Live screen (vc45 H.264 stream + full screen + fixed gestures). */
@Composable
private fun WirelessScreenView(deps: AppDeps, onClose: () -> Unit) =
    WirelessLiveScreen(deps, onClose)

// ---------- Target App Manager / Debloat ----------

@Composable
fun AppManagerScreen(deps: AppDeps, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var apps by remember { mutableStateOf<List<FlashEngine.TargetApp>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("User") }
    var selected by remember { mutableStateOf<FlashEngine.TargetApp?>(null) }
    var confirmUninstall by remember { mutableStateOf<FlashEngine.TargetApp?>(null) }
    var noDevice by remember { mutableStateOf(false) }

    fun load() {
        error = null
        scope.launch(Dispatchers.IO) {
            // vc34: detector first — no spinner and no listing attempt
            // (which waits ~30s) when no usable device is connected.
            val detected = withTimeoutOrNull(TargetScreenGate.DETECT_TIMEOUT_MS) {
                runCatching { deps.engine.detectNow() }.getOrNull()
            }
            if (!TargetScreenGate.canListApps(detected?.state?.name, deps.engine.wirelessConnected)) {
                withContext(Dispatchers.Main) { noDevice = true; loading = false; apps = null }
                return@launch
            }
            withContext(Dispatchers.Main) { noDevice = false; loading = true }
            try {
                val list = withTimeoutOrNull(TargetScreenGate.LOAD_TIMEOUT_MS) {
                    deps.engine.listTargetApps(JobContext(deps.jobs))
                } ?: throw IllegalStateException(
                    "Timed out listing target packages. Check the cable, then Refresh.")
                withContext(Dispatchers.Main) { apps = list; loading = false }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { error = e.message; loading = false }
            }
        }
    }
    LaunchedEffect(Unit) { load() }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp).padding(bottom = 130.dp)) {
        ScreenHeader("Apps on the other phone", onBack)
        Text(
            "Disable bloat, uninstall, clear data, or extract APKs from the target. System apps: disable is safer than uninstall.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            query, { query = it },
            label = { Text("Search packages") },
            leadingIcon = { Icon(Icons.Filled.Search, null) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
            listOf("User", "System", "All", "Disabled").forEach { f ->
                FilterChip(selected = filter == f, onClick = { filter = f }, label = { Text(f) })
            }
            TextButton(onClick = { load() }) {
                Icon(Icons.Filled.Refresh, null)
                Text(" Refresh")
            }
        }
        when {
            noDevice -> Column(Modifier.padding(top = 16.dp)) {
                Text("No device connected", fontWeight = FontWeight.SemiBold)
                Text(
                    "Connect the target phone with an OTG cable and turn on USB debugging " +
                        "(or connect Wireless ADB), then tap Refresh. Its apps will appear here.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            loading -> Row(Modifier.padding(top = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(24.dp))
                Spacer(Modifier.width(10.dp))
                Text("Listing target packages…")
            }
            error != null -> Column(Modifier.padding(top = 16.dp)) {
                Text("Could not list apps: $error", color = MaterialTheme.colorScheme.error)
                Text(
                    "Connect target by USB ADB or Wireless ADB, allow USB debugging, then Refresh.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            apps != null -> {
                val shown = apps!!.filter { app ->
                    val byFilter = when (filter) {
                        "User" -> !app.system
                        "System" -> app.system
                        "Disabled" -> !app.enabled
                        else -> true
                    }
                    byFilter && (query.isBlank() || app.packageName.contains(query.trim(), true))
                }
                Text("${shown.size} packages", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                FastScrollLazy(Modifier.weight(1f), resetKey = query + "|" + filter) { fsState -> LazyColumn(state = fsState, modifier = Modifier.fillMaxSize()) {
                    items(shown, key = { it.packageName }) { app ->
                        ListItem(
                            leadingContent = {
                                Icon(
                                    painterResource(R.drawable.ic_apk), contentDescription = null,
                                    tint = if (app.system) MaterialTheme.colorScheme.tertiary
                                    else MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(28.dp),
                                )
                            },
                            headlineContent = { Text(app.packageName, maxLines = 1) },
                            supportingContent = {
                                Text(
                                    (if (app.system) "System" else "User") +
                                        if (app.enabled) "" else " · Disabled",
                                )
                            },
                            modifier = Modifier.appClickable { selected = app },
                        )
                    }
                } }
            }
        }
    }

    selected?.let { app ->
        AlertDialog(
            onDismissRequest = { selected = null },
            title = { Text(app.packageName, style = MaterialTheme.typography.titleSmall) },
            text = {
                Column {
                    if (app.system) {
                        Text(
                            "System app. Disabling is reversible; uninstalling for user 0 can break features until factory reset / reinstall.",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Spacer(Modifier.height(8.dp))
                    }
                    if (app.enabled) {
                        TextButton(onClick = {
                            selected = null
                            deps.jobs.run("Disable ${app.packageName}") { ctx ->
                                val r = deps.engine.targetAppAction(ctx, "disable", app.packageName)
                                load()
                                r
                            }
                        }) { Text("Disable") }
                    } else {
                        TextButton(onClick = {
                            selected = null
                            deps.jobs.run("Enable ${app.packageName}") { ctx ->
                                val r = deps.engine.targetAppAction(ctx, "enable", app.packageName)
                                load()
                                r
                            }
                        }) { Text("Enable") }
                    }
                    TextButton(onClick = {
                        selected = null
                        deps.jobs.run("Clear data ${app.packageName}") { ctx ->
                            deps.engine.targetAppAction(ctx, "clear", app.packageName)
                        }
                    }) { Text("Clear data") }
                    TextButton(onClick = {
                        selected = null
                        deps.jobs.run("Clear cache ${app.packageName}") { ctx ->
                            deps.engine.targetAppAction(ctx, "clearcache", app.packageName)
                        }
                    }) { Text("Clear cache") }
                    TextButton(onClick = {
                        selected = null
                        deps.jobs.run("Extract APK ${app.packageName}") { ctx ->
                            deps.engine.extractTargetApk(ctx, app.packageName)
                        }
                    }) { Text("Extract APK to Download/SuperFlasher/apks") }
                    TextButton(onClick = { confirmUninstall = app; selected = null }) {
                        Icon(Icons.Filled.Delete, null, tint = MaterialTheme.colorScheme.error)
                        Text(" Uninstall (user 0)", color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { selected = null }) { Text("Close") } },
        )
    }

    confirmUninstall?.let { app ->
        AlertDialog(
            onDismissRequest = { confirmUninstall = null },
            title = { Text("Uninstall ${app.packageName}?") },
            text = {
                Text(
                    if (app.system) {
                        "This is a SYSTEM app. Uninstalling for user 0 removes it for this user and can break other features. Disable is safer. Continue?"
                    } else {
                        "The app and its data will be removed from the target. Continue?"
                    },
                )
            },
            confirmButton = {
                Button(onClick = {
                    confirmUninstall = null
                    deps.jobs.run("Uninstall ${app.packageName}") { ctx ->
                        val r = deps.engine.targetAppAction(ctx, "uninstall", app.packageName)
                        load()
                        r
                    }
                }) { Text("Uninstall") }
            },
            dismissButton = { TextButton(onClick = { confirmUninstall = null }) { Text("Cancel") } },
        )
    }
}

// ---------- Live Logcat + Screenshot ----------

@Composable
fun LogcatScreen(deps: AppDeps, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    var lines by remember { mutableStateOf<List<String>>(emptyList()) }
    var filter by remember { mutableStateOf("") }
    var paused by remember { mutableStateOf(false) }
    var running by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }
    var shot by remember { mutableStateOf<File?>(null) }

    fun stop() {
        job?.cancel()
        job = null
        running = false
    }
    DisposableEffect(Unit) { onDispose { stop() } }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp).padding(bottom = 130.dp)) {
        ScreenHeader("Phone logs + screenshot", onBack)
        Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
            Button(
                enabled = !running,
                onClick = {
                    running = true
                    job = scope.launch(Dispatchers.IO) {
                        try {
                            deps.engine.streamLogcat(JobContext(deps.jobs)) { line ->
                                if (!paused) {
                                    scope.launch(Dispatchers.Main) {
                                        // Amortized trim, not O(800) copy per line.
                                        val grown = lines + line
                                        lines = if (grown.size > 1000) grown.takeLast(800) else grown
                                    }
                                }
                            }
                        } catch (e: Exception) {
                            scope.launch(Dispatchers.Main) {
                                lines = lines + "Logcat stopped: ${e.message}"
                            }
                        } finally {
                            scope.launch(Dispatchers.Main) { running = false }
                        }
                    }
                },
            ) { Text("Start logcat") }
            OutlinedButton(enabled = running, onClick = { paused = !paused }) {
                Text(if (paused) "Resume" else "Pause")
            }
            OutlinedButton(enabled = running, onClick = { stop() }) { Text("Stop") }
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { lines = emptyList() }) { Text("Clear") }
            OutlinedButton(onClick = {
                val text = lines.joinToString("\n")
                clipboard.setText(AnnotatedString(text))
                deps.showMessage("Log copied")
            }) { Text("Copy") }
            OutlinedButton(onClick = {
                scope.launch(Dispatchers.IO) {
                    val dir = File(
                        Environment.getExternalStorageDirectory(),
                        "Download/SuperFlasher/logs",
                    ).apply { mkdirs() }
                    val f = File(dir, "logcat-${System.currentTimeMillis() / 1000}.txt")
                    val msg = try {
                        f.writeText(lines.joinToString("\n"))
                        "Saved ${f.absolutePath}"
                    } catch (e: Throwable) {
                        "Could not save log: ${e.message}"
                    }
                    withContext(Dispatchers.Main) { deps.showMessage(msg) }
                }
            }) { Text("Save") }
            Button(onClick = {
                deps.jobs.run("Target screenshot") { ctx ->
                    val f = deps.engine.targetScreenshot(ctx)
                    scope.launch(Dispatchers.Main) { shot = f }
                    "Screenshot saved to ${f.absolutePath}"
                }
            }) { Text("Screenshot") }
        }
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            filter, { filter = it },
            label = { Text("Filter text") },
            leadingIcon = { Icon(Icons.Filled.Search, null) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        shot?.let { file ->
            val bmp = remember(file) {
                try { android.graphics.BitmapFactory.decodeFile(file.absolutePath) } catch (e: Exception) { null }
            }
            Spacer(Modifier.height(10.dp))
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "Target screenshot",
                    modifier = Modifier.fillMaxWidth().height(260.dp),
                    contentScale = ContentScale.Fit,
                )
            }
            Row {
                Text(file.absolutePath, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                TextButton(onClick = {
                    try {
                        val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
                        val intent = Intent(Intent.ACTION_SEND).apply {
                            type = "image/png"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(Intent.createChooser(intent, "Share screenshot"))
                    } catch (e: Exception) {
                        deps.showMessage("Share failed: ${e.message}")
                    }
                }) {
                    Icon(Icons.Filled.Share, null)
                    Text(" Share")
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        val shown = if (filter.isBlank()) lines else lines.filter { it.contains(filter, true) }
        Card(
            Modifier.fillMaxWidth().weight(1f),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        
            elevation = CardDefaults.cardElevation(defaultElevation = appCardElevation()),
            border = appCardBorder(),
        ) {
            val scroll = rememberTopScrollState()
            LaunchedEffect(shown.size) { scroll.animateScrollTo(scroll.maxValue) }
            Text(
                if (shown.isEmpty()) "No log lines yet. Connect target (USB or Wireless ADB) and Start logcat."
                else shown.joinToString("\n"),
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.verticalScroll(scroll).padding(10.dp),
            )
        }
    }
}

// ---------- Partition Viewer ----------

@Composable
fun PartitionsScreen(deps: AppDeps, onBack: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    var report by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun load() {
        scope.launch(Dispatchers.IO) {
            // vc34: detector first — no spinner / no read attempt
            // when no usable device is connected.
            val detected = withTimeoutOrNull(TargetScreenGate.DETECT_TIMEOUT_MS) {
                runCatching { deps.engine.detectNow() }.getOrNull()
            }
            if (!TargetScreenGate.canReadPartitions(
                    detected?.state?.name, deps.engine.wirelessConnected)) {
                withContext(Dispatchers.Main) {
                    report = if (TargetScreenGate.isNoDevice(
                            detected?.state?.name, deps.engine.wirelessConnected))
                        "No device connected.\nConnect the target phone with an OTG cable " +
                            "(booted with USB debugging, in recovery, or in fastboot), " +
                            "then tap Refresh."
                    else
                        "Target is in ${detected?.headline ?: "an unsupported"} mode. " +
                            "Partitions read over ADB or fastboot — reboot the target " +
                            "normally, into recovery, or into fastboot, then tap Refresh."
                    loading = false
                }
                return@launch
            }
            withContext(Dispatchers.Main) { loading = true }
            val text = try {
                withTimeoutOrNull(TargetScreenGate.LOAD_TIMEOUT_MS) {
                    deps.engine.partitionReport(JobContext(deps.jobs))
                } ?: "Timed out reading partitions. Check the cable, then Refresh."
            } catch (e: Exception) {
                "Could not read partitions: ${e.message}\nConnect target in ADB or fastboot mode."
            }
            withContext(Dispatchers.Main) { report = text; loading = false }
        }
    }
    LaunchedEffect(Unit) { load() }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp).padding(bottom = 130.dp)) {
        ScreenHeader("Phone parts (partitions)", onBack)
        Text(
            "Sizes/slot from fastboot getvar when in fastboot; by-name and /proc/partitions over ADB when booted. Sources that are unavailable are said plainly.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
            Button(onClick = { load() }) {
                Icon(Icons.Filled.Refresh, null)
                Spacer(Modifier.width(6.dp))
                Text("Refresh")
            }
            OutlinedButton(
                enabled = report != null,
                onClick = {
                    clipboard.setText(AnnotatedString(report ?: ""))
                    deps.showMessage("Copied")
                },
            ) { Text("Copy report") }
        }
        Spacer(Modifier.height(10.dp))
        if (loading) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(24.dp))
                Spacer(Modifier.width(10.dp))
                Text("Reading partitions…")
            }
        } else {
            Card(
                Modifier.fillMaxWidth().weight(1f),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            
                elevation = CardDefaults.cardElevation(defaultElevation = appCardElevation()),
                border = appCardBorder(),
            ) {
                Text(
                    report ?: "No data yet.",
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.verticalScroll(rememberTopScrollState()).padding(12.dp),
                )
            }
        }
    }
}

// ---------- Backups / Restore ----------

@Composable
fun BackupsScreen(deps: AppDeps, onBack: () -> Unit) {
    var refreshTick by remember { mutableStateOf(0) }
    var confirmRestore by remember { mutableStateOf<File?>(null) }
    val backups = remember(refreshTick) {
        val dir = deps.engine.backupDir()
        dir.walkTopDown().filter { it.isFile && it.name.endsWith(".img") }
            .sortedByDescending { it.lastModified() }.toList()
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp).padding(bottom = 130.dp)) {
        ScreenHeader("Backups", onBack)
        Text(
            "Auto-backups of boot/dtbo/vbmeta live in Download/SuperFlasher/backups. Restore flashes the image back in fastboot mode.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                deps.jobs.run("Backup boot/dtbo/vbmeta") { ctx ->
                    val r = deps.engine.autoBackup(ctx)
                    refreshTick++
                    r
                }
            }) { Text("Backup now") }
            OutlinedButton(onClick = { refreshTick++ }) { Text("Refresh") }
        }
        Spacer(Modifier.height(10.dp))
        if (backups.isEmpty()) {
            Text(
                "No backups yet. Backup works when fastboot fetch is supported, or over ADB with root on the target.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            FastScrollLazy(Modifier.weight(1f), resetKey = refreshTick) { fsState -> LazyColumn(state = fsState, modifier = Modifier.fillMaxSize()) {
                items(backups, key = { it.absolutePath }) { file ->
                    ListItem(
                        leadingContent = {
                            Icon(
                                painterResource(R.drawable.ic_storage), contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(28.dp),
                            )
                        },
                        headlineContent = { Text(file.name, fontWeight = FontWeight.SemiBold) },
                        supportingContent = {
                            Text("${fmtSize(file.length())} · ${file.parentFile?.name} · ${fmtDate(file.lastModified())}")
                        },
                        trailingContent = {
                            TextButton(onClick = { confirmRestore = file }) { Text("Restore") }
                        },
                    )
                }
            } }
        }
    }
    confirmRestore?.let { file ->
        val partition = file.nameWithoutExtension
        AlertDialog(
            onDismissRequest = { confirmRestore = null },
            title = { Text("Restore $partition?") },
            text = {
                Text("Flash ${file.name} (${fmtSize(file.length())}) back to partition '$partition'. Target must be in fastboot mode. Do not unplug.")
            },
            confirmButton = {
                Button(onClick = {
                    confirmRestore = null
                    deps.jobs.run("Restore $partition") { ctx ->
                        deps.engine.restoreBackup(ctx, file, partition)
                    }
                }) { Text("Restore") }
            },
            dismissButton = { TextButton(onClick = { confirmRestore = null }) { Text("Cancel") } },
        )
    }
}
