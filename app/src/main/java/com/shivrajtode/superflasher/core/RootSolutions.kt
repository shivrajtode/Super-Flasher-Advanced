package com.shivrajtode.superflasher.core

/**
 * Built-in database of root solutions: how each one is installed and
 * whether Super Flasher can patch it in-app. Researched Dec 2026:
 *  - Magisk: ramdisk patch of boot/init_boot (topjohnwu/Magisk).
 *  - APatch/FolkPatch: KernelPatch into boot.img kernel, ARM64,
 *    kernel 3.18-6.12, needs CONFIG_KALLSYMS=y (+ALL for full support).
 *  - KernelSU: LKM module patched into init_boot/boot, GKI 5.10+ only
 *    officially; non-GKI needs a custom kernel (kernelsu.org).
 *  - KernelSU Next / SukiSU (Ultra/Nova) / WildKSU / MKSU: KernelSU
 *    forks, same LKM/GKI model, some reach older kernels via custom
 *    kernels; patch with their own manager.
 *  - Kitsune Mask / Magisk Delta / Magisk Alpha: Magisk forks, same
 *    ramdisk boot patch method, patch with their own app.
 */
object RootSolutions {

    enum class Support(val label: String) {
        IN_APP("Supported in this app"),
        OWN_APP("Patch in its own app"),
        CUSTOM_KERNEL("Needs a custom kernel"),
        NOT_SUPPORTED("Not supported"),
    }

    data class Entry(
        val name: String,
        val aliases: String,
        val support: Support,
        val method: String,
        val detail: String,
    )

    val entries = listOf(
        Entry(
            "Magisk", "magisk topjohnwu",
            Support.IN_APP, "Patch boot / init_boot here",
            "Works on almost every phone. Pick boot.img above, choose " +
                "Magisk, patch, flash, then install the Magisk app.",
        ),
        Entry(
            "APatch", "apatch kernelpatch bmax121",
            Support.IN_APP, "Patch boot.img here",
            "ARM64 only, kernel 3.18-6.12, and the kernel must be built " +
                "with CONFIG_KALLSYMS_ALL. Old/custom kernels without it " +
                "cannot be patched — use Magisk for those.",
        ),
        Entry(
            "FolkPatch", "folkpatch folk patch",
            Support.IN_APP, "Patch boot.img here",
            "APatch fork, same rules as APatch: ARM64, boot.img only, " +
                "kernel needs CONFIG_KALLSYMS_ALL.",
        ),
        Entry(
            "KernelSU", "kernelsu ksu tiann",
            Support.OWN_APP, "LKM: patch init_boot/boot in KernelSU app",
            "Officially GKI kernels 5.10+ only (phones launched with " +
                "Android 12+). Install the KernelSU app; if it says " +
                "\"Not installed\" your kernel is supported, patch " +
                "init_boot (or boot) there and flash it here. " +
                "\"Unsupported\" means you need a custom kernel.",
        ),
        Entry(
            "KernelSU Next", "kernelsu next ksun",
            Support.OWN_APP, "LKM: patch init_boot/boot in its app",
            "KernelSU fork reaching some older/non-GKI kernels, usually " +
                "through a prebuilt custom kernel for your model. Patch " +
                "in the KernelSU Next app, flash the result here.",
        ),
        Entry(
            "SukiSU Ultra / Nova", "sukisu ultra nova",
            Support.OWN_APP, "LKM: patch init_boot/boot in its app",
            "KernelSU fork with KPM modules. GKI 5.10+ patch in its " +
                "app; older kernels need a custom kernel built with it.",
        ),
        Entry(
            "WildKSU", "wildksu wild ksu",
            Support.CUSTOM_KERNEL, "Flash a WildKSU kernel",
            "KernelSU fork distributed as custom kernels. Find a " +
                "WildKSU kernel for your exact model and flash it here; " +
                "there is no boot.img patch for stock kernels.",
        ),
        Entry(
            "MKSU", "mksu",
            Support.CUSTOM_KERNEL, "Flash an MKSU kernel",
            "KernelSU fork built into custom kernels. Flash a kernel " +
                "built with MKSU for your model; stock boot.img cannot " +
                "be patched for it here.",
        ),
        Entry(
            "Kitsune Mask", "kitsune mask magisk delta",
            Support.OWN_APP, "Patch boot/init_boot in Kitsune app",
            "Magisk fork (ex-Magisk Delta). Same ramdisk patch method " +
                "as Magisk, but patch with the Kitsune app so its own " +
                "binaries go in. Flash the patched image here.",
        ),
        Entry(
            "Magisk Delta", "magisk delta kitsune",
            Support.OWN_APP, "Now called Kitsune Mask",
            "Renamed to Kitsune Mask. Patch boot/init_boot in that " +
                "app, flash the result here.",
        ),
        Entry(
            "Magisk Alpha", "magisk alpha",
            Support.OWN_APP, "Patch boot/init_boot in Alpha app",
            "Magisk fork with early features. Patch in its own app, " +
                "flash the patched image here.",
        ),
        Entry(
            "KernelPatch", "kernelpatch kpatch",
            Support.IN_APP, "Via APatch / FolkPatch above",
            "The engine inside APatch. Use APatch or FolkPatch above " +
                "to patch boot.img with it.",
        ),
        Entry(
            "SuperSU", "supersu chainfire",
            Support.NOT_SUPPORTED, "Dead project",
            "Discontinued years ago and does not work on modern " +
                "Android. Use Magisk instead.",
        ),
        Entry(
            "phh Superuser", "phh superuser treble",
            Support.NOT_SUPPORTED, "GSI built-in only",
            "Only inside phh GSI ROMs, not a boot patch. Use Magisk " +
                "or KernelSU on a normal ROM.",
        ),
    )

    fun search(query: String): List<Entry> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return entries
        return entries.filter {
            it.name.lowercase().contains(q) || it.aliases.contains(q)
        }
    }

    /** "Linux version 4.4.281-..." -> (4,4) ; null if not found. */
    fun parseKernelVersion(banner: String): Pair<Int, Int>? {
        val m = Regex("""Linux version (\d+)\.(\d+)""").find(banner) ?: return null
        return m.groupValues[1].toInt() to m.groupValues[2].toInt()
    }

    /** APatch/FolkPatch documented range: kernel 3.18 - 6.12, ARM64. */
    fun kernelPatchRangeOk(version: Pair<Int, Int>): Boolean {
        val v = version.first * 100 + version.second
        return v in 318..612
    }

    fun kernelPatchUnsupportedMessage(managerLabel: String, kernel: String?): String =
        "$managerLabel cannot patch this kernel" +
            (kernel?.let { " ($it)" } ?: "") +
            ". It needs an ARM64 kernel 3.18-6.12 built with " +
            "CONFIG_KALLSYMS_ALL, and this kernel does not have the " +
            "symbols it needs. This is a kernel limit, not an app bug. " +
            "Use Magisk above instead — it works on this phone."
}
