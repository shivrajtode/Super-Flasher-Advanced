package com.shivrajtode.superflasher.core

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import java.io.File

data class HostApp(
    val name: String,
    val packageName: String,
    val versionName: String,
    val versionCode: Long,
    val sizeBytes: Long,
    val isSystem: Boolean,
    val apkPaths: List<String>,
) {
    val isSplit: Boolean get() = apkPaths.size > 1
}

object InstalledApps {
    @Suppress("DEPRECATION")
    fun list(context: Context): List<HostApp> {
        val pm = context.packageManager
        return pm.getInstalledPackages(0).mapNotNull { pkg ->
            val info = pkg.applicationInfo ?: return@mapNotNull null
            val base = info.sourceDir?.takeIf { File(it).isFile } ?: return@mapNotNull null
            val paths = listOf(base) + info.splitSourceDirs.orEmpty().filterNotNull()
            HostApp(
                name = info.loadLabel(pm).toString(),
                packageName = pkg.packageName,
                versionName = pkg.versionName.orEmpty(),
                versionCode = if (Build.VERSION.SDK_INT >= 28) pkg.longVersionCode else pkg.versionCode.toLong(),
                sizeBytes = paths.sumOf { path -> File(path).let { if (it.exists()) it.length() else 0L } },
                isSystem = info.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0,
                apkPaths = paths,
            )
        }.sortedWith(compareBy<HostApp> { it.isSystem }.thenBy { it.name.lowercase() })
    }

    fun filter(apps: List<HostApp>, query: String, showSystem: Boolean): List<HostApp> {
        val search = query.trim()
        return apps.filter { app ->
            (showSystem || !app.isSystem) &&
                (app.name.contains(search, ignoreCase = true) || app.packageName.contains(search, ignoreCase = true))
        }
    }

    fun extractToCache(
        context: Context,
        app: HostApp,
        progress: (done: Long, total: Long) -> Unit,
        cancelled: () -> Boolean,
    ): List<File> {
        require(app.apkPaths.isNotEmpty()) { "No APK paths for ${app.packageName}" }
        require(app.packageName.matches(Regex("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)*"))) {
            "Invalid package name: ${app.packageName}"
        }
        if (cancelled()) throw JobCancelledException()
        val sources = app.apkPaths.map { path ->
            val source = File(path)
            check(source.isFile) { "APK source does not exist or is not a file: $path" }
            source to source.length()
        }
        val total = sources.sumOf { it.second }
        val directory = File(context.cacheDir, "installed-apps/${app.packageName}")
        check(directory.mkdirs() || directory.isDirectory) { "Could not create APK cache directory: $directory" }
        val buffer = ByteArray(64 * 1024)
        var done = 0L
        progress(done, total)
        return sources.mapIndexed { index, (source, expected) ->
            if (cancelled()) throw JobCancelledException()
            val destination = File(directory, if (index == 0) "base.apk" else "split_$index.apk")
            var copied = 0L
            try {
                source.inputStream().use { input ->
                    destination.outputStream().use { output ->
                        while (true) {
                            if (cancelled()) throw JobCancelledException()
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                            copied += count
                            done += count
                            progress(done, total)
                        }
                    }
                }
                check(copied == expected && destination.length() == expected && source.length() == expected) {
                    "APK copy length mismatch for ${source.path}: expected $expected bytes, copied $copied bytes, " +
                        "destination has ${destination.length()} bytes, source has ${source.length()} bytes"
                }
            } catch (e: Exception) {
                destination.delete()
                throw e
            }
            destination
        }
    }
}

object InstallCommands {
    fun sanitizeFlags(flags: String): String = flags.split(Regex("\\s+"))
        .filter { it in setOf("-r", "-d", "-g", "-t") }
        .joinToString(" ")

