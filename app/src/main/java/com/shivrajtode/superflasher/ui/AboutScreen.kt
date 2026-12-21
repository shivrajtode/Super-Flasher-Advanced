package com.shivrajtode.superflasher.ui

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.shivrajtode.superflasher.R
import com.shivrajtode.superflasher.core.AppSettings
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun ScreenHeader(title: String, onBack: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(44.dp).clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .clickable(onClick = onBack),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
        }
        Spacer(Modifier.width(12.dp))
        Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
    }
}

private suspend fun fetchBitmap(url: String, noCache: Boolean = false): android.graphics.Bitmap? =
    withContext(Dispatchers.IO) {
        try {
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 8000
            conn.readTimeout = 8000
            if (noCache) {
                conn.useCaches = false
                conn.setRequestProperty("Cache-Control", "no-cache")
            }
            conn.inputStream.use { BitmapFactory.decodeStream(it) }
        } catch (e: Exception) {
            null
        }
    }

@Composable
fun AboutScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var avatar by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    var showCoffee by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        val cache = File(context.filesDir, "avatar.png")
        if (cache.exists()) {
            avatar = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(cache.absolutePath) }
        }
        val fresh = fetchBitmap("https://avatars.githubusercontent.com/shivrajtode")
        if (fresh != null) {
            avatar = fresh
            withContext(Dispatchers.IO) {
                try {
                    cache.outputStream().use { fresh.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                } catch (e: Exception) { /* cache is best-effort */ }
            }
        }
    }

    fun open(url: String) {
        try { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } catch (e: Exception) { }
    }

    val version = remember {
        try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "1.0"
        } catch (e: Exception) { "1.0" }
    }

    FastScrollColumn(Modifier.fillMaxSize()) { Column(Modifier.fillMaxWidth().padding(bottom = 130.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        ScreenHeader("About", onBack)
        Image(
            painter = painterResource(R.drawable.logo_lockup),
            contentDescription = "Super Flasher Advanced",
            modifier = Modifier.size(220.dp).clip(RoundedCornerShape(28.dp)),
            contentScale = ContentScale.Crop,
        )
        Spacer(Modifier.height(20.dp))
        Box(
            Modifier.size(96.dp).clip(CircleShape)
                .border(3.dp, MaterialTheme.colorScheme.primary, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            val bmp = avatar
            if (bmp != null) {
                Image(
                    painter = BitmapPainter(bmp.asImageBitmap()),
                    contentDescription = "Shivraj Tode",
                    modifier = Modifier.fillMaxSize().clip(CircleShape),
                    contentScale = ContentScale.Crop,
                )
            } else {
                Image(
                    painter = painterResource(R.drawable.ic_launcher_foreground),
                    contentDescription = "Shivraj Tode",
                    modifier = Modifier.fillMaxSize().clip(CircleShape),
                    contentScale = ContentScale.Crop,
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        Text("Shivraj Tode", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text("@shivrajtode", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("Super Flasher Advanced v$version (Beta)", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            "Beta testing phase — please back up before flashing and report any bugs.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(20.dp))
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            listOf(
                "GitHub" to "https://github.com/shivrajtode",
                "Telegram Updates" to "https://t.me/shivrajtode",
                "Discussion" to "https://t.me/shivrajtodechat",
                "Profile" to "https://t.me/Shivraj_editx",
            ).forEach { (label, url) ->
                ListItem(
                    headlineContent = { Text(label) },
                    supportingContent = { Text(url) },
                    modifier = Modifier.clickable { open(url) },
                )
            }
            Spacer(Modifier.height(16.dp))
            Text(
                "Root/Shizuku modes use bundled Android platform-tools " +
                    "(adb/fastboot 34.0.0, Apache License 2.0, Android Open Source Project; " +
                    "Android builds via rendiix/termux-adb-fastboot). " +
                    "Non-root mode uses the in-app USB engine. " +
                    "Patch boot uses bundled official patchers: Magisk v31.1 " +
                    "(github.com/topjohnwu/Magisk, GPL-3.0), APatch 11307 " +
                    "(github.com/bmax121/APatch, GPL-3.0), FolkPatch 115478 " +
                    "(github.com/LyraVoid/FolkPatch, GPL-3.0).",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(16.dp))
            Button(
                onClick = { showCoffee = true },
                modifier = Modifier.fillMaxWidth().height(54.dp),
            ) {
                Icon(Icons.Filled.Star, null)
                Spacer(Modifier.width(8.dp))
                Text("Buy Me a Coffee")
            }
        }
    } }

    if (showCoffee) {
        CoffeeDialog { showCoffee = false }
    }
}

@Composable
private fun CoffeeDialog(onDismiss: () -> Unit) {
    var qr by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    var failed by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        loading = true
        failed = false
        val bmp = fetchBitmap(
            "https://raw.githubusercontent.com/shivrajtode/Super-Flasher-Advanced/main/assets/coffee-qr.png?t=${System.currentTimeMillis()}",
            noCache = true,
        )
        if (bmp != null) qr = bmp else failed = true
        loading = false
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Buy Me a Coffee") },
        text = {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                when {
                    loading -> CircularProgressIndicator()
                    failed -> Text("Please connect to the internet to view the QR code.")
                    qr != null -> Image(
                        painter = BitmapPainter(qr!!.asImageBitmap()),
                        contentDescription = "QR code",
                        modifier = Modifier.size(260.dp),
                        contentScale = ContentScale.Fit,
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}
