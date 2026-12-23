package com.shivrajtode.superflasher.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import android.os.Build
import android.os.Environment
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.shivrajtode.superflasher.R
import com.shivrajtode.superflasher.core.FolderNavState
import com.shivrajtode.superflasher.core.PickerLogic
import com.shivrajtode.superflasher.core.StorageEntry
import com.shivrajtode.superflasher.core.StorageLoader
import com.shivrajtode.superflasher.core.PickerSort
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Real Material-style icon resource for a file, by type/extension. */
fun fileIconRes(file: File): Int = fileIconRes(file.name, file.isDirectory)

/** Icon from name only — no disk IO, safe in composition. */
fun fileIconRes(name: String, isDir: Boolean): Int {
    if (isDir) return R.drawable.ic_folder
    val n = name.lowercase()
    return when {
        n.endsWith(".apk") -> R.drawable.ic_apk
        n.endsWith(".zip") || n.endsWith(".jar") || n.endsWith(".tar") ||
            n.endsWith(".tgz") || n.endsWith(".tar.gz") || n.endsWith(".gz") ||
            n.endsWith(".xz") || n.endsWith(".7z") || n.endsWith(".rar") -> R.drawable.ic_archive
        n.endsWith(".img") || n.endsWith(".bin") || n.endsWith(".mbn") ||
            n.endsWith(".elf") -> R.drawable.ic_storage
        n.endsWith(".png") || n.endsWith(".jpg") || n.endsWith(".jpeg") ||
            n.endsWith(".webp") || n.endsWith(".gif") || n.endsWith(".bmp") -> R.drawable.ic_image
        n.endsWith(".mp3") || n.endsWith(".wav") || n.endsWith(".ogg") ||
            n.endsWith(".flac") || n.endsWith(".m4a") -> R.drawable.ic_audio
        n.endsWith(".mp4") || n.endsWith(".mkv") || n.endsWith(".webm") ||
            n.endsWith(".avi") -> R.drawable.ic_video
        n.endsWith(".txt") || n.endsWith(".md") || n.endsWith(".log") ||
            n.endsWith(".json") || n.endsWith(".xml") || n.endsWith(".prop") ||
            n.endsWith(".sh") || n.endsWith(".py") || n.endsWith(".kt") -> R.drawable.ic_text
        else -> R.drawable.ic_file
    }
}

private val dateFormat = ThreadLocal.withInitial {
    SimpleDateFormat("dd MMM yyyy, HH:mm", Locale.getDefault())
}
fun fmtDate(millis: Long): String = dateFormat.get()!!.format(Date(millis))

