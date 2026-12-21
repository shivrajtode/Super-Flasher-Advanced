package com.shivrajtode.superflasher.core

/**
 * Mode permission refresh (vc23): the saved mode is only a preference —
 * reality is the permission right now. removed Shizuku permission in
 * the Shizuku app, reopened Super Flasher, and it still showed Shizuku
 * selected (stale), then the selector got stuck. Every app start/resume
 * re-checks and falls back truthfully instead of showing a dead mode.
 */
object ModeRefresh {

    data class Result(
        val effective: Mode,
        val changed: Boolean,
        val message: String?,
    )

    /**
     * Pure decision, unit-tested. [suAvailable] is a no-popup check (su
     * binary exists); root grant itself is only asked when the user taps
     * Root, never on start.
     */
    fun resolve(
        saved: Mode,
        shizukuRunning: Boolean,
        shizukuGranted: Boolean,
        suAvailable: Boolean,
    ): Result = when (saved) {
        Mode.SHIZUKU -> when {
            !shizukuRunning -> Result(
                Mode.NON_ROOT, true,
                "Shizuku is not running — Non-root mode. Start Shizuku, then tap Shizuku.",
            )
            !shizukuGranted -> Result(
                Mode.NON_ROOT, true,
                "Shizuku permission removed — Non-root mode. Tap Shizuku to allow again.",
            )
            else -> Result(Mode.SHIZUKU, false, null)
        }
        Mode.ROOT -> if (!suAvailable) {
            Result(
                Mode.NON_ROOT, true,
                "Root (su) not found — Non-root mode.",
            )
        } else {
            Result(Mode.ROOT, false, null)
        }
        Mode.NON_ROOT -> Result(Mode.NON_ROOT, false, null)
    }

    /** Live check against the real Shizuku binder / su binary. No popups. */
    fun refresh(saved: Mode): Result = resolve(
        saved = saved,
        shizukuRunning = Privilege.isShizukuRunning(),
        shizukuGranted = Privilege.hasShizukuPermission(),
        suAvailable = Privilege.isRootAvailable(),
    )
}
