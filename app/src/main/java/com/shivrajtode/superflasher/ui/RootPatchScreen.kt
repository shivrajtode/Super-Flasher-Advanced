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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.shivrajtode.superflasher.core.RootPatch
import com.shivrajtode.superflasher.core.RootSolutions
import java.io.File

/**
 * Patch boot.img with Magisk / APatch / FolkPatch directly in-app.
 * Patcher is built into the app — nothing downloads. Output saves to
 * Download/SuperFlasher/ with Flash now.
 */
@Composable
fun RootPatchScreen(deps: AppDeps, onBack: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var manager by remember { mutableStateOf(RootPatch.Manager.MAGISK) }
    var bootFile by remember { mutableStateOf<File?>(null) }
    var showPicker by remember { mutableStateOf(false) }
    var superKey by remember { mutableStateOf("") }
    var patchedFile by remember { mutableStateOf<File?>(null) }
    var confirmFlash by remember { mutableStateOf(false) }

    val destDir = remember {
        File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "SuperFlasher",
        )
    }
    val extractedBoot = remember { File(destDir, "boot.img") }

    LaunchedEffect(manager) { patchedFile = null }

    val superKeyError = RootPatch.superKeyError(superKey)

    Column(
        Modifier.fillMaxSize().padding(horizontal = 16.dp).padding(bottom = 130.dp)
            .verticalScroll(rememberTopScrollState()),
    ) {
        ScreenHeader("Patch boot (root)", onBack)
        Text(
            "Root your boot.img here, then flash it. Patching happens " +
                "directly in the app — nothing downloads. Output saves to " +
                "Download/SuperFlasher/.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(14.dp))

        Text("Root manager", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(8.dp))
        Row {
            RootPatch.Manager.entries.forEach { entry ->
                FilterChip(
                    selected = manager == entry,
                    onClick = { manager = entry },
                    label = { Text(entry.label) },
                )
                Spacer(Modifier.width(8.dp))
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            manager.note,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(14.dp))

        Text("Version", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(8.dp))
        Row {
            FilterChip(
                selected = true,
                onClick = {},
                label = { Text("Latest (recommended)") },
            )
            Spacer(Modifier.width(8.dp))
            FilterChip(
                selected = false,
                onClick = {},
                label = { Text(manager.versionLabel) },
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            "Built into the app, ready to patch. No download needed.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(14.dp))

        Text("Boot image", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(8.dp))
        val picked = bootFile
        if (picked != null) {
            // Picked image shown big and clear.
            Button(
                onClick = { showPicker = true },
                modifier = Modifier.fillMaxWidth().height(64.dp),
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        "✓ ${picked.name}  ·  ${fmtSize(picked.length())}",
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        "Tap to change",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                picked.absolutePath,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Text(
                "Pick the stock boot.img of the exact firmware on the target.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(8.dp))
        Row {
            if (picked == null) {
                Button(onClick = { showPicker = true }) { Text("Pick boot.img") }
            }
            if (extractedBoot.exists()) {
                Spacer(Modifier.width(10.dp))
                OutlinedButton(onClick = { bootFile = extractedBoot }) {
                    Text("Use extracted boot.img")
                }
            }
        }

        if (manager.needsSuperKey) {
            Spacer(Modifier.height(14.dp))
            OutlinedTextField(
                value = superKey,
                onValueChange = { superKey = it.trim() },
                label = { Text("SuperKey (optional)") },
                supportingText = {
                    Text(
                        superKeyError
                            ?: "Leave empty for signed-manager mode (newer versions). " +
                            "If you set one, remember it — it unlocks root.",
                        color = if (superKeyError != null) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        Spacer(Modifier.height(18.dp))
        Button(
            enabled = bootFile != null && superKeyError == null,
            onClick = {
                val chosenBoot = bootFile ?: return@Button
                val chosenManager = manager
                val key = superKey
                patchedFile = null
                deps.jobs.run(
                    "Patch boot (${chosenManager.label})",
                    onSuccess = {
                        patchedFile = File(destDir, chosenManager.outputName)
                    },
                ) { ctx ->
                    val out = RootPatch.patch(
                        context, chosenManager, chosenBoot, key,
                        destDir,
                        log = { ctx.log(it) },
                        cancelled = { ctx.cancelled() },
                    )
                    "Patched with ${chosenManager.versionLabel}: " +
                        out.absolutePath
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Patch boot.img") }

        patchedFile?.let { file ->
            Spacer(Modifier.height(14.dp))
            Card(
                Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                ),
            
                elevation = CardDefaults.cardElevation(defaultElevation = appCardElevation()),
                border = appCardBorder(),
            ) {
                Column(Modifier.padding(14.dp)) {
                    Text("Patched and verified", fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(4.dp))
                    Text("${file.name} (${fmtSize(file.length())})")
                    Text(
                        file.absolutePath,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    Row {
                        Button(onClick = { confirmFlash = true }) { Text("Flash now") }
                        Spacer(Modifier.width(10.dp))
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

        Spacer(Modifier.height(22.dp))
        Text(
            "Other root solutions",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            "Search your root manager. The app tells you if it is " +
                "supported here and how to install it.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
        var rootQuery by remember { mutableStateOf("") }
        OutlinedTextField(
            value = rootQuery,
            onValueChange = { rootQuery = it },
            label = { Text("Search root manager (e.g. KernelSU)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        val results = RootSolutions.search(rootQuery)
        if (results.isEmpty()) {
            Text(
                "Not in the list. If it patches boot.img like Magisk, " +
                    "patch it in its own app and flash the result here.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        results.forEach { entry ->
            Card(
                Modifier.fillMaxWidth().padding(bottom = 8.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                ),
            
                elevation = CardDefaults.cardElevation(defaultElevation = appCardElevation()),
                border = appCardBorder(),
            ) {
                Column(Modifier.padding(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(entry.name, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            entry.support.label,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Text(
                        entry.method,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        entry.detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        Spacer(Modifier.height(14.dp))
        Text(
            "Bootloader must be unlocked to flash a patched boot. Keep the " +
                "stock boot.img backup — flashing it back removes root.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    if (showPicker) {
        InAppFilePicker("Pick boot.img", listOf(".img"), onDismiss = { showPicker = false }) { file ->
            showPicker = false
            bootFile = file
            patchedFile = null
        }
    }

    if (confirmFlash) {
        val file = patchedFile
        AlertDialog(
            onDismissRequest = { confirmFlash = false },
            title = { Text("Flash patched boot?") },
            text = {
                Text(
                    "This flashes ${file?.name} to the target's boot partition. " +
                        "Target must be in fastboot mode with an unlocked bootloader. " +
                        "Do not unplug during flashing.",
                )
            },
            confirmButton = {
                Button(onClick = {
                    confirmFlash = false
                    if (file != null) {
                        deps.jobs.run("Flash boot") { ctx ->
                            deps.engine.flashImage(ctx, "boot", file)
                        }
                    }
                }) { Text("Flash boot") }
            },
            dismissButton = {
                TextButton(onClick = { confirmFlash = false }) { Text("Cancel") }
            },
        )
    }
}
