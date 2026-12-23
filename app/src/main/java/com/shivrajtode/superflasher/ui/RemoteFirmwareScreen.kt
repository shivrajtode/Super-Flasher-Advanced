package com.shivrajtode.superflasher.ui

import android.content.Intent
import android.os.Environment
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.shivrajtode.superflasher.core.RemoteFirmware
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Firmware Extractor: paste a ROM zip / OTA / payload.bin link, pick
 * partitions (boot, system, vbmeta...), only those bytes download.
 * Files save straight to Download/SuperFlasher/ and the saved path is
 * shown with Share / Copy path.
 */
@Composable
fun RemoteFirmwareScreen(deps: AppDeps, onBack: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var url by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var listing by remember { mutableStateOf<RemoteFirmware.Listing?>(null) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var savedFiles by remember { mutableStateOf<List<File>>(emptyList()) }

    val destDir = remember {
        File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "SuperFlasher",
        )
    }

    fun inspect() {
        val link = url.trim()
        if (link.isBlank()) {
            error = "Paste the direct download link of the firmware zip first."
            return
        }
        loading = true
        error = null
        listing = null
        selected = emptySet()
        savedFiles = emptyList()
        scope.launch(Dispatchers.IO) {
            try {
                val found = RemoteFirmware.inspect(link)
                withContext(Dispatchers.Main) {
                    listing = found
                    loading = false
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    error = e.message ?: "Could not read this link"
                    loading = false
                }
            }
        }
    }

    fun startExtract() {
        val current = listing ?: return
        val dests = mutableListOf<File>()
        deps.jobs.run(
            "Extract firmware",
            onSuccess = { savedFiles = dests.toList() },
        ) { ctx ->
            destDir.mkdirs()
            val startedAt = System.currentTimeMillis()
            fun speedLabel(done: Long, total: Long, name: String): String {
                val secs = ((System.currentTimeMillis() - startedAt) / 1000.0).coerceAtLeast(0.1)
                val mbps = done / 1_048_576.0 / secs
                return String.format(
                    Locale.US, "%s · %.1f MB / %.1f MB · %.1f MB/s",
                    name, done / 1_048_576.0, total / 1_048_576.0, mbps,
                )
            }
            when (current) {
                is RemoteFirmware.PayloadListing -> {
                    val parts = current.manifest.partitions.filter { it.name in selected }
                    val totalDownload = parts.sumOf { it.downloadBytes }.coerceAtLeast(1)
                    val baseDone = AtomicLong(0)
                    ctx.log(
                        "Firmware is ${fmtSize(current.totalSize)} — downloading only " +
                            "${fmtSize(totalDownload)} for ${parts.size} partition(s).",
                    )
                    for (part in parts) {
                        val dest = File(destDir, RemoteFirmware.outputName(part.name, true))
                        val partBase = baseDone.get()
                        RemoteFirmware.extractPartition(
                            current, part, dest,
                            onDownloaded = { doneInPart ->
                                val done = partBase + doneInPart
                                ctx.progress(
                                    done.coerceAtMost(totalDownload), totalDownload,
                                    speedLabel(done, totalDownload, "${part.name}.img"),
                                )
                            },
                            cancelled = { ctx.cancelled() },
                        )
                        baseDone.addAndGet(part.downloadBytes)
                        dests += dest
                        ctx.log("Saved: ${dest.absolutePath} (${fmtSize(dest.length())})")
                    }
                }
                is RemoteFirmware.ZipListing -> {
                    val chosen = current.entries.filter { it.name in selected }
                    val totalDownload = chosen.sumOf { it.compressedSize }.coerceAtLeast(1)
                    val baseDone = AtomicLong(0)
                    ctx.log(
                        "Firmware is ${fmtSize(current.totalSize)} — downloading only " +
                            "${fmtSize(totalDownload)} for ${chosen.size} file(s).",
                    )
                    for (entry in chosen) {
                        val dest = File(destDir, RemoteFirmware.outputName(entry.name, false))
                        val partBase = baseDone.get()
                        val inEntry = AtomicLong(0)
                        RemoteFirmware.extractZipEntry(
                            current, entry, dest,
                            onDownloaded = { delta ->
                                val done = partBase + inEntry.addAndGet(delta)
                                ctx.progress(
                                    done.coerceAtMost(totalDownload), totalDownload,
                                    speedLabel(done, totalDownload, dest.name),
                                )
                            },
                            cancelled = { ctx.cancelled() },
                        )
                        baseDone.addAndGet(entry.compressedSize)
                        dests += dest
                        ctx.log("Saved: ${dest.absolutePath} (${fmtSize(dest.length())})")
                    }
                }
            }
            "Saved to ${destDir.absolutePath}: " +
                dests.joinToString { it.name }
        }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp).padding(bottom = 130.dp)) {
        ScreenHeader("Firmware Extractor", onBack)
        Text(
            "Paste a firmware ZIP / OTA / payload.bin link. Pick boot, system or any " +
                "partition — only that part downloads, not the full ROM. " +
                "Files save to Download/SuperFlasher/.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = url,
            onValueChange = { url = it },
            label = { Text("Firmware download link") },
            placeholder = { Text("https://…/rom.zip") },
            singleLine = false,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        Row {
            OutlinedButton(onClick = {
                clipboard.getText()?.text?.let { url = it.trim() }
            }) { Text("Paste") }
            Spacer(Modifier.width(10.dp))
            Button(
                onClick = { inspect() },
                enabled = !loading,
                modifier = Modifier.weight(1f),
            ) { Text(if (loading) "Reading link…" else "List partitions") }
        }
        Spacer(Modifier.height(12.dp))

        if (savedFiles.isNotEmpty()) {
            Card(
                Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                ),
            
                elevation = CardDefaults.cardElevation(defaultElevation = appCardElevation()),
                border = appCardBorder(),
            ) {
                Column(Modifier.padding(14.dp)) {
                    Text("Saved in Download/SuperFlasher/", fontWeight = FontWeight.SemiBold)
                    savedFiles.forEach { file ->
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "${file.name} (${fmtSize(file.length())})",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            file.absolutePath,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row {
                            OutlinedButton(onClick = {
                                try {
                                    val uri = FileProvider.getUriForFile(
                                        context, context.packageName + ".files", file,
                                    )
                                    val intent = Intent(Intent.ACTION_SEND).apply {
                                        type = "application/octet-stream"
                                        putExtra(Intent.EXTRA_STREAM, uri)
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    context.startActivity(
                                        Intent.createChooser(intent, "Share ${file.name}"),
                                    )
                                } catch (e: Exception) {
                                    deps.showMessage("Share failed: ${e.message}")
                                }
                            }) {
                                Icon(Icons.Filled.Share, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Share")
                            }
                            Spacer(Modifier.width(10.dp))
                            OutlinedButton(onClick = {
                                clipboard.setText(AnnotatedString(file.absolutePath))
                                deps.showMessage("Path copied")
                            }) { Text("Copy path") }
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }

        when {
            loading -> Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(24.dp))
                Spacer(Modifier.width(10.dp))
                Text("Reading firmware directory (small download only)…")
            }
            error != null -> Text(error!!, color = MaterialTheme.colorScheme.error)
            listing is RemoteFirmware.PayloadListing -> {
                val current = listing as RemoteFirmware.PayloadListing
                Text(
                    "${current.manifest.partitions.size} partitions · firmware " +
                        fmtSize(current.totalSize) +
                        if (current.insideZip) " · payload.bin inside OTA zip" else " · payload.bin",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.height(8.dp))
                FastScrollLazy(Modifier.weight(1f), resetKey = url) { fsState ->
                    LazyColumn(state = fsState, modifier = Modifier.fillMaxSize()) {
                        items(current.manifest.partitions, key = { it.name }) { part ->
                            ListItem(
                                leadingContent = {
                                    Checkbox(
                                        checked = part.name in selected,
                                        onCheckedChange = { checked ->
                                            selected =
                                                if (checked) selected + part.name
                                                else selected - part.name
                                        },
                                        enabled = part.supported,
                                    )
                                },
                                headlineContent = {
                                    Text("${part.name}.img", fontWeight = FontWeight.SemiBold)
                                },
                                supportingContent = {
                                    Text(
                                        "${fmtSize(part.sizeBytes)} · downloads " +
                                            fmtSize(part.downloadBytes) +
                                            if (part.supported) "" else
                                                " · unsupported: ${part.unsupportedOps.joinToString()}",
                                        color = if (part.supported) {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        } else {
                                            MaterialTheme.colorScheme.error
                                        },
                                    )
                                },
                                modifier = Modifier.appClickable(enabled = part.supported) {
                                    selected =
                                        if (part.name in selected) selected - part.name
                                        else selected + part.name
                                },
                            )
                        }
                    }
                }
            }
            listing is RemoteFirmware.ZipListing -> {
                val current = listing as RemoteFirmware.ZipListing
                Text(
                    "${current.entries.size} files · firmware ${fmtSize(current.totalSize)}",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                current.note?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Spacer(Modifier.height(8.dp))
                FastScrollLazy(Modifier.weight(1f), resetKey = url) { fsState ->
                    LazyColumn(state = fsState, modifier = Modifier.fillMaxSize()) {
                        items(current.entries, key = { it.name }) { entry ->
                            ListItem(
                                leadingContent = {
                                    Checkbox(
                                        checked = entry.name in selected,
                                        onCheckedChange = { checked ->
                                            selected =
                                                if (checked) selected + entry.name
                                                else selected - entry.name
                                        },
                                    )
                                },
                                headlineContent = {
                                    Text(entry.name, fontWeight = FontWeight.SemiBold)
                                },
                                supportingContent = {
                                    Text(
                                        "${fmtSize(entry.size)} · downloads " +
                                            fmtSize(entry.compressedSize),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                },
                                modifier = Modifier.appClickable {
                                    selected =
                                        if (entry.name in selected) selected - entry.name
                                        else selected + entry.name
                                },
                            )
                        }
                    }
                }
            }
            else -> Text(
                "No link read yet. Works with OTA zips (payload.bin), plain firmware " +
                    "zips with .img files, and direct payload.bin links.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (listing != null) {
            Spacer(Modifier.height(8.dp))
            Button(
                enabled = selected.isNotEmpty(),
                onClick = { startExtract() },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    "Extract selected (${selected.size}) to Download/SuperFlasher",
                )
            }
        }
    }
}
