package com.shivrajtode.superflasher.core

import java.io.File

/** Partition catalogue shown in Flash / Erase (full list + custom entry). */
object Partitions {
    val ALL = listOf(
        "boot", "recovery", "vbmeta", "vbmeta_system", "dtbo", "vendor_boot",
        "init_boot", "super", "system", "system_ext", "vendor", "product",
        "odm", "userdata", "cache", "metadata", "persist", "modem", "abl",
        "xbl", "xbl_config", "tz", "hyp", "rpm", "keymaster", "cmnlib",
        "cmnlib64", "devcfg", "devinfo", "bluetooth", "dsp", "logo", "splash",
        "bootloader", "aboot", "sbl1", "efs", "modemst1", "modemst2", "fsg",
        "fsc", "frp", "apdp", "msadp", "misc", "splash2", "vbmeta_vendor",
    )
    val RISKY = setOf(
        "boot", "init_boot", "vendor_boot", "recovery", "vbmeta", "vbmeta_system",
        "vbmeta_vendor", "dtbo", "super", "system", "system_ext", "vendor",
        "product", "odm", "userdata", "persist", "modem", "abl", "xbl",
        "xbl_config", "tz", "hyp", "rpm", "keymaster", "cmnlib", "cmnlib64",
        "devcfg", "devinfo", "bluetooth", "dsp", "bootloader", "aboot", "sbl1",
        "efs", "modemst1", "modemst2", "fsg", "fsc", "frp", "apdp", "msadp",
    )
    fun isRisky(name: String): Boolean {
        val n = name.lowercase()
        return n in RISKY || n.removeSuffix("_a").removeSuffix("_b") in RISKY
    }
    fun filter(query: String): List<String> =
        if (query.isBlank()) ALL else ALL.filter { it.contains(query.trim().lowercase()) }
    fun isValidName(name: String): Boolean = name.matches(Regex("[A-Za-z0-9_.\\-]+"))
}

/** Two sequential warning popups before erase; second is type-to-confirm. */
class EraseGate(val partition: String) {
    enum class Stage { WARNING_1, WARNING_2_TYPE, APPROVED, CANCELLED }
    var stage: Stage = Stage.WARNING_1
        private set
    fun confirmFirst(): Stage {
        if (stage == Stage.WARNING_1) stage = Stage.WARNING_2_TYPE
        return stage
    }
    fun confirmTyped(typed: String): Boolean {
        if (stage == Stage.WARNING_2_TYPE && typed == partition) {
            stage = Stage.APPROVED
            return true
        }
        return false
    }
    fun cancel() { stage = Stage.CANCELLED }
}

/** Files-tab state: no device must never show loading. */
enum class FilesState { NO_DEVICE, WRONG_MODE, LOADING, READY, ERROR }

object FilesStateLogic {
    /** kindLabel null = nothing on USB. Only ADB may enter LOADING. */
    fun initialState(kindLabel: String?): FilesState = when (kindLabel) {
        null -> FilesState.NO_DEVICE
        "ADB device" -> FilesState.LOADING
        else -> FilesState.WRONG_MODE
    }
    fun shouldLoad(kindLabel: String?): Boolean = kindLabel == "ADB device"

    // vc34: no device must never show the loading skeleton (Field report:
    // /sdcard skeleton forever with nothing plugged in). The screen
    // checks the detector FIRST and only enters LOADING (skeleton)
    // once a listable device is actually present; SD detection and
    // listing are never attempted without one (the Non-root SD probe
    // waited 30s for a device that was not there).
    const val DETECT_TIMEOUT_MS = 15_000L
    const val SD_TIMEOUT_MS = 15_000L
    const val LIST_TIMEOUT_MS = 40_000L
    /** Empty-state watcher cadence: one debounced probe, no storm. */
    const val WATCH_INTERVAL_MS = 2_500L

    /** May the Files tab attempt a listing for this detector state?
     *  [wirelessUsable] = wireless ADB connected AND binary route
     *  (the in-app Non-root engine is USB-only). */
    fun shouldList(stateName: String?, wirelessUsable: Boolean): Boolean =
        stateName == "ADB_DEVICE" || stateName == "RECOVERY" ||
            (wirelessUsable && (stateName == null || stateName == "NONE"))

