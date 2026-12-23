package com.shivrajtode.superflasher.core

/**
 * Console command rewriting so pulled files land in the host Flasher
 * folder (Download/SuperFlasher) instead of an unknown working directory.
 *
 * - `adb pull <remote>`            -> dest = <flasherDir>/
 * - `adb pull <remote> <relative>` -> dest = <flasherDir>/<relative>
 * - `adb pull <remote> /abs/path`  -> respected as typed
 * - `fastboot fetch <part>`        -> dest = <flasherDir>/<part>.img
 * - `fastboot fetch <part> <rel>`  -> dest = <flasherDir>/<rel>
 * - `fastboot fetch <part> /abs`   -> respected as typed
 */
object ConsoleCommands {

    data class Rewritten(val args: List<String>, val savedTo: String?)

    /** Split respecting single/double quotes (quotes removed). */
    fun splitArgs(text: String): List<String> {
        val out = mutableListOf<String>(); val cur = StringBuilder(); var quote: Char? = null
        for (c in text) {
            when {
                quote != null -> if (c == quote) quote = null else cur.append(c)
                c == '"' || c == '\'' -> quote = c
                c.isWhitespace() -> if (cur.isNotEmpty()) { out += cur.toString(); cur.clear() }
                else -> cur.append(c)
            }
        }
        if (cur.isNotEmpty()) out += cur.toString()
        return out
    }

    private fun isAbsolute(p: String) = p.startsWith("/")

    /** adb args (without leading "adb"). Options before remote are kept. */
    fun rewriteAdbPull(args: List<String>, flasherDir: String): Rewritten {
        if (args.firstOrNull() != "pull") return Rewritten(args, null)
        val rest = args.drop(1)
        val options = rest.takeWhile { it.startsWith("-") }
        val positional = rest.drop(options.size)
        if (positional.isEmpty()) return Rewritten(args, null)
        val remote = positional[0]
        val local = positional.getOrNull(1)
        val dest = when {
            local == null -> flasherDir.trimEnd('/') + "/"
            isAbsolute(local) -> local
            else -> flasherDir.trimEnd('/') + "/" + local.trimStart('/')
        }
        val extra = positional.drop(2)
        return Rewritten(listOf("pull") + options + remote + dest + extra, dest)
    }

    /**
     * vc56: `fastboot -w` / `fastboot format[:fs] <partition>` plan.
     *
     * The bundled fastboot binary generates the empty ext4/f2fs image
     * by exec-ing a sibling `mke2fs`/`make_f2fs` helper. Android only
     * extracts jniLibs entries named lib*.so, so no such sibling can
     * exist in nativeLibraryDir: on-device it erased userdata OKAY
     * then died "mke2fs failed … Cannot generate image for userdata".
     * The bootloader/fastbootd itself formats userdata on erase
     * (same as recovery Format data), so the app intercepts -w/format
     * and erases directly in every mode — no helper needed.
     * metadata/cache are best-effort (absent on some devices);
     * userdata (or the named partition) must succeed.
     */
    data class FastbootWipePlan(
        val partitions: List<String>,
        val required: Set<String>,
        val serialArgs: List<String>,
        val remainingArgs: List<String>,
    )

    private val partitionName = Regex("[A-Za-z0-9_][A-Za-z0-9_-]*")

    /** fastboot args (without leading "fastboot"); null = not -w/format. */
    fun fastbootWipePlan(args: List<String>): FastbootWipePlan? {
        val serial = mutableListOf<String>()
        val rest = mutableListOf<String>()
        var i = 0
        while (i < args.size) {
            if (args[i] == "-s" && i + 1 < args.size) {
                serial += listOf("-s", args[i + 1]); i += 2
            } else { rest += args[i]; i++ }
        }
        if ("-w" in rest) {
            return FastbootWipePlan(
                partitions = listOf("userdata", "metadata", "cache"),
                required = setOf("userdata"),
                serialArgs = serial,
                remainingArgs = rest - "-w",
            )
        }
        val head = rest.firstOrNull() ?: return null
        if (head == "format" || head.startsWith("format:")) {
            val part = rest.getOrNull(1) ?: return null
            if (!partitionName.matches(part)) return null
            val parts = if (part == "userdata")
                listOf("userdata", "metadata", "cache") else listOf(part)
            return FastbootWipePlan(parts, setOf(part), serial, emptyList())
        }
        return null
    }

