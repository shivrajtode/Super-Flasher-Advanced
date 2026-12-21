package com.shivrajtode.superflasher.core

import android.content.Context
import android.os.Build
import android.system.Os
import java.io.File

/**
 * Patch boot.img with a root manager, directly in-app. Nothing downloads.
 *
 * Why bundled: Android 10+ W^X (SELinux) forbids execve() of files in the
 * app data directory (error=13 Permission denied), so patcher binaries
 * extracted from a downloaded manager APK can never run. The manager apps
 * themselves ship their patchers as lib .so files inside their APK; Android
 * extracts those to nativeLibraryDir (exec_type) where exec is allowed.
 * We bundle the same official patcher files the same way:
 *  - executables as jniLibs lib*.so (busybox, magiskboot, kptools, ...)
 *  - scripts + kpimg (data, never exec'd) in assets/rootpatch/
 * Pinned official releases, SHA-256 verified by scripts/fetch-binaries.sh:
 *  Magisk v31.1 (topjohnwu/Magisk, GPL-3.0),
 *  APatch 11307 (bmax121/APatch, GPL-3.0),
 *  FolkPatch 115478 (LyraVoid/FolkPatch, GPL-3.0).
 * kpimg trust: each kpimg authorises its own official manager app
 * (signature/SuperKey), so after flashing, install that manager.
 *
 * Output is verified before it is handed over:
 *  - Magisk: magiskboot cpio ramdisk test == 1 (Magisk patched)
 *  - APatch/FolkPatch: kptools kernel info shows patched=true
 */
object RootPatch {

    enum class Manager(
        val id: String,
        val label: String,
        val versionLabel: String,
        val repo: String,
        val outputName: String,
        val needsSuperKey: Boolean,
        val note: String,
    ) {
        MAGISK(
            "magisk", "Magisk", "Magisk v31.1", "topjohnwu/Magisk",
            "magisk_patched.img", false,
            "Patches boot or init_boot. Flash the patched image, then " +
                "install the Magisk app.",
        ),
        APATCH(
            "apatch", "APatch", "APatch 11307", "bmax121/APatch",
            "apatch_patched.img", true,
            "KernelPatch root. ARM64 only, boot.img only (not init_boot). " +
                "Flash, then install the APatch app.",
        ),
        FOLKPATCH(
            "folkpatch", "FolkPatch", "FolkPatch 115478", "LyraVoid/FolkPatch",
            "folkpatch_patched.img", true,
            "APatch fork with its own app. ARM64 only, boot.img only. " +
                "Flash, then install the FolkPatch app.",
        ),
    }

    /** Empty = signed-manager mode; otherwise 8-63 letters/numbers. */
    fun superKeyError(superKey: String): String? {
        if (superKey.isBlank()) return null
        if (superKey.length !in 8..63) return "SuperKey must be 8-63 characters"
        if (!superKey.all { it.isLetterOrDigit() }) {
            return "SuperKey: letters and numbers only, no special characters"
        }
        return null
    }

    fun isBootImage(file: File): Boolean = try {
        file.inputStream().use { input ->
            val magic = ByteArray(8)
            input.read(magic) == 8 && String(magic, Charsets.US_ASCII) == "ANDROID!"
        }
    } catch (e: Exception) {
        false
    }

    private fun nativeLib(context: Context, name: String): File {
        val dir = context.applicationInfo.nativeLibraryDir
        val file = File(dir, name)
        require(file.exists()) {
            "Bundled patcher $name missing for this device " +
                "(${Build.SUPPORTED_ABIS.joinToString()})"
        }
        return file
    }

    /** Symlink workDir/<name> -> nativeLibraryDir lib, so scripts' ./name execs. */
    private fun linkTool(context: Context, work: File, libName: String, asName: String) {
        val target = nativeLib(context, libName)
        val link = File(work, asName)
        link.delete()
        Os.symlink(target.absolutePath, link.absolutePath)
    }

    /** Copy a data file (script/kpimg/payload binary) into the work dir. */
    private fun copyAsset(context: Context, asset: String, dest: File) {
        context.assets.open(asset).use { input ->
            dest.outputStream().use { input.copyTo(it, 256 * 1024) }
        }
    }

    private fun copyNative(context: Context, libName: String, dest: File) {
        nativeLib(context, libName).inputStream().use { input ->
            dest.outputStream().use { input.copyTo(it, 256 * 1024) }
        }
    }

    private fun run(
        workDir: File,
        command: List<String>,
        log: (String) -> Unit,
        cancelled: () -> Boolean,
    ): Int {
        val process = ProcessBuilder(command)
            .directory(workDir)
            .redirectErrorStream(true)
            .apply {
                environment()["BOOTMODE"] = "true"
                environment()["PATH"] = workDir.absolutePath + ":/system/bin:/system/xbin"
                environment()["HOME"] = workDir.absolutePath
            }
            .start()
        // Reader thread can never crash the app: cancelling destroys
        // the process mid-readLine, which Android reports as
        // InterruptedIOException on the reader thread (vc40 crash).
        // ProcessLineRunner swallows that race and joins the reader
        // before Cancelled is thrown.
        return try {
            ProcessLineRunner.run(process, log, cancelled)
        } catch (e: ProcessLineRunner.Cancelled) {
            throw IllegalStateException("Cancelled")
        }
    }

