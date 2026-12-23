package com.shivrajtode.superflasher.ui

import android.graphics.BitmapFactory
import android.media.MediaCodec
import android.media.MediaFormat
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.size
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
import androidx.compose.material3.Surface
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Slider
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


/** vc50 Picture-in-Picture: leaving the app while screen view is
 *  connected minimizes it to a small floating window instead of
 *  stopping. Tap the small window to come back full. */
object PipState {
    @Volatile var screenActive = false
    @Volatile var aspectW = 9
    @Volatile var aspectH = 20
    @Volatile var onKey: ((String) -> Unit)? = null
    @Volatile var onToggleSound: (() -> Unit)? = null
    val inPip = androidx.compose.runtime.mutableStateOf(false)
}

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
    DisposableEffect(Unit) {
        PipState.screenActive = true
        onDispose {
            PipState.screenActive = false
            PipState.onKey = null
            PipState.onToggleSound = null
        }
    }
    if (PipState.inPip.value) {
        // Minimized floating window: only the live screen, no controls.
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            LiveScreenBody(deps, fullscreen = true, pip = true,
                onToggleFullscreen = {},
                onClose = onClose)
        }
    } else if (fullscreen) {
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
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            elevation = CardDefaults.cardElevation(defaultElevation = appCardElevation()),
            border = appCardBorder(),
        ) {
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
    deps: AppDeps, fullscreen: Boolean, pip: Boolean = false,
    onToggleFullscreen: () -> Unit, onClose: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf("Getting the phone's screen…") }
    var streamFailed by remember { mutableStateOf(false) }
    var frame by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    var locked by remember { mutableStateOf(false) }
    var screenW by remember { mutableStateOf(0) }
    var screenH by remember { mutableStateOf(0) }
    val stopFlag = remember { java.util.concurrent.atomic.AtomicBoolean(false) }
    var soundOn by remember { mutableStateOf(true) }
    var soundVolume by remember { mutableStateOf(1f) }
    var soundStatus by remember { mutableStateOf("Sound: starting…") }
    val soundVolumeRef = remember { java.util.concurrent.atomic.AtomicReference(1f) }
    DisposableEffect(Unit) { onDispose { stopFlag.set(true) } }
    var controlsOpen by remember { mutableStateOf(true) }
    LaunchedEffect(screenW, screenH) {
        if (screenW > 0 && screenH > 0) {
            val g = gcd(screenW, screenH)
            PipState.aspectW = (screenW / g).coerceIn(1, 100)
            PipState.aspectH = (screenH / g).coerceIn(1, 100)
        }
    }
    DisposableEffect(Unit) {
        PipState.onKey = { name ->
            scope.launch(Dispatchers.IO) {
                runCatching { deps.engine.wirelessKey(name) }
            }
        }
        PipState.onToggleSound = { soundOn = !soundOn }
        onDispose { }
    }

    // vc48 lock screen: secure pattern/PIN screen is FLAG_SECURE —
    // Android blacks it out of every capture (screenrecord/screencap/
    // scrcpy), so it can never show here. Detect lock, wake + swipe up
    // once so pattern shows on the other phone, say it honestly, and
    // the live screen resumes by itself after unlock. Keep awake with
    // a gentle wakeup while locked (no repeated swipes over pattern).
    LaunchedEffect(Unit) {
        var wokenForThisLock = false
        var ticks = 0
        while (!stopFlag.get()) {
            val isLocked = withContext(Dispatchers.IO) {
                runCatching { deps.engine.wirelessIsLocked() }.getOrNull()
            }
            if (isLocked == true) {
                if (!locked) {
                    locked = true
                    status = "Other phone is locked. Enter pattern/PIN on " +
                        "the other phone — Android does not allow showing " +
                        "the lock screen here. Screen will appear by " +
                        "itself after unlock."
                }
                if (!wokenForThisLock && screenW > 0 && screenH > 0) {
                    wokenForThisLock = true
                    val w = screenW; val h = screenH
                    withContext(Dispatchers.IO) {
                        runCatching { deps.engine.wirelessWakeToLock(w, h) }
                    }
                }
                ticks++
                if (ticks % 6 == 0) { // keep awake ~every 15s
                    withContext(Dispatchers.IO) {
                        runCatching { deps.engine.wirelessWakeToLock(0, 0) }
                    }
                }
            } else if (isLocked == false && locked) {
                locked = false
                wokenForThisLock = false
                ticks = 0
                status = "Unlocked ✓ Live screen. Tap, swipe or " +
                    "press-and-hold to control the phone."
            }
            delay(1_000)
        }
    }

    // vc49 other-phone sound: PCM stream -> AudioTrack here.
    LaunchedEffect(soundOn) {
        if (!soundOn) { soundStatus = "Sound: off (muted)"; return@LaunchedEffect }
        soundStatus = "Sound: starting…"
        withContext(Dispatchers.IO) {
            var process: Process? = null
            var track: android.media.AudioTrack? = null
            try {
                process = deps.engine.startWirelessAudioStream()
                val minBuf = android.media.AudioTrack.getMinBufferSize(
                    WirelessPairing.AUDIO_RATE,
                    android.media.AudioFormat.CHANNEL_OUT_STEREO,
                    android.media.AudioFormat.ENCODING_PCM_16BIT)
                track = android.media.AudioTrack.Builder()
                    .setAudioAttributes(android.media.AudioAttributes.Builder()
                        .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MOVIE)
                        .build())
                    .setAudioFormat(android.media.AudioFormat.Builder()
                        .setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(WirelessPairing.AUDIO_RATE)
                        .setChannelMask(android.media.AudioFormat.CHANNEL_OUT_STEREO)
                        .build())
                    .setBufferSizeInBytes(maxOf(minBuf, 16384))
                    .setTransferMode(android.media.AudioTrack.MODE_STREAM)
                    .build()
                track.play()
                val input = process.inputStream
                val buf = ByteArray(8192)
                var heard = false
                val deadline = System.currentTimeMillis() + 8_000
                while (!stopFlag.get() && soundOn) {
                    if (input.available() == 0) {
                        if (!heard && System.currentTimeMillis() > deadline) {
                            withContext(Dispatchers.Main) {
                                soundStatus = "Sound: this phone did not allow " +
                                    "sound capture (needs Android 11+, unlocked " +
                                    "when starting). Video still works."
                            }
                            break
                        }
                        Thread.sleep(30); continue
                    }
                    val n = input.read(buf)
                    if (n < 0) break
                    if (n > 0) {
                        if (!heard) { heard = true
                            // vc50: tell honestly if both phones play
                            // together (dup, Android 13+) or only here.
                            val mode = runCatching {
                                deps.engine.wirelessAudioMode()
                            }.getOrNull()
                            val sdk = if (mode == null) runCatching {
                                deps.engine.wirelessTargetSdk()
                            }.getOrNull() else null
                            withContext(Dispatchers.Main) {
                                soundStatus = when {
                                    mode == "dup" ->
                                        "Sound: on — both phones together ✓"
                                    mode == "submix" ->
                                        "Sound: on here. Other phone is " +
                                            "muted while sharing (its " +
                                            "Android does not allow both " +
                                            "together; needs Android 13+)."
                                    sdk != null && sdk >= 33 ->
                                        "Sound: on — both phones together ✓"
                                    sdk != null ->
                                        "Sound: on here only. Both " +
                                            "together needs Android 13+ " +
                                            "on the other phone."
                                    else ->
                                        "Sound: on — you hear the other phone here."
                                }
                            }
                        }
                        track.setVolume(soundVolumeRef.get())
                        track.write(buf, 0, n)
                    }
                }
            } catch (e: Throwable) {
                if (!stopFlag.get()) withContext(Dispatchers.Main) {
                    soundStatus = "Sound: could not start. " +
                        (e.message ?: "Video still works.")
                }
            } finally {
                runCatching { process?.destroyForcibly() }
                runCatching { track?.stop() }
                runCatching { track?.release() }
            }
        }
    }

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
                    // Black frame = secure lockscreen capture block.
                    val sample = IntArray(64)
                    runCatching {
                        var i = 0
                        for (gy in 1..8) for (gx in 1..8) {
                            sample[i++] = bmp.getPixel(
                                bmp.width * gx / 9, bmp.height * gy / 9)
                        }
                    }
                    val black = WirelessPairing.isBlackFrame(sample)
                    withContext(Dispatchers.Main) {
                        if (!black && locked) locked = false // visible content = not locked, clear instantly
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

    Column(if (fullscreen) Modifier.fillMaxSize().padding(if (pip) 0.dp else 6.dp) else Modifier.fillMaxWidth()) {
        if (!pip) Row(verticalAlignment = Alignment.CenterVertically) {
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
        if (!pip && (!fullscreen || locked)) {
            Text(status, style = MaterialTheme.typography.bodySmall,
                color = if (fullscreen) Color.LightGray
                        else MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(4.dp))
        }
        // vc48: letterbox — video/picture/touch all share ONE rect with
        // the target's real aspect ratio. Filling the whole box stretched
        // the Infinix screen (surface scaled to box, aspect ignored).
        BoxWithConstraints(
            (if (fullscreen) Modifier.fillMaxWidth().weight(1f)
             else Modifier.fillMaxWidth().height(520.dp))
                .background(Color.Black),
            contentAlignment = Alignment.Center,
        ) {
            val aspectW = if (screenW > 0) screenW else 1080
            val aspectH = if (screenH > 0) screenH else 2400
            val density = LocalDensity.current
            val rect = WirelessPairing.letterboxRect(
                constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat(),
                aspectW, aspectH)
            val shownW = with(density) { (rect?.get(0) ?: constraints.maxWidth.toFloat()).toDp() }
            val shownH = with(density) { (rect?.get(1) ?: constraints.maxHeight.toFloat()).toDp() }
            val shownModifier = Modifier.size(shownW, shownH)
            if (!streamFailed) {
                AndroidView(
                    factory = { ctx -> SurfaceView(ctx) },
                    modifier = shownModifier,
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
                        contentScale = ContentScale.FillBounds, modifier = shownModifier)
                } else {
                    CircularProgressIndicator(color = Color.White)
                }
            }
            // Touch layer above video/picture; page cannot scroll here.
            if (screenW > 0 && screenH > 0) {
                Box(shownModifier.screenGestures(screenW, screenH,
                    onTap = { x, y -> sendInput { deps.engine.wirelessTap(x, y) } },
                    onLongPress = { x, y ->
                        sendInput { deps.engine.wirelessSwipe(x, y, x, y, 700) }
                    },
                    onSwipe = { x1, y1, x2, y2, d ->
                        sendInput { deps.engine.wirelessSwipe(x1, y1, x2, y2, d) }
                    }))
            }
        }
        if (locked) {
            Spacer(Modifier.height(8.dp))
            Card(Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer),
                elevation = CardDefaults.cardElevation(defaultElevation = appCardElevation()),
                border = appCardBorder(),
            ) {
                Text(
                    "🔒 Other phone is locked.\n" +
                    "Enter pattern/PIN on the other phone. Android blocks " +
                    "showing the lock screen in any screen-sharing app, " +
                    "so it looks black here. After unlock, the live " +
                    "screen will appear by itself.",
                    Modifier.padding(12.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onErrorContainer)
            }
        }
        if (pip) {
            // Minimized: video only.
        } else if (fullscreen) {
            // vc50 compact floating bar: screen gets max area.
            if (controlsOpen) {
                Surface(shape = RoundedCornerShape(24.dp),
                    color = Color.Black.copy(alpha = 0.72f),
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
                    Column(Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
                        Row(
                            Modifier.horizontalScroll(rememberTopScrollState()),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CompactKey("Vol −") { sendInput { deps.engine.wirelessKey("volume_down") } }
                            CompactKey("Vol +") { sendInput { deps.engine.wirelessKey("volume_up") } }
                            CompactKey("⏻") { sendInput { deps.engine.wirelessKey("power") } }
                            CompactKey("‹ Back") { sendInput { deps.engine.wirelessKey("back") } }
                            CompactKey("⌂") { sendInput { deps.engine.wirelessKey("home") } }
                            CompactKey("▢") { sendInput { deps.engine.wirelessKey("recents") } }
                            CompactKey(if (soundOn) "🔊" else "🔇") { soundOn = !soundOn }
                            CompactKey("Stop") { stopFlag.set(true); onClose() }
                            CompactKey("⌄ Hide") { controlsOpen = false }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Slider(value = soundVolume, onValueChange = {
                                soundVolume = it; soundVolumeRef.set(it)
                            }, valueRange = 0f..1f,
                                modifier = Modifier.weight(1f))
                        }
                        Text(soundStatus, style = MaterialTheme.typography.labelSmall,
                            color = Color.LightGray, maxLines = 1)
                    }
                }
            } else {
                Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                    Spacer(Modifier.weight(1f))
                    CompactKey("⌃ Controls") { controlsOpen = true }
                }
            }
        } else {
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = { soundOn = !soundOn }) {
                    Text(if (soundOn) "🔊 Sound on" else "🔇 Sound off")
                }
                Slider(value = soundVolume, onValueChange = {
                    soundVolume = it; soundVolumeRef.set(it)
                }, valueRange = 0f..1f, modifier = Modifier.weight(1f).padding(horizontal = 8.dp))
            }
            Text(soundStatus, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            WirelessKeyRow(deps)
            OutlinedButton(onClick = { stopFlag.set(true); onClose() },
                modifier = Modifier.fillMaxWidth()) { Text("Stop screen view") }
        }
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
                            runCatching { holder.setFixedSize(vw, vh) }
                            codec = MediaCodec.createDecoderByType(
                                MediaFormat.MIMETYPE_VIDEO_AVC).apply {
                                configure(format, holder.surface, null, 0)
                                runCatching {
                                    setVideoScalingMode(
                                        MediaCodec.VIDEO_SCALING_MODE_SCALE_TO_FIT)
                                }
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

private fun gcd(a: Int, b: Int): Int = if (b == 0) a else gcd(b, a % b)

@Composable
private fun CompactKey(label: String, onClick: () -> Unit) {
    FilledTonalButton(onClick = onClick,
        modifier = Modifier.padding(horizontal = 3.dp).height(40.dp),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(
            horizontal = 12.dp, vertical = 0.dp)) {
        Text(label, maxLines = 1, softWrap = false)
    }
}