    // NOTE: on-device `pm` has NO install-multiple subcommand (it answers
    // "Unknown command: install-multiple", vc30 log). Real adb host
    // install-multiple is a session: cmd package install-create/write/commit.
    fun installCreateCommand(flags: String, totalBytes: Long): String {
        require(totalBytes > 0) { "Total APK size must be positive" }
        return listOf("cmd package install-create", sanitizeFlags(flags), "-S $totalBytes")
            .filter { it.isNotEmpty() }.joinToString(" ") + "; echo EXIT:\$?"
    }

    fun installWriteCommand(sessionId: Long, sizeBytes: Long, name: String, remotePath: String): String {
        require(sessionId > 0 && sizeBytes > 0) { "Valid session id and size required" }
        require(name.isNotBlank() && '/' !in name) { "Split name must be a plain file name" }
        return "cmd package install-write -S $sizeBytes $sessionId ${quote(name)} ${quote(remotePath)}; echo EXIT:\$?"
    }

    fun installCommitCommand(sessionId: Long): String =
        "cmd package install-commit $sessionId; echo EXIT:\$?"

    fun installAbandonCommand(sessionId: Long): String =
        "cmd package install-abandon $sessionId"

    /** "Success: created install session [123]" -> 123, else null. */
    fun parseSessionId(output: String): Long? =
        Regex("""created install session \[(\d+)\]""").find(output)?.groupValues?.get(1)?.toLongOrNull()

    fun statSizesCommand(remotePaths: List<String>): String {
        require(remotePaths.isNotEmpty()) { "At least one remote APK path is required" }
        return "stat -c '%s' " + remotePaths.joinToString(" ") { quote(it) }
    }

    /** Sizes from stat output lines, in order; non-numeric lines skipped. */
    fun parseStatSizes(output: String): List<Long> =
        output.lineSequence().map { it.trim() }.filter { it.matches(Regex("\\d+")) }
            .map { it.toLong() }.toList()

    fun installCommand(flags: String, remotePath: String): String =
        listOf("pm install", sanitizeFlags(flags), quote(remotePath))
            .filter { it.isNotEmpty() }.joinToString(" ") + "; echo EXIT:\$?"

    private fun quote(path: String): String {
        require(path.isNotBlank() && '\u0000' !in path) { "A non-empty remote APK path without NUL characters is required" }
        return "'" + path.replace("'", "'\"'\"'") + "'"
    }
}

/** Pure multi-select helpers for the installed-apps picker (unit-tested). */
object MultiInstall {
    fun toggle(selected: Set<String>, packageName: String): Set<String> =
        if (packageName in selected) selected - packageName else selected + packageName

    /** Select-all adds only the currently shown apps; hidden selections stay. */
    fun selectShown(selected: Set<String>, shown: List<HostApp>): Set<String> =
        selected + shown.map { it.packageName }

    fun selectedApps(apps: List<HostApp>, selected: Set<String>): List<HostApp> =
        apps.filter { it.packageName in selected }

    fun totalBytes(apps: List<HostApp>): Long = apps.sumOf { it.sizeBytes.coerceAtLeast(0) }

    fun pillLabel(apps: List<HostApp>, fmtSize: (Long) -> String): String =
        if (apps.size == 1) "Install 1 app · ${fmtSize(totalBytes(apps))}"
        else "Install ${apps.size} apps · ${fmtSize(totalBytes(apps))}"

    /** Map one app's local progress into the overall multi-install bar. */
    fun overallDone(base: Long, weight: Long, done: Long, total: Long): Long {
        if (weight <= 0) return base
        val fraction = if (total > 0) (done.toDouble() / total).coerceIn(0.0, 1.0) else 0.0
        return base + (weight * fraction).toLong().coerceIn(0, weight)
    }

    fun summary(installed: List<String>, failed: List<Pair<String, String>>): String = buildString {
        append("Installed ${installed.size} of ${installed.size + failed.size} app(s)")
        if (installed.isNotEmpty()) append(": ").append(installed.joinToString(", "))
        if (failed.isNotEmpty()) {
            append(". Failed: ")
            append(failed.joinToString("; ") { "${it.first} (${it.second})" })
        }
        append(".")
    }
}
