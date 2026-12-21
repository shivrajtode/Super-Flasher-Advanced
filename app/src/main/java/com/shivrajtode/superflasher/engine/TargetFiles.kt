package com.shivrajtode.superflasher.engine

data class TargetEntry(
    val name: String,
    val isDir: Boolean,
    val isSymlink: Boolean,
    val linkTarget: String?,
    val size: Long,
    val permissions: String,
    val modified: String,
)

enum class FilesRoot(val label: String, val path: String?) {
    INTERNAL("Internal storage", "/sdcard"),
    ROOT("Root Directory", "/"),
    SD_CARD("SD Card", null),
}

object TargetFilesLogic {
    private val whitespace = Regex("\\s+")
    private val volumeId = Regex("[0-9a-fA-F]{4}-[0-9a-fA-F]{4}")
    private val listing = Regex(
        """^([bcdlps-][rwxStTs-]{9}[+@.]?)\s+(?:\d+\s+)?\S+\s+\S+\s+(\d+(?:,\s*\d+)?)\s+""" +
            """(\d{4}-\d{2}-\d{2}\s+\d{2}:\d{2}(?::\d{2})?|[A-Za-z]{3}\s+\d{1,2}\s+(?:\d{2}:\d{2}(?::\d{2})?|\d{4}))\s+(.+)$""",
    )

    fun parseLsLa(output: String): List<TargetEntry> = output.lineSequence().mapNotNull { line ->
        val match = listing.matchEntire(line.removeSuffix("\r").trimStart()) ?: return@mapNotNull null
        val (permissions, size, modified, rawName) = match.destructured
        val isSymlink = permissions.startsWith('l')
        val arrow = if (isSymlink) rawName.indexOf(" -> ") else -1
        val name = if (arrow >= 0) rawName.substring(0, arrow) else rawName
        if (name == "." || name == "..") return@mapNotNull null
        TargetEntry(
            name = name,
            isDir = permissions.startsWith('d'),
            isSymlink = isSymlink,
            linkTarget = if (arrow >= 0) rawName.substring(arrow + 4) else null,
            size = size.toLongOrNull() ?: 0L,
            permissions = permissions,
            modified = modified.replace(whitespace, " "),
        )
    }.toList()

    fun joinPath(dir: String, name: String): String =
        dir.trimEnd('/') + "/" + name.trimStart('/')

    // Storage roots whose parent is not a folder the user came from:
    // back/up stops here even when the listing path is a fallback alias
    // (e.g. SD card listed as /external_sd while floor is /storage/XXXX-XXXX,
    // internal listed as /data/media/0 while floor is /sdcard).
    private val knownRoots = setOf(
        "/sdcard", "/external_sd", "/sdcard1", "/microsd",
        "/storage/emulated/0", "/data/media/0",
    )

    fun parentPath(path: String, rootFloor: String): String? {
        val current = normalizePath(path)
        val floor = normalizePath(rootFloor)
        if (current == "/" || current == floor) return null
        if (floor != "/" && current in knownRoots) return null
        if (floor != "/" && current.startsWith("$floor/")) {
            val parent = current.substringBeforeLast('/').ifEmpty { "/" }
            return if (parent.length < floor.length) floor else parent
        }
        // Fallback-alias path (not under the floor): one folder up, but
        // never above a known storage root (handled above).
        return current.substringBeforeLast('/').ifEmpty { "/" }
    }

    /** Host folder parent, never above [root]. Null at root. */
    fun localParent(path: String, root: String): String? {
        val current = normalizePath(path)
        val floor = normalizePath(root)
        if (current == floor || !current.startsWith("$floor/")) return null
        val parent = current.substringBeforeLast('/').ifEmpty { "/" }
        return if (parent.length < floor.length) floor else parent
    }

    /** Archive (zip) folder parent prefix; null at archive root. */
    fun archiveParent(prefix: String): String? {
        if (prefix.isEmpty()) return null
        val trimmed = prefix.trimEnd('/')
        val parent = trimmed.substringBeforeLast('/', "")
        return if (parent.isEmpty()) "" else "$parent/"
    }

    fun breadcrumb(path: String): List<Pair<String, String>> = buildList {
        add("/" to "/")
        var current = ""
        for (part in normalizePath(path).split('/').filter { it.isNotEmpty() }) {
            current += "/$part"
            add(part to current)
        }
    }

