package com.shivrajtode.superflasher

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * vc57 optimisation guards (user: "app optimise karo, lag hota thoda").
 * Source-scan style like DesignPolishTest: these pin the structural
 * fixes so a future edit cannot silently reintroduce the lag.
 */
class PerfVc57Test {

    private fun mainDir(): File {
        val a = File("app/src/main/java/com/shivrajtode/superflasher")
        if (a.isDirectory) return a
        return File("src/main/java/com/shivrajtode/superflasher")
    }

    private fun read(rel: String): String = File(mainDir(), rel).readText()

    @Test
    fun rootDoesNotCollectWholeJobState() {
        // Every progress/log tick used to recompose the whole app.
        val app = read("ui/App.kt")
        assertFalse(
            "root must not collect full JobState",
            app.contains("val jobState = deps?.jobs?.state?.collectAsState()"),
        )
        assertTrue(app.contains("distinctUntilChanged()"))
        assertTrue(app.contains("JobSheetHost"))
    }

    @Test
    fun jobLogRenderIsTailCapped() {
        val app = read("ui/App.kt")
        assertTrue(app.contains("state.log.takeLast(300)"))
    }

    @Test
    fun logBatchingAndProgressThrottlePresent() {
        val jm = read("core/JobManager.kt")
        assertTrue(jm.contains("pendingLog"))
        assertTrue(jm.contains("flushLog() // vc57"))
        assertTrue(jm.contains("lastProgressMs"))
    }

    @Test
    fun scrollThumbIsIsolatedFromContent() {
        val fs = read("ui/FastScroll.kt")
        assertTrue(fs.contains("LazyScrollThumb(state)"))
        assertTrue(fs.contains("ColumnScrollThumb(state)"))
    }

    @Test
    fun detectorPollingPausesInBackground() {
        val home = read("ui/HomeScreen.kt")
        assertTrue(home.contains("repeatOnLifecycle(Lifecycle.State.RESUMED)"))
    }

    @Test
    fun disconnectIsInstantViaDetachBroadcast() {
        val home = read("ui/HomeScreen.kt")
        assertTrue(home.contains("ACTION_USB_DEVICE_DETACHED"))
        assertTrue(home.contains("onUsbDetached()"))
        // Debouncer: forceNone immediate, NONE no longer needs 3 polls.
        val deb = com.shivrajtode.superflasher.engine.DetectionDebouncer(required = 2)
        val connected = com.shivrajtode.superflasher.engine.DetectedDevice.NONE.copy(
            state = com.shivrajtode.superflasher.engine.DetectedState.SIDELOAD)
        deb.offer(connected); deb.offer(connected)
        assertTrue(deb.current.state ==
            com.shivrajtode.superflasher.engine.DetectedState.SIDELOAD)
        assertTrue(deb.forceNone().state ==
            com.shivrajtode.superflasher.engine.DetectedState.NONE)
    }

    @Test
    fun rootNeverTriggersUsbPopup() {
        val ops = read("engine/Operations.kt")
        assertTrue(ops.contains("Mode.ROOT ||"))
        assertTrue(ops.contains("NEVER fall through to the Non-root"))
        val manifest = listOf(
            File("app/src/main/AndroidManifest.xml"),
            File("src/main/AndroidManifest.xml"),
        ).first { it.isFile }.readText()
        // USB attach filter only on the alias, disabled by default.
        assertTrue(manifest.contains("UsbAttachAlias"))
        assertTrue(manifest.contains("android:enabled=\"false\""))
        val app = read("ui/App.kt")
        assertTrue(app.contains("UsbAttachAlias"))
        assertTrue(app.contains("Mode.NON_ROOT"))
    }

    @Test
    fun rootSideloadProgressStreamsUnbuffered() {
        val bt = read("engine/BinaryTransport.kt")
        assertTrue(bt.contains("stdbuf -o0 -e0"))
        val svc = read("core/ShizukuShellService.kt")
        assertTrue(svc.contains("stdbuf"))
        // Parser: real adb serving line yields the percent.
        assertTrue(
            com.shivrajtode.superflasher.engine.BinaryOutputParser
                .sideloadPercent("serving: 'rom.zip'  (~47%)    ") == 47)
    }

    @Test
    fun jobPopupLogScrollsButtonsVisibleNoClippedLines() {
        val app = read("ui/App.kt")
        assertTrue(app.contains("FastScrollColumn(state = scroll)"))
        assertTrue(app.contains("heightIn(max = 640.dp)"))
        assertTrue(app.contains("heightIn(min = 140.dp, max = 360.dp)"))
        assertTrue(app.contains("bottom = 16.dp"))
        // Copy log still present in the popup.
        assertTrue(app.contains("Copy log"))
    }

    @Test
    fun consoleClearHistoryAndGrowingInput() {
        val logic = com.shivrajtode.superflasher.core.ConsoleHistoryLogic
        var h = logic.add(emptyList(), "adb devices")
        h = logic.add(h, "fastboot devices")
        h = logic.add(h, "adb devices") // dedupe -> moves to top
        assertTrue(h == listOf("adb devices", "fastboot devices"))
        assertTrue(logic.remove(h, "adb devices") == listOf("fastboot devices"))
        assertTrue(logic.add(h, "  ") == h)
        val ui = read("ui/OtherScreens.kt")
        assertTrue(ui.contains("Clear command"))
        assertTrue(ui.contains("Recent commands"))
        assertTrue(ui.contains("maxLines = 6"))
        assertTrue(ui.contains("singleLine = false"))
    }

    @Test
    fun releaseBuildIsMinifiedWithShizukuKeep() {
        val gradle = listOf(
            File("app/build.gradle.kts"),
            File("build.gradle.kts"),
        ).first { it.isFile }.readText()
        assertTrue(gradle.contains("isMinifyEnabled = true"))
        assertTrue(gradle.contains("isShrinkResources = true"))
        val rules = listOf(
            File("app/proguard-rules.pro"),
            File("proguard-rules.pro"),
        ).first { it.isFile }.readText()
        // Shizuku instantiates this class by name in its own process.
        assertTrue(rules.contains("ShizukuShellService"))
    }
}
