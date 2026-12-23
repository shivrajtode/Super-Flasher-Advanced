package com.shivrajtode.superflasher.ui

import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.shivrajtode.superflasher.R
import com.shivrajtode.superflasher.core.ActionGate
import com.shivrajtode.superflasher.core.AppSettings
import com.shivrajtode.superflasher.core.GateResult
import com.shivrajtode.superflasher.core.InstalledApps
import com.shivrajtode.superflasher.core.presenceOfDetected
import com.shivrajtode.superflasher.core.EraseGate
import com.shivrajtode.superflasher.core.JobManager
import com.shivrajtode.superflasher.core.Mode
import com.shivrajtode.superflasher.core.Partitions
import com.shivrajtode.superflasher.core.Privilege
import com.shivrajtode.superflasher.engine.DetectedDevice
import com.shivrajtode.superflasher.engine.DetectedState
import com.shivrajtode.superflasher.engine.FlashEngine
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AppDeps(
    val engine: FlashEngine,
    val jobs: JobManager,
    val showMessage: (String) -> Unit,
)

suspend fun copyPickedToCache(context: android.content.Context, uri: Uri): File =
    withContext(Dispatchers.IO) {
        var name = "picked.bin"
        context.contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (c.moveToFirst() && idx >= 0) name = c.getString(idx) ?: name
        }
        val dir = File(context.cacheDir, "picked").apply { mkdirs() }
        val dest = File(dir, name.replace(Regex("[^A-Za-z0-9._-]"), "_"))
        context.contentResolver.openInputStream(uri)?.use { input ->
            dest.outputStream().use { out -> input.copyTo(out, 64 * 1024) }
        } ?: throw IllegalStateException("Could not open picked file")
        dest
    }

