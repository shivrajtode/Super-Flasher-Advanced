package com.shivrajtode.superflasher.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.background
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
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.shivrajtode.superflasher.core.HostApp
import com.shivrajtode.superflasher.core.InstalledApps
import com.shivrajtode.superflasher.core.MultiInstall
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Pick apps installed on THIS device (multi-select) to install on the target. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InstalledAppsPicker(
    onDismiss: () -> Unit,
    onInstall: (List<HostApp>) -> Unit,
) {
    val context = LocalContext.current
    var query by remember { mutableStateOf("") }
    var showSystem by remember { mutableStateOf(false) }
    var refreshTick by remember { mutableIntStateOf(0) }
    var pullRefreshing by remember { mutableStateOf(false) }
    // Selection is by package name and lives outside the filtered list:
    // searching / toggling system apps / pull-refresh never drops it.
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    val appsState = produceState<List<HostApp>?>(initialValue = null, refreshTick) {
        value = withContext(Dispatchers.IO) {
            try { InstalledApps.list(context) } catch (e: Exception) { emptyList() }
        }
        pullRefreshing = false
    }
    val apps = appsState.value
    val shown = remember(apps, query, showSystem) {
        apps?.let { InstalledApps.filter(it, query, showSystem) } ?: emptyList()
    }
    val selectedApps = remember(apps, selected) {
        apps?.let { MultiInstall.selectedApps(it, selected) } ?: emptyList()
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        androidx.compose.material3.Surface(
            modifier = Modifier.fillMaxSize().padding(12.dp),
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surface,
        ) {
            Column(Modifier.fillMaxSize().padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "From installed apps",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            "Apps on this device. Tick apps, then tap Install below.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = onDismiss) { Text("Close") }
                }
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    query, { query = it },
                    label = { Text("Search apps") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Show system apps", Modifier.weight(1f))
                    Switch(showSystem, { showSystem = it })
                }
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = { selected = MultiInstall.selectShown(selected, shown) },
                        enabled = shown.isNotEmpty(),
                    ) { Text("Select all shown") }
                    Spacer(Modifier.weight(1f))
                    if (selected.isNotEmpty()) {
                        Text(
                            "${selected.size} selected",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TextButton(onClick = { selected = emptySet() }) { Text("Clear") }
                    }
                }
                Box(Modifier.fillMaxSize()) {
                when {
                    apps == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator()
                            Spacer(Modifier.height(10.dp))
                            Text("Loading installed apps…")
                        }
                    }
                    shown.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            if (apps.isEmpty()) "No installed apps found on this device."
                            else "No apps match your search.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    else -> PullToRefreshBox(
                        isRefreshing = pullRefreshing,
                        onRefresh = {
                            if (!pullRefreshing) { pullRefreshing = true; refreshTick++ }
                        },
                        modifier = Modifier.fillMaxSize(),
                    ) {
                    FastScrollLazy(resetKey = query + "|" + showSystem) { fsState -> LazyColumn(state = fsState, modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                        // Room so the floating Install pill never hides a row.
                        contentPadding = PaddingValues(bottom = if (selectedApps.isEmpty()) 8.dp else 92.dp),
                    ) {
                        items(shown, key = { it.packageName }) { app ->
                            HostAppRow(
                                app,
                                checked = app.packageName in selected,
                            ) { selected = MultiInstall.toggle(selected, app.packageName) }
                        }
                    } }
                    }
                }
                // Floating bottom Install pill (Restore-button style):
                // appears as soon as one app is ticked.
                androidx.compose.animation.AnimatedVisibility(
                    visible = selectedApps.isNotEmpty(),
                    enter = fadeIn() + slideInVertically { it / 2 },
                    exit = fadeOut() + slideOutVertically { it / 2 },
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp),
                ) {
                    Button(
                        onClick = { onInstall(selectedApps) },
                        shape = RoundedCornerShape(50),
                        modifier = Modifier.height(56.dp),
                        contentPadding = PaddingValues(horizontal = 28.dp),
                    ) {
                        Text(
                            MultiInstall.pillLabel(selectedApps) { fmtSize(it) },
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
                }
            }
        }
    }
}

@Composable
private fun HostAppRow(app: HostApp, checked: Boolean, onClick: () -> Unit) {
    val context = LocalContext.current
    val iconState = produceState<Bitmap?>(initialValue = null, app.packageName) {
        value = withContext(Dispatchers.IO) {
            try {
                val drawable = context.packageManager.getApplicationIcon(app.packageName)
                val size = 96
                val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bmp)
                drawable.setBounds(0, 0, size, size)
                drawable.draw(canvas)
                bmp
            } catch (e: Exception) {
                null
            }
        }
    }
    Row(
        Modifier.fillMaxWidth()
            .background(
                if (checked) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                else MaterialTheme.colorScheme.surface,
                RoundedCornerShape(12.dp),
            )
            .clickable { onClick() }
            .padding(horizontal = 4.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Small tick box at the left of every app; row tap toggles too.
        Checkbox(checked = checked, onCheckedChange = null) // row tap toggles once (vc44 double-toggle fix)

        val bmp = iconState.value
        if (bmp != null) {
            Image(bmp.asImageBitmap(), contentDescription = null, modifier = Modifier.size(44.dp))
        } else {
            Box(Modifier.size(44.dp))
        }
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(
                app.name,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                app.packageName,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                buildString {
                    if (app.versionName.isNotBlank()) append("v${app.versionName} · ")
                    append(fmtSize(app.sizeBytes))
                    if (app.isSplit) append(" · ${app.apkPaths.size} parts (split APK)")
                    if (app.isSystem) append(" · system")
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
