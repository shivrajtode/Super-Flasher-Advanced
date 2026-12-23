package com.shivrajtode.superflasher.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.content.FileProvider
import com.shivrajtode.superflasher.R
import com.shivrajtode.superflasher.core.AppSettings
import com.shivrajtode.superflasher.core.ThemeMode
import com.shivrajtode.superflasher.core.ConsolePresets
import com.shivrajtode.superflasher.core.FilesState
import com.shivrajtode.superflasher.core.FolderNavState
import com.shivrajtode.superflasher.core.StorageEntry
import com.shivrajtode.superflasher.core.FilesStateLogic
import com.shivrajtode.superflasher.core.JobContext
import com.shivrajtode.superflasher.core.Mode
import com.shivrajtode.superflasher.core.PermissionsLogic
import com.shivrajtode.superflasher.core.PickerSort
import com.shivrajtode.superflasher.core.ZipTools
import com.shivrajtode.superflasher.engine.AdbConnection
import com.shivrajtode.superflasher.engine.DeviceKind
import com.shivrajtode.superflasher.engine.FilesRoot
import com.shivrajtode.superflasher.engine.TargetEntry
import com.shivrajtode.superflasher.engine.TargetFilesLogic
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

fun fmtSize(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "%.1f KB".format(bytes / 1024.0)
    bytes < 1024L * 1024 * 1024 -> "%.1f MB".format(bytes / 1024.0 / 1024)
    else -> "%.1f GB".format(bytes / 1024.0 / 1024 / 1024)
}

@Composable
private fun EmptyStateCard(title: String, body: String, actionLabel: String? = null, onAction: (() -> Unit)? = null) {
    Card(
        Modifier.fillMaxWidth().padding(top = 24.dp),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    
        elevation = CardDefaults.cardElevation(defaultElevation = appCardElevation()),
        border = appCardBorder(),
    ) {
        Column(Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                painterResource(R.drawable.ic_phone), contentDescription = null,
                tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(44.dp),
            )
            Spacer(Modifier.height(10.dp))
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(6.dp))
            Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (actionLabel != null && onAction != null) {
                Spacer(Modifier.height(14.dp))
                Button(onClick = onAction) {
                    Icon(Icons.Filled.Refresh, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(actionLabel)
                }
            }
        }
    }
}

/** Stable-height skeleton rows while a folder loads: no layout shift,
 *  no stale rows under the new title, back row keeps its position. */
