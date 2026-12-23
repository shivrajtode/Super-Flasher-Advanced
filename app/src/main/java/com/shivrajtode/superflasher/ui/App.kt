package com.shivrajtode.superflasher.ui

import android.app.Activity
import android.app.WallpaperManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.platform.LocalView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.shivrajtode.superflasher.R
import com.shivrajtode.superflasher.core.BackgroundMode
import com.shivrajtode.superflasher.core.JobManager
import com.shivrajtode.superflasher.core.JobStatus
import com.shivrajtode.superflasher.core.Mode
import com.shivrajtode.superflasher.core.ModeRefresh
import com.shivrajtode.superflasher.core.ModeStore
import com.shivrajtode.superflasher.core.SettingsStore
import com.shivrajtode.superflasher.engine.FlashEngine
import java.io.File
import kotlin.coroutines.coroutineContext
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private enum class SubScreen { NONE, ABOUT, SETUP, TOOL }

@Composable
fun SuperFlasherApp() {
    val context = LocalContext.current
    // Small toast only: short pill above the nav bar, never a big snackbar
    // covering it. Long/technical messages are shortened for display.
    var toast by remember { mutableStateOf<Pair<String, Long>?>(null) }
    fun showToast(msg: String) {
        val short = com.shivrajtode.superflasher.core.ToastText.short(msg)
        if (short.isNotEmpty()) toast = short to System.nanoTime()
    }

    val settingsStore = remember { SettingsStore(context.applicationContext) }
    val settings by settingsStore.settings.collectAsState()
    val modeStore = remember { ModeStore(context.applicationContext) }
    var mode by remember { mutableStateOf(modeStore.current()) }

    // Mode permission refresh (vc23): saved mode is only a preference.
    // Every start/resume re-checks reality (Shizuku binder + permission,
    // su presence — no popups on start). If the permission was removed
    // outside the app, fall back truthfully instead of showing a stale
    // Shizuku/Root selection; tapping that mode re-requests permission.
    fun refreshModePermission() {
        val result = ModeRefresh.refresh(modeStore.current())
        if (result.changed) {
            mode = result.effective
            modeStore.set(result.effective)
            result.message?.let { showToast(it) }
        } else if (mode != result.effective) {
            mode = result.effective
        }
    }
    LaunchedEffect(Unit) { refreshModePermission() }
    // vc57: USB-attach alias ON only in Non-root. Root/Shizuku must
    // never trigger Android's USB popup on plug-in.
    LaunchedEffect(mode) {
        withContext(Dispatchers.IO) {
            try {
                val pm = context.packageManager
                val alias = android.content.ComponentName(
                    context, "com.shivrajtode.superflasher.UsbAttachAlias")
                val want = if (mode == com.shivrajtode.superflasher.core.Mode.NON_ROOT)
                    android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                else
                    android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                if (pm.getComponentEnabledSetting(alias) != want) {
                    pm.setComponentEnabledSetting(
                        alias, want,
                        android.content.pm.PackageManager.DONT_KILL_APP)
                }
            } catch (_: Throwable) { /* popup guard is best-effort */ }
        }
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refreshModePermission()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var deps by remember { mutableStateOf<AppDeps?>(null) }
    LaunchedEffect(Unit) {
        val appContext = context.applicationContext
        deps = withContext(Dispatchers.IO) {
            val engine = FlashEngine(appContext)
            val jobs = JobManager.get(appContext, ::showToast)
            AppDeps(engine, jobs, ::showToast)
        }
    }

    var backdropReady by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        // Let the first frame draw before creating the backdrop layer.
        withFrameNanos { }
        withFrameNanos { }
        backdropReady = true
    }

    DisposableEffect(settings.keepScreenOn) {
        val activity = context as? Activity
        if (settings.keepScreenOn) {
            activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose { }
    }

    SuperFlasherTheme(settings) {
        var tab by remember { mutableIntStateOf(0) }
        var sub by remember { mutableStateOf(SubScreen.NONE) }
        var tool by remember { mutableStateOf("") }
        var homeInitialAction by remember { mutableStateOf<String?>(null) }
        val tabs = remember { listOf(
            TabItem("Home", R.drawable.ic_home),
            TabItem("Files", R.drawable.ic_phone),
            TabItem("Storage", R.drawable.ic_storage),
            TabItem("Tools", R.drawable.ic_tools),
            TabItem("Console", R.drawable.ic_terminal),
            TabItem("Settings", R.drawable.ic_gear),
        ) }
        // vc57 perf: root collects only two booleans (distinct), NOT the
        // whole JobState. Before, every progress/log tick recomposed the
        // entire app (current screen included) — visible lag during jobs.
        // The popup collects the full state itself (JobSheetHost below).
        val jobRunning by remember(deps) {
            deps?.jobs?.state?.map { it.status == JobStatus.RUNNING }
                ?.distinctUntilChanged() ?: flowOf(false)
        }.collectAsState(false)
        val jobPopupShowing by remember(deps) {
            deps?.jobs?.state?.map { it.status != JobStatus.IDLE }
                ?.distinctUntilChanged() ?: flowOf(false)
        }.collectAsState(false)
        val badges = if (jobRunning) mapOf(0 to 1) else emptyMap()
        val showSetup = !settings.onboardingDone || sub == SubScreen.SETUP
        val backdrop = rememberBackdrop(
            enabled = backdropReady && !showSetup && settings.floatingBar && settings.liquidGlass && settings.blurEnabled,
        )
        val selectTab: (Int) -> Unit = { index ->
            // vc46: tapping a tab is a FRESH entry -> top of the tab.
            // Back from a tool does not come through here, so Tools
            // keeps its place on back (user's vc44 request).
            if (index == 3) UiMemory.scroll.remove("tools")
            tab = index
            sub = SubScreen.NONE
        }

        // Back never closes the app on a single press: sub-screen -> back,
        // other tab -> Home, Home -> double-back within 2s to exit.
        var lastBackAt by remember { androidx.compose.runtime.mutableLongStateOf(0L) }
        BackHandler {
            val outcome = com.shivrajtode.superflasher.core.BackLogic.decide(
                subScreenOpen = sub != SubScreen.NONE && settings.onboardingDone,
                tab = tab,
                lastBackAtMs = lastBackAt,
                nowMs = System.currentTimeMillis(),
            )
            when (outcome) {
                com.shivrajtode.superflasher.core.BackLogic.Outcome.CLOSE_SUBSCREEN ->
                    sub = SubScreen.NONE
                com.shivrajtode.superflasher.core.BackLogic.Outcome.GO_HOME_TAB -> tab = 0
                com.shivrajtode.superflasher.core.BackLogic.Outcome.SHOW_EXIT_TOAST -> {
                    lastBackAt = System.currentTimeMillis()
                    showToast("Press back again to exit")
                }
                com.shivrajtode.superflasher.core.BackLogic.Outcome.EXIT ->
                    (context as? Activity)?.finish()
            }
        }

        // Software blur snapshot: guaranteed even when device blur is off
        // or RenderEffect no-ops. Captured once when the popup appears.
        var blurredBackdrop by remember { mutableStateOf<Bitmap?>(null) }
        var backdropReady by remember { mutableStateOf(false) }
        LaunchedEffect(jobPopupShowing, settings.blurEnabled) {
            // Capture BEFORE any scrim draws: vc39 captured after the
            // black scrim + dialog dim, so the "blur" was a black screen.
            // backdropReady stays false (no scrim) until capture finishes.
            backdropReady = false
            blurredBackdrop = null
            if (jobPopupShowing && settings.blurEnabled) {
                blurredBackdrop = (context as? Activity)?.let {
                    SoftwareBlur.captureWindowBlurred(it)
                }
            }
            backdropReady = true
        }
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
        ) { padding ->
            // Real in-app blur of everything behind the job popup.
            // FLAG_BLUR_BEHIND alone did nothing on the user's tablet
            // (cross-window blur disabled there), so blur our own content
            // with Compose RenderEffect (API 31+, no-op below + scrim).
            // Stability first: no RenderEffect/graphicsLayer blur here.
            // Blurred PixelCopy snapshot + scrim overlay below instead.
            Box(Modifier.fillMaxSize()) {
                val d = deps
                val screenKey = when {
                    showSetup -> "setup"
                    sub == SubScreen.TOOL -> "tool:$tool"
                    sub != SubScreen.NONE -> sub.name
                    else -> "tab:$tab"
                }
                PageTransition(screenKey, tab, settings, backdrop, Modifier.padding(padding)) {
                    when {
                        showSetup -> SetupScreen(
                            mode = mode,
                            onModeChange = { m -> mode = m; modeStore.set(m) },
                            showMessage = { msg -> showToast(msg) },
                            onDone = {
                                settingsStore.update { it.copy(onboardingDone = true) }
                                sub = SubScreen.NONE
                            },
                        )
                        d == null -> {
                            Column(Modifier.fillMaxSize().padding(16.dp)) {
                                Text("Super Flasher", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                                Text("ADVANCED", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                        sub == SubScreen.ABOUT -> AboutScreen { sub = SubScreen.NONE }
                        sub == SubScreen.TOOL -> when (tool) {
                            "rescue" -> RescueDoctorScreen(d, onBack = { sub = SubScreen.NONE }) { action ->
                                homeInitialAction = action
                                tab = 0
                                sub = SubScreen.NONE
                            }
                            "payload" -> PayloadScreen(d) { sub = SubScreen.NONE }
                            "remote" -> RemoteFirmwareScreen(d) { sub = SubScreen.NONE }
                            "patch" -> RootPatchScreen(d) { sub = SubScreen.NONE }
                            "wireless" -> WirelessScreen(
                                d,
                                onBack = { sub = SubScreen.NONE },
                                onOpenTool = { t -> tool = t; sub = SubScreen.TOOL },
                                onOpenTab = { index -> tab = index; sub = SubScreen.NONE },
                            )
                            "apps" -> AppManagerScreen(d) { sub = SubScreen.NONE }
                            "logcat" -> LogcatScreen(d) { sub = SubScreen.NONE }
                            "partitions" -> PartitionsScreen(d) { sub = SubScreen.NONE }
                            "backups" -> BackupsScreen(d) { sub = SubScreen.NONE }
                            else -> HomeScreen(d, settings, mode, onModeChange = { m ->
                                mode = m; modeStore.set(m)
                            }, onOpenTool = { t -> tool = t; sub = SubScreen.TOOL })
                        }
                        tab == 0 -> HomeScreen(
                            d, settings, mode,
                            onModeChange = { m -> mode = m; modeStore.set(m) },
                            onOpenTool = { t -> tool = t; sub = SubScreen.TOOL },
                            initialAction = homeInitialAction,
                        )
                        tab == 1 -> FilesScreen(d)
                        tab == 2 -> StorageScreen(d)
                        tab == 3 -> ToolsTabScreen(
                            d,
                            onOpenTool = { t -> tool = t; sub = SubScreen.TOOL },
                            onHomeAction = { action ->
                                homeInitialAction = action
                                tab = 0
                            },
                        )
                        tab == 4 -> ConsoleScreen(d)
                        else -> SettingsScreen(
                            d, settings, settingsStore::update, mode,
                            onOpenAbout = { sub = SubScreen.ABOUT },
                            onOpenSetup = { sub = SubScreen.SETUP },
                            onQuit = { d.jobs.clearForQuit(); (context as? Activity)?.finishAndRemoveTask() },
                        )
                    }
                }

                if (!showSetup) {
                    val bottom = Modifier.align(Alignment.BottomCenter)
                    if (settings.floatingBar) {
                        FloatingTabBar(tabs, tab, badges, settings, backdrop, selectTab, bottom.padding(padding))
                    } else {
                        // NavigationBar draws to the edges and applies system insets to its items.
                        ClassicTabBar(tabs, tab, badges, settings, backdrop, selectTab, bottom)
                    }
                }

                // Small toast pill, always above the navigation bar.
                val currentToast = toast
                if (currentToast != null) {
                    LaunchedEffect(currentToast.second) {
                        delay(2000)
                        if (toast?.second == currentToast.second) toast = null
                    }
                    Box(
                        Modifier.align(Alignment.BottomCenter)
                            .padding(padding)
                            .padding(bottom = 92.dp, start = 24.dp, end = 24.dp)
                            .clip(RoundedCornerShape(24.dp))
                            .background(MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.94f))
                            .padding(horizontal = 16.dp, vertical = 9.dp),
                    ) {
                        Text(
                            currentToast.first,
                            color = MaterialTheme.colorScheme.inverseOnSurface,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 2,
                        )
                    }
                }

                if (!showSetup) {
                    var showSplash by remember { mutableStateOf(true) }
                    if (showSplash) {
                        SplashMorph(Modifier.padding(padding)) { showSplash = false }
                    }
                }
                if (jobPopupShowing && backdropReady) {
                    val bmp = blurredBackdrop
                    if (bmp != null) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = null,
                            contentScale = ContentScale.FillBounds,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                    // Light scrim over blurred snapshot; translucent (never
                    // black) if capture failed, content stays visible.
                    Box(
                        Modifier.fillMaxSize()
                            .background(Color.Black.copy(alpha = if (bmp != null) 0.15f else 0.35f)),
                    )
                }
            }
        }

        val d = deps
        if (d != null && jobPopupShowing) {
            JobSheetHost(d, mode, settings.blurEnabled)
        }
        // Inbuilt updates: check GitHub Releases on launch; a newer
        // version shows the update popup (not during first setup).
        if (!showSetup) {
            UpdateChecker { msg -> showToast(msg) }
        }
        // Crash safe-mode: after repeated crashes, suggest turning blur
        // off (3+ crashes: blur is turned off automatically).
        if (!showSetup) {
            var crashDecision by remember {
                mutableStateOf(
                    com.shivrajtode.superflasher.core.CrashGuard.decision(
                        com.shivrajtode.superflasher.core.CrashGuard.crashCount(context),
                        com.shivrajtode.superflasher.core.CrashGuard.dismissedAt(context),
                        settings.blurEnabled,
                    ),
                )
            }
            LaunchedEffect(crashDecision) {
                if (crashDecision == com.shivrajtode.superflasher.core.CrashGuard.Decision.AUTO_TURN_OFF) {
                    settingsStore.update { it.copy(blurEnabled = false) }
                }
            }
            if (crashDecision != com.shivrajtode.superflasher.core.CrashGuard.Decision.NONE) {
                val auto = crashDecision ==
                    com.shivrajtode.superflasher.core.CrashGuard.Decision.AUTO_TURN_OFF
                AlertDialog(
                    onDismissRequest = {
                        com.shivrajtode.superflasher.core.CrashGuard.dismiss(context)
                        crashDecision = com.shivrajtode.superflasher.core.CrashGuard.Decision.NONE
                    },
                    title = { Text("The app crashed a few times") },
                    text = {
                        Text(
                            if (auto) {
                                "Blur effects were turned off automatically to keep the app stable on your phone. " +
                                    "You can turn blur back on anytime in Settings."
                            } else {
                                "Blur effects can be heavy on some phones and may cause crashes. " +
                                    "Turning blur off can make the app more stable. You can change this anytime in Settings."
                            },
                        )
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            if (!auto) settingsStore.update { it.copy(blurEnabled = false) }
                            com.shivrajtode.superflasher.core.CrashGuard.reset(context)
                            crashDecision = com.shivrajtode.superflasher.core.CrashGuard.Decision.NONE
                        }) { Text(if (auto) "OK" else "Turn off blur") }
                    },
                    dismissButton = {
                        if (!auto) {
                            TextButton(onClick = {
                                com.shivrajtode.superflasher.core.CrashGuard.dismiss(context)
                                crashDecision = com.shivrajtode.superflasher.core.CrashGuard.Decision.NONE
                            }) { Text("Keep blur on") }
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun PageTransition(
    screenKey: String,
    tab: Int,
    settings: com.shivrajtode.superflasher.core.AppSettings,
    backdrop: BackdropState,
    modifier: Modifier,
    content: @Composable () -> Unit,
) {
    var previousTab by remember { mutableIntStateOf(tab) }
    SideEffect { previousTab = tab }
    Box(
        modifier.fillMaxSize()
            .captureBackdrop(backdrop)
            .background(MaterialTheme.colorScheme.background),
    ) {
        AppBackground(settings)
        key(screenKey) {
            // vc52: EVERY opening animates — tab switch slides sideways,
            // tool/sub-screen opening rises gently. Single screen only,
            // no ghost/overlap (old screen is gone before this composes).
            val direction = when {
                tab > previousTab -> 1f
                tab < previousTab -> -1f
                else -> 0f
            }
            val progress = remember { Animatable(0f) }
            LaunchedEffect(progress) {
                progress.animateTo(1f, animationSpec = tween(durationMillis = 230))
            }
            val transition = Modifier.graphicsLayer {
                val rest = 1f - progress.value
                translationX = direction * 22.dp.toPx() * rest
                translationY = if (direction == 0f) 14.dp.toPx() * rest else 0f
                alpha = 0.35f + 0.65f * progress.value
                scaleX = 0.992f + 0.008f * progress.value
                scaleY = 0.992f + 0.008f * progress.value
            }
            Box(
                Modifier.widthIn(max = 900.dp).fillMaxSize().align(Alignment.TopCenter).then(transition),
            ) { content() }
        }
    }
}

@Composable
private fun AppBackground(settings: com.shivrajtode.superflasher.core.AppSettings) {
    val context = LocalContext.current
    val mode = settings.backgroundMode
    val path = settings.customBackgroundPath
    if (mode != BackgroundMode.NONE) {
        val bitmap = produceState<ImageBitmap?>(null, mode, path) {
            value = null
            value = withContext(Dispatchers.IO) {
                try {
                    when (mode) {
                        BackgroundMode.CUSTOM -> {
                            if (!File(path).isFile) return@withContext null
                            val maxWidth = 1080
                            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                            BitmapFactory.decodeFile(path, options)
                            if (options.outWidth <= 0 || options.outHeight <= 0) return@withContext null
                            // Decode close to the target width before the final proportional resize.
                            options.inSampleSize = Integer.highestOneBit((options.outWidth / maxWidth).coerceAtLeast(1))
                            options.inJustDecodeBounds = false
                            val image = BitmapFactory.decodeFile(path, options) ?: return@withContext null
                            if (image.width <= maxWidth) image else {
                                val height = (image.height * (maxWidth.toFloat() / image.width)).roundToInt().coerceAtLeast(1)
                                Bitmap.createScaledBitmap(image, maxWidth, height, true)
                            }
                        }
                        BackgroundMode.WALLPAPER -> {
                            val drawable = WallpaperManager.getInstance(context).drawable ?: return@withContext null
                            val image = Bitmap.createBitmap(720, 1280, Bitmap.Config.ARGB_8888)
                            drawable.setBounds(0, 0, image.width, image.height)
                            drawable.draw(android.graphics.Canvas(image))
                            image
                        }
                        BackgroundMode.NONE -> null
                    }?.asImageBitmap()
                } catch (e: Exception) {
                    null
                }
            }
        }.value
        Box(Modifier.fillMaxSize()) {
            if (bitmap != null) {
                Image(
                    bitmap = bitmap,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize()
                        .then(if (settings.progressiveBlur && settings.blurEnabled) Modifier.blur(18.dp) else Modifier),
                    contentScale = ContentScale.Crop,
                )
            } else {
                Box(
                    Modifier.fillMaxSize().background(
                        Brush.verticalGradient(
                            listOf(
                                MaterialTheme.colorScheme.primaryContainer,
                                MaterialTheme.colorScheme.tertiaryContainer,
                                MaterialTheme.colorScheme.surface,
                            ),
                        ),
                    ),
                )
            }
            // Readability scrim, stronger toward the bottom (progressive).
            Box(
                Modifier.fillMaxSize().background(
                    Brush.verticalGradient(
                        listOf(
                            MaterialTheme.colorScheme.surface.copy(alpha = 0.45f),
                            MaterialTheme.colorScheme.surface.copy(alpha = 0.72f),
                            MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
                        ),
                    ),
                ),
            )
        }
    }
}

/**
 * Real app-open morph: the splash logo mark starts at splash size in the
 * centre (matching the system splash icon) and moves up-left into the
 * Home header area while shrinking and fading; Home is already interactive
 * underneath. Tapping the mark skips instantly.
 */
@Composable
private fun SplashMorph(modifier: Modifier, onFinish: () -> Unit) {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        if (coroutineContext[MotionDurationScale]?.scaleFactor != 0f) {
            withTimeoutOrNull(450) {
                progress.animateTo(1f, animationSpec = tween(durationMillis = 400))
            }
        }
        onFinish()
    }
    Box(
        modifier.fillMaxSize().drawBehind {
            val alpha = (1f - progress.value * 3f).coerceIn(0f, 1f)
            if (alpha > 0f) drawRect(Color(0xFFFDBE91).copy(alpha = alpha))
        },
    ) {
        Image(
            painter = painterResource(R.drawable.ic_launcher_foreground),
            contentDescription = "Super Flasher Advanced",
            modifier = Modifier
                .align(Alignment.Center)
                .size(132.dp)
                .graphicsLayer {
                    val p = progress.value
                    // Centre -> top-left header, in px approximations.
                    translationX = -p * 420f
                    translationY = -p * 760f
                    scaleX = 1f - p * (88f / 132f)
                    scaleY = scaleX
                    alpha = 1f - (p - 0.75f).coerceAtLeast(0f) * 4f
                }
                .clip(CircleShape)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onFinish,
                ),
            contentScale = ContentScale.Crop,
        )
    }
}

@Composable
private fun JobSheetHost(deps: AppDeps, mode: Mode, blurEnabled: Boolean) {
    // Full job state is collected HERE only, so progress/log ticks
    // recompose the popup, never the screen behind it (vc57).
    val state by deps.jobs.state.collectAsState()
    if (state.status != JobStatus.IDLE) {
        JobSheet(deps, state, mode, blurEnabled) { deps.jobs.clear() }
    }
}

@Composable
private fun JobSheet(
    deps: AppDeps,
    state: com.shivrajtode.superflasher.core.JobState,
    mode: Mode,
    blurEnabled: Boolean = true,
    onClose: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    var confirmCancel by remember { mutableStateOf(false) }
    val running = state.status == JobStatus.RUNNING
    val scroll = rememberTopScrollState()
    LaunchedEffect(state.log.size) {
        // vc57 popup fix: follow new lines only if already near the
        // bottom; if user scrolled up to read, never yank him down.
        if (scroll.maxValue == 0 || scroll.value >= scroll.maxValue - 240) {
            scroll.animateScrollTo(scroll.maxValue)
        }
    }
    // Live device state for the small chip above the big popup. Reads
    // the detector cache only (never probes during a job, so the
    // transfer is never raced); the job thread's own probes refresh it.
    var device by remember { mutableStateOf(deps.engine.currentDetected()) }
    LaunchedEffect(Unit) {
        while (true) {
            try { device = deps.engine.currentDetected() } catch (t: Throwable) { /* chip is cosmetic */ }
            delay(1000)
        }
    }
    Dialog(
        onDismissRequest = { if (!running) onClose() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        // Full-background blur behind the flashing popup (real window
        // blur on API 31+, scrim fallback below).
        val view = LocalView.current
        SideEffect {
          try {
            val window = (view.parent as? DialogWindowProvider)?.window
            if (window != null) {
                window.setDimAmount(0.12f)
                if (blurEnabled && android.os.Build.VERSION.SDK_INT >= 31) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                    window.attributes = window.attributes.apply { blurBehindRadius = 48 }
                }
            }
          } catch (t: Throwable) { /* window blur is optional, never crash popup */ }
        }
        Box(
            Modifier.fillMaxSize()
                .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.45f))
                .padding(horizontal = 16.dp, vertical = 24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                Modifier.widthIn(max = 560.dp).fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // Small popup above the big one: live device state,
                // device jobs only (local extract/zip/storage: no chip).
                if (com.shivrajtode.superflasher.core.JobChipPolicy.showsDeviceChip(state.title)) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    shadowElevation = 6.dp,
                ) {
                    Row(
                        Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier.size(8.dp).clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            buildString {
                                if (deps.engine.wirelessConnected &&
                                    device.state == com.shivrajtode.superflasher.engine.DetectedState.NONE) {
                                    append(deps.engine.wirelessLabel())
                                } else {
                                    append(device.headline)
                                    device.serial?.takeIf { it.isNotBlank() }
                                        ?.let { append(" \u2022 $it") }
                                }
                                append(" \u2022 ${mode.label}")
                            },
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                }
                Card(
                    shape = RoundedCornerShape(28.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    ),
                    // vc57: bounded height so buttons are ALWAYS
                    // visible; only the log area shrinks/scrolls.
                    modifier = Modifier.fillMaxWidth().heightIn(max = 640.dp),
                    elevation = CardDefaults.cardElevation(defaultElevation = appCardElevation()),
                    border = appCardBorder(),
                ) {
                    Column(Modifier.padding(24.dp)) {
                        Text(
                            when (state.status) {
                                JobStatus.RUNNING -> state.title
                                JobStatus.SUCCESS -> "Done: ${state.title}"
                                JobStatus.FAILED -> "Failed: ${state.title}"
                                JobStatus.CANCELLED -> "Cancelled"
                                JobStatus.IDLE -> state.title
                            },
                            style = MaterialTheme.typography.headlineSmall,
                        )
                        Spacer(Modifier.height(16.dp))
                        if (running) {
                            if (state.progressTotal > 0) {
                                // Smooth bar between integer % steps from
                                // binary adb/fastboot (vc28, like Non-root).
                                val smoothFraction by animateFloatAsState(
                                    targetValue = state.fraction,
                                    animationSpec = tween(450),
                                    label = "job-progress",
                                )
                                LinearWavyProgressIndicator(
                                    progress = { smoothFraction },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Text(
                                    "${state.progressLabel} ${(state.fraction * 100).toInt()}%",
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            } else {
                                LinearProgressIndicator(Modifier.fillMaxWidth())
                                if (state.progressLabel.isNotBlank()) {
                                    Text(state.progressLabel, style = MaterialTheme.typography.labelMedium)
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                        } else if (state.resultMessage.isNotBlank()) {
                            Text(state.resultMessage, style = MaterialTheme.typography.bodyMedium)
                            Spacer(Modifier.height(8.dp))
                        }
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                            modifier = Modifier.fillMaxWidth()
                                .weight(1f, fill = false)
                                .heightIn(min = 140.dp, max = 360.dp),
                        
                            elevation = CardDefaults.cardElevation(defaultElevation = appCardElevation()),
                            border = appCardBorder(),
                        ) {
                            // vc57: render only the log tail. Joining +
                            // laying out up to 2400 lines on every tick
                            // was a major lag source; Copy log / saved
                            // log still carry the full log.
                            val logTail = remember(state.log.size, state.log.lastOrNull()) {
                                state.log.takeLast(300).joinToString("\n")
                            }
                            // vc57: draggable scrollbar thumb (same as
                            // every list), full lines never half-cut:
                            // bottom padding lets the last line scroll
                            // fully into view above the card edge.
                            FastScrollColumn(state = scroll) {
                                Text(
                                    logTail,
                                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.padding(
                                        start = 10.dp, end = 30.dp,
                                        top = 10.dp, bottom = 16.dp),
                                )
                            }
                        }
                        Spacer(Modifier.height(16.dp))
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (!running) {
                                OutlinedButton(onClick = onClose) { Text("Close") }
                                Spacer(Modifier.width(8.dp))
                            }
                            TextButton(onClick = {
                                clipboard.setText(AnnotatedString(state.log.joinToString("\n")))
                                deps.showMessage("Log copied")
                            }) { Text("Copy log") }
                            Spacer(Modifier.width(8.dp))
                            if (running) {
                                Button(onClick = {
                                    if (state.writingPartition) confirmCancel = true
                                    else deps.jobs.cancel()
                                }) { Text("Cancel") }
                            } else {
                                Button(onClick = onClose) { Text("Done") }
                            }
                        }
                    }
                }
            }
        }
    }
    if (confirmCancel) {
        AlertDialog(
            onDismissRequest = { confirmCancel = false },
            title = { Text("Cancel during partition write?") },
            text = {
                Text("A partition is being written right now. Cancelling can leave the target unbootable. Cancel anyway?")
            },
            confirmButton = {
                Button(onClick = {
                    confirmCancel = false
                    deps.jobs.cancel()
                }) { Text("Cancel anyway") }
            },
            dismissButton = {
                TextButton(onClick = { confirmCancel = false }) { Text("Keep going") }
            },
        )
    }
}
