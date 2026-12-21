package com.shivrajtode.superflasher.core

import android.content.Context

/**
 * Crash counter for the blur safe-mode suggestion. The uncaught-exception
 * handler records every crash (synchronous commit, process is dying);
 * on next launch, 2+ crashes suggest turning blur off and 3+ crashes
 * auto-disable blur (safe mode) so a weak GPU cannot crash-loop the app.
 */
object CrashGuard {
    private const val PREFS = "crash_guard"
    const val SUGGEST_AT = 2
    const val AUTO_OFF_AT = 3

    fun recordCrash(context: Context) {
        try {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            prefs.edit()
                .putInt("crash_count", prefs.getInt("crash_count", 0) + 1)
                .putLong("last_crash_ms", System.currentTimeMillis())
                .commit()
        } catch (_: Throwable) { }
    }

    fun crashCount(context: Context): Int = try {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt("crash_count", 0)
    } catch (_: Throwable) { 0 }

    fun dismissedAt(context: Context): Int = try {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt("dismissed_at", 0)
    } catch (_: Throwable) { 0 }

    fun dismiss(context: Context) {
        try {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putInt("dismissed_at", crashCount(context)).apply()
        } catch (_: Throwable) { }
    }

    fun reset(context: Context) {
        try {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putInt("crash_count", 0).putInt("dismissed_at", 0).apply()
        } catch (_: Throwable) { }
    }

    /** Pure decision, unit-tested. */
    fun decision(crashCount: Int, dismissedAt: Int, blurEnabled: Boolean): Decision = when {
        !blurEnabled -> Decision.NONE
        crashCount >= AUTO_OFF_AT && crashCount > dismissedAt -> Decision.AUTO_TURN_OFF
        crashCount >= SUGGEST_AT && crashCount > dismissedAt -> Decision.SUGGEST_TURN_OFF
        else -> Decision.NONE
    }

    enum class Decision { NONE, SUGGEST_TURN_OFF, AUTO_TURN_OFF }
}