@Composable
fun FolderSkeletonRows(rows: Int = 7) {
    Column(Modifier.fillMaxWidth()) {
        repeat(rows) {
            Row(
                Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(44.dp).clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                )
                Spacer(Modifier.width(14.dp))
                Column {
                    Box(
                        Modifier.width(150.dp).height(14.dp).clip(RoundedCornerShape(7.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                    )
                    Spacer(Modifier.height(8.dp))
                    Box(
                        Modifier.width(96.dp).height(11.dp).clip(RoundedCornerShape(6.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainer),
                    )
                }
            }
        }
    }
}

// ---------------- Files (target storage / root / SD card) ----------------

/**
 * Last good Files listing, kept across tab switches (the screen itself is
 * disposed on switch). Returning to Files shows this instantly and
 * refreshes silently instead of slow "Loading /sdcard…" every time.
 */
private object FilesUiCache {
    var root: FilesRoot = FilesRoot.INTERNAL
    var path: String = "/sdcard"
    var entries: List<TargetEntry> = emptyList()
    var note: String? = null
    var sdPath: String? = null
    var ready: Boolean = false
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun FilesScreen(deps: AppDeps) {
    val scope = rememberCoroutineScope()
    var root by remember { mutableStateOf(FilesUiCache.root) }
    var sdPath by remember { mutableStateOf(FilesUiCache.sdPath) }
    var sdChecked by remember { mutableStateOf(FilesUiCache.ready) }
    var path by remember { mutableStateOf(FilesUiCache.path) }
    var entries by remember { mutableStateOf(FilesUiCache.entries) }
    var note by remember { mutableStateOf(FilesUiCache.note) }
    var state by remember {
        mutableStateOf(if (FilesUiCache.ready) FilesState.READY else FilesState.NO_DEVICE)
    }
    var error by remember { mutableStateOf<String?>(null) }
    var wrongModeLabel by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<TargetEntry?>(null) }
    var showPushPicker by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var showHidden by remember { mutableStateOf(true) }
    var loadJob by remember { mutableStateOf<Job?>(null) }
    var generation by remember { mutableIntStateOf(0) }
    var pullRefreshing by remember { mutableStateOf(false) }

    fun floorOf(r: FilesRoot): String = when (r) {
        FilesRoot.INTERNAL -> "/sdcard"
        FilesRoot.ROOT -> "/"
        FilesRoot.SD_CARD -> sdPath ?: "/external_sd"
    }

    fun load(r: FilesRoot, p: String, keepOnError: Boolean = false, forceDetect: Boolean = false) {
        // Single-flight: attach broadcasts / retries while a listing (and its
        // one USB permission popup) is in flight must not stack more loads —
        // that loop repeated the popup endlessly in Non-root (vc24 video).
        if (loadJob?.isActive == true && !forceDetect && r == root && p == path) return
        loadJob?.cancel()
        val gen = ++generation
        val samePlace = r == root && p == path
        // Folder taps after a good listing skip re-detection entirely:
        // detectNow()+detectSdCard() per tap was the "folder opens late".
        val skipDetect = !forceDetect && FilesUiCache.ready &&
            state != FilesState.NO_DEVICE && state != FilesState.WRONG_MODE
        if (!keepOnError) {
            root = r; path = p; query = if (samePlace) query else ""
            if (skipDetect || state == FilesState.READY || state == FilesState.LOADING) {
                // Device known present: instant navigation — new
                // title/path/back-row + skeleton in the same frame as
                // the tap; never old rows under the new title.
                entries = emptyList(); note = null
                state = FilesState.LOADING; error = null
            } else {
                // vc34: no (usable) device known — keep the clear
                // empty-state card on screen while checking, never a
                // skeleton searching for a device that is not there.
                entries = emptyList(); note = null; error = null
                if (state == FilesState.ERROR) state = FilesState.NO_DEVICE
            }
        }
        loadJob = scope.launch(Dispatchers.IO) {
            // 1) Detector first, with a timeout. No SD probe and no
            //    listing attempt unless a listable device is present.
            val detected = if (skipDetect) null else withTimeoutOrNull(
                FilesStateLogic.DETECT_TIMEOUT_MS,
            ) { runCatching { deps.engine.detectNow() }.getOrNull() }
            if (!skipDetect && detected == null) {
                withContext(Dispatchers.Main) {
                    if (gen != generation) return@withContext
                    pullRefreshing = false
                    if (keepOnError) deps.showMessage("Timed out checking the device")
                    else {
                        state = FilesState.ERROR
                        error = "Timed out checking for a device. Connect the target, then Retry."
                    }
                }
                return@launch
            }
            val stateName = if (skipDetect) "ADB_DEVICE" else detected?.state?.name
            val mode = deps.engine.currentMode()
            val wirelessUsable = deps.engine.wirelessConnected && deps.engine.useBinaryAdb()
            if (!FilesStateLogic.shouldList(stateName, wirelessUsable)) {
                withContext(Dispatchers.Main) {
                    if (gen != generation) return@withContext
                    pullRefreshing = false
                    state = FilesStateLogic.stateForDetected(stateName, wirelessUsable)
                    if (state == FilesState.WRONG_MODE) {
                        wrongModeLabel = detected?.headline ?: stateName ?: ""
                    }
                    entries = emptyList(); note = null
                    sdPath = null; sdChecked = true
                    FilesUiCache.ready = false; FilesUiCache.entries = emptyList()
                }
                return@launch
            }
            // 2) Device present: only now may the skeleton show.
            if (!keepOnError) withContext(Dispatchers.Main) {
                if (gen == generation) {
                    state = FilesState.LOADING; entries = emptyList(); note = null
                }
            }
            val sd = withTimeoutOrNull(FilesStateLogic.SD_TIMEOUT_MS) {
                when {
                    skipDetect -> sdPath
                    deps.engine.useBinaryAdb() ->
                        runCatching { deps.engine.detectSdCard() }.getOrNull()
                            ?: if (mode == com.shivrajtode.superflasher.core.Mode.SHIZUKU)
                                runCatching {
                                    deps.engine.detectSdCardInApp(JobContext(deps.jobs), allowInApp = true)
                                }.getOrNull()
                            else null
                    // Non-root: SD was never detected before vc33 (sd=null
                    // always, chip disabled) — detect via in-app shell.
                    else -> runCatching {
                        deps.engine.detectSdCardInApp(JobContext(deps.jobs))
                    }.getOrNull()
                }
            } ?: sdPath
            val result = withTimeoutOrNull(FilesStateLogic.LIST_TIMEOUT_MS) {
                runCatching {
                    if (deps.engine.useBinaryAdb()) {
                        try {
                            deps.engine.targetList(r, p, sd)
                        } catch (e: Exception) {
                            // Shizuku shell-uid adb may not see USB or
                            // the SD FUSE view: in-app engine fallback.
                            if (mode == com.shivrajtode.superflasher.core.Mode.SHIZUKU)
                                deps.engine.targetListNonRoot(
                                    JobContext(deps.jobs), r, p, sd, allowInApp = true)
                            else throw e
                        }
                    } else deps.engine.targetListNonRoot(JobContext(deps.jobs), r, p, sd)
                }
            }
            withContext(Dispatchers.Main) {
                if (gen != generation) return@withContext
                pullRefreshing = false
                sdPath = sd; sdChecked = true
                when {
                    result == null -> {
                        if (keepOnError) deps.showMessage("Timed out listing $p")
                        else { state = FilesState.ERROR; error = "Timed out listing $p. Check the cable, then Retry." }
                    }
                    result.isFailure -> {
                        val msg = result.exceptionOrNull()?.message ?: "Listing failed"
                        if (keepOnError) deps.showMessage(msg)
                        else { state = FilesState.ERROR; error = msg }
                    }
                    else -> {
                        val listing = result.getOrThrow()
                        entries = listing.entries
                        note = listing.note
                        path = listing.path
                        root = r
                        state = FilesState.READY
                        error = null
                        FilesUiCache.root = r; FilesUiCache.path = listing.path
                        FilesUiCache.entries = listing.entries; FilesUiCache.note = listing.note
                        FilesUiCache.sdPath = sd; FilesUiCache.ready = true
                    }
                }
            }
        }
    }
    // Device back inside a folder = one folder up, never straight home.
    // At the root folder the handler is disabled and back leaves as before.
    val backParent = TargetFilesLogic.parentPath(path, floorOf(root))
    BackHandler(enabled = backParent != null && !showPushPicker && selected == null) {
        backParent?.let { load(root, it) }
    }
    // Cached listing already on screen: refresh silently in background.
    LaunchedEffect(Unit) { load(root, path, keepOnError = FilesUiCache.ready) }
    // vc34: while the empty state is showing, watch lightly for the
    // target being plugged in (one debounced probe every few seconds,
    // only in NO_DEVICE/WRONG_MODE, never during a load or a job) and
    // auto-load once it appears. No skeleton, no polling storm.
    LaunchedEffect(state) {
        if (state != FilesState.NO_DEVICE && state != FilesState.WRONG_MODE) return@LaunchedEffect
        while (true) {
            delay(FilesStateLogic.WATCH_INTERVAL_MS)
            if (loadJob?.isActive == true) continue
            if (deps.jobs.state.value.status == com.shivrajtode.superflasher.core.JobStatus.RUNNING) continue
            val d = withContext(Dispatchers.IO) {
                runCatching { deps.engine.detectOnce() }.getOrNull()
            } ?: continue
            val wirelessUsable = deps.engine.wirelessConnected && deps.engine.useBinaryAdb()
            if (FilesStateLogic.shouldList(d.state.name, wirelessUsable)) {
                load(root, path)
                break
            }
        }
    }
    DisposableEffect(Unit) {
        // Root/Shizuku: NO USB attach receiver (vc12 Files disconnect).
        // Non-root only, presence refresh, never a permission ask.
        val receiver = if (deps.engine.currentMode() == Mode.NON_ROOT) {
            deps.engine.usb.registerAttachDetachAction { action ->
                scope.launch(Dispatchers.Main) {
                    // Only react when idle without a listing; never interrupt
                    // an in-flight load/permission popup. Detach just marks
                    // no-device instead of triggering a doomed reload.
                    if (loadJob?.isActive == true) return@launch
                    if (action == android.hardware.usb.UsbManager.ACTION_USB_DEVICE_DETACHED) {
                        if (state == FilesState.READY) { state = FilesState.NO_DEVICE; entries = emptyList() }
                    } else if (state == FilesState.NO_DEVICE || state == FilesState.WRONG_MODE) {
                        delay(800)
                        if (loadJob?.isActive != true) load(root, path)
                    }
                }
            }
        } else null
        onDispose { receiver?.let { deps.engine.usb.unregister(it) } }
    }

    val visible = TargetFilesLogic.filterEntries(entries, query, showHidden)

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 16.dp).padding(bottom = 110.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val parent = TargetFilesLogic.parentPath(path, floorOf(root))
            if (parent != null) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Up one folder",
                    modifier = Modifier.size(24.dp).appClickable { load(root, parent) },
                )
                Spacer(Modifier.width(10.dp))
            }
            Column(Modifier.weight(1f)) {
                Text("Target files", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(
                    path, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                )
            }
            Icon(
                Icons.Filled.Refresh, contentDescription = "Refresh",
                modifier = Modifier.size(24.dp).appClickable { load(root, path, forceDetect = true) },
            )
        }
        Spacer(Modifier.height(10.dp))
        Row(Modifier.horizontalScroll(rememberTopScrollState())) {
            FilesRoot.entries.forEach { r ->
                val enabled = r != FilesRoot.SD_CARD || sdPath != null || !sdChecked
                FilterChip(
                    selected = root == r,
                    enabled = enabled,
                    onClick = {
                        query = ""
                        val start = when (r) {
                            FilesRoot.INTERNAL -> "/sdcard"
                            FilesRoot.ROOT -> "/"
                            FilesRoot.SD_CARD -> sdPath ?: "/external_sd"
                        }
                        load(r, start)
                    },
                    label = { Text(r.label, maxLines = 1, softWrap = false) },
                )
                Spacer(Modifier.width(8.dp))
            }
        }
        if (sdChecked && sdPath == null && state == FilesState.READY) {
            Text(
                "No SD card detected on the target.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(8.dp))
        when (state) {
            FilesState.NO_DEVICE -> EmptyStateCard(
                "No device connected",
                "Connect the target phone with an OTG cable and turn on USB debugging. Its files will appear here.",
                "Refresh",
            ) { load(root, path) }
            FilesState.WRONG_MODE -> EmptyStateCard(
                "Target is not in ADB mode",
                "The target is in $wrongModeLabel. Files work in normal ADB or recovery ADB. Boot it normally or into recovery, then refresh.",
                "Refresh",
            ) { load(root, path) }
            FilesState.LOADING -> {
                val parent = TargetFilesLogic.parentPath(path, floorOf(root))
                if (parent != null) {
                    ListItem(
                        leadingContent = {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Previous folder",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(26.dp),
                            )
                        },
                        headlineContent = { Text("..", fontWeight = FontWeight.SemiBold) },
                        supportingContent = {
                            Text("Previous folder · $parent", style = MaterialTheme.typography.bodySmall, maxLines = 1)
                        },
                        modifier = Modifier.appClickable { load(root, parent) },
                    )
                }
                FolderSkeletonRows()
            }
            FilesState.ERROR -> EmptyStateCard(
                "Could not list files", error ?: "Listing failed", "Retry",
            ) { load(root, path) }
            FilesState.READY -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        query, { query = it },
                        label = { Text("Search in folder") }, singleLine = true,
                        leadingIcon = { Icon(Icons.Filled.Search, null) },
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Checkbox(showHidden, { showHidden = it })
                        Text("Hidden", style = MaterialTheme.typography.labelSmall)
                    }
                }
                Spacer(Modifier.height(8.dp))
                Button(onClick = { showPushPicker = true }, Modifier.fillMaxWidth()) {
                    Text("Push a file to this folder")
                }
                note?.let {
                    Spacer(Modifier.height(8.dp))
                    Card(
                        shape = MaterialTheme.shapes.large,
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                    
                        elevation = CardDefaults.cardElevation(defaultElevation = appCardElevation()),
                        border = appCardBorder(),
                    ) {
                        Text(it, Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall)
                    }
                }
                Spacer(Modifier.height(8.dp))
                val parent = TargetFilesLogic.parentPath(path, floorOf(root))
                if (parent != null) {
                    ListItem(
                        leadingContent = {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Previous folder",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(26.dp),
                            )
                        },
                        headlineContent = { Text("..", fontWeight = FontWeight.SemiBold) },
                        supportingContent = {
                            Text("Previous folder · $parent", style = MaterialTheme.typography.bodySmall, maxLines = 1)
                        },
                        modifier = Modifier.appClickable { load(root, parent) },
                    )
                }
                if (visible.isEmpty()) {
                    Text(
                        if (entries.isEmpty()) "This folder is empty." else "Nothing matches.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    PullToRefreshBox(
                        isRefreshing = pullRefreshing,
                        onRefresh = {
                            pullRefreshing = true
                            load(root, path, keepOnError = true, forceDetect = true)
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                    FastScrollLazy(resetKey = root.name + "|" + path + "|" + query) { fsState -> LazyColumn(state = fsState, modifier = Modifier.fillMaxSize()) {
                        items(visible, key = { it.name }, contentType = { it.isDir }) { entry ->
                            ListItem(
                                leadingContent = {
                                    Icon(
                                        painterResource(
                                            if (entry.isDir) R.drawable.ic_folder else R.drawable.ic_file,
                                        ),
                                        contentDescription = null,
                                        tint = if (entry.isDir) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(26.dp),
                                    )
                                },
                                headlineContent = { Text(entry.name, maxLines = 1) },
                                supportingContent = {
                                    Text(
                                        buildString {
                                            if (entry.isDir) append("Folder")
                                            else if (entry.isSymlink) append("Link → ${entry.linkTarget ?: "?"}")
                                            else append(fmtSize(entry.size))
                                            if (entry.modified.isNotBlank()) append(" · ${entry.modified}")
                                            if (entry.permissions.isNotBlank()) append(" · ${entry.permissions}")
                                        },
                                        style = MaterialTheme.typography.bodySmall, maxLines = 1,
                                    )
                                },
                                trailingContent = {
                                    IconButton(onClick = { selected = entry }) {
                                        Icon(Icons.Filled.MoreVert, contentDescription = "Actions")
                                    }
                                },
                                modifier = Modifier.combinedClickable(
                                    onClick = {
                                        if (entry.isDir || entry.isSymlink) {
                                            load(root, TargetFilesLogic.joinPath(path, entry.name))
                                        } else selected = entry
                                    },
                                    onLongClick = { selected = entry },
                                ),
                            )
                        }
                    } }
                    }
                }
            }
        }
    }

    if (showPushPicker) {
        InAppFilePicker("Pick file to push", emptyList(), onDismiss = { showPushPicker = false }) { file ->
            showPushPicker = false
            deps.jobs.run("Push ${file.name}") { ctx ->
                val msg = deps.engine.targetPush(ctx, file, path)
                load(root, path)
                msg
            }
        }
    }

    selected?.let { entry ->
        TargetEntryActionsDialog(
            entry = entry,
            remote = TargetFilesLogic.joinPath(path, entry.name),
            onDismiss = { selected = null },
            onPull = {
                selected = null
                deps.jobs.run("Copy ${entry.name} to this device") { ctx ->
                    val destDir = File(
                        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                        "SuperFlasher",
                    ).apply { mkdirs() }
                    deps.engine.targetPull(
                        ctx, TargetFilesLogic.joinPath(path, entry.name),
                        File(destDir, entry.name), isDir = entry.isDir,
                    )
                }
            },
            onShell = { title, command ->
                selected = null
                deps.jobs.run(title) { ctx ->
                    val out = deps.engine.targetShell(ctx, command)
                    load(root, path)
                    out.ifBlank { "Done" }
                }
            },
            onChmod = { octal, recursive ->
                selected = null
                deps.jobs.run("Permissions ${entry.name} → $octal") { ctx ->
                    val msg = deps.engine.targetChmod(
                        ctx, TargetFilesLogic.joinPath(path, entry.name), octal, recursive,
                    )
                    load(root, path)
                    msg
                }
            },
        )
    }
}

