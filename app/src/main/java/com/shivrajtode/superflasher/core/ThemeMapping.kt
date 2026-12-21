package com.shivrajtode.superflasher.core

fun isDarkTheme(mode: ThemeMode, systemDark: Boolean): Boolean = when (mode) {
    ThemeMode.SYSTEM -> systemDark
    ThemeMode.LIGHT -> false
    ThemeMode.DARK, ThemeMode.AMOLED -> true
}

fun isAmoled(mode: ThemeMode): Boolean = mode == ThemeMode.AMOLED