private data class HomeAction(val title: String, val subtitle: String, val iconRes: Int, val id: String, val section: String)

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    deps: AppDeps,
    settings: AppSettings,
    mode: Mode,
    onModeChange: (Mode) -> Unit,
    onOpenTool: (String) -> Unit = {},
    initialAction: String? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Start from the engine's cached last-good state: tab switches dispose
    // this screen, and starting at NONE flipped the card to "No device
    // detected" on return while the device was still connected.
    var device by remember { mutableStateOf(deps.engine.currentDetected()) }
    var modeBusy by remember { mutableStateOf(false) }
    LaunchedEffect(modeBusy) {
        if (modeBusy) { delay(95_000); modeBusy = false }
    }

    var pendingAction by remember { mutableStateOf<String?>(null) }

    var pullRefreshing by remember { mutableStateOf(false) }
    fun refresh(force: Boolean = false, showIndicator: Boolean = false) {
        if (showIndicator) pullRefreshing = true
        scope.launch(Dispatchers.IO) {
            val info = try {
                if (force) deps.engine.detectNow() else deps.engine.detectOnce()
            } catch (e: Throwable) { deps.engine.currentDetected() }
            withContext(Dispatchers.Main) {
                // detectNow debounces empty probes: no stale flip.
                if (info != device) device = info
                if (showIndicator) pullRefreshing = false
            }
        }
    }
    LaunchedEffect(initialAction) {
        if (initialAction != null) pendingAction = initialAction
    }
    var deviceMonitoringReady by remember { mutableStateOf(false) }
    // vc57: attach/detach receiver in EVERY mode (presence only, never
    // a permission ask). Detach = disconnected instantly (was: poll
    // 3s + debounce = card showed connected ~5s after unplug).
    // Keyed on mode so switching modes re-registers cleanly instead
    // of leaving a stale Non-root receiver alive in Root mode.
    LaunchedEffect(mode) {
        withFrameNanos { }
        delay(600)
        val receiver = deps.engine.usb.registerAttachDetachAction { action ->
            if (action == android.hardware.usb.UsbManager.ACTION_USB_DEVICE_DETACHED) {
                deps.engine.onUsbDetached()
                device = DetectedDevice.NONE
            } else {
                refresh(force = true)
            }
        }
        try {
            refresh(force = true)
            deviceMonitoringReady = true
            awaitCancellation()
        } finally {
            deps.engine.usb.unregister(receiver)
        }
    }
    // vc57: poll only while the app is actually on screen. Before,
    // the 3s binary-probe loop kept spawning adb/fastboot processes
    // even with the app backgrounded — battery + lag on return.
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(deviceMonitoringReady, settings.deviceAutoCheck, lifecycleOwner) {
        if (deviceMonitoringReady && settings.deviceAutoCheck) {
            lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) {
                    delay(3000)
                    refresh()
                }
            }
        }
    }

    var pickedFile by remember { mutableStateOf<File?>(null) }
    var vbmetaFile by remember { mutableStateOf<File?>(null) }
    var partition by remember { mutableStateOf("boot") }
    var partitionQuery by remember { mutableStateOf("") }
    var gsiMode by remember { mutableStateOf("clean") }
    var pickingVbmeta by remember { mutableStateOf(false) }
    var pickerFor by remember { mutableStateOf<String?>(null) } // sideload/flash/install/gsi/vbmeta
    var installReplace by remember { mutableStateOf(true) }
    var installDowngrade by remember { mutableStateOf(false) }
    var installGrantAll by remember { mutableStateOf(false) }
    var showInstalledPicker by remember { mutableStateOf(false) }
    var eraseGate by remember { mutableStateOf<EraseGate?>(null) }
    var flashConfirm by remember { mutableStateOf(false) }
    var gsiConfirm by remember { mutableStateOf(false) }
    var safetyRequest by remember {
        mutableStateOf<Triple<String, File?, String?>?>(null)
    }
    var safetyBody by remember {
        mutableStateOf<((com.shivrajtode.superflasher.core.JobContext) -> String)?>(null)
    }

    fun selectMode(newMode: Mode) {
        if (modeBusy) return
        // Tapping the already-selected privileged mode re-validates it
        // (vc23): if its permission was removed outside the app, this
        // re-requests it instead of doing nothing / staying stuck.
        if (newMode == mode && newMode == Mode.NON_ROOT) return
        when (newMode) {
            Mode.NON_ROOT -> {
                onModeChange(newMode)
                deps.showMessage("Non-root mode"); refresh(force = true)
            }
            Mode.ROOT -> {
                modeBusy = true
                scope.launch(Dispatchers.IO) {
                    val (ok, msg) = Privilege.requestRoot()
                    withContext(Dispatchers.Main) {
                        modeBusy = false
                        if (ok) { onModeChange(newMode); refresh(force = true) }
                        deps.showMessage(msg)
                    }
                }
            }
            Mode.SHIZUKU -> {
                modeBusy = true
                Privilege.requestShizuku { ok, msg ->
                    modeBusy = false
                    if (ok) { onModeChange(newMode); refresh(force = true) }
                    deps.showMessage(msg)
                }
            }
        }
    }

    val actions = listOf(
        HomeAction("Sideload ROM", "Install zip from recovery", R.drawable.ic_archive, "sideload", "Flash"),
        HomeAction("Flash image", "Write image to a partition", R.drawable.ic_storage, "flash", "Flash"),
        HomeAction("GSI flash", "Generic system image", R.drawable.ic_folder, "gsi", "Flash"),
        HomeAction("Erase partition", "Clear a partition", R.drawable.ic_terminal, "erase", "Flash"),
        HomeAction("Install APK", "Install app on target", R.drawable.ic_apk, "install", "Target phone"),
        HomeAction("Reboot target", "System, recovery, fastboot", R.drawable.ic_phone, "reboot", "Target phone"),
        HomeAction("Apps on phone", "Remove unwanted apps", R.drawable.ic_apk, "tool:apps", "Target phone"),
        HomeAction("Phone logs", "Live messages and screenshot", R.drawable.ic_text, "tool:logcat", "Target phone"),
        HomeAction("Phone parts", "Partition sizes and slot info", R.drawable.ic_storage, "tool:partitions", "Target phone"),
    )
    val presence = presenceOfDetected(device.state.name, deps.engine.wirelessConnected)
    var guidance by remember { mutableStateOf<GateResult.Blocked?>(null) }

    fun openAction(action: HomeAction) {
        try {
            when (val gate = ActionGate.check(action.id, presence)) {
                is GateResult.Blocked -> if (action.id == "install") {
                    // Host installed-apps list stays browsable without a
                    // target; the Install button itself stays gated.
                    pickedFile = null
                    pendingAction = action.id
                } else guidance = gate
                GateResult.Allowed -> {
                    if (action.id.startsWith("tool:")) {
                        onOpenTool(action.id.removePrefix("tool:"))
                    } else {
                        pickedFile = null
                            vbmetaFile = null
                        partitionQuery = ""
                        eraseGate = null
                        flashConfirm = false
                        pendingAction = action.id
                    }
                }
            }
        } catch (e: Throwable) {
            deps.showMessage("Could not open: ${e.message}")
        }
    }

    PullToRefreshBox(
        isRefreshing = pullRefreshing,
        onRefresh = { refresh(force = true, showIndicator = true) },
        modifier = Modifier.fillMaxSize(),
    ) {
    FastScrollColumn(Modifier.fillMaxSize()) { Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 16.dp, bottom = 130.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Super Flasher", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                Text("ADVANCED", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
        }
        Spacer(Modifier.height(16.dp))

        val info = device
        Card(
            Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.extraLarge,
            colors = CardDefaults.cardColors(
                containerColor = when {
                    deps.engine.wirelessConnected && info.state == DetectedState.NONE ->
                        MaterialTheme.colorScheme.primaryContainer
                    info.state == DetectedState.ADB_DEVICE ||
                        info.state == DetectedState.RECOVERY ||
                        info.state == DetectedState.FASTBOOT ||
                        info.state == DetectedState.FASTBOOTD ||
                        info.state == DetectedState.SIDELOAD ->
                        MaterialTheme.colorScheme.primaryContainer
                    info.state == DetectedState.BROM || info.state == DetectedState.EDL ->
                        MaterialTheme.colorScheme.errorContainer
                    info.state == DetectedState.NONE ->
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    else -> MaterialTheme.colorScheme.secondaryContainer
                },
            ),
        
            elevation = CardDefaults.cardElevation(defaultElevation = appCardElevation()),
            border = appCardBorder(),
        ) {
            Column(Modifier.padding(18.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        when (info.state) {
                            DetectedState.BROM, DetectedState.EDL,
                            DetectedState.OFFLINE, DetectedState.UNAUTHORIZED -> Icons.Filled.Warning
                            DetectedState.NONE -> Icons.Filled.Info
                            else -> Icons.Filled.Check
                        },
                        contentDescription = null,
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        if (deps.engine.wirelessConnected &&
                            info.state == DetectedState.NONE) {
                            deps.engine.wirelessLabel()
                        } else {
                            listOfNotNull(info.headline, info.model, info.serial)
                                .joinToString(" — ")
                        },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    when {
                        deps.engine.wirelessConnected &&
                            info.state == DetectedState.NONE ->
                            "Connected without a cable. Files, install, screen view " +
                                "and more work from Tools > Connect phone on Wi-Fi. " +
                                "Installing a ROM still needs a USB cable."
                        info.state == DetectedState.NONE ->
                            "Connect the other phone with an OTG cable, or connect " +
                                "it on Wi-Fi from Tools. For cable: turn on USB " +
                                "debugging, or open fastboot/recovery on that phone."
                        else -> info.hint
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    listOfNotNull(info.usbId?.let { "USB $it" }, "Mode: ${mode.label}")
                        .joinToString(" · "),
                    style = MaterialTheme.typography.labelMedium,
                )
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(onClick = { refresh(force = true) }) {
                        Icon(Icons.Filled.Refresh, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Refresh status")
                    }
                    Button(onClick = {
                        deps.jobs.run("Fix connection") { ctx ->
                            deps.engine.fixConnection(ctx).also { refresh(force = true) }
                        }
                    }) {
                        Icon(Icons.Filled.Build, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Fix connection")
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Mode", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            if (modeBusy) {
                Spacer(Modifier.width(10.dp))
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            }
        }
        Spacer(Modifier.height(8.dp))
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            Mode.entries.forEachIndexed { i, m ->
                SegmentedButton(
                    selected = mode == m,
                    onClick = { selectMode(m) },
                    shape = SegmentedButtonDefaults.itemShape(i, Mode.entries.size),
                ) { Text(m.label) }
            }
        }
        Spacer(Modifier.height(16.dp))

        listOf("Flash", "Target phone").forEach { section ->
            Text(
                section,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = 6.dp, bottom = 8.dp),
            )
            val sectionActions = actions.filter { it.section == section }
            // Two clean columns, fixed card height, no truncation.
            sectionActions.chunked(2).forEach { rowActions ->
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    rowActions.forEach { action ->
                        val blocked = ActionGate.check(action.id, presence) is GateResult.Blocked
                        Card(
                            Modifier.weight(1f).heightIn(min = 104.dp)
                                .alpha(if (blocked) 0.45f else 1f)
                                .appClickable { openAction(action) },
                            shape = MaterialTheme.shapes.large,
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                            ),
                        
                            elevation = CardDefaults.cardElevation(defaultElevation = appCardElevation()),
                            border = appCardBorder(),
                        ) {
                            Column(Modifier.padding(14.dp)) {
                                Icon(
                                    painterResource(action.iconRes), contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(26.dp),
                                )
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    action.title, fontWeight = FontWeight.SemiBold,
                                    style = MaterialTheme.typography.titleSmall, maxLines = 2,
                                )
                                Text(
                                    if (blocked) "Connect device first" else action.subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                )
                            }
                        }
                    }
                    if (rowActions.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    } }
    }

    guidance?.let { g ->
        AlertDialog(
            onDismissRequest = { guidance = null },
            title = { Text(g.title) },
            text = { Text(g.guidance) },
            confirmButton = {
                Button(onClick = { guidance = null; refresh(force = true) }) { Text("Refresh status") }
            },
            dismissButton = { TextButton(onClick = { guidance = null }) { Text("OK") } },
        )
    }

    // In-app picker (used by every file selection on Home)
    pickerFor?.let { kind ->
        val (title, exts) = when (kind) {
            "sideload" -> "Pick ROM zip" to listOf(".zip")
            "flash" -> "Pick image for $partition" to listOf(".img", ".bin", ".mbn", ".elf")
            "install" -> "Pick APK" to listOf(".apk")
            "gsi" -> "Pick GSI system/super image" to listOf(".img")
            "vbmeta" -> "Pick vbmeta image" to listOf(".img")
            else -> "Pick file" to emptyList()
        }
        InAppFilePicker(title, exts, onDismiss = { pickerFor = null }) { file ->
            pickerFor = null
            when (kind) {
                "vbmeta" -> vbmetaFile = file
                // Flash: partition + file chosen = flash directly.
                // No type-to-confirm popup, no safety-check dialog.
                "flash" -> {
                    val part = partition
                    pendingAction = null
                    deps.jobs.run("Flash $part") { ctx -> deps.engine.flashImage(ctx, part, file) }
                }
                else -> pickedFile = file
            }
        }
    }

    if (showInstalledPicker) {
        InstalledAppsPicker(
            onDismiss = { showInstalledPicker = false },
            onInstall = { apps ->
                // Bottom Install pill: install the ticked apps one by one
                // with the dialog's flags, continuing past failures.
                showInstalledPicker = false
                pendingAction = null
                pickedFile = null
                val flags = buildString {
                    if (installReplace) append("-r ")
                    if (installDowngrade) append("-d ")
                    if (installGrantAll) append("-g ")
                }.trim()
                val title = if (apps.size == 1) "Install ${apps[0].name}"
                    else "Install ${apps.size} apps"
                deps.jobs.run(title) { ctx ->
                    val totalBytes = com.shivrajtode.superflasher.core.MultiInstall.totalBytes(apps)
                        .coerceAtLeast(1)
                    var base = 0L
                    val installed = mutableListOf<String>()
                    val failed = mutableListOf<Pair<String, String>>()
                    apps.forEachIndexed { index, hostApp ->
                        ctx.checkCancelled()
                        val weight = hostApp.sizeBytes.coerceAtLeast(1)
                        val prefix = "App ${index + 1}/${apps.size} ${hostApp.name}"
                        ctx.log("== $prefix (${fmtSize(hostApp.sizeBytes)}) ==")
                        try {
                            ctx.log("Extracting ${hostApp.name} from this device…")
                            val extractCtx = ctx.subProgress(base, weight / 10, totalBytes, prefix)
                            val files = InstalledApps.extractToCache(
                                context, hostApp,
                                progress = { done, total ->
                                    extractCtx.progress(done, total, "Extracting APK")
                                },
                                cancelled = { ctx.cancelled() },
                            )
                            ctx.log(
                                if (files.size == 1) "Extracted 1 APK."
                                else "Extracted base + ${files.size - 1} split APK(s).",
                            )
                            val installCtx = ctx.subProgress(
                                base + weight / 10, weight - weight / 10, totalBytes, prefix)
                            deps.engine.installApks(installCtx, files, flags, hostApp.name)
                            installed += hostApp.name
                            ctx.log("Installed ${hostApp.name} (${installed.size}/${apps.size} done).")
                        } catch (e: com.shivrajtode.superflasher.core.JobCancelledException) {
                            throw e
                        } catch (e: Exception) {
                            if (ctx.cancelled()) throw e
                            val reason = e.message ?: e.javaClass.simpleName
                            failed += hostApp.name to reason
                            ctx.log("FAILED ${hostApp.name}: $reason — continuing with the rest.")
                        }
                        base += weight
                        ctx.progress(base, totalBytes, "$prefix done")
                    }
                    val summary = com.shivrajtode.superflasher.core.MultiInstall
                        .summary(installed, failed)
                    if (failed.isNotEmpty()) throw IllegalStateException(summary)
                    summary
                }
            },
        )
    }

    @Composable
    fun PartitionPicker() {
        OutlinedTextField(
            partitionQuery, { partitionQuery = it },
            label = { Text("Filter partitions") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(10.dp))
        Column(
            Modifier.heightIn(max = 260.dp).verticalScroll(rememberTopScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Partitions.filter(partitionQuery).chunked(2).forEach { rowParts ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    rowParts.forEach { part ->
                        Card(
                            Modifier.weight(1f).appClickable { partition = part },
                            shape = MaterialTheme.shapes.medium,
                            colors = CardDefaults.cardColors(
                                containerColor = if (partition == part) {
                                    MaterialTheme.colorScheme.primaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerHigh
                                },
                            ),
                        
                            elevation = CardDefaults.cardElevation(defaultElevation = appCardElevation()),
                            border = appCardBorder(),
                        ) {
                            Text(
                                part,
                                Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                                fontWeight = FontWeight.SemiBold,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                            )
                        }
                    }
                    if (rowParts.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            partition, { partition = it.trim() },
            label = { Text("Selected / custom partition") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
    }

    when (pendingAction) {
        "sideload" -> AlertDialog(
            onDismissRequest = { pendingAction = null },
            title = { Text("Sideload ROM") },
            text = {
                Column(Modifier.verticalScroll(rememberTopScrollState())) {
                    Text("Step 1 — Pick the ROM zip", fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        pickedFile?.let { "${it.name} (${fmtSize(it.length())})" }
                            ?: "The .zip file you want to install on the target phone.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.height(8.dp))
                    Button(onClick = { pickerFor = "sideload" }, Modifier.fillMaxWidth()) {
                        Text(if (pickedFile == null) "Pick ROM zip" else "Pick a different zip")
                    }
                    Spacer(Modifier.height(16.dp))
                    Text("Step 2 — Prepare the target phone", fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "On the target, open Recovery, choose Apply update, then " +
                            "Apply from ADB. Keep the OTG cable connected.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.height(16.dp))
                    Text("Step 3 — Start", fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Tap Start sideload below. Do not unplug until it finishes. " +
                            "You will come back to Home automatically.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = pickedFile != null,
                    onClick = {
                        val zip = pickedFile ?: return@Button
                        pendingAction = null
                        safetyBody = { ctx -> deps.engine.sideload(ctx, zip) }
                        safetyRequest = Triple("Sideload ${zip.name}", zip, null)
                    },
                ) { Text("Start sideload") }
            },
            dismissButton = { TextButton(onClick = { pendingAction = null }) { Text("Cancel") } },
        )

        "flash" -> {
            // Choose a partition; tapping one opens the image picker, and
            // picking the image starts flashing directly (no popup).
            AlertDialog(
                onDismissRequest = { pendingAction = null },
                title = { Text("Flash image") },
                text = {
                    Column {
                        Text(
                            "Which partition do you want to flash? Tap one, pick its image, and flashing starts directly.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Spacer(Modifier.height(10.dp))
                        OutlinedTextField(
                            partitionQuery, { partitionQuery = it },
                            label = { Text("Filter partitions") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(10.dp))
                        Column(
                            Modifier.heightIn(max = 340.dp)
                                .verticalScroll(rememberTopScrollState()),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Partitions.filter(partitionQuery).chunked(2).forEach { rowParts ->
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    rowParts.forEach { part ->
                                        Card(
                                            Modifier.weight(1f).appClickable {
                                                partition = part
                                                        pickerFor = "flash"
                                            },
                                            shape = MaterialTheme.shapes.medium,
                                            colors = CardDefaults.cardColors(
                                                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                            ),
                                        
                                            elevation = CardDefaults.cardElevation(defaultElevation = appCardElevation()),
                                            border = appCardBorder(),
                                        ) {
                                            Text(
                                                part,
                                                Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                                                fontWeight = FontWeight.SemiBold,
                                                style = MaterialTheme.typography.bodyMedium,
                                                maxLines = 1,
                                            )
                                        }
                                    }
                                    if (rowParts.size == 1) Spacer(Modifier.weight(1f))
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "Custom partition",
                                fontWeight = FontWeight.SemiBold,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            var customName by remember { mutableStateOf("") }
                            OutlinedTextField(
                                customName, { customName = it.trim() },
                                label = { Text("Partition name, e.g. boot_a") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Button(
                                enabled = Partitions.isValidName(customName),
                                onClick = {
                                    partition = customName
                                                pickerFor = "flash"
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text("Use custom partition") }
                        }
                    }
                },
                confirmButton = {},
                dismissButton = { TextButton(onClick = { pendingAction = null }) { Text("Cancel") } },
            )
        }

        "erase" -> {
            if (eraseGate == null) {
                AlertDialog(
                    onDismissRequest = { pendingAction = null },
                    title = { Text("Erase partition") },
                    text = {
                        Column(Modifier.verticalScroll(rememberTopScrollState())) {
                            Text(
                                "Choose the partition to erase (fastboot erase). Target must be in fastboot mode.",
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Spacer(Modifier.height(8.dp))
                            PartitionPicker()
                        }
                    },
                    confirmButton = {
                        TextButton(
                            enabled = Partitions.isValidName(partition),
                            onClick = { eraseGate = EraseGate(partition) },
                        ) { Text("Continue") }
                    },
                    dismissButton = { TextButton(onClick = { pendingAction = null }) { Text("Cancel") } },
                )
            } else {
                // One simple confirmation (no type-to-confirm, no double warning).
                val part = eraseGate!!.partition
                AlertDialog(
                    onDismissRequest = { eraseGate = null; pendingAction = null },
                    title = { Text("Erase $part?") },
                    text = {
                        Text(
                            "This erases the '$part' partition and cannot be undone. " +
                                "The device may not boot until it is reflashed.",
                            color = MaterialTheme.colorScheme.error,
                        )
                    },
                    confirmButton = {
                        Button(onClick = {
                            eraseGate = null
                            pendingAction = null
                            deps.jobs.run("Erase $part") { ctx -> deps.engine.erasePartition(ctx, part) }
                        }) { Text("Erase it") }
                    },
                    dismissButton = {
                        TextButton(onClick = { eraseGate = null; pendingAction = null }) { Text("Cancel") }
                    },
                )
            }
        }

        "install" -> {
            val installAllowed = ActionGate.check("install", presence) == GateResult.Allowed
            AlertDialog(
                onDismissRequest = { pendingAction = null },
                title = { Text("Install APK on target") },
                text = {
                    Column(Modifier.verticalScroll(rememberTopScrollState())) {
                        Text(
                            pickedFile?.let { "${it.name} (${fmtSize(it.length())})" }
                                ?: "Pick an APK from storage, or tick apps already installed on this device. Target must be booted with USB debugging allowed.",
                        )
                        if (!installAllowed) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "No target connected yet. You can browse and pick now; connect the target to install.",
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        Button(
                            onClick = { pickerFor = "install" },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("Browse storage") }
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = { showInstalledPicker = true },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("From installed apps") }
                        Spacer(Modifier.height(8.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(installReplace, { installReplace = it })
                            Text("Replace if already installed (-r)")
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(installDowngrade, { installDowngrade = it })
                            Text("Allow downgrade (-d)")
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(installGrantAll, { installGrantAll = it })
                            Text("Grant all permissions (-g)")
                        }
                    }
                },
                confirmButton = {
                    TextButton(
                        enabled = installAllowed && pickedFile != null,
                        onClick = {
                            val flags = buildString {
                                if (installReplace) append("-r ")
                                if (installDowngrade) append("-d ")
                                if (installGrantAll) append("-g ")
                            }.trim()
                            val apk = pickedFile
                            pendingAction = null
                            if (apk != null) {
                                deps.jobs.run("Install ${apk.name}") { ctx -> deps.engine.installApk(ctx, apk, flags) }
                            }
                        },
                    ) { Text("Install") }
                },
                dismissButton = { TextButton(onClick = { pendingAction = null }) { Text("Cancel") } },
            )
        }

        "reboot" -> AlertDialog(
            onDismissRequest = { pendingAction = null },
            title = { Text("Reboot target") },
            text = {
                Column(Modifier.verticalScroll(rememberTopScrollState())) {
                    listOf(
                        "system" to "System",
                        "recovery" to "Recovery",
                        "bootloader" to "Bootloader (fastboot)",
                        "fastbootd" to "Fastbootd",
                    ).forEach { (target, label) ->
                        TextButton(
                            onClick = {
                                pendingAction = null
                                deps.jobs.run("Reboot to $label") { ctx ->
                                    deps.engine.rebootTarget(ctx, target)
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(label, modifier = Modifier.fillMaxWidth()) }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { pendingAction = null }) { Text("Cancel") } },
        )

        "gsi" -> {
            AlertDialog(
                onDismissRequest = { pendingAction = null },
                title = { Text("GSI flash") },
                text = {
                    Column(Modifier.verticalScroll(rememberTopScrollState())) {
                        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                            listOf("clean" to "Clean", "dirty" to "Dirty", "dirty-super" to "Dirty super")
                                .forEachIndexed { i, (m, label) ->
                                    SegmentedButton(
                                        selected = gsiMode == m,
                                        onClick = { gsiMode = m },
                                        shape = SegmentedButtonDefaults.itemShape(i, 3),
                                    ) { Text(label) }
                                }
                        }
                        Spacer(Modifier.height(8.dp))
                        Text(
                            when (gsiMode) {
                                "clean" -> "Clean: flash vbmeta (bootloader), reboot to fastbootd, delete product, flash system. Factory reset in Recovery afterwards. Data will be wiped by the reset."
                                "dirty" -> "Dirty: flash vbmeta, reboot to fastbootd, flash system only. Nothing deleted, data kept."
                                else -> "Dirty super: flash vbmeta, reboot to fastbootd, flash super image. Nothing deleted, data kept."
                            },
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Spacer(Modifier.height(12.dp))
                        Text("System/super image: ${pickedFile?.let { "${it.name} (${fmtSize(it.length())})" } ?: "not picked"}")
                        Button(onClick = { pickerFor = "gsi" }) { Text("Browse storage for system image") }
                        Spacer(Modifier.height(8.dp))
                        Text("vbmeta image (recommended): ${vbmetaFile?.let { "${it.name} (${fmtSize(it.length())})" } ?: "not picked"}")
                        OutlinedButton(onClick = { pickerFor = "vbmeta" }) { Text("Browse storage for vbmeta") }
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "Target must start in bootloader (fastboot) mode. Stages run in order and stop if one fails.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                confirmButton = {
                    TextButton(
                        enabled = pickedFile != null,
                        onClick = { gsiConfirm = true },
                    ) { Text("Start GSI flash") }
                },
                dismissButton = { TextButton(onClick = { pendingAction = null }) { Text("Cancel") } },
            )
            if (gsiConfirm) {
                AlertDialog(
                    onDismissRequest = { gsiConfirm = false },
                    title = { Text("Confirm GSI flash ($gsiMode)") },
                    text = {
                        Text(
                            "Image: ${pickedFile?.name}\nvbmeta: ${vbmetaFile?.name ?: "skipped"}\nPartition: ${if (gsiMode == "dirty-super") "super" else "system"}\n\nDo not unplug during flashing.",
                        )
                    },
                    confirmButton = {
                        Button(onClick = {
                            val img = pickedFile!!
                            val vb = vbmetaFile
                            val m = gsiMode
                            gsiConfirm = false
                            pendingAction = null
                            safetyBody = { ctx -> deps.engine.gsiFlash(ctx, m, vb, img) }
                            safetyRequest = Triple("GSI flash ($m)", img, if (m == "dirty-super") "super" else "system")
                        }) { Text("Flash GSI") }
                    },
                    dismissButton = { TextButton(onClick = { gsiConfirm = false }) { Text("Back") } },
                )
            }
        }

        "recoveryfix" -> AlertDialog(
            onDismissRequest = { pendingAction = null },
            title = { Text("Recovery black-screen fix") },
            text = {
                Text("Boot the target into Recovery first (ADB in recovery). This mounts /vendor from /dev/block/mapper/vendor and verifies it.")
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingAction = null
                    deps.jobs.run("Recovery fix") { ctx -> deps.engine.recoveryFix(ctx) }
                }) { Text("Run fix") }
            },
            dismissButton = { TextButton(onClick = { pendingAction = null }) { Text("Cancel") } },
        )
    }

    safetyRequest?.let { (title, file, part) ->
        SafetyGateDialog(
            deps = deps,
            action = title,
            file = file,
            partition = part,
            backupDefault = !title.startsWith("Sideload"),
            onDismiss = { safetyRequest = null; safetyBody = null },
            onProceed = { withBackup ->
                val body = safetyBody
                safetyRequest = null
                safetyBody = null
                if (body != null) {
                    deps.jobs.run(
                        title,
                        onSuccess = if (title.startsWith("Sideload")) {
                            { deps.showMessage("Sideload complete") }
                        } else null,
                    ) { ctx ->
                        if (withBackup) {
                            ctx.log("== Auto-backup before $title ==")
                            ctx.log(deps.engine.autoBackup(ctx))
                        }
                        body(ctx)
                    }
                }
            },
        )
    }
}
