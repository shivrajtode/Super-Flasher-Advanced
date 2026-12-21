package com.shivrajtode.superflasher.core

import android.content.Context

/**
 * Execution mode for the shared flashing engine.
 * Root / Shizuku / Non-root are transports for ONE engine.
 */
enum class Mode(val id: String, val label: String) {
    ROOT("root", "Root"),
    SHIZUKU("shizuku", "Shizuku (Beta)"),
    NON_ROOT("non_root", "Non-root");

    companion object {
        fun fromId(id: String?): Mode = entries.firstOrNull { it.id == id } ?: NON_ROOT
    }
}

/** Persisted mode via SharedPreferences. */
class ModeStore(context: Context) {
    private val prefs = context.getSharedPreferences("superflasher_mode", Context.MODE_PRIVATE)

    fun current(): Mode = Mode.fromId(prefs.getString(KEY, null))

    fun set(mode: Mode) {
        prefs.edit().putString(KEY, mode.id).apply()
    }

    private companion object {
        const val KEY = "current_mode"
    }
}