    /** Screen state for a detector result, before any listing. */
    fun stateForDetected(stateName: String?, wirelessUsable: Boolean): FilesState = when {
        shouldList(stateName, wirelessUsable) -> FilesState.LOADING
        stateName == null || stateName == "NONE" -> FilesState.NO_DEVICE
        else -> FilesState.WRONG_MODE
    }
}

enum class PickerSort { NAME, SIZE, DATE, TYPE }

/**
 * Instant folder navigation state (Material file-manager pattern):
 * tapping a folder synchronously moves title/path/back-row to the new
 * folder with an EMPTY listing + loading skeleton. The previous folder's
 * rows must never render under the new title (vc20 ghost frames), and a
 * late result for an old path is dropped.
 */
data class FolderNavState<T>(
    val path: String,
    val entries: List<T> = emptyList(),
    val loading: Boolean = false,
) {
    fun navigate(newPath: String, cached: List<T>? = null): FolderNavState<T> =
        FolderNavState(newPath, cached ?: emptyList(), loading = cached == null)
    fun accept(resultPath: String, result: List<T>): FolderNavState<T> =
        if (resultPath == path) copy(entries = result, loading = false) else this
    fun fail(resultPath: String): FolderNavState<T> =
        if (resultPath == path) copy(entries = emptyList(), loading = false) else this
}

object PickerLogic {
    fun matches(file: File, extensions: List<String>): Boolean {
        if (file.isDirectory || extensions.isEmpty()) return true
        val n = file.name.lowercase()
        return extensions.any { n.endsWith(it.lowercase()) }
    }
    /** Stat each file exactly once; comparators never touch disk. IO only. */
    fun list(dir: File, query: String, sort: PickerSort): List<File> {
        val all = try { dir.listFiles()?.toList() ?: emptyList() } catch (e: Exception) { emptyList() }
        val q = query.trim().lowercase()
        data class Row(val f: File, val isDir: Boolean, val size: Long, val modified: Long)
        val rows = all.asSequence()
            .filter { q.isEmpty() || it.name.lowercase().contains(q) }
            .map { val d = it.isDirectory; Row(it, d, if (d) -1L else it.length(), it.lastModified()) }
            .toList()
        val cmp: Comparator<Row> = when (sort) {
            PickerSort.NAME -> compareBy { it.f.name.lowercase() }
            PickerSort.SIZE -> compareByDescending { it.size }
            PickerSort.DATE -> compareByDescending { it.modified }
            PickerSort.TYPE -> compareBy({ it.f.extension.lowercase() }, { it.f.name.lowercase() })
        }
        return rows.sortedWith(compareByDescending<Row> { it.isDir }.then(cmp)).map { it.f }
    }
    /** In-memory filter/sort of an already-loaded listing: zero disk IO. */
    fun filterEntries(
        entries: List<StorageEntry>, query: String, sort: PickerSort, showHidden: Boolean,
    ): List<StorageEntry> {
        val q = query.trim().lowercase()
        val filtered = entries.filter {
            (showHidden || !it.name.startsWith(".")) &&
                (q.isEmpty() || it.name.lowercase().contains(q))
        }
        val cmp: Comparator<StorageEntry> = when (sort) {
            PickerSort.NAME -> compareBy { it.name.lowercase() }
            PickerSort.SIZE -> compareByDescending { if (it.isDir) -1L else it.size }
            PickerSort.DATE -> compareByDescending { it.modified }
            PickerSort.TYPE -> compareBy({ it.name.substringAfterLast('.', "").lowercase() }, { it.name.lowercase() })
        }
        return filtered.sortedWith(compareByDescending<StorageEntry> { it.isDir }.then(cmp))
    }
}

data class ConsolePreset(val command: String, val description: String, val danger: Boolean)

