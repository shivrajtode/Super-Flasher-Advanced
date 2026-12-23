package com.shivrajtode.superflasher.core

import android.content.Context

/** Pure history logic (unit-tested): newest first, deduped, capped. */
object ConsoleHistoryLogic {
    const val MAX = 30

    fun add(history: List<String>, command: String): List<String> {
        val cmd = command.trim()
        if (cmd.isBlank()) return history
        return (listOf(cmd) + history.filter { it != cmd }).take(MAX)
    }

    fun remove(history: List<String>, command: String): List<String> =
        history.filter { it != command }
}

/**
 * Recent Console commands, persisted across app restarts (vc57,
 * user: history list tap to reuse). Stored newline-joined; commands
 * are single-line by construction (newlines stripped on save).
 */
class ConsoleHistoryStore(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences("console_history", Context.MODE_PRIVATE)

    fun load(): List<String> =
        prefs.getString(KEY, "").orEmpty()
            .lineSequence().map { it.trim() }.filter { it.isNotEmpty() }
            .take(ConsoleHistoryLogic.MAX).toList()

    fun record(command: String): List<String> {
        val updated = ConsoleHistoryLogic.add(load(), command.replace('\n', ' '))
        save(updated)
        return updated
    }

    fun remove(command: String): List<String> {
        val updated = ConsoleHistoryLogic.remove(load(), command)
        save(updated)
        return updated
    }

    fun clear() {
        prefs.edit().remove(KEY).apply()
    }

    private fun save(history: List<String>) {
        prefs.edit().putString(KEY, history.joinToString("\n")).apply()
    }

    private companion object {
        const val KEY = "recent_commands"
    }
}