    /** fastboot args (without leading "fastboot"). */
    fun rewriteFastbootFetch(args: List<String>, flasherDir: String): Rewritten {
        if (args.firstOrNull() != "fetch") return Rewritten(args, null)
        val partition = args.getOrNull(1) ?: return Rewritten(args, null)
        val out = args.getOrNull(2)
        val dest = when {
            out == null -> flasherDir.trimEnd('/') + "/" + partition + ".img"
            isAbsolute(out) -> out
            else -> flasherDir.trimEnd('/') + "/" + out.trimStart('/')
        }
        return Rewritten(listOf("fetch", partition, dest) + args.drop(3), dest)
    }
}

/**
 * Console 📎 file-picker detection (vc27, user request):
 * EVERY command needing a local file argument gets the picker, not
 * just sideload/flash/push/install. Audit basis: all Console presets
 * (none take a file — info/reboot/danger only), the console parser
 * (adb/fastboot/shell/bare), and standard adb/fastboot file args:
 * sideload, install(-multiple), push, pull(dest placeholder),
 * backup/restore, shell pm/cmd install, dd if=, cp/mv source,
 * unzip/zip/tar/gzip archives, sh script; fastboot flash/boot/
 * update/stage/fetch(dest placeholder)/oem file commands; plus any
 * <placeholder> / path/to/... token anywhere. Safe info commands
 * (devices, getvar, getprop, df, logcat, tail…) never get a picker.
 * flashall takes no file argument (uses product-out dir): no picker.
 */
object ConsoleFileArg {
    data class Need(val label: String, val extensions: List<String>)

    private val placeholder = Regex("""^<[^>]+>$|^path/to/.*|^\.\.\.$|^\[.*\]$""")

    private fun extFor(token: String): List<String> {
        val t = token.lowercase()
        return when {
            "zip" in t || "ota" in t || "sideload" in t -> listOf(".zip")
            "apk" in t -> listOf(".apk", ".apks", ".xapk")
            "img" in t || "boot" in t || "recovery" in t || "partition" in t ->
                listOf(".img", ".bin")
            "bin" in t -> listOf(".bin", ".img")
            "sh" in t || "script" in t -> listOf(".sh")
            else -> emptyList()
        }
    }

    /** Skip adb/fastboot global options (-s serial, -P port, -H host, -t). */
    private fun subcommand(tokens: List<String>): List<String> {
        var i = 1
        while (i < tokens.size) {
            when (tokens[i]) {
                "-s", "-P", "-H", "-t", "-L" -> i += 2
                else -> if (tokens[i].startsWith("-")) i++ else break
            }
        }
        return tokens.drop(i)
    }

    private fun positionals(args: List<String>): List<String> =
        args.filter { !it.startsWith("-") }