object ConsolePresets {
    val ADB = listOf(
        ConsolePreset("adb devices -l", "List devices (detailed)", false),
        ConsolePreset("adb get-state", "Connection state", false),
        ConsolePreset("adb shell getprop ro.product.model", "Device model", false),
        ConsolePreset("adb shell getprop ro.build.version.release", "Android version", false),
        ConsolePreset("adb shell getprop ro.build.fingerprint", "Build fingerprint", false),
        ConsolePreset("adb shell getprop ro.boot.slot_suffix", "Active slot suffix", false),
        ConsolePreset("adb shell dumpsys battery", "Battery info", false),
        ConsolePreset("adb shell df -h", "Storage usage", false),
        ConsolePreset("adb shell pm list packages -3", "Installed user apps", false),
        ConsolePreset("adb shell tail -n 150 /tmp/recovery.log", "Recovery log, last 150 lines", false),
        ConsolePreset("adb shell mount -t ext4 /dev/block/mapper/vendor /vendor", "Mount vendor (black-screen recovery fix)", false),
        ConsolePreset("adb logcat -d -t 200", "Last 200 log lines", false),
        ConsolePreset("adb reboot", "Reboot to system", false),
        ConsolePreset("adb reboot bootloader", "Reboot to bootloader", false),
        ConsolePreset("adb reboot recovery", "Reboot to recovery", false),
        ConsolePreset("adb reboot sideload", "Reboot to sideload", false),
        ConsolePreset("adb reboot fastboot", "Reboot to fastbootd", false),
        ConsolePreset("adb remount", "Remount partitions read-write", true),
        ConsolePreset("adb shell pm clear com.android.settings", "Clear Settings app data", true),
        ConsolePreset("adb shell svc data disable", "Turn mobile data off", true),
        ConsolePreset("adb sideload", "Sideload zip (pick file)", true),
        ConsolePreset("adb install -r", "Install APK (pick file)", false),
        ConsolePreset("adb push", "Push file to target (pick file)", false),
        ConsolePreset("adb pull /sdcard/Download/", "Pull file to Download/SuperFlasher", false),
    )
    val FASTBOOT = listOf(
        ConsolePreset("fastboot devices", "List connected devices", false),
        ConsolePreset("fastboot getvar all", "Show every bootloader variable", false),
        ConsolePreset("fastboot getvar product", "Product name", false),
        ConsolePreset("fastboot getvar current-slot", "Active slot (A/B devices)", false),
        ConsolePreset("fastboot getvar is-userspace", "Are we in fastbootd?", false),
        ConsolePreset("fastboot getvar unlocked", "Bootloader unlocked?", false),
        ConsolePreset("fastboot oem device-info", "OEM device info", false),
        ConsolePreset("fastboot flashing get_unlock_ability", "Can the bootloader be unlocked?", false),
        ConsolePreset("fastboot continue", "Resume normal boot", false),
        ConsolePreset("fastboot reboot", "Reboot to system", false),
        ConsolePreset("fastboot reboot bootloader", "Reboot to bootloader", false),
        ConsolePreset("fastboot reboot recovery", "Reboot to recovery", false),
        ConsolePreset("fastboot reboot fastboot", "Reboot to fastbootd", false),
        ConsolePreset("fastboot flashing unlock", "Unlock bootloader (WIPES the device)", true),
        ConsolePreset("fastboot flashing lock", "Lock bootloader (WIPES the device)", true),
        ConsolePreset("fastboot flashing unlock_critical", "Unlock critical partitions", true),
        ConsolePreset("fastboot oem unlock", "Unlock bootloader, older devices (WIPES)", true),
        ConsolePreset("fastboot oem lock", "Lock bootloader, older devices", true),
        ConsolePreset("fastboot set_active a", "Switch active slot to A", true),
        ConsolePreset("fastboot set_active b", "Switch active slot to B", true),
        ConsolePreset("fastboot erase userdata", "Erase userdata (factory reset)", true),
        ConsolePreset("fastboot erase cache", "Erase cache", true),
        ConsolePreset("fastboot -w", "Wipe userdata + cache", true),
        ConsolePreset("fastboot getvar battery-voltage", "Battery voltage", false),
        ConsolePreset("fastboot getvar battery-soc-ok", "Battery charge OK?", false),
        ConsolePreset("fastboot flash boot", "Flash boot image (pick file)", true),
        ConsolePreset("fastboot flash recovery", "Flash recovery image (pick file)", true),
        ConsolePreset("fastboot boot", "Boot image without flashing (pick file)", false),
        ConsolePreset("fastboot update", "Update from zip (pick file)", true),
        ConsolePreset("fastboot fetch boot", "Fetch boot to Download/SuperFlasher", false),
    )
    /**
     * Danger = can wipe, lock/unlock, write a partition, delete data, or
     * persistently change the target. One confirmation popup before running.
     * Read-only and plain reboot commands are safe and run instantly.
     */
    fun isDangerCommand(cmd: String): Boolean {
        val c = " " + cmd.trim().lowercase().replace(Regex("\\s+"), " ") + " "
        if (" getvar " in c || " get-state " in c || " devices " in c ||
            " getprop " in c || "get_unlock_ability" in c) return false
        val danger = listOf(
            " flashing unlock", " flashing lock", " oem unlock", " oem lock",
            " unlock_critical", " lock_critical", " set_active",
            " erase ", " format ", " format:", " flash ", " flash:",
            " update ", " -w ", " remount", " pm clear", " pm uninstall",
            " factory", " dd ", " dd if=", " rm -rf", " rm -fr", " rm -r ",
            " setprop persist", " svc data disable", " svc wifi disable",
            " delete-logical-partition", " create-logical-partition",
            " resize-logical-partition", " snapshot-update",
            " oem frp", " flashing unlock_critical",
        )
        return danger.any { it in c }
    }
}

