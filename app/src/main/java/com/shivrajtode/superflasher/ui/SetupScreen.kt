package com.shivrajtode.superflasher.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.shivrajtode.superflasher.R
import com.shivrajtode.superflasher.core.Mode
import com.shivrajtode.superflasher.core.Privilege
import com.shivrajtode.superflasher.core.Updater
import com.shivrajtode.superflasher.core.UiStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun hasFilesAccess(context: Context): Boolean =
    if (Build.VERSION.SDK_INT >= 30) {
        Environment.isExternalStorageManager()
    } else {
        ContextCompat.checkSelfPermission(
            context, Manifest.permission.READ_EXTERNAL_STORAGE,
        ) == PackageManager.PERMISSION_GRANTED
    }

private fun hasNotifications(context: Context): Boolean =
    if (Build.VERSION.SDK_INT >= 33) {
        ContextCompat.checkSelfPermission(
            context, Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
    } else {
        true
    }

private fun isBackgroundAllowed(context: Context): Boolean {
    val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
    return pm.isIgnoringBatteryOptimizations(context.packageName)
}

/**
 * First-launch setup (re-openable from Settings). Five steps, all skippable:
 * files access, notifications, background, and mode choice. Nothing is
 * forced; features ask again later when they actually need a permission.
 */
@Composable
fun SetupScreen(
    mode: Mode,
    onModeChange: (Mode) -> Unit,
    showMessage: (String) -> Unit,
    onDone: () -> Unit,
) {
    val context = LocalContext.current
    val miuix = LocalUiStyle.current == UiStyle.MIUIX
    val scope = rememberCoroutineScope()
    var refreshTick by remember { mutableIntStateOf(0) }
    var modeBusy by remember { mutableStateOf(false) }

    // Re-check statuses when returning from system settings screens.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refreshTick++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val filesGranted = remember(refreshTick) { hasFilesAccess(context) }
    val notifGranted = remember(refreshTick) { hasNotifications(context) }
    val backgroundAllowed = remember(refreshTick) { isBackgroundAllowed(context) }
    val installAllowed = remember(refreshTick) { Updater.canInstallPackages(context) }

    val notifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { refreshTick++ }
    val storageLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { refreshTick++ }

    fun selectMode(newMode: Mode) {
        if (modeBusy) return
        if (newMode == mode && newMode == Mode.NON_ROOT) return
        when (newMode) {
            Mode.NON_ROOT -> {
                onModeChange(newMode)
                showMessage("Non-root mode selected")
            }
            Mode.ROOT -> {
                modeBusy = true
                scope.launch(Dispatchers.IO) {
                    val (ok, msg) = Privilege.requestRoot()
                    withContext(Dispatchers.Main) {
                        modeBusy = false
                        if (ok) onModeChange(newMode)
                        showMessage(msg)
                    }
                }
            }
            Mode.SHIZUKU -> {
                modeBusy = true
                Privilege.requestShizuku { ok, msg ->
                    modeBusy = false
                    if (ok) onModeChange(newMode)
                    showMessage(msg)
                }
            }
        }
    }

    @Composable
    fun StepCard(
        number: Int,
        title: String,
        why: String,
        done: Boolean,
        grantLabel: String,
        onGrant: () -> Unit,
        extra: (@Composable () -> Unit)? = null,
    ) {
        AppCard(Modifier.fillMaxWidth().padding(vertical = if (miuix) 8.dp else 6.dp)) {
            val background = when {
                miuix -> Modifier
                done -> Modifier.background(MaterialTheme.colorScheme.primaryContainer)
                else -> Modifier.background(MaterialTheme.colorScheme.surfaceContainerLow)
            }
            Column(Modifier.fillMaxWidth().then(background).padding(if (miuix) 20.dp else 18.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(36.dp).clip(CircleShape)
                            .background(
                                if (done) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.surfaceContainerHigh,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (done) {
                            Icon(
                                Icons.Filled.Check, contentDescription = "Done",
                                tint = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(20.dp),
                            )
                        } else {
                            Text(number.toString(), fontWeight = FontWeight.Bold)
                        }
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            title,
                            style = if (miuix) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
                            fontWeight = if (miuix) FontWeight.Bold else FontWeight.SemiBold,
                        )
                        Text(
                            why,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (extra != null) {
                    Spacer(Modifier.height(12.dp))
                    extra()
                } else if (!done) {
                    Spacer(Modifier.height(12.dp))
                    AppButton(grantLabel, onGrant, Modifier.fillMaxWidth())
                } else {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Done",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }

    FastScrollColumn(Modifier.fillMaxSize()) { Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(top = 24.dp, bottom = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Image(
            painter = painterResource(R.drawable.logo_lockup),
            contentDescription = "Super Flasher Advanced",
            modifier = Modifier.size(190.dp).clip(RoundedCornerShape(32.dp)),
            contentScale = ContentScale.Crop,
        )
        Spacer(Modifier.height(16.dp))
        Text(
            "Welcome",
            style = if (miuix) MaterialTheme.typography.headlineLarge else MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
        )
        Text(
            "Five quick steps so flashing works smoothly. You can skip any of them and grant later when a feature asks.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 6.dp),
        )
        Spacer(Modifier.height(16.dp))

        StepCard(
            1, "Files permission",
            "To browse ROM zips and images in storage and pick them for flashing.",
            filesGranted, "Grant files access",
            onGrant = {
                if (Build.VERSION.SDK_INT >= 30) {
                    try {
                        context.startActivity(
                            Intent(
                                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                Uri.parse("package:${context.packageName}"),
                            ),
                        )
                    } catch (e: Exception) {
                        try {
                            context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                        } catch (e2: Exception) {
                            showMessage("Open Settings > Apps > Super Flasher Advanced > Permissions")
                        }
                    }
                } else {
                    storageLauncher.launch(
                        arrayOf(
                            Manifest.permission.READ_EXTERNAL_STORAGE,
                            Manifest.permission.WRITE_EXTERNAL_STORAGE,
                        ),
                    )
                }
            },
        )
        StepCard(
            2, "Notification permission",
            "So long flashing jobs can show progress and are not killed silently.",
            notifGranted, "Allow notifications",
            onGrant = {
                if (Build.VERSION.SDK_INT >= 33) {
                    notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    refreshTick++
                }
            },
        )
        StepCard(
            3, "Allow in background",
            "Unrestricted background so long flashing jobs are not killed by battery saving.",
            backgroundAllowed, "Allow in background",
            onGrant = {
                try {
                    context.startActivity(
                        Intent(
                            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            Uri.parse("package:${context.packageName}"),
                        ),
                    )
                } catch (e: Exception) {
                    try {
                        context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                    } catch (e2: Exception) {
                        showMessage("Open Settings > Battery > Super Flasher Advanced > Unrestricted")
                    }
                }
            },
        )
        StepCard(
            4, "Install unknown apps",
            "So inbuilt updates can download the new version and install it without a browser or file manager.",
            installAllowed, "Allow installing updates",
            onGrant = { Updater.requestInstallPermission(context) },
        )
        StepCard(
            5, "Choose mode",
            "Root and Shizuku (Beta) ask for their permission popup right away. Shizuku mode is still in beta testing. Non-root works over USB only.",
            done = false, grantLabel = "",
            onGrant = {},
            extra = {
                AppChoiceGroup(Mode.entries, mode, ::selectMode) { it.label }
                Spacer(Modifier.height(8.dp))
                Text(
                    when (mode) {
                        Mode.ROOT -> "Root selected. The superuser popup decides access."
                        Mode.SHIZUKU -> "Shizuku (Beta) selected — this mode is still in beta testing. Allow the Shizuku popup to continue."
                        Mode.NON_ROOT -> "Non-root selected. Everything runs over the USB protocol engine."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
        )

        Spacer(Modifier.height(20.dp))
        AppButton("Continue", onDone, Modifier.fillMaxWidth().height(54.dp))
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = onDone, modifier = Modifier.fillMaxWidth()) {
            Text("Skip for now")
        }
        TextButton(onClick = { refreshTick++ }) { Text("Re-check status") }
    } }
}