    fun filterEntries(entries: List<TargetEntry>, query: String, showHidden: Boolean): List<TargetEntry> =
        entries.filter { (showHidden || !it.name.startsWith('.')) && it.name.contains(query, ignoreCase = true) }
            .sortedWith(compareBy<TargetEntry> { !it.isDir }.thenBy { it.name.lowercase() })

    fun internalCandidates(inRecovery: Boolean): List<String> =
        if (inRecovery) listOf("/sdcard", "/storage/emulated/0", "/data/media/0") else listOf("/sdcard")

    fun sdCandidates(inRecovery: Boolean, sdPath: String? = null): List<String> {
        val common = listOf("/storage/sdcard1", "/storage/extSdCard", "/sdcard1", "/mnt/extSdCard")
        // /storage/<id> is a FUSE view the target shell user often cannot
        // list (permission denied) in Non-root/Shizuku; the raw mount
        // /mnt/media_rw/<id> is the fallback adb shell can usually read.
        val derived = sdPath?.takeIf { it.startsWith("/storage/") }
            ?.removePrefix("/storage/")?.takeIf { volumeId.matches(it) }
            ?.let { listOf("/storage/$it", "/mnt/media_rw/$it") } ?: emptyList()
        return if (inRecovery)
            (listOf("/external_sd", "/sdcard1", "/microsd") + derived + common).distinct()
        else (derived + common).distinct()
    }

    /** Candidates to try, in order, for a Files root listing. */
    fun candidatesFor(root: FilesRoot, path: String, sdPath: String?, inRecovery: Boolean): List<String> =
        when {
            root == FilesRoot.INTERNAL && path == FilesRoot.INTERNAL.path ->
                internalCandidates(inRecovery)
            root == FilesRoot.SD_CARD && (path == sdPath || path.isBlank() ||
                path == "/external_sd") ->
                sdCandidates(inRecovery, sdPath)
            else -> listOf(path)
        }

    /**
     * Parse stat batch output into name -> true
     * byte size (Long, so >2GB/>4GB ROM zips are exact — sync LIST sizes
     * are uint32 and wrap, ls device nodes show major,minor). Names with
     * spaces survive because only the first '|' is the separator.
     */
    fun parseStatBatch(output: String, dir: String): Map<String, Long> {
        val prefix = dir.trimEnd('/') + "/"
        return output.lineSequence().mapNotNull { line ->
            val sep = line.indexOf('|')
            if (sep <= 0) return@mapNotNull null
            val size = line.substring(0, sep).trim().toLongOrNull() ?: return@mapNotNull null
            var name = line.substring(sep + 1).trimEnd('\r')
            if (name.startsWith(prefix)) name = name.removePrefix(prefix)
            else name = name.substringAfterLast('/')
            if (name.isEmpty() || name.contains('/')) null else name to size
        }.toMap()
    }

    /** Overlay true stat sizes on ls entries (dirs keep ls size). */
    fun mergeStatSizes(entries: List<TargetEntry>, statSizes: Map<String, Long>): List<TargetEntry> =
        if (statSizes.isEmpty()) entries else entries.map { e ->
            val s = statSizes[e.name]
            if (s != null && !e.isDir) e.copy(size = s) else e
        }

    fun parseStorageListing(lsStorageOutput: String, smListVolumesOutput: String): String? {
        for (line in smListVolumesOutput.lineSequence()) {
            val fields = line.trim().split(whitespace)
            if (fields.size >= 3 && fields[0].startsWith("public:") &&
                fields[1].startsWith("mounted") && volumeId.matches(fields[2])
            ) return "/storage/${fields[2]}"
        }
        return lsStorageOutput.split(whitespace).asSequence()
            .map { it.removePrefix("/storage/").trimEnd('/') }
            .firstOrNull { volumeId.matches(it) }?.let { "/storage/$it" }
    }

    fun recoverySdPathFromLsRoot(names: Set<String>): String? =
        listOf("external_sd", "sdcard1", "microsd").firstOrNull { it in names }?.let { "/$it" }

    private fun normalizePath(path: String): String {
        val parts = mutableListOf<String>()
        for (part in path.split('/')) when (part) {
            "", "." -> Unit
            ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.lastIndex) else Unit
            else -> parts.add(part)
        }
        return "/" + parts.joinToString("/")
    }
}
