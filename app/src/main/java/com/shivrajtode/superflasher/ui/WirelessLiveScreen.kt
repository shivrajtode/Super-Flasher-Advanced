package com.shivrajtode.superflasher.ui

import android.graphics.BitmapFactory
import android.media.MediaCodec
import android.media.MediaFormat
import android.view.SurfaceHolder
import android.view.SurfaceView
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
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.shivrajtode.superflasher.core.WirelessPairing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.hypot

/**
 * Live screen, vc45: real H.264 video stream (screenrecord on the
 * other phone -> MediaCodec decode here) instead of slow repeated
 * PNG pictures. If a phone cannot stream, falls back automatically
 * to pictures. One gesture detector: tap / swipe / press-and-hold
 * are classified in one place so they never fight each other.
 */
@Composable
fun WirelessLiveScreen(deps: AppDeps, onClose: () -> Unit) {
    var fullscreen by remember { mutableStateOf(false) }
    if (fullscreen) {
        Dialog(
            onDismissRequest = { fullscreen = false },
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                LiveScreenBody(deps, fullscreen = true,
                    onToggleFullscreen = { fullscreen = false },
                    onClose = { fullscreen = false; onClose() })
            }
        }
    } else {
        Card(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large,
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
            Box(Modifier.padding(14.dp)) {
                LiveScreenBody(deps, fullscreen = false,
                    onToggleFullscreen = { fullscreen = true },
                    onClose = onClose)
            }
        }
    }
}

@Composable
private fun LiveScreenBody(
    deps: AppDeps, fullscreen: Boolean,
    onToggleFullscreen: () -> Unit, onClose: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf("Getting the phone's screen…") }
    var streamFailed by remember { mutableStateOf(false) }
    var frame by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    var screenW by remember { mutableStateOf(0) }
    var screenH by remember { mutableStateOf(0) }
    val stopFlag = remember { java.util.concurrent.atomic.AtomicBoolean(false) }
    DisposableEffect(Unit) { onDispose { stopFlag.set(true) } }

    fun sendInput(block: () -> Unit) {
        scope.launch(Dispatchers.IO) {
            try { block() } catch (e: Throwable) {
                withContext(Dispatchers.Main) {
                    deps.showMessage(e.message ?: "Touch did not reach the phone")
                }
            }
        }
    }

    // Fallback picture mode only if video stream cannot start.
    LaunchedEffect(streamFailed) {
        if (!streamFailed) return@LaunchedEffect
        status = "Video stream not available on this phone. Showing pictures instead."
        var failures = 0
        withContext(Dispatchers.IO) {
            while (!stopFlag.get() && failures < 5) {
                try {
                    val file = deps.engine.wirelessScreenFrame(cancelled = { stopFlag.get() })
                    val bmp = BitmapFactory.decodeFile(file.absolutePath)
                        ?: throw IllegalStateException("Bad screen picture")
                    withContext(Dispatchers.Main) {
                        screenW = bmp.width; screenH = bmp.height
                        val old = frame; frame = bmp
                        if (old != null && old !== bmp) runCatching { old.recycle() }
                    }
                    failures = 0
                } catch (e: Throwable) {
                    if (stopFlag.get()) break
                    failures++
                    delay(400)
                }
                delay(60)
            }
            if (failures >= 5) withContext(Dispatchers.Main) {
                status = "Screen view stopped. Unlock the other phone, " +
                    "keep both on the same Wi-Fi, then try again."
            }
        }
    }

    Column(if (fullscreen) Modifier.fillMaxSize().padding(10.dp) else Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Other phone's screen",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = if (fullscreen) Color.White else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f))
            TextButton(onClick = onToggleFullscreen) {
                Text(if (fullscreen) "Exit full screen" else "Full screen")
            }
            TextButton(onClick = { stopFlag.set(true); onClose() }) { Text("Close") }
        }
        Text(status, style = MaterialTheme.typography.bodySmall,
            color = if (fullscreen) Color.LightGray
                    else MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(8.dp))
        Box(
            (if (fullscreen) Modifier.fillMaxWidth().weight(1f)
             else Modifier.fillMaxWidth().height(520.dp))
                .background(Color.Black),
            contentAlignment = Alignment.Center,
        ) {
            if (!streamFailed) {
                AndroidView(
                    factory = { ctx -> SurfaceView(ctx) },
                    modifier = Modifier.fillMaxSize(),
                    update = { view ->
                        startStreamOnce(view, deps, stopFlag,
                            onSize = { w, h -> screenW = w; screenH = h },
                            onLive = { status = "Live screen. Tap, swipe or press-and-hold to control the phone." },
                            onFail = { streamFailed = true })
                    },
                )
            } else {
                val bmp = frame
                if (bmp != null) {
                    Image(bmp.asImageBitmap(), "Live screen of the other phone",
                        contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                } else {
                    CircularProgressIndicator(color = Color.White)
                }
            }
            // Touch layer above video/picture; page cannot scroll here.
            if (screenW > 0 && screenH > 0) {
                Box(Modifier.fillMaxSize().screenGestures(screenW, screenH,
                    onTap = { x, y -> sendInput { deps.engine.wirelessTap(x, y) } },
                    onLongPress = { x, y ->
                        sendInput { deps.engine.wirelessSwipe(x, y, x, y, 700) }
                    },
                    onSwipe = { x1, y1, x2, y2, d ->
                        sendInput { deps.engine.wirelessSwipe(x1, y1, x2, y2, d) }
                    }))
            }
        }
        Spacer(Modifier.height(8.dp))
        WirelessKeyRow(deps)
        OutlinedButton(onClick = { stopFlag.set(true); onClose() },
            modifier = Modifier.fillMaxWidth()) { Text("Stop screen view") }
    }
}

