package com.shivrajtode.superflasher

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.graphics.drawable.Icon
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.view.doOnPreDraw
import com.shivrajtode.superflasher.ui.SuperFlasherApp
import java.io.File
import java.io.FileOutputStream
import java.time.Instant
import kotlin.system.exitProcess

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        if (previous !is CrashLogger) {
            Thread.setDefaultUncaughtExceptionHandler(CrashLogger(applicationContext, previous))
        }
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Fast cold start: no engine/USB/network work before first frame.
        setContent { SuperFlasherApp() }
        window.decorView.doOnPreDraw { view ->
            view.post { reportFullyDrawn() }
        }
        maybeStartDemoJob(intent)
        maybeShowDemoUpdate(intent)
    }

    // vc50: exit/home while wireless screen connected -> minimize
    // to Picture-in-Picture small floating window, stream keeps going.
    private val pipReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                PIP_BACK -> com.shivrajtode.superflasher.ui.PipState
                    .onKey?.invoke("back")
                PIP_HOME -> com.shivrajtode.superflasher.ui.PipState
                    .onKey?.invoke("home")
                PIP_SOUND -> com.shivrajtode.superflasher.ui.PipState
                    .onToggleSound?.invoke()
            }
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        val pip = com.shivrajtode.superflasher.ui.PipState
        if (pip.screenActive && Build.VERSION.SDK_INT >= 26 &&
            !isInPictureInPictureMode) {
            runCatching {
                val w = pip.aspectW.coerceIn(1, 100)
                val h = pip.aspectH.coerceIn(1, 100)
                // PiP aspect must be within 1:2.39 .. 2.39:1
                val ratio = w.toFloat() / h
                val safe = when {
                    ratio < 0.42f -> Rational(42, 100)
                    ratio > 2.38f -> Rational(238, 100)
                    else -> Rational(w, h)
                }
                fun action(code: Int, act: String, label: String): RemoteAction {
                    val pi = android.app.PendingIntent.getBroadcast(
                        this, code, Intent(act).setPackage(packageName),
                        android.app.PendingIntent.FLAG_UPDATE_CURRENT or
                            android.app.PendingIntent.FLAG_IMMUTABLE)
                    return RemoteAction(
                        Icon.createWithResource(this, R.mipmap.ic_launcher),
                        label, label, pi)
                }
                val builder = PictureInPictureParams.Builder()
                    .setAspectRatio(safe)
                    .setActions(listOf(
                        action(1, PIP_BACK, "Back"),
                        action(2, PIP_HOME, "Home"),
                        action(3, PIP_SOUND, "Sound on/off"),
                    ))
                if (Build.VERSION.SDK_INT >= 31) {
                    builder.setAutoEnterEnabled(true)
                    builder.setSeamlessResizeEnabled(true)
                }
                enterPictureInPictureMode(builder.build())
            }
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: android.content.res.Configuration,
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        com.shivrajtode.superflasher.ui.PipState.inPip.value =
            isInPictureInPictureMode
    }

    override fun onStart() {
        super.onStart()
        runCatching {
            val filter = IntentFilter().apply {
                addAction(PIP_BACK); addAction(PIP_HOME); addAction(PIP_SOUND)
            }
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(pipReceiver, filter, RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                registerReceiver(pipReceiver, filter)
            }
        }
    }

    override fun onStop() {
        // Keep receiver while in PiP (activity is started in PiP).
        if (!isInPictureInPictureMode) {
            runCatching { unregisterReceiver(pipReceiver) }
        }
        super.onStop()
    }

    companion object {
        const val PIP_BACK = "com.shivrajtode.superflasher.PIP_BACK"
        const val PIP_HOME = "com.shivrajtode.superflasher.PIP_HOME"
        const val PIP_SOUND = "com.shivrajtode.superflasher.PIP_SOUND"
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        maybeStartDemoJob(intent)
        maybeShowDemoUpdate(intent)
    }

    // Smoke-test hook (explicit intent extra only): show the update
    // popup with sample data so screenshots can capture it.
    private fun maybeShowDemoUpdate(intent: Intent?) {
        if (intent?.getBooleanExtra("demo_update", false) == true) {
            com.shivrajtode.superflasher.ui.UpdateUiState.demoRelease =
                com.shivrajtode.superflasher.core.Updater.Release(
                    version = "1.1.0",
                    name = "Super Flasher Advanced v1.1.0",
                    notes = "- Faster sideload verify\n- New file picker animations\n- Bug fixes",
                    apkUrl = "https://example.invalid/app.apk",
                    apkSize = 29_000_000,
                    pageUrl = "",
                )
        }
    }

    // Smoke-test hook (explicit intent extra only): fake 90s job to
    // prove wavy notification, bubble metadata and background survival.
    private fun maybeStartDemoJob(intent: Intent?) {
        if (intent?.getBooleanExtra("demo_job", false) == true) {
            val jobs = com.shivrajtode.superflasher.core.JobManager.get(applicationContext)
            if (!jobs.isRunning()) {
                // Demo push job (smoke only, explicit intent extra): proves
                // push MB/total + % progress in dialog + wavy notification.
                jobs.run("Sideload rom.zip") { ctx ->
                    val total = 1925617505L
                    for (pct in 0..100 step 2) {
                        ctx.checkCancelled()
                        val done = total * pct / 100
                        ctx.progress(done, total,
                            "Sending zip \u00b7 " + String.format("%.1f MB / %.2f GB", done / 1_000_000.0, total / 1_000_000_000.0))
                        if (pct % 20 == 0) ctx.log(
                            "${com.shivrajtode.superflasher.engine.PushProgress.label(done, total)} ($pct%)")
                        Thread.sleep(900)
                    }
                    "Sideload installed (recovery reported DONEDONE)."
                }
            }
        }
    }
}

private class CrashLogger(
    private val context: Context,
    private val previous: Thread.UncaughtExceptionHandler?,
) : Thread.UncaughtExceptionHandler {
    override fun uncaughtException(thread: Thread, error: Throwable) {
        try {
            com.shivrajtode.superflasher.core.CrashGuard.recordCrash(context)
            val dir = File(context.filesDir, "logs").apply { mkdirs() }
            val file = File(dir, "crash-${System.currentTimeMillis()}.log")
            java.io.PrintWriter(FileOutputStream(file, true)).use { out ->
                out.println("${Instant.now()} SDK ${Build.VERSION.SDK_INT} thread=${thread.name}")
                error.printStackTrace(out)
            }
        } catch (_: Throwable) {
            // Always pass the original failure to Android, even if logging fails.
        } finally {
            if (previous != null) previous.uncaughtException(thread, error) else exitProcess(1)
        }
    }
}