    fun detect(raw: String): Need? {
        val tokens = ConsoleCommands.splitArgs(raw.trim())
        if (tokens.isEmpty()) return null
        // Any explicit placeholder anywhere -> picker replaces it.
        tokens.firstOrNull { placeholder.matches(it) }?.let {
            return Need("Pick file for $it", extFor(it))
        }
        val head = tokens[0].lowercase()
        val args = when (head) {
            "adb", "fastboot" -> subcommand(tokens)
            else -> tokens
        }
        if (args.isEmpty()) return null
        val sub = args[0].lowercase()
        val rest = args.drop(1)
        val pos = positionals(rest)

        if (head == "fastboot") return when {
            sub == "flash" || sub.startsWith("flash:") ->
                Need("Pick partition image", listOf(".img", ".bin"))
            sub == "boot" -> Need("Pick boot image", listOf(".img", ".bin"))
            sub == "update" -> Need("Pick update zip", listOf(".zip"))
            sub == "stage" -> Need("Pick file to stage", emptyList())
            sub == "oem" && rest.any { it.lowercase() in setOf("flash", "update", "sideload") } ->
                Need("Pick file", emptyList())
            // fetch/get_staged: dest defaults to Download/SuperFlasher;
            // picker only via placeholder (handled above).
            else -> null
        }

        // adb subcommands, or bare equivalents typed without prefix.
        val shellArgs = when {
            head == "adb" && sub == "shell" -> rest
            head == "adb" -> null
            else -> args
        }
        if (shellArgs == null) return when (sub) {
            "sideload" -> Need("Pick sideload zip", listOf(".zip"))
            "install", "install-multiple", "install-multi-package" ->
                Need("Pick APK", listOf(".apk", ".apks", ".xapk"))
            "push" -> Need("Pick file to push", emptyList())
            "pull" -> null // remote path manual; local dest defaults
            "backup" -> Need("Pick backup file", listOf(".ab"))
            "restore" -> Need("Pick backup file", listOf(".ab"))
            else -> null
        }
        if (shellArgs.isEmpty()) return null
        val cmd = shellArgs[0].lowercase().substringAfterLast('/')
        val srest = shellArgs.drop(1)
        val spos = positionals(srest)
        return when {
            cmd == "pm" && srest.firstOrNull()?.lowercase() in
                setOf("install", "install-write", "install-commit") &&
                srest.firstOrNull()?.lowercase() == "install" ->
                Need("Pick APK", listOf(".apk"))
            cmd == "cmd" && srest.map { it.lowercase() }.contains("install") ->
                Need("Pick APK", listOf(".apk"))
            cmd == "dd" && srest.none { it.startsWith("if=") && !placeholder.matches(it.removePrefix("if=")) } ->
                Need("Pick input file (if=)", emptyList())
            cmd in setOf("cp", "mv") && spos.size < 2 ->
                Need("Pick file", emptyList())
            cmd in setOf("unzip", "zip", "tar", "gzip", "gunzip", "7z", "busybox") ->
                Need("Pick archive", listOf(".zip", ".tar", ".gz", ".tgz", ".7z"))
            cmd in setOf("sh", "bash") && spos.isEmpty() ->
                Need("Pick shell script", listOf(".sh"))
            cmd == "sideload" -> Need("Pick sideload zip", listOf(".zip"))
            cmd == "install" -> Need("Pick APK", listOf(".apk"))
            else -> null
        }
    }

    private fun quote(path: String): String =
        if (path.any { it.isWhitespace() || it in "\"'\\$`!&;()<>|" })
            "'" + path.replace("'", "'\\''") + "'" else path

    /** Insert [path] at the right position for the detected command. */
    fun insert(raw: String, path: String): String {
        val tokens = ConsoleCommands.splitArgs(raw.trim()).toMutableList()
        if (tokens.isEmpty()) return quote(path)
        val q = quote(path)
        // Replace first placeholder token.
        val ph = tokens.indexOfFirst { placeholder.matches(it) }
        if (ph >= 0) { tokens[ph] = q; return tokens.joinToString(" ") { quoteIfNeeded(it) } }
        val head = tokens[0].lowercase()
        val args = if (head in setOf("adb", "fastboot")) subcommand(tokens) else tokens
        val rawSub = args.firstOrNull()?.lowercase().orEmpty()
        // adb shell cp/mv: effective command is after "shell".
        val sub = if (head == "adb" && rawSub == "shell")
            args.getOrNull(1)?.lowercase().orEmpty() else rawSub
        val rest = if (head == "adb" && rawSub == "shell") args.drop(2) else args.drop(1)
        val pos = positionals(rest)
        when {
            // dd: if=<path>
            tokens.any { it.lowercase().substringAfterLast('/') == "dd" } &&
                tokens.none { it.startsWith("if=") } -> {
                val ofIdx = tokens.indexOfFirst { it.startsWith("of=") }
                if (ofIdx >= 0) tokens.add(ofIdx, "if=$q") else tokens += "if=$q"
            }
            // fastboot flash with no partition yet: keep placeholder.
            head == "fastboot" && sub == "flash" && pos.isEmpty() ->
                tokens += listOf("<partition>", q)
            // adb push with no remote yet: keep placeholder after source.
            sub == "push" && pos.isEmpty() -> tokens += listOf(q, "<remote>")
            // cp/mv with nothing yet: source picked, destination placeholder.
            sub in setOf("cp", "mv") && pos.isEmpty() -> tokens += listOf(q, "<destination>")
            // adb push with source+remote already: replace source.
            sub == "push" && pos.size >= 2 -> {
                val idx = tokens.indexOf(pos[0]); tokens[idx] = q
            }
            else -> tokens += q
        }
        return tokens.joinToString(" ") { quoteIfNeeded(it) }
    }

    private fun quoteIfNeeded(token: String): String =
        if (token.startsWith("'") || token.startsWith("<")) token else quote(token)
}