/**
 * In-app file picker: browse storage like a file manager, matching files
 * highlighted, others dimmed. Used for sideload/flash/GSI/install/push.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InAppFilePicker(
    title: String,
    extensions: List<String>,
    onDismiss: () -> Unit,
    onPick: (File) -> Unit,
) {
    val root = remember { Environment.getExternalStorageDirectory() }
    var dir by remember { mutableStateOf(root) }
    var query by remember { mutableStateOf("") }
    var sort by remember { mutableStateOf(PickerSort.NAME) }
    val hasAccess = if (Build.VERSION.SDK_INT >= 30) {
        Environment.isExternalStorageManager()
    } else {
        root.canRead()
    }
    val entryCache = remember { mutableMapOf<String, List<StorageEntry>>() }
    var nav by remember {
        mutableStateOf(FolderNavState<StorageEntry>(root.absolutePath, loading = true))
    }
    // Folder-change animation direction: deeper = slide forward,
    // shallower (back) = slide back. Navigation itself stays instant
    // (vc21 lesson): header/path/back row swap same-frame, only the
    // list area animates, never stale rows under the new title.
    var navForward by remember { mutableStateOf(true) }
    var refreshTick by remember { mutableIntStateOf(0) }
    var pullRefreshing by remember { mutableStateOf(false) }
    // vc29 glitch fix: ONE list is ever composed. Folder change animates
    // the whole container (fade + small slide, clipped); the old
    // AnimatedContent + per-item placement kept old and new rows on
    // screen together, ghosting double text/icons.
    val listAnim = remember { Animatable(1f) }
    fun navigateTo(target: File) {
        if (target.absolutePath == dir.absolutePath) return
        navForward = target.absolutePath.count { it == '/' } >=
            dir.absolutePath.count { it == '/' }
        dir = target; query = ""
        nav = nav.navigate(target.absolutePath, entryCache[target.absolutePath])
    }
    LaunchedEffect(dir.absolutePath) {
        listAnim.snapTo(0f)
        listAnim.animateTo(1f, tween(180))
    }
    LaunchedEffect(dir, refreshTick) {
        // Fast taps cancel the previous load (LaunchedEffect), and
        // FolderNavState.accept drops results for folders already left.
        if (refreshTick > 0) entryCache.remove(dir.absolutePath)
        val cached = entryCache[dir.absolutePath]
        if (cached != null) {
            nav = nav.accept(dir.absolutePath, cached)
        } else {
            val target = dir
            val loaded = withContext(Dispatchers.IO) {
                StorageLoader.load(target, "", PickerSort.NAME, true, ::fmtSize, ::fmtDate)
            }
            entryCache[target.absolutePath] = loaded
            nav = nav.accept(target.absolutePath, loaded)
        }
        pullRefreshing = false
    }
    val files = remember(nav.entries, query, sort) {
        PickerLogic.filterEntries(nav.entries, query, sort, showHidden = true)
    }
    val quick = remember {
        listOf("Download", "Documents", "DCIM", "Pictures").map { File(root, it) }.filter { it.isDirectory }
    }

    val pickerParent = com.shivrajtode.superflasher.engine.TargetFilesLogic
        .localParent(dir.absolutePath, root.absolutePath)
    Dialog(
        // Device back inside a folder = one folder up; only at the storage
        // root does back close the picker.
        onDismissRequest = {
            if (pickerParent != null) navigateTo(File(pickerParent)) else onDismiss()
        },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        var sheetVisible by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { sheetVisible = true }
        AnimatedVisibility(
            visible = sheetVisible,
            enter = fadeIn(tween(180)) + slideInVertically(tween(220)) { it / 14 } +
                scaleIn(tween(220), initialScale = 0.97f),
            exit = fadeOut(tween(140)),
        ) {
        Surface(
            Modifier.fillMaxSize().padding(12.dp),
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surface,
        ) {
            BackHandler(enabled = pickerParent != null) {
                pickerParent?.let { navigateTo(File(it)) }
            }
            Column(Modifier.fillMaxSize().padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (dir.absolutePath != root.absolutePath) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Up",
                            modifier = Modifier.size(40.dp).clip(CircleShape)
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                .appClickable { navigateTo(dir.parentFile ?: root) }
                                .padding(8.dp),
                        )
                        Spacer(Modifier.width(10.dp))
                    }
                    Column(Modifier.weight(1f)) {
                        Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Text(
                            dir.absolutePath,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                    Icon(
                        Icons.Filled.Close, contentDescription = "Close",
                        modifier = Modifier.size(40.dp).clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                            .appClickable(onClick = onDismiss)
                            .padding(8.dp),
                    )
                }
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    query, { query = it },
                    label = { Text("Search in this folder") },
                    leadingIcon = { Icon(Icons.Filled.Search, null) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Row(Modifier.horizontalScroll(rememberTopScrollState())) {
                    FilterChip(
                        selected = dir.absolutePath == root.absolutePath,
                        onClick = { navigateTo(root) },
                        label = { Text("Storage") },
                    )
                    quick.forEach { q ->
                        Spacer(Modifier.width(8.dp))
                        FilterChip(
                            selected = dir.absolutePath == q.absolutePath,
                            onClick = { navigateTo(q) },
                            label = { Text(q.name) },
                        )
                    }
                    Spacer(Modifier.width(16.dp))
                    PickerSort.entries.forEach { s ->
                        FilterChip(
                            selected = sort == s,
                            onClick = { sort = s },
                            label = { Text(s.name.lowercase().replaceFirstChar { it.uppercase() }) },
                        )
                        Spacer(Modifier.width(8.dp))
                    }
                }
                if (extensions.isNotEmpty()) {
                    Text(
                        "Looking for: " + extensions.joinToString(", "),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(vertical = 6.dp),
                    )
                }
                if (!hasAccess) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                    
                        elevation = CardDefaults.cardElevation(defaultElevation = appCardElevation()),
                        border = appCardBorder(),
                    ) {
                        Text(
                            "All-files access is off, so some folders may look empty. Grant it in Storage tab > Grant access, then come back.",
                            Modifier.padding(14.dp),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
                if (pickerParent != null) {
                    ListItem(
                        leadingContent = {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Previous folder",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(30.dp),
                            )
                        },
                        headlineContent = { Text("..", fontWeight = FontWeight.SemiBold) },
                        supportingContent = {
                            Text("Previous folder · $pickerParent", style = MaterialTheme.typography.bodySmall, maxLines = 1)
                        },
                        modifier = Modifier.appClickable { navigateTo(File(pickerParent)) },
                    )
                }
                Box(
                    Modifier.weight(1f).fillMaxWidth().clipToBounds()
                        .graphicsLayer {
                            alpha = listAnim.value
                            translationX = (1f - listAnim.value) *
                                (if (navForward) 56f else -56f)
                        },
                ) {
                PullToRefreshBox(
                    isRefreshing = pullRefreshing,
                    onRefresh = {
                        if (!pullRefreshing) {
                            pullRefreshing = true
                            refreshTick++
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                ) {
                    FastScrollLazy(resetKey = dir.absolutePath + "|" + query + "|" + sort) { fsState -> LazyColumn(state = fsState, modifier = Modifier.fillMaxSize()) {
                        if (nav.loading) {
                            item(key = "__skeleton") { FolderSkeletonRows() }
                        } else if (files.isEmpty()) {
                            item(key = "__empty") {
                                Text(
                                    "Nothing here. Pull down to refresh, or try another folder above.",
                                    Modifier.padding(top = 24.dp),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        if (!nav.loading && files.isNotEmpty()) {
                        items(files, key = { it.path }, contentType = { it.isDir }) { entry ->
                            val file = entry.file
                            val match = entry.isDir || extensions.isEmpty() || extensions.any { entry.name.lowercase().endsWith(it.lowercase()) }
                            ListItem(
                                leadingContent = {
                                    Icon(
                                        painterResource(fileIconRes(entry.name, entry.isDir)),
                                        contentDescription = null,
                                        tint = if (entry.isDir) MaterialTheme.colorScheme.primary
                                        else if (match) MaterialTheme.colorScheme.tertiary
                                        else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(30.dp),
                                    )
                                },
                                headlineContent = {
                                    Text(
                                        entry.name,
                                        fontWeight = if (match && !entry.isDir) FontWeight.SemiBold else FontWeight.Normal,
                                        maxLines = 1,
                                    )
                                },
                                supportingContent = {
                                    Text(
                                        entry.subtitle,
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                },
                                modifier = Modifier
                                    .alpha(if (match) 1f else 0.45f)
                                    .appClickable(enabled = entry.isDir || match) {
                                        if (entry.isDir) {
                                            navigateTo(file)
                                        } else {
                                            onPick(file)
                                        }
                                    },
                            )
                        }
                        }
                    } }
                }
                }
                TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) {
                    Text("Cancel")
                }
            }
        }
        }
    }
}