/** Single-detector gestures: long-press fires at 500ms if finger stays
 *  still; movement past slop becomes swipe; quick still release = tap. */
private fun Modifier.screenGestures(
    screenW: Int, screenH: Int,
    onTap: (Int, Int) -> Unit,
    onLongPress: (Int, Int) -> Unit,
    onSwipe: (Int, Int, Int, Int, Int) -> Unit,
): Modifier = pointerInput(screenW, screenH) {
    val slop = viewConfiguration.touchSlop
    awaitPointerEventScope {
        while (true) {
            val downEvent = awaitPointerEvent()
            val down = downEvent.changes.firstOrNull { it.pressed } ?: continue
            val start: Offset = down.position
            var last: Offset = start
            val startAt = System.currentTimeMillis()
            var longFired = false
            var moved = false
            var up = false
            while (!up) {
                val elapsed = System.currentTimeMillis() - startAt
                val waitMs = if (!longFired && !moved) (500 - elapsed).coerceAtLeast(1) else 10_000
                val event = withTimeoutOrNull(waitMs) { awaitPointerEvent() }
                if (event == null) {
                    // Held still for 500ms: press-and-hold.
                    if (!moved && !longFired) {
                        longFired = true
                        WirelessPairing.mapPoint(start.x, start.y,
                            size.width.toFloat(), size.height.toFloat(),
                            screenW, screenH)?.let { onLongPress(it.first, it.second) }
                    }
                    continue
                }
                val change = event.changes.firstOrNull() ?: continue
                last = change.position
                if (hypot(last.x - start.x, last.y - start.y) > slop) moved = true
                change.consume()
                if (event.type == PointerEventType.Release || !change.pressed) up = true
            }
            val duration = (System.currentTimeMillis() - startAt).toInt()
            val dist = hypot(last.x - start.x, last.y - start.y)
            when (WirelessPairing.classifyGesture(duration.toLong(), dist, slop)) {
                WirelessPairing.Gesture.SWIPE -> if (!longFired) {
                    val a = WirelessPairing.mapPoint(start.x, start.y,
                        size.width.toFloat(), size.height.toFloat(), screenW, screenH)
                    val b = WirelessPairing.mapPoint(last.x, last.y,
                        size.width.toFloat(), size.height.toFloat(), screenW, screenH)
                    if (a != null && b != null) {
                        onSwipe(a.first, a.second, b.first, b.second,
                            duration.coerceIn(80, 1_500))
                    }
                }
                WirelessPairing.Gesture.TAP -> if (!longFired) {
                    WirelessPairing.mapPoint(start.x, start.y,
                        size.width.toFloat(), size.height.toFloat(),
                        screenW, screenH)?.let { onTap(it.first, it.second) }
                }
                else -> { /* long-press already fired while holding */ }
            }
        }
    }
}

private val startedViews = java.util.Collections.newSetFromMap(
    java.util.WeakHashMap<SurfaceView, Boolean>())