    /**
     * Patch [bootImage] with bundled [manager]; returns patched file inside
     * [destDir] (Download/SuperFlasher). Verified before returning.
     */
    fun patch(
        context: Context,
        manager: Manager,
        bootImage: File,
        superKey: String,
        destDir: File,
        log: (String) -> Unit,
        cancelled: () -> Boolean = { false },
    ): File {
        require(bootImage.exists()) { "Boot image not found: ${bootImage.absolutePath}" }
        require(isBootImage(bootImage)) {
            "${bootImage.name} is not a boot image (no ANDROID! header). " +
                "Pick boot.img" + if (manager == Manager.MAGISK) " or init_boot.img." else "."
        }
        superKeyError(superKey)?.let { throw IllegalArgumentException(it) }
        if (manager != Manager.MAGISK) {
            require(Build.SUPPORTED_ABIS.any { it == "arm64-v8a" }) {
                "${manager.label} only supports ARM64 devices"
            }
            require(!bootImage.name.contains("init_boot", ignoreCase = true)) {
                "${manager.label} patches boot.img only, never init_boot.img"
            }
        }

        val work = File(context.filesDir, "rootpatch/work-${manager.id}")
        work.deleteRecursively()
        work.mkdirs()

        // Executables: symlink to nativeLibraryDir (exec-able). Data: copy.
        linkTool(context, work, "libpatchbusybox.so", "busybox")
        copyAsset(context, "rootpatch/${manager.id}/boot_patch.sh", File(work, "boot_patch.sh"))
        copyAsset(context, "rootpatch/${manager.id}/util_functions.sh", File(work, "util_functions.sh"))
        when (manager) {
            Manager.MAGISK -> {
                linkTool(context, work, "libmagiskboot.so", "magiskboot")
                linkTool(context, work, "libmagisk.so", "magisk")
                copyNative(context, "libmagiskinit.so", File(work, "magiskinit"))
                copyNative(context, "libinitld.so", File(work, "init-ld"))
            }
            Manager.APATCH -> {
                linkTool(context, work, "libkptoolsapatch.so", "kptools")
                copyAsset(context, "rootpatch/apatch/kpimg", File(work, "kpimg"))
            }
            Manager.FOLKPATCH -> {
                linkTool(context, work, "libkptoolsfolk.so", "kptools")
                copyAsset(context, "rootpatch/folkpatch/kpimg", File(work, "kpimg"))
            }
        }

        bootImage.inputStream().use { input ->
            File(work, "boot.img").outputStream().use { input.copyTo(it, 256 * 1024) }
        }
        if (manager != Manager.MAGISK) {
            // Pre-check before patching: APatch/FolkPatch only support
            // ARM64 kernels 3.18-6.12 with CONFIG_KALLSYMS_ALL. A kernel
            // outside the range fails here with easy English, not a raw
            // kptools log after a long patch attempt.
            log("Checking kernel for ${manager.label} …")
            val banner = kernelBanner(bootImage)
            val version = banner?.let { RootSolutions.parseKernelVersion(it) }
            if (version != null) {
                log("Kernel: Linux ${version.first}.${version.second}")
                require(RootSolutions.kernelPatchRangeOk(version)) {
                    RootSolutions.kernelPatchUnsupportedMessage(
                        manager.label, "Linux ${version.first}.${version.second}",
                    )
                }
            }
        }
        log("Patching ${bootImage.name} with ${manager.versionLabel} (built into the app) …")
        val command = when (manager) {
            Manager.MAGISK -> listOf("./busybox", "sh", "boot_patch.sh", "boot.img")
            Manager.APATCH, Manager.FOLKPATCH -> listOf(
                "./busybox", "sh", "boot_patch.sh",
                superKey.ifBlank { "su" }, "boot.img",
            )
        }
        val outputLines = java.util.Collections.synchronizedList(mutableListOf<String>())
        val exit = run(work, command, { line -> outputLines += line; log(line) }, cancelled)
        val patched = File(work, "new-boot.img")
        if (exit != 0 || !patched.exists() || patched.length() == 0L) {
            val out = outputLines.joinToString("\n")
            // kallsyms failure = kernel built without the symbols
            // KernelPatch needs (e.g. 4.4 custom kernels). Say it in
            // easy English and point to Magisk, not the raw log.
            if (manager != Manager.MAGISK &&
                (out.contains("kallsym", ignoreCase = true) ||
                    out.contains("analyze_kallsym"))
            ) {
                val banner = kernelBanner(bootImage)
                val version = banner?.let { RootSolutions.parseKernelVersion(it) }
                throw IllegalStateException(
                    RootSolutions.kernelPatchUnsupportedMessage(
                        manager.label,
                        version?.let { "Linux ${it.first}.${it.second}" },
                    ),
                )
            }
            throw IllegalStateException(
                "${manager.label} patch failed (exit $exit). See the log " +
                    "above — common causes: already patched by another " +
                    "manager, or wrong boot image.",
            )
        }

        log("Verifying patched image …")
        verify(manager, work, patched, log, cancelled)

        destDir.mkdirs()
        val dest = File(destDir, manager.outputName)
        patched.inputStream().use { input ->
            dest.outputStream().use { input.copyTo(it, 256 * 1024) }
        }
        log("Saved: ${dest.absolutePath} (${dest.length()} bytes)")
        return dest
    }