@Composable
private fun TargetEntryActionsDialog(
    entry: TargetEntry,
    remote: String,
    onDismiss: () -> Unit,
    onPull: () -> Unit,
    onShell: (String, String) -> Unit,
    onChmod: (String, Boolean) -> Unit,
) {
    var moveTarget by remember { mutableStateOf(remote.substringBeforeLast('/').ifBlank { "/" }) }
    var renameTo by remember { mutableStateOf(entry.name) }
    var showPermissions by remember { mutableStateOf(false) }
    val q = { s: String -> "'" + s.replace("'", "'\\''") + "'" }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(entry.name, style = MaterialTheme.typography.titleMedium, maxLines = 2) },
        text = {
            Column(Modifier.verticalScroll(rememberTopScrollState())) {
                Text(remote, style = MaterialTheme.typography.bodySmall)
                if (entry.permissions.isNotBlank()) {
                    Text(
                        "${entry.permissions}  (${PermissionsLogic.octalFromPermissions(entry.permissions) ?: "?"})",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(8.dp))
                TextButton(onClick = onPull) { Text("Copy to this device (Download/SuperFlasher)") }
                TextButton(onClick = { showPermissions = true }) { Text("Permissions (chmod)") }
                OutlinedTextField(
                    renameTo, { renameTo = it },
                    label = { Text("Rename to") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                TextButton(
                    enabled = renameTo.isNotBlank() && renameTo != entry.name && !renameTo.contains('/'),
                    onClick = {
                        val dest = TargetFilesLogic.joinPath(
                            remote.substringBeforeLast('/').ifBlank { "/" }, renameTo.trim(),
                        )
                        onShell("Rename ${entry.name}", "mv ${q(remote)} ${q(dest)} && echo renamed")
                    },
                ) { Text("Rename") }
                OutlinedTextField(
                    moveTarget, { moveTarget = it },
                    label = { Text("Move to folder") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                TextButton(
                    enabled = moveTarget.isNotBlank(),
                    onClick = {
                        val dest = TargetFilesLogic.joinPath(moveTarget.trim(), entry.name)
                        onShell("Move ${entry.name}", "mv ${q(remote)} ${q(dest)} && echo moved")
                    },
                ) { Text("Move", maxLines = 1, softWrap = false) }
                TextButton(onClick = {
                    onShell("Delete ${entry.name} on target", "rm -rf ${q(remote)} && echo deleted")
                }) {
                    Text("Delete on target", color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
    if (showPermissions) {
        PermissionsDialog(
            entry = entry,
            onDismiss = { showPermissions = false },
            onApply = { octal, recursive ->
                showPermissions = false
                onChmod(octal, recursive)
            },
        )
    }
}

@Composable
private fun PermissionsDialog(
    entry: TargetEntry,
    onDismiss: () -> Unit,
    onApply: (String, Boolean) -> Unit,
) {
    val currentOctal = PermissionsLogic.octalFromPermissions(entry.permissions) ?: "644"
    var octal by remember { mutableStateOf(currentOctal) }
    var recursive by remember { mutableStateOf(false) }
    val bits = PermissionsLogic.octalToBits(octal.padStart(3, '0').takeLast(3))
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Permissions — ${entry.name}", style = MaterialTheme.typography.titleMedium, maxLines = 2) },
        text = {
            Column(Modifier.verticalScroll(rememberTopScrollState())) {
                Text(
                    "Current: ${entry.permissions.ifBlank { "unknown" }} ($currentOctal)",
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(10.dp))
                Row(Modifier.horizontalScroll(rememberTopScrollState())) {
                    PermissionsLogic.PRESETS.forEach { preset ->
                        FilterChip(
                            selected = octal == preset,
                            onClick = { octal = preset },
                            label = { Text(preset, maxLines = 1, softWrap = false) },
                        )
                        Spacer(Modifier.width(6.dp))
                    }
                }
                Spacer(Modifier.height(10.dp))
                listOf("Owner", "Group", "Other").forEachIndexed { group, label ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(label, Modifier.width(56.dp), style = MaterialTheme.typography.bodyMedium)
                        listOf("r", "w", "x").forEachIndexed { i, letter ->
                            val index = group * 3 + i
                            Checkbox(
                                checked = bits[index],
                                onCheckedChange = { checked ->
                                    val next = bits.toMutableList().also { it[index] = checked }
                                    octal = PermissionsLogic.bitsToOctal(next)
                                },
                            )
                            Text(letter)
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    octal, { octal = it.filter { c -> c in '0'..'7' }.take(4) },
                    label = { Text("Octal (e.g. 755)") }, singleLine = true,
                    supportingText = {
                        Text(
                            if (PermissionsLogic.isValidOctal(octal))
                                PermissionsLogic.rwxString(octal) else "Enter 3-4 digits, each 0-7",
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                if (entry.isDir) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(recursive, { recursive = it })
                        Text("Apply to all files inside too (recursive)")
                    }
                    if (recursive) {
                        Text(
                            "Warning: this changes permissions of everything inside this folder.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = PermissionsLogic.isValidOctal(octal),
                onClick = { onApply(octal, recursive) },
            ) { Text("Apply") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StorageScreen(deps: AppDeps) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val root = remember { Environment.getExternalStorageDirectory() }
    var dir by remember { mutableStateOf(root) }
    var refreshTick by remember { mutableIntStateOf(0) }
    var pullRefreshing by remember { mutableStateOf(false) }
    var archive by remember { mutableStateOf<File?>(null) }
    var selected by remember { mutableStateOf<File?>(null) }
    var multi by remember { mutableStateOf<Set<File>>(emptySet()) }
    var query by remember { mutableStateOf("") }
    var sort by remember { mutableStateOf(PickerSort.NAME) }
    var showHidden by remember { mutableStateOf(false) }
    var renameText by remember { mutableStateOf("") }
    var newFolderText by remember { mutableStateOf<String?>(null) }
    var clipboard by remember { mutableStateOf<Pair<List<File>, Boolean>?>(null) }
    var textPreview by remember { mutableStateOf<Pair<String, String>?>(null) }
    var imagePreview by remember { mutableStateOf<File?>(null) }
    var confirmDelete by remember { mutableStateOf<List<File>?>(null) }
    var showSearch by remember { mutableStateOf(false) }
    var showSortMenu by remember { mutableStateOf(false) }
    var selectedSubtitle by remember { mutableStateOf("") }
    // Instant folder nav: title/path/back-row move in the tap frame with
    // skeleton rows; cached folders appear instantly, never stale rows.
    val entryCache = remember { mutableMapOf<String, List<StorageEntry>>() }
    var nav by remember { mutableStateOf(FolderNavState<StorageEntry>(root.absolutePath, loading = true)) }
    fun navigateTo(target: File) {
        dir = target; query = ""; multi = emptySet()
        nav = nav.navigate(target.absolutePath, entryCache[target.absolutePath])
    }

    val hasAccess = if (Build.VERSION.SDK_INT >= 30) {
        Environment.isExternalStorageManager()
    } else {
        dir.canRead()
    }

    if (archive != null) {
        ArchiveScreen(deps, archive!!) { archive = null; refreshTick++ }
        return
    }

    // Device back inside a folder = one folder up, never straight home.
    val storageParent = TargetFilesLogic.localParent(dir.absolutePath, root.absolutePath)
    BackHandler(enabled = storageParent != null) {
        storageParent?.let { navigateTo(File(it)) }
    }

    fun openFile(file: File) {
        when {
            file.isDirectory -> navigateTo(file)
            ZipTools.isArchive(file) && !file.name.lowercase().endsWith(".apk") -> archive = file
            file.name.lowercase().endsWith(".apk") -> { selected = file; renameText = file.name }
            file.name.lowercase().let {
                it.endsWith(".png") || it.endsWith(".jpg") || it.endsWith(".jpeg") ||
                    it.endsWith(".webp") || it.endsWith(".gif") || it.endsWith(".bmp")
            } -> imagePreview = file
            // Text/log/no-extension files always preview (size-capped IO read),
            // even large dmesg logs. Failure shows a clear toast, never silent.
            com.shivrajtode.superflasher.core.TextPreview.isTextLike(file.name) ||
                file.length() in 1..(512 * 1024) -> {
                scope.launch(Dispatchers.IO) {
                    val result = runCatching {
                        com.shivrajtode.superflasher.core.TextPreview.read(file)
                    }
                    withContext(Dispatchers.Main) {
                        result.onSuccess { text -> textPreview = file.name to text }
                            .onFailure { e ->
                                deps.showMessage(
                                    "Could not preview ${file.name}: ${e.message ?: "unreadable"}",
                                )
                            }
                    }
                }
            }
            else -> { selected = file; renameText = file.name }
        }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 16.dp).padding(bottom = 110.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (dir.absolutePath != root.absolutePath) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Up one folder",
                    modifier = Modifier.size(24.dp).appClickable {
                        navigateTo(dir.parentFile ?: root)
                    },
                )
                Spacer(Modifier.width(10.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(
                    if (dir.absolutePath == root.absolutePath) "Storage" else dir.name,
                    style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
                    maxLines = 1,
                )
                Text(
                    dir.absolutePath, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                )
            }
            Icon(
                Icons.Filled.Search, contentDescription = "Search",
                modifier = Modifier.size(24.dp).appClickable {
                    showSearch = !showSearch
                    if (!showSearch) query = ""
                },
            )
            Spacer(Modifier.width(16.dp))
            Box {
                Icon(
                    Icons.Filled.MoreVert, contentDescription = "More options",
                    modifier = Modifier.size(24.dp).appClickable { showSortMenu = true },
                )
                DropdownMenu(expanded = showSortMenu, onDismissRequest = { showSortMenu = false }) {
                    DropdownMenuItem(
                        text = { Text("New folder") },
                        onClick = { showSortMenu = false; newFolderText = "" },
                    )
                    PickerSort.entries.forEach { opt ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    (if (sort == opt) "\u2713 " else "") + "Sort by " +
                                        opt.name.lowercase(),
                                )
                            },
                            onClick = { sort = opt; showSortMenu = false },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(if (showHidden) "\u2713 Show hidden files" else "Show hidden files") },
                        onClick = { showHidden = !showHidden; showSortMenu = false },
                    )
                }
            }
        }
        if (showSearch) {
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                query, { query = it },
                label = { Text("Search in this folder") },
                leadingIcon = { Icon(Icons.Filled.Search, null) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Spacer(Modifier.height(8.dp))
        if (!hasAccess) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                modifier = Modifier.fillMaxWidth(),
            
                elevation = CardDefaults.cardElevation(defaultElevation = appCardElevation()),
                border = appCardBorder(),
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text("All-files access is needed to browse storage and handle ROM zips.")
                    Spacer(Modifier.height(8.dp))
                    Button(onClick = {
                        try {
                            val intent = Intent(
                                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                Uri.parse("package:${context.packageName}"),
                            )
                            context.startActivity(intent)
                        } catch (e: Exception) {
                            context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                        }
                    }) { Text("Grant access") }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
        val clip = clipboard
        if (clip != null) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            
                elevation = CardDefaults.cardElevation(defaultElevation = appCardElevation()),
                border = appCardBorder(),
            ) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(
                        "${clip.first.size} item(s) to ${if (clip.second) "move" else "copy"} here",
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    TextButton(onClick = {
                        val (files, move) = clip
                        clipboard = null
                        deps.jobs.run(if (move) "Move files" else "Copy files") { ctx ->
                            var n = 0
                            files.forEach { f ->
                                val dest = File(dir, f.name)
                                if (f.absolutePath != dest.absolutePath) {
                                    if (move) {
                                        if (!f.renameTo(dest)) {
                                            f.copyRecursively(dest, overwrite = true)
                                            f.deleteRecursively()
                                        }
                                    } else {
                                        f.copyRecursively(dest, overwrite = true)
                                    }
                                    n++
                                    ctx.log("${f.name} -> ${dest.absolutePath}")
                                }
                            }
                            refreshTick++
                            "Done: $n item(s) ${if (move) "moved" else "copied"} to ${dir.absolutePath}"
                        }
                    }) { Text("Paste here") }
                    Icon(
                        Icons.Filled.Close, contentDescription = "Cancel paste",
                        modifier = Modifier.appClickable { clipboard = null },
                    )
                }
            }
        }

        if (multi.isNotEmpty()) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            
                elevation = CardDefaults.cardElevation(defaultElevation = appCardElevation()),
                border = appCardBorder(),
            ) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("${multi.size} selected", Modifier.weight(1f), fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                    TextButton(onClick = { clipboard = multi.toList() to false; multi = emptySet() }) { Text("Copy", maxLines = 1, softWrap = false) }
                    TextButton(onClick = { clipboard = multi.toList() to true; multi = emptySet() }) { Text("Move", maxLines = 1, softWrap = false) }
                    TextButton(onClick = {
                        val files = multi.toList()
                        multi = emptySet()
                        deps.jobs.run("Compress ${files.size} items") { ctx ->
                            val dest = File(dir, "archive-${System.currentTimeMillis() / 1000}.zip")
                            val n = ZipTools.compress(files, dest) { d, t ->
                                ctx.progress(d.toLong(), t.toLong(), "Compressing")
                            }
                            refreshTick++
                            "Compressed $n files to ${dest.name}"
                        }
                    }) { Text("Zip", maxLines = 1, softWrap = false) }
                    TextButton(onClick = { confirmDelete = multi.toList() }) {
                        Text("Delete", color = MaterialTheme.colorScheme.error, maxLines = 1, softWrap = false)
                    }
                    Icon(Icons.Filled.Close, contentDescription = "Clear selection", modifier = Modifier.appClickable { multi = emptySet() })
                }
            }
        }

        // Full listing loads once per folder on IO; search/sort/hidden are
        // in-memory filters (zero disk IO per keystroke). Results for a
        // folder the user already left are dropped by FolderNavState.
        LaunchedEffect(dir, refreshTick) {
            if (refreshTick > 0) entryCache.remove(dir.absolutePath)
            val cached = entryCache[dir.absolutePath]
            if (cached != null) {
                nav = nav.accept(dir.absolutePath, cached)
            } else {
                val target = dir
                val loaded = withContext(Dispatchers.IO) {
                    com.shivrajtode.superflasher.core.StorageLoader.load(
                        target, "", PickerSort.NAME, true, ::fmtSize, ::fmtDate,
                    )
                }
                entryCache[target.absolutePath] = loaded
                nav = nav.accept(target.absolutePath, loaded)
            }
            pullRefreshing = false
        }
        val entries = remember(nav.entries, query, sort, showHidden) {
            com.shivrajtode.superflasher.core.PickerLogic
                .filterEntries(nav.entries, query, sort, showHidden)
        }
        val loadingEntries = nav.loading
        Spacer(Modifier.height(8.dp))
        if (storageParent != null) {
            ListItem(
                leadingContent = {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Previous folder",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(26.dp),
                    )
                },
                headlineContent = { Text("..", fontWeight = FontWeight.SemiBold) },
                supportingContent = {
                    Text("Previous folder · $storageParent", style = MaterialTheme.typography.bodySmall, maxLines = 1)
                },
                modifier = Modifier.appClickable { navigateTo(File(storageParent)) },
            )
        }
        if (loadingEntries) {
            FolderSkeletonRows()
        } else if (entries.isEmpty()) {
            Text("Empty or not readable.", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 16.dp))
        } else {
            PullToRefreshBox(
                isRefreshing = pullRefreshing,
                onRefresh = { pullRefreshing = true; refreshTick++ },
                modifier = Modifier.weight(1f),
            ) {
            FastScrollLazy(resetKey = dir.absolutePath + "|" + query + "|" + sort + "|" + showHidden) { fsState -> LazyColumn(state = fsState, modifier = Modifier.fillMaxSize()) {
                items(entries, key = { it.path }, contentType = { it.isDir }) { entry ->
                    val file = entry.file
                    val isSel = file in multi
                    ListItem(
                        leadingContent = {
                            Box(
                                Modifier.size(44.dp).clip(RoundedCornerShape(14.dp))
                                    .background(
                                        if (isSel) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.surfaceContainerHigh,
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (isSel) {
                                    Icon(Icons.Filled.Check, null, tint = MaterialTheme.colorScheme.onPrimary)
                                } else {
                                    Icon(
                                        painterResource(fileIconRes(entry.name, entry.isDir)), contentDescription = null,
                                        tint = if (entry.isDir) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(26.dp),
                                    )
                                }
                            }
                        },
                        headlineContent = { Text(entry.name, maxLines = 1) },
                        supportingContent = {
                            Text(entry.subtitle, style = MaterialTheme.typography.bodySmall)
                        },
                        trailingContent = {
                            IconButton(onClick = {
                                selected = file; renameText = entry.name
                                selectedSubtitle = entry.subtitle
                            }) {
                                Icon(Icons.Filled.MoreVert, contentDescription = "Actions")
                            }
                        },
                        modifier = Modifier.combinedClickable(
                            onClick = {
                                if (multi.isNotEmpty()) {
                                    multi = if (isSel) multi - file else multi + file
                                } else if (entry.isDir) {
                                    navigateTo(file)
                                } else {
                                    selectedSubtitle = entry.subtitle
                                    openFile(file)
                                }
                            },
                            onLongClick = { multi = if (isSel) multi - file else multi + file },
                        ),
                    )
                }
            } }
            }
        }
    }

    newFolderText?.let { text ->
        AlertDialog(
            onDismissRequest = { newFolderText = null },
            title = { Text("New folder") },
            text = {
                OutlinedTextField(
                    text, { newFolderText = it },
                    label = { Text("Folder name") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    enabled = text.isNotBlank(),
                    onClick = {
                        val ok = File(dir, text.trim()).mkdirs()
                        deps.showMessage(if (ok) "Folder created" else "Could not create folder")
                        newFolderText = null
                        refreshTick++
                    },
                ) { Text("Create") }
            },
            dismissButton = { TextButton(onClick = { newFolderText = null }) { Text("Cancel") } },
        )
    }

    confirmDelete?.let { files ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Delete ${files.size} item(s)?") },
            text = { Text(files.joinToString("\n") { it.name } + "\n\nThis cannot be undone.") },
            confirmButton = {
                Button(onClick = {
                    files.forEach { it.deleteRecursively() }
                    confirmDelete = null
                    multi = emptySet()
                    refreshTick++
                    deps.showMessage("Deleted")
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel") } },
        )
    }

    textPreview?.let { (name, text) ->
        AlertDialog(
            onDismissRequest = { textPreview = null },
            title = { Text(name, style = MaterialTheme.typography.titleSmall) },
            text = {
                Text(
                    text, fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.verticalScroll(rememberTopScrollState()),
                )
            },
            confirmButton = { TextButton(onClick = { textPreview = null }) { Text("Close") } },
        )
    }

    imagePreview?.let { file ->
        val bmp = remember(file) {
            try { android.graphics.BitmapFactory.decodeFile(file.absolutePath) } catch (e: Exception) { null }
        }
        AlertDialog(
            onDismissRequest = { imagePreview = null },
            title = { Text(file.name, style = MaterialTheme.typography.titleSmall) },
            text = {
                if (bmp != null) {
                    Image(
                        bitmap = bmp.asImageBitmap(), contentDescription = file.name,
                        modifier = Modifier.fillMaxWidth().height(320.dp),
                        contentScale = ContentScale.Fit,
                    )
                } else {
                    Text("Could not preview this image.")
                }
            },
            confirmButton = { TextButton(onClick = { imagePreview = null }) { Text("Close") } },
        )
    }

    selected?.let { file ->
        AlertDialog(
            onDismissRequest = { selected = null },
            title = { Text(file.name, style = MaterialTheme.typography.titleMedium) },
            text = {
                Column(Modifier.verticalScroll(rememberTopScrollState())) {
                    Text(
                        file.absolutePath + if (selectedSubtitle.isNotBlank()) "\n$selectedSubtitle" else "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    if (file.isDirectory) {
                        TextButton(onClick = { selected = null; openFile(file) }) { Text("Open folder") }
                    }
                    if (ZipTools.isArchive(file)) {
                        TextButton(onClick = { archive = file; selected = null }) { Text("View inside (no extract)") }
                        TextButton(onClick = {
                            selected = null
                            deps.jobs.run("Extract ${file.name}") { ctx ->
                                val dest = File(file.parentFile, file.nameWithoutExtension + "-extracted")
                                val n = ZipTools.extract(file, dest,
                                    progress = { d, t -> ctx.progress(d.toLong(), t.toLong(), "Extracting") },
                                    cancelled = { ctx.cancelled() })
                                refreshTick++
                                "Extracted $n files to ${dest.absolutePath}"
                            }
                        }) { Text("Extract all here") }
                    }
                    if (file.name.lowercase().endsWith(".apk")) {
                        TextButton(onClick = {
                            selected = null
                            try {
                                val uri = FileProvider.getUriForFile(
                                    context, context.packageName + ".files", file,
                                )
                                val intent = Intent(Intent.ACTION_VIEW).apply {
                                    setDataAndType(uri, "application/vnd.android.package-archive")
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                                context.startActivity(intent)
                            } catch (e: Exception) {
                                deps.showMessage("Install failed: ${e.message}")
                            }
                        }) { Text("Install APK on this phone") }
                        TextButton(onClick = {
                            selected = null
                            deps.jobs.run("Install ${file.name} on target") { ctx ->
                                deps.engine.installApk(ctx, file, "-r")
                            }
                        }) { Text("Install APK on target device") }
                    }
                    TextButton(onClick = { selected = null; openFile(file) }) { Text("Open / preview") }
                    TextButton(onClick = {
                        val cm = context.getSystemService(android.content.ClipboardManager::class.java)
                        cm?.setPrimaryClip(
                            android.content.ClipData.newPlainText("path", file.absolutePath),
                        )
                        selected = null
                        deps.showMessage("Path copied")
                    }) { Text("Copy path") }
                    TextButton(onClick = {
                        clipboard = listOf(file) to false
                        selected = null
                        deps.showMessage("Copied — go to a folder and Paste here")
                    }) { Text("Copy", maxLines = 1, softWrap = false) }
                    TextButton(onClick = {
                        clipboard = listOf(file) to true
                        selected = null
                        deps.showMessage("Move ready — go to a folder and Paste here")
                    }) { Text("Move", maxLines = 1, softWrap = false) }
                    TextButton(onClick = {
                        selected = null
                        deps.jobs.run("Compress ${file.name}") { ctx ->
                            val dest = File(file.parentFile, file.name + ".zip")
                            val n = ZipTools.compress(listOf(file), dest) { d, t ->
                                ctx.progress(d.toLong(), t.toLong(), "Compressing")
                            }
                            refreshTick++
                            "Compressed $n files to ${dest.name}"
                        }
                    }) { Text("Compress to zip") }
                    OutlinedTextField(
                        renameText, { renameText = it },
                        label = { Text("Rename to") }, singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    TextButton(
                        enabled = renameText.isNotBlank() && renameText != file.name,
                        onClick = {
                            val ok = file.renameTo(File(file.parentFile, renameText.trim()))
                            deps.showMessage(if (ok) "Renamed" else "Rename failed")
                            selected = null
                            refreshTick++
                        },
                    ) { Text("Rename") }
                    TextButton(onClick = { confirmDelete = listOf(file); selected = null }) {
                        Icon(Icons.Filled.Delete, null, tint = MaterialTheme.colorScheme.error)
                        Text(" Delete", color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { selected = null }) { Text("Close") } },
        )
    }
}

@Composable
private fun ArchiveScreen(deps: AppDeps, archive: File, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var prefix by remember { mutableStateOf("") }
    var entries by remember { mutableStateOf<List<ZipTools.ArchiveEntry>>(emptyList()) }
    var archiveLoading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    fun goPrefix(next: String) { prefix = next; entries = emptyList(); archiveLoading = true; error = null }
    var preview by remember { mutableStateOf<Pair<String, String>?>(null) }
    var selected by remember { mutableStateOf<ZipTools.ArchiveEntry?>(null) }
    var renameText by remember { mutableStateOf("") }
    var tick by remember { mutableIntStateOf(0) }
    var showAddPicker by remember { mutableStateOf(false) }
    val isZip = !archive.name.lowercase().let { it.endsWith(".tar") || it.endsWith(".tgz") || it.endsWith(".tar.gz") }

    LaunchedEffect(prefix, tick) {
        withContext(Dispatchers.IO) {
            try {
                val list = ZipTools.listArchive(archive, prefix)
                withContext(Dispatchers.Main) { entries = list; error = null; archiveLoading = false }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { error = e.message; archiveLoading = false }
            }
        }
    }

    // Device back inside an archive folder = one folder up; at the
    // archive root it leaves the archive (back to Storage folder).
    BackHandler {
        val parent = TargetFilesLogic.archiveParent(prefix)
        if (parent != null) goPrefix(parent) else onBack()
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp).padding(bottom = 130.dp)) {
        ScreenHeader(archive.name, onBack)
        Text("/$prefix", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.horizontalScroll(rememberTopScrollState())) {
            if (prefix.isNotEmpty()) {
                OutlinedButton(onClick = {
                    TargetFilesLogic.archiveParent(prefix)?.let { goPrefix(it) }
                }) { Text(".. Previous folder") }
                Spacer(Modifier.width(8.dp))
            }
            Button(onClick = {
                deps.jobs.run("Extract ${archive.name}") { ctx ->
                    val dest = File(archive.parentFile, archive.nameWithoutExtension + "-extracted")
                    val n = ZipTools.extract(archive, dest,
                        progress = { d, t -> ctx.progress(d.toLong(), t.toLong(), "Extracting") },
                        cancelled = { ctx.cancelled() })
                    "Extracted $n files to ${dest.absolutePath}"
                }
            }) { Text("Extract all") }
            if (isZip) {
                Spacer(Modifier.width(8.dp))
                OutlinedButton(onClick = { showAddPicker = true }) { Text("Add file") }
            }
        }
        Spacer(Modifier.height(8.dp))
        if (error != null) {
            Text("Could not read archive: $error", color = MaterialTheme.colorScheme.error)
        } else if (archiveLoading) {
            FolderSkeletonRows()
        } else {
            FastScrollLazy(Modifier.weight(1f), resetKey = archive.absolutePath + "|" + prefix) { fsState -> LazyColumn(state = fsState, modifier = Modifier.fillMaxSize()) {
                items(entries, key = { it.name }, contentType = { it.isDir }) { entry ->
                    val display = entry.name.removePrefix(prefix)
                    ListItem(
                        leadingContent = {
                            Icon(
                                painterResource(if (entry.isDir) R.drawable.ic_folder else fileIconRes(File(display))),
                                contentDescription = null,
                                tint = if (entry.isDir) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(28.dp),
                            )
                        },
                        headlineContent = { Text(display, maxLines = 1) },
                        supportingContent = { Text(if (entry.isDir) "Folder" else fmtSize(entry.size)) },
                        trailingContent = {
                            IconButton(onClick = { selected = entry; renameText = display }) {
                                Icon(Icons.Filled.MoreVert, contentDescription = "Actions")
                            }
                        },
                        modifier = Modifier.appClickable {
                            if (entry.isDir) {
                                goPrefix(entry.name.trimEnd('/') + "/")
                            } else {
                                scope.launch(Dispatchers.IO) {
                                    val text = ZipTools.previewEntry(archive, entry.name)
                                    withContext(Dispatchers.Main) { preview = entry.name to text }
                                }
                            }
                        },
                    )
                }
            } }
        }
        Text(
            "Viewing inside without extracting. Use the menu on a file to extract only that file.",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    if (showAddPicker) {
        InAppFilePicker("Pick file to add", emptyList(), onDismiss = { showAddPicker = false }) { file ->
            showAddPicker = false
            deps.jobs.run("Add to ${archive.name}") { ctx ->
                ctx.log("Adding ${file.name}…")
                ZipTools.editZip(archive, add = listOf(file to (prefix + file.name)))
                tick++
                "Added ${file.name}"
            }
        }
    }

    preview?.let { (name, text) ->
        AlertDialog(
            onDismissRequest = { preview = null },
            title = { Text(name, style = MaterialTheme.typography.titleSmall) },
            text = {
                Text(
                    text.take(8000),
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.verticalScroll(rememberTopScrollState()),
                )
            },
            confirmButton = { TextButton(onClick = { preview = null }) { Text("Close") } },
        )
    }

    selected?.let { entry ->
        AlertDialog(
            onDismissRequest = { selected = null },
            title = { Text(entry.name, style = MaterialTheme.typography.titleMedium) },
            text = {
                Column {
                    TextButton(onClick = {
                        val e = entry
                        selected = null
                        scope.launch(Dispatchers.IO) {
                            val text = ZipTools.previewEntry(archive, e.name)
                            withContext(Dispatchers.Main) { preview = e.name to text }
                        }
                    }) { Text("View without extracting") }
                    TextButton(onClick = {
                        val e = entry
                        selected = null
                        deps.jobs.run("Extract ${e.name}") { ctx ->
                            val dest = File(archive.parentFile, archive.nameWithoutExtension + "-extracted")
                            val n = ZipTools.extract(archive, dest, onlyPrefix = e.name.trimEnd('/'),
                                progress = { d, t -> ctx.progress(d.toLong(), t.toLong(), "Extracting") },
                                cancelled = { ctx.cancelled() })
                            "Extracted $n files to ${dest.absolutePath}"
                        }
                    }) { Text("Extract only this") }
                    if (isZip) {
                        OutlinedTextField(
                            renameText, { renameText = it },
                            label = { Text("Rename/move inside zip to") },
                            singleLine = true, modifier = Modifier.fillMaxWidth(),
                        )
                        TextButton(
                            enabled = renameText.isNotBlank(),
                            onClick = {
                                val e = entry
                                val newName = prefix + renameText.trim()
                                selected = null
                                deps.jobs.run("Rename in zip") { ctx ->
                                    ctx.log("Rewriting zip…")
                                    ZipTools.editZip(archive, rename = mapOf(e.name to newName))
                                    tick++
                                    "Renamed to $newName"
                                }
                            },
                        ) { Text("Rename / move in zip") }
                        TextButton(onClick = {
                            val e = entry
                            selected = null
                            deps.jobs.run("Delete from zip") { ctx ->
                                ctx.log("Rewriting zip…")
                                val del = if (e.isDir) {
                                    ZipTools.listArchive(archive, "")
                                        .map { it.name }
                                        .filter { it == e.name || it.startsWith(e.name.trimEnd('/') + "/") }
                                        .toSet()
                                } else setOf(e.name)
                                ZipTools.editZip(archive, delete = del)
                                tick++
                                "Deleted ${e.name} from zip"
                            }
                        }) {
                            Icon(Icons.Filled.Delete, null, tint = MaterialTheme.colorScheme.error)
                            Text(" Delete from zip", color = MaterialTheme.colorScheme.error)
                        }
                    } else {
                        Text("Tar archives are read/extract only.", style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { selected = null }) { Text("Close") } },
        )
    }
}

// ---------------- Console ----------------

@Composable
fun ConsoleScreen(deps: AppDeps) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val historyStore = remember {
        com.shivrajtode.superflasher.core.ConsoleHistoryStore(context)
    }
    var history by remember { mutableStateOf(historyStore.load()) }
    var command by remember { mutableStateOf("") }
    var section by remember { mutableStateOf("All") }
    var dangerConfirm by remember { mutableStateOf<String?>(null) }
    var showFilePicker by remember { mutableStateOf(false) }
    // 📎 picker appears automatically for every file-needing command.
    val fileNeed = com.shivrajtode.superflasher.core.ConsoleFileArg.detect(command)

    fun run(cmd: String, presetDanger: Boolean = false) {
        history = historyStore.record(cmd)
        if (presetDanger || ConsolePresets.isDangerCommand(cmd)) {
            dangerConfirm = cmd
        } else {
            deps.jobs.run("Console: $cmd") { ctx -> deps.engine.consoleCommand(ctx, cmd) }
        }
    }

    FastScrollColumn(Modifier.fillMaxSize(), resetKey = section) { Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 16.dp).padding(bottom = 130.dp)) {
        Text("Type commands", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text(
            "Advanced. Type a command starting with adb or fastboot. Example: adb shell getprop. Works on cable and on Wi-Fi.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(12.dp))
        // vc57: big command input grows downward (multiline) instead
        // of hiding half the command in a single-line field; one-tap
        // clear (✕) inside the field.
        OutlinedTextField(
            command, { command = it },
            label = { Text("Command") },
            placeholder = { Text("adb shell getprop") },
            singleLine = false,
            minLines = 1,
            maxLines = 6,
            trailingIcon = if (command.isNotEmpty()) {
                {
                    IconButton(onClick = { command = "" }) {
                        Icon(Icons.Filled.Close, contentDescription = "Clear command")
                    }
                }
            } else null,
            modifier = Modifier.fillMaxWidth(),
        )
        if (command.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = { command = "" },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Clear command") }
        }
        if (fileNeed != null) {
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = { showFilePicker = true },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("\uD83D\uDCCE ${fileNeed.label}") }
        }
        Spacer(Modifier.height(8.dp))
        Button(
            enabled = command.isNotBlank(),
            onClick = { run(command.trim()) },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Run") }
        if (history.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            ) {
                Text(
                    "Recent commands",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                TextButton(onClick = {
                    historyStore.clear()
                    history = emptyList()
                }) { Text("Clear history") }
            }
            Text(
                "Tap one to use it again.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            history.forEach { past ->
                ListItem(
                    headlineContent = {
                        Text(
                            past,
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    },
                    leadingContent = {
                        Icon(
                            painterResource(R.drawable.ic_terminal),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(24.dp),
                        )
                    },
                    trailingContent = {
                        IconButton(onClick = {
                            history = historyStore.remove(past)
                        }) {
                            Icon(Icons.Filled.Close, contentDescription = "Remove from history")
                        }
                    },
                    modifier = Modifier.appClickable { command = past },
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
            listOf("All", "ADB", "Fastboot").forEach { s ->
                FilterChip(
                    selected = section == s,
                    onClick = { section = s },
                    label = { Text(s) },
                )
            }
        }
        // Default All: ADB and Fastboot reference sections both visible
        // together (Field report: show fastboot examples too, not only getprop).
        val sections = when (section) {
            "ADB" -> listOf("ADB commands" to ConsolePresets.ADB)
            "Fastboot" -> listOf("Fastboot commands" to ConsolePresets.FASTBOOT)
            else -> listOf(
                "ADB commands" to ConsolePresets.ADB,
                "Fastboot commands" to ConsolePresets.FASTBOOT,
            )
        }
        sections.forEach { (sectionTitle, presets) ->
        Spacer(Modifier.height(8.dp))
        Text(
            sectionTitle,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
        )
        presets.forEach { preset ->
            val danger = preset.danger
            ListItem(
                headlineContent = {
                    Text(
                        preset.command,
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (danger) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurface,
                    )
                },
                supportingContent = {
                    Text(
                        preset.description,
                        color = if (danger) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                leadingContent = {
                    Icon(
                        painterResource(R.drawable.ic_terminal), contentDescription = null,
                        tint = if (danger) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(24.dp),
                    )
                },
                // Tap = run directly, except file-needing presets fill
                // the input so the \uD83D\uDCCE picker appears; danger
                // commands confirm once in run().
                modifier = Modifier.appClickable {
                    if (com.shivrajtode.superflasher.core.ConsoleFileArg
                            .detect(preset.command) != null) {
                        command = preset.command + " "
                    } else {
                        run(preset.command, preset.danger)
                    }
                },
            )
        }
        }
        Text(
            "Tap a command to run it directly. Red danger commands ask once before running.",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.padding(top = 8.dp),
        )
    } }

    if (showFilePicker && fileNeed != null) {
        InAppFilePicker(fileNeed.label, fileNeed.extensions,
            onDismiss = { showFilePicker = false }) { file ->
            showFilePicker = false
            command = com.shivrajtode.superflasher.core.ConsoleFileArg
                .insert(command, file.absolutePath)
        }
    }

    dangerConfirm?.let { cmd ->
        AlertDialog(
            onDismissRequest = { dangerConfirm = null },
            title = { Text("Danger command", color = MaterialTheme.colorScheme.error) },
            text = {
                Text("This can wipe, lock, or change slots on the target:\n\n$cmd\n\nRun it only if you are sure.")
            },
            confirmButton = {
                Button(onClick = {
                    dangerConfirm = null
                    deps.jobs.run("Console: $cmd") { ctx -> deps.engine.consoleCommand(ctx, cmd) }
                }) { Text("Run anyway") }
            },
            dismissButton = { TextButton(onClick = { dangerConfirm = null }) { Text("Cancel") } },
        )
    }
}

// ---------------- Settings ----------------

@Composable
fun SettingsScreen(
    deps: AppDeps,
    settings: AppSettings,
    update: ((AppSettings) -> AppSettings) -> Unit,
    mode: Mode,
    onOpenAbout: () -> Unit,
    onOpenSetup: () -> Unit,
    onQuit: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    var logView by remember { mutableStateOf<Pair<String, String>?>(null) }
    var showLogs by remember { mutableStateOf(false) }
    var showQuit by remember { mutableStateOf(false) }

    FastScrollColumn(Modifier.fillMaxSize()) { Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 16.dp).padding(bottom = 130.dp)) {
        Text("Settings", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        val cardItemColors = ListItemDefaults.colors(containerColor = Color.Transparent)
        AppCard(Modifier.fillMaxWidth(), onClick = {
            deps.jobs.run("Doctor") { ctx -> deps.engine.doctor(ctx, mode) }
        }) {
            ListItem(
                headlineContent = { Text("Rescue Doctor") },
                supportingContent = { Text("Check mode, USB, Shizuku/root, storage") },
                leadingContent = { Icon(Icons.Filled.Info, null) },
                colors = cardItemColors,
            )
        }
        Spacer(Modifier.height(8.dp))
        AppCard(Modifier.fillMaxWidth(), onClick = { showLogs = true }) {
            ListItem(
                headlineContent = { Text("Saved logs") },
                supportingContent = { Text("View and copy past job logs") },
                leadingContent = {
                    Icon(painterResource(R.drawable.ic_text), null, modifier = Modifier.size(24.dp))
                },
                colors = cardItemColors,
            )
        }
        Spacer(Modifier.height(16.dp))
        Text("Behaviour", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        @Composable
        fun toggle(title: String, sub: String, value: Boolean, set: (Boolean) -> Unit) {
            ListItem(
                headlineContent = { Text(title) },
                supportingContent = { Text(sub) },
                trailingContent = { AppSwitch(value, set) },
            )
        }
        toggle("Auto-fix connection", "Try to recover dropped USB links", settings.autoFix) { v -> update { it.copy(autoFix = v) } }
        toggle("Keep screen on", "While the app is open", settings.keepScreenOn) { v -> update { it.copy(keepScreenOn = v) } }
        toggle("Device auto-check", "Refresh device status automatically", settings.deviceAutoCheck) { v -> update { it.copy(deviceAutoCheck = v) } }
        toggle("Blur effects", "Blur behind popups. Turn off if the app feels slow or crashes on your phone", settings.blurEnabled) { v -> update { it.copy(blurEnabled = v) } }

        Spacer(Modifier.height(12.dp))
        Text("Theme", style = MaterialTheme.typography.labelSmall)
        Spacer(Modifier.height(8.dp))
        val themeOptions = listOf(
            ThemeMode.SYSTEM to "System",
            ThemeMode.LIGHT to "White",
            ThemeMode.DARK to "Black",
            ThemeMode.AMOLED to "AMOLED",
        )
        Row(Modifier.horizontalScroll(rememberTopScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            themeOptions.forEach { (modeValue, label) ->
                FilterChip(
                    selected = settings.themeMode == modeValue,
                    onClick = { update { it.copy(themeMode = modeValue) } },
                    label = { Text(label, style = MaterialTheme.typography.labelSmall, maxLines = 1) },
                    modifier = Modifier.height(32.dp),
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        ListItem(
            headlineContent = { Text("Setup & permissions") },
            supportingContent = { Text("Files access, notifications, background") },
            leadingContent = { Icon(Icons.Filled.Check, null) },
            modifier = Modifier.appClickable(onClick = onOpenSetup),
        )
        ListItem(
            headlineContent = { Text("Check for updates") },
            supportingContent = { Text("Beta testing phase · inbuilt update from GitHub Releases") },
            leadingContent = { Icon(Icons.Filled.Refresh, null) },
            modifier = Modifier.appClickable(onClick = { UpdateUiState.requestManualCheck() }),
        )
        ListItem(
            headlineContent = { Text("About") },
            supportingContent = { Text("Developer, links, Buy Me a Coffee") },
            leadingContent = {
                Icon(painterResource(R.drawable.ic_phone), null, modifier = Modifier.size(24.dp))
            },
            modifier = Modifier.appClickable(onClick = onOpenAbout),
        )
        Spacer(Modifier.height(16.dp))
        OutlinedButton(onClick = { showQuit = true }, modifier = Modifier.fillMaxWidth()) {
            Text("Quit completely", color = MaterialTheme.colorScheme.error)
        }
        Spacer(Modifier.height(24.dp))
    } }

    if (showQuit) {
        AlertDialog(
            properties = DialogProperties(usePlatformDefaultWidth = false),
            onDismissRequest = { showQuit = false },
            title = {
                // Use the dialog window so blur covers the entire activity, including the tab bar.
                val window = (LocalView.current.parent as? DialogWindowProvider)?.window
                LaunchedEffect(window) {
                    if (window == null) return@LaunchedEffect
                    window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && window.windowManager.isCrossWindowBlurEnabled) {
                        window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                        window.attributes = window.attributes.apply { setBlurBehindRadius(80) }
                        window.setDimAmount(0.35f)
                    } else {
                        window.setDimAmount(0.7f)
                    }
                }
                Text("Quit completely?")
            },
            text = { Text("The app will close.") },
            dismissButton = { TextButton(onClick = { showQuit = false }) { Text("Cancel") } },
            confirmButton = {
                TextButton(onClick = onQuit) { Text("Quit", color = MaterialTheme.colorScheme.error) }
            },
        )
    }

    if (showLogs) {
        val logs = deps.jobs.savedLogs()
        AlertDialog(
            onDismissRequest = { showLogs = false },
            title = { Text("Saved logs") },
            text = {
                if (logs.isEmpty()) {
                    Text("No saved logs yet.")
                } else {
                    FastScrollLazy { fsState -> LazyColumn(state = fsState) {
                        items(logs, key = { it.absolutePath }) { file ->
                            ListItem(
                                headlineContent = { Text(file.name, style = MaterialTheme.typography.bodySmall) },
                                modifier = Modifier.appClickable {
                                    logView = file.name to try { file.readText() } catch (e: Exception) { "Could not read log" }
                                    showLogs = false
                                },
                            )
                        }
                    } }
                }
            },
            confirmButton = { TextButton(onClick = { showLogs = false }) { Text("Close") } },
        )
    }

    logView?.let { (name, text) ->
        AlertDialog(
            onDismissRequest = { logView = null },
            title = { Text(name, style = MaterialTheme.typography.titleSmall) },
            text = {
                Text(
                    text.take(12000),
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.verticalScroll(rememberTopScrollState()),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    clipboard.setText(AnnotatedString(text))
                    deps.showMessage("Log copied")
                }) { Text("Copy log") }
            },
            dismissButton = { TextButton(onClick = { logView = null }) { Text("Close") } },
        )
    }
}