private fun startStreamOnce(
    view: SurfaceView, deps: AppDeps,
    stopFlag: java.util.concurrent.atomic.AtomicBoolean,
    onSize: (Int, Int) -> Unit, onLive: () -> Unit, onFail: () -> Unit,
) {
    synchronized(startedViews) { if (!startedViews.add(view)) return }
    view.holder.addCallback(object : SurfaceHolder.Callback {
        @Volatile var thread: Thread? = null
        override fun surfaceCreated(holder: SurfaceHolder) {
            thread = Thread({
                try { streamLoop(holder, deps, stopFlag, onSize, onLive, onFail) }
                catch (_: Throwable) { if (!stopFlag.get()) onFail() }
            }, "wireless-screen-stream").apply {
                isDaemon = true
                setUncaughtExceptionHandler { _, _ -> }
                start()
            }
        }
        override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, ht: Int) {}
        override fun surfaceDestroyed(holder: SurfaceHolder) { stopFlag.set(true) }
    })
}

private fun streamLoop(
    holder: SurfaceHolder, deps: AppDeps,
    stopFlag: java.util.concurrent.atomic.AtomicBoolean,
    onSize: (Int, Int) -> Unit, onLive: () -> Unit, onFail: () -> Unit,
) {
    val (screenW, screenH) = deps.engine.wirelessScreenSize() ?: (1080 to 2400)
    onSize(screenW, screenH)
    val (vw, vh) = WirelessPairing.streamSize(screenW, screenH)
    var everLive = false
    while (!stopFlag.get()) {
        val startedAt = System.currentTimeMillis()
        var process: Process? = null
        var codec: MediaCodec? = null
        try {
            process = deps.engine.startWirelessScreenStream(screenW, screenH)
            val input = process.inputStream
            var buffer = ByteArray(0)
            var sps: ByteArray? = null
            var pps: ByteArray? = null
            var pts = 0L
            val chunk = ByteArray(64 * 1024)
            val info = MediaCodec.BufferInfo()
            while (!stopFlag.get()) {
                val n = input.read(chunk)
                if (n < 0) break
                if (n == 0) continue
                buffer += chunk.copyOf(n)
                val (nals, rest) = WirelessPairing.splitAnnexB(buffer)
                buffer = rest
                for (nal in nals) {
                    when (WirelessPairing.nalType(nal)) {
                        7 -> sps = nal
                        8 -> pps = nal
                    }
                    if (codec == null) {
                        val s = sps; val p = pps
                        if (s != null && p != null) {
                            val format = MediaFormat.createVideoFormat(
                                MediaFormat.MIMETYPE_VIDEO_AVC, vw, vh)
                            format.setByteBuffer("csd-0", java.nio.ByteBuffer.wrap(s))
                            format.setByteBuffer("csd-1", java.nio.ByteBuffer.wrap(p))
                            codec = MediaCodec.createDecoderByType(
                                MediaFormat.MIMETYPE_VIDEO_AVC).apply {
                                configure(format, holder.surface, null, 0)
                                start()
                            }
                        } else continue
                    }
                    val c = codec ?: continue
                    val idx = c.dequeueInputBuffer(10_000)
                    if (idx >= 0) {
                        val buf = c.getInputBuffer(idx)
                        if (buf != null && nal.size <= buf.capacity()) {
                            buf.clear(); buf.put(nal)
                            pts += 33_000
                            c.queueInputBuffer(idx, 0, nal.size, pts, 0)
                        } else {
                            c.queueInputBuffer(idx, 0, 0, pts, 0)
                        }
                    }
                    var outIdx = c.dequeueOutputBuffer(info, 0)
                    while (outIdx >= 0) {
                        c.releaseOutputBuffer(outIdx, true)
                        if (!everLive) { everLive = true; onLive() }
                        outIdx = c.dequeueOutputBuffer(info, 0)
                    }
                }
                if (buffer.size > 4 * 1024 * 1024) buffer = ByteArray(0)
            }
        } catch (_: Throwable) {
            // fall through to restart/fallback decision below
        } finally {
            runCatching { process?.destroyForcibly() }
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
        }
        if (stopFlag.get()) return
        // Stream died quickly without ever showing a frame: this phone
        // cannot stream -> picture fallback. Long stream ending is the
        // 170s screenrecord limit: restart silently.
        if (!everLive && System.currentTimeMillis() - startedAt < 8_000) {
            onFail(); return
        }
        Thread.sleep(300)
    }
}