/**
 * One storage row with every display field precomputed OFF the main thread.
 * Composition must never stat files: on the user's phone per-row
 * list()/length()/lastModified() in composition made Storage lag badly.
 */
data class StorageEntry(
    val file: File,
    val name: String,
    val path: String,
    val isDir: Boolean,
    val subtitle: String,
    val size: Long = 0L,
    val modified: Long = 0L,
)

object StorageLoader {
    /** Call from Dispatchers.IO only. All disk IO happens here, once. */
    fun load(
        dir: File,
        query: String,
        sort: PickerSort,
        showHidden: Boolean,
        fmtSize: (Long) -> String,
        fmtDate: (Long) -> String,
    ): List<StorageEntry> {
        val files = PickerLogic.list(dir, query, sort)
            .filter { showHidden || !it.name.startsWith(".") }
        // No per-folder list() item-count: that stat storm (one directory
        // scan per row) was the folder-open lag. One stat per row total.
        return files.map { file ->
            val isDir = file.isDirectory
            val modified = file.lastModified()
            val size = if (isDir) 0L else file.length()
            val subtitle = if (isDir) "Folder \u00B7 ${fmtDate(modified)}"
                else "${fmtSize(size)} \u00B7 ${fmtDate(modified)}"
            StorageEntry(file, file.name, file.absolutePath, isDir, subtitle, size, modified)
        }
    }
}

/** Short plain toast text: no technical ids, never a wall of text. */
object ToastText {
    fun short(msg: String): String {
        val clean = msg.lineSequence().firstOrNull()?.trim().orEmpty()
            .replace(Regex("uid=\\S+"), "").replace(Regex("gid=\\S+"), "")
            .replace(Regex("groups=\\S+"), "").replace(Regex("context=\\S+"), "")
            .replace(Regex("\\s+"), " ").trim().trimEnd(':').trim()
        return if (clean.length > 64) clean.take(61).trimEnd() + "\u2026" else clean
    }
}


/** chmod helpers: octal <-> rwx checkboxes for the Files permissions dialog. */
object PermissionsLogic {
    val PRESETS = listOf("644", "755", "777", "600", "664")
    fun isValidOctal(s: String): Boolean = s.matches(Regex("[0-7]{3,4}"))
    /** 9 booleans owner rwx, group rwx, other rwx from octal (last 3 digits). */
    fun octalToBits(octal: String): List<Boolean> {
        val digits = octal.takeLast(3).padStart(3, '0')
        return digits.flatMap { d ->
            val v = d.digitToIntOrNull() ?: 0
            listOf(v and 4 != 0, v and 2 != 0, v and 1 != 0)
        }
    }
    fun bitsToOctal(bits: List<Boolean>): String {
        require(bits.size == 9)
        return (0..2).joinToString("") { g ->
            val v = (if (bits[g * 3]) 4 else 0) + (if (bits[g * 3 + 1]) 2 else 0) +
                (if (bits[g * 3 + 2]) 1 else 0)
            v.toString()
        }
    }
    /** Octal from an ls permission string like drwxr-xr-x / -rw-r--r--. */
    fun octalFromPermissions(perms: String): String? {
        val body = perms.trim().drop(1).take(9)
        if (body.length < 9) return null
        val bits = body.map { it != '-' }
        return bitsToOctal(bits)
    }
    fun rwxString(octal: String): String {
        val letters = "rwxrwxrwx"
        return octalToBits(octal).mapIndexed { i, on -> if (on) letters[i] else '-' }.joinToString("")
    }
}
