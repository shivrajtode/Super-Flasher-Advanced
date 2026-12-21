package com.shivrajtode.superflasher.core

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONArray
import org.json.JSONObject

/**
 * Inbuilt updates from the public GitHub repository's Releases.
 * The app is in beta testing, so releases are published as GitHub
 * prereleases; the checker therefore reads the releases list (the
 * "/releases/latest" endpoint excludes prereleases) and picks the
 * newest version with an APK asset. When its version
 * is newer than the installed one, an update popup offers to download
 * the APK in-app (with progress) and hand it to the system installer.
 * Every release is signed with the same permanent key, so the update
 * installs over the existing app.
 */
object Updater {
    const val REPO = "shivrajtode/Super-Flasher-Advanced"
    private const val RELEASES_API = "https://api.github.com/repos/$REPO/releases?per_page=10"

    data class Release(
        val version: String,
        val name: String,
        val notes: String,
        val apkUrl: String,
        val apkSize: Long,
        val pageUrl: String,
    )

    /** Compare dotted numeric versions: >0 when [a] is newer than [b]. */
    fun compareVersions(a: String, b: String): Int {
        fun parts(v: String) = v.trim().removePrefix("v").removePrefix("V")
            .substringBefore('-').split('.')
            .map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        val pa = parts(a); val pb = parts(b)
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val d = (pa.getOrElse(i) { 0 }) - (pb.getOrElse(i) { 0 })
            if (d != 0) return d
        }
        return 0
    }

    fun isNewer(remoteVersion: String, currentVersion: String): Boolean =
        compareVersions(remoteVersion, currentVersion) > 0

    fun currentVersion(context: Context): String = try {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "0"
    } catch (e: Exception) { "0" }

    /** Parse a GitHub release JSON payload. Null when no APK asset. */
    fun parseRelease(json: String): Release? = parseRelease(JSONObject(json))

    fun parseRelease(root: JSONObject): Release? {
        if (root.optBoolean("draft")) return null
        val tag = root.optString("tag_name").ifBlank { return null }
        val assets = root.optJSONArray("assets") ?: return null
        var apkUrl = ""; var apkSize = 0L
        for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            val name = asset.optString("name")
            if (name.endsWith(".apk", ignoreCase = true)) {
                apkUrl = asset.optString("browser_download_url")
                apkSize = asset.optLong("size")
                break
            }
        }
        if (apkUrl.isBlank()) return null
        return Release(
            version = tag.removePrefix("v").removePrefix("V"),
            name = root.optString("name").ifBlank { tag },
            notes = root.optString("body").trim(),
            apkUrl = apkUrl,
            apkSize = apkSize,
            pageUrl = root.optString("html_url"),
        )
    }

    /**
     * Parse the releases-list payload (includes beta prereleases) and
     * return the newest release that carries an APK asset.
     */
    fun parseReleases(json: String): Release? {
        val array = JSONArray(json)
        var best: Release? = null
        for (i in 0 until array.length()) {
            val rel = array.optJSONObject(i)?.let { parseRelease(it) } ?: continue
            if (best == null || compareVersions(rel.version, best.version) > 0) best = rel
        }
        return best
    }

    /** Blocking network call; run on IO. Null on any failure (offline etc). */
    fun fetchLatest(): Release? = try {
        val conn = (URL(RELEASES_API).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000; readTimeout = 15_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "SuperFlasherAdvanced")
        }
        if (conn.responseCode != 200) null
        else parseReleases(conn.inputStream.bufferedReader().use { it.readText() })
    } catch (e: Exception) { null }

    /** Latest release only when it is actually newer than the installed app. */
    fun checkForUpdate(context: Context): Release? =
        fetchLatest()?.takeIf { isNewer(it.version, currentVersion(context)) }

    fun canInstallPackages(context: Context): Boolean =
        Build.VERSION.SDK_INT < 26 || context.packageManager.canRequestPackageInstalls()

    /** Open the system "Install unknown apps" screen for this app. */
    fun requestInstallPermission(context: Context) {
        try {
            context.startActivity(
                Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}"),
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        } catch (e: Exception) {
            try {
                context.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            } catch (e2: Exception) { /* settings unavailable */ }
        }
    }

    /**
     * Download the release APK into cache with progress callbacks
     * (downloaded bytes, total bytes). Blocking; run on IO.
     */
    fun downloadApk(
        context: Context,
        release: Release,
        onProgress: (Long, Long) -> Unit,
    ): File {
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        val out = File(dir, "SuperFlasherAdvanced-v${release.version}.apk")
        val conn = (URL(release.apkUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000; readTimeout = 60_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "SuperFlasherAdvanced")
        }
        if (conn.responseCode !in 200..299) {
            throw IllegalStateException("Download failed (HTTP ${conn.responseCode})")
        }
        val total = if (conn.contentLengthLong > 0) conn.contentLengthLong else release.apkSize
        conn.inputStream.use { input ->
            out.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                var done = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                    done += read
                    onProgress(done, total)
                }
            }
        }
        if (release.apkSize > 0 && out.length() != release.apkSize) {
            throw IllegalStateException("Download incomplete (${out.length()} of ${release.apkSize} bytes)")
        }
        return out
    }

    /** Hand the downloaded APK to the system installer. */
    fun installApk(context: Context, apk: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", apk)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}