    private fun verify(
        manager: Manager,
        work: File,
        patched: File,
        log: (String) -> Unit,
        cancelled: () -> Boolean,
    ) {
        val dir = File(work, "verify").apply { deleteRecursively(); mkdirs() }
        when (manager) {
            Manager.MAGISK -> {
                val magiskboot = File(work, "magiskboot").absolutePath
                val unpack = run(dir, listOf(magiskboot, "unpack", patched.absolutePath), log, cancelled)
                require(unpack == 0 || unpack == 3) {
                    "Verification failed: magiskboot cannot unpack the patched image"
                }
                val ramdisk = listOf(
                    "ramdisk.cpio", "vendor_ramdisk/init_boot.cpio",
                    "vendor_ramdisk/ramdisk.cpio",
                ).map { File(dir, it) }.firstOrNull { it.exists() }
                    ?: throw IllegalStateException(
                        "Verification failed: no ramdisk in patched image",
                    )
                val status = run(
                    dir,
                    listOf(magiskboot, "cpio", ramdisk.absolutePath, "test"),
                    log, cancelled,
                )
                require(status == 1) {
                    "Verification failed: ramdisk is not Magisk-patched (status $status)"
                }
                log("Verified: ramdisk contains Magisk (magiskinit + overlay.d).")
            }
            Manager.APATCH, Manager.FOLKPATCH -> {
                val kptools = File(work, "kptools").absolutePath
                val unpack = run(dir, listOf(kptools, "unpack", patched.absolutePath), log, cancelled)
                require(unpack == 0 && File(dir, "kernel").exists()) {
                    "Verification failed: kptools cannot unpack the patched image"
                }
                val lines = java.util.Collections.synchronizedList(mutableListOf<String>())
                run(
                    dir,
                    listOf(kptools, "-i", File(dir, "kernel").absolutePath, "-l"),
                    { lines += it }, cancelled,
                )
                require(lines.any { it.contains("patched=true") }) {
                    "Verification failed: kernel does not report KernelPatch " +
                        "(${lines.joinToString("; ")})"
                }
                log("Verified: kernel contains KernelPatch (kpimg embedded).")
            }
        }
    }
}


/** Read the kernel banner ("Linux version x.y...") from a boot image. */
internal fun kernelBanner(bootImage: File): String? = try {
    bootImage.inputStream().use { input ->
        val header = ByteArray(4096)
        val read = input.read(header)
        if (read < 48) return null
        fun u32(off: Int) =
            (header[off].toInt() and 0xFF) or
                ((header[off + 1].toInt() and 0xFF) shl 8) or
                ((header[off + 2].toInt() and 0xFF) shl 16) or
                ((header[off + 3].toInt() and 0xFF) shl 24)
        val kernelSize = u32(8)
        val pageSize = u32(36).let { if (it in 512..65536) it else 4096 }
        // Skip to kernel start (page-aligned after header page).
        var toSkip = (pageSize - read).toLong()
        while (toSkip > 0) {
            val skipped = input.skip(toSkip)
            if (skipped <= 0) break
            toSkip -= skipped
        }
        val kernel = ByteArray(minOf(kernelSize, 24 * 1024 * 1024).coerceAtLeast(0))
        var filled = 0
        while (filled < kernel.size) {
            val n = input.read(kernel, filled, kernel.size - filled)
            if (n <= 0) break
            filled += n
        }
        val raw: ByteArray = when {
            filled > 2 && kernel[0] == 0x1F.toByte() && kernel[1] == 0x8B.toByte() ->
                java.util.zip.GZIPInputStream(kernel.inputStream(0, filled))
                    .use { gz -> val buf = ByteArray(64 * 1024 * 1024); var n = 0; while (n < buf.size) { val r = gz.read(buf, n, buf.size - n); if (r <= 0) break; n += r }; buf.copyOf(n) }
            else -> kernel.copyOf(filled)
        }
        val text = String(raw, Charsets.ISO_8859_1)
        val idx = text.indexOf("Linux version ")
        if (idx < 0) null else text.substring(idx, minOf(idx + 120, text.length))
    }
} catch (t: Throwable) {
    null
}
