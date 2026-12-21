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
 * Inbuilt updates from the public GitHub repository.
 *
 * Primary source is `update.json` on the repo's main branch served via
 * raw.githubusercontent.com, which is NOT subject to the unauthenticated
 * api.github.com limit (60 requests/hour per IP — easily exhausted on
 * shared mobile CGNAT IPs, which silently broke update checks). The
 * GitHub Releases API (releases list, because beta builds are
 * prereleases and "/releases/latest" excludes those) is only a fallback.
 *
 * A failed check (offline / rate-limited / bad payload) is reported as
 * [CheckResult.Failed], never as "up to date".
 *
 * Newer means: remote versionCode greater than the installed
 * versionCode, OR remote versionName greater than the installed one.
 * versionCode matters because beta builds can share one versionName
 * (e.g. 1.0.2-beta vc45 installed vs 1.0.2-beta vc46 published).
 * Every release is signed with the same permanent key, so the update
 * installs over the existing app.
 */
object Updater {
    const val REPO = "shivrajtode/Super-Flasher-Advanced"
    const val UPDATE_JSON_URL =
        "https://raw.githubusercontent.com/$REPO/main/update.json"
    private const val RELEASES_API = "https://api.github.com/repos/$REPO/releases?per_page=10"

    data class Release(
        val version: String,
        val name: String,
        val notes: String,
        val apkUrl: String,
        val apkSize: Long,
        val pageUrl: String,
        /** 0 when unknown (old releases without metadata). */
        val versionCode: Int = 0,
    )

    /** Outcome of an update check; failure is distinct from up-to-date. */
    sealed interface CheckResult {
        data class UpdateAvailable(val release: Release) : CheckResult
        data object UpToDate : CheckResult
        data object Failed : CheckResult
    }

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

    /**
     * Newer by versionCode OR versionName. The versionCode leg catches
     * same-versionName republishes (1.0.2-beta vc45 -> vc46); unknown
     * codes (0) never trigger it on their own.
     */
    fun isNewer(remote: Release, currentVersion: String, currentVersionCode: Int): Boolean =
        (remote.versionCode > 0 && currentVersionCode > 0 &&
            remote.versionCode > currentVersionCode) ||
            isNewer(remote.version, currentVersion)

    /** Decide the check outcome for an already-fetched remote release. */
    fun decide(remote: Release?, currentVersion: String, currentVersionCode: Int): CheckResult =
        when {
            remote == null -> CheckResult.Failed
            isNewer(remote, currentVersion, currentVersionCode) ->
                CheckResult.UpdateAvailable(remote)
            else -> CheckResult.UpToDate
        }

    fun currentVersion(context: Context): String = try {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "0"
    } catch (e: Exception) { "0" }

    fun currentVersionCode(context: Context): Int = try {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        if (Build.VERSION.SDK_INT >= 28) info.longVersionCode.toInt()
        else @Suppress("DEPRECATION") info.versionCode
    } catch (e: Exception) { 0 }

    /**
     * Parse the primary `update.json` metadata:
     * {version, versionCode, name, notes, apkUrl, apkSize, pageUrl}.
     * Null when version/apkUrl are missing or the JSON is malformed.
     */
    fun parseUpdateJson(json: String): Release? = try {
        val root = JSONObject(json)
        val version = root.optString("version").trim()
            .removePrefix("v").removePrefix("V")
        val apkUrl = root.optString("apkUrl").trim()
        if (version.isBlank() || apkUrl.isBlank()) null else Release(
            version = version,
            name = root.optString("name").ifBlank { "Super Flasher Advanced v$version" },
            notes = root.optString("notes").trim(),
            apkUrl = apkUrl,
            apkSize = root.optLong("apkSize"),
            pageUrl = root.optString("pageUrl"),
            versionCode = root.optInt("versionCode", 0),
        )
    } catch (e: Exception) { null }

    /**
     * Best-effort versionCode from free text (release notes / asset
     * name), e.g. "versionCode: 46", "Version code 46", "-vc46.apk".
     * 0 when absent.
     */
    fun extractVersionCode(vararg texts: String): Int {
        val patterns = listOf(
            Regex("""(?i)version\s*code\s*[:=#]?\s*(\d+)"""),
            Regex("""(?i)(?<![A-Za-z])vc\s*[:=#]?\s*(\d+)(?![0-9])"""),
        )
        for (text in texts) for (pattern in patterns) {
            pattern.find(text)?.groupValues?.get(1)?.toIntOrNull()
                ?.takeIf { it > 0 }?.let { return it }
        }
        return 0
    }

    /** Parse a GitHub release JSON payload. Null when no APK asset. */
    fun parseRelease(json: String): Release? = parseRelease(JSONObject(json))

    fun parseRelease(root: JSONObject): Release? {
        if (root.optBoolean("draft")) return null
        val tag = root.optString("tag_name").ifBlank { return null }
        val assets = root.optJSONArray("assets") ?: return null
        var apkUrl = ""; var apkSize = 0L; var apkName = ""
        for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            val name = asset.optString("name")
            if (name.endsWith(".apk", ignoreCase = true)) {
                apkUrl = asset.optString("browser_download_url")
                apkSize = asset.optLong("size")
                apkName = name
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
            versionCode = extractVersionCode(root.optString("body"), apkName),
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
            if (best == null || compareVersions(rel.version, best.version) > 0 ||
                (compareVersions(rel.version, best.version) == 0 &&
                    rel.versionCode > best.versionCode)
            ) best = rel
        }
        return best
    }

    /** GET [url] as text; null on non-200 (incl. API 403 rate limit) or IO error. */
    private fun httpGet(url: String, accept: String? = null): String? = try {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000; readTimeout = 15_000
            instanceFollowRedirects = true
            // Never serve a stale cached update.json.
            useCaches = false
            setRequestProperty("Cache-Control", "no-cache")
            if (accept != null) setRequestProperty("Accept", accept)
            setRequestProperty("User-Agent", "SuperFlasherAdvanced")
        }
        if (conn.responseCode != 200) null
        else conn.inputStream.bufferedReader().use { it.readText() }
    } catch (e: Exception) { null }

    /** Primary source: raw update.json (not API rate-limited). */
    fun fetchFromUpdateJson(): Release? =
        httpGet(UPDATE_JSON_URL)?.let { parseUpdateJson(it) }

    /** Fallback source: GitHub Releases API (rate-limited unauthenticated). */
    fun fetchFromReleasesApi(): Release? =
        httpGet(RELEASES_API, "application/vnd.github+json")?.let {
            try { parseReleases(it) } catch (e: Exception) { null }
        }

    /**
     * Try primary, then fallback; if both fail, retry the pair once.
     * Null only when every attempt failed — callers must treat that as
     * "check failed", not "up to date". Fetchers are injectable for tests.
     */
    fun fetchLatest(
        primary: () -> Release? = ::fetchFromUpdateJson,
        fallback: () -> Release? = ::fetchFromReleasesApi,
    ): Release? {
        repeat(2) {
            primary()?.let { return it }
            fallback()?.let { return it }
        }
        return null
    }

    /** Full check with honest failure state. Blocking; run on IO. */
    fun checkForUpdate(context: Context): CheckResult = decide(
        fetchLatest(), currentVersion(context), currentVersionCode(context),
    )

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
