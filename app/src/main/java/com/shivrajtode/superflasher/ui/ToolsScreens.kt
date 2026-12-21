package com.shivrajtode.superflasher.ui

import android.content.Intent
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Environment
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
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
            Column(Modifier.verticalScroll(rememberScrollState())) {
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
                FastScrollLazy(Modifier.weight(1f)) { fsState -> LazyColumn(state = fsState, modifier = Modifier.fillMaxSize()) {
                    items(m.partitions) { part ->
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
                            modifier = Modifier.clickable(enabled = part.supported) {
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

// ---------- Wireless ADB ----------

@Composable
fun WirelessScreen(deps: AppDeps, onBack: () -> Unit) {
    val context = LocalContext.current
    var host by remember { mutableStateOf("") }
    var port by remember { mutableStateOf("5555") }
    var discovered by remember { mutableStateOf<List<String>>(emptyList()) }
    var discovering by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose { }
    }

    fun discover() {
        discovering = true
        discovered = emptyList()
        val nsd = context.getSystemService(android.content.Context.NSD_SERVICE) as? NsdManager
        if (nsd == null) {
            discovering = false
            deps.showMessage("mDNS not available on this phone")
            return
        }
        val found = mutableSetOf<String>()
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
            nsd.discoverServices("_adb._tcp", NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (e: Exception) {
            discovering = false
            deps.showMessage("Discovery failed: ${e.message}")
        }
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            try { nsd.stopServiceDiscovery(listener) } catch (e: Exception) { /* ignore */ }
            discovering = false
        }, 8000)
    }

    FastScrollColumn(Modifier.fillMaxSize()) { Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 130.dp)) {
        ScreenHeader("Wireless ADB", onBack)
        Text(
            "Connect over Wi-Fi for Files, Install, Console, App Manager and Logcat. " +
                "Sideload and flashing still need a USB cable.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(12.dp))
        Card(
            Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.large,
            colors = CardDefaults.cardColors(
                containerColor = if (deps.engine.wirelessConnected) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainerLow
                },
            ),
        ) {
            Text(
                if (deps.engine.wirelessConnected) "Wireless ADB is connected."
                else "Not connected over Wi-Fi.",
                Modifier.padding(16.dp),
                fontWeight = FontWeight.SemiBold,
            )
        }
        Spacer(Modifier.height(14.dp))
        OutlinedTextField(
            host, { host = it.trim() },
            label = { Text("Target IP address") },
            placeholder = { Text("192.168.1.10") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            port, { port = it.filter { c -> c.isDigit() } },
            label = { Text("Connect port") },
            placeholder = { Text("5555 or port from Wireless debugging screen") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(12.dp))
        Button(
            enabled = host.isNotBlank() && port.isNotBlank(),
            onClick = {
                val h = host
                val p = port.toIntOrNull() ?: 5555
                deps.jobs.run("Wireless ADB connect") { ctx -> deps.engine.wirelessConnect(ctx, h, p) }
            },
            modifier = Modifier.fillMaxWidth().height(52.dp),
        ) { Text("Connect") }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(
            onClick = { deps.showMessage(deps.engine.wirelessDisconnect()) },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Disconnect wireless") }
        Spacer(Modifier.height(16.dp))
        Text("Find on this Wi-Fi", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = { discover() }, modifier = Modifier.fillMaxWidth()) {
            Text(if (discovering) "Searching…" else "Search mDNS devices")
        }
        discovered.forEach { endpoint ->
            ListItem(
                headlineContent = { Text(endpoint, fontFamily = FontFamily.Monospace) },
                supportingContent = { Text("Tap to fill IP and port") },
                modifier = Modifier.clickable {
                    host = endpoint.substringBeforeLast(':')
                    port = endpoint.substringAfterLast(':')
                },
            )
        }
        Spacer(Modifier.height(16.dp))
        Text(
            "How: target Developer options > Wireless debugging ON, same Wi-Fi. " +
                "Enter the IP:port shown there. If this app's key is not trusted yet, " +
                "connect once by USB and tap Allow, or pair from a computer first — " +
                "pairing-code pairing inside the app is not supported yet.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    } }
}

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
        ScreenHeader("Target App Manager", onBack)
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
                FastScrollLazy(Modifier.weight(1f)) { fsState -> LazyColumn(state = fsState, modifier = Modifier.fillMaxSize()) {
                    items(shown) { app ->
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
                            modifier = Modifier.clickable { selected = app },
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
        ScreenHeader("Live Logcat + Screenshot", onBack)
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
                                        lines = (lines + line).takeLast(800)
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
                    f.writeText(lines.joinToString("\n"))
                    withContext(Dispatchers.Main) { deps.showMessage("Saved ${f.absolutePath}") }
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
        ) {
            val scroll = rememberScrollState()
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
        ScreenHeader("Partition Viewer", onBack)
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
            ) {
                Text(
                    report ?: "No data yet.",
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.verticalScroll(rememberScrollState()).padding(12.dp),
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
            FastScrollLazy(Modifier.weight(1f)) { fsState -> LazyColumn(state = fsState, modifier = Modifier.fillMaxSize()) {
                items(backups) { file ->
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
