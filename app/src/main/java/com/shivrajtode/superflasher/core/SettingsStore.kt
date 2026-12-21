package com.shivrajtode.superflasher.core

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class ThemeMode { SYSTEM, LIGHT, DARK, AMOLED }
enum class UiStyle { MATERIAL, MIUIX }
enum class ColorStyle { TONAL, EXPRESSIVE, VIBRANT, NEUTRAL }
enum class BackgroundMode { NONE, WALLPAPER, CUSTOM }

data class AppSettings(
    val autoFix: Boolean = true,
    val keepScreenOn: Boolean = true,
    val deviceAutoCheck: Boolean = true,
    // Fixed appearance (no customization UI): floating bar, liquid glass at
    // full strength, blur, tab names, system theme + wallpaper colors.
    val floatingBar: Boolean = true,
    val blurBars: Boolean = true,
    val liquidGlass: Boolean = true,
    val liquidGlassIntensity: Float = 0.7f,
    val blurStrength: Float = 0.6f,
    val navBadges: Boolean = true,
    val navLabels: Boolean = true,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val monet: Boolean = true,
    val keyColor: Int = 0xFF1A6FDB.toInt(),
    val colorStyle: ColorStyle = ColorStyle.TONAL,
    val uiStyle: UiStyle = UiStyle.MATERIAL,
    val openingAnimation: Boolean = true,
    val progressiveBlur: Boolean = true,
    val blurEnabled: Boolean = true,
    val backgroundMode: BackgroundMode = BackgroundMode.NONE,
    val customBackgroundPath: String = "",
    val cornerRadius: Float = 1f,
    val onboardingDone: Boolean = false,
)

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("superflasher_settings", Context.MODE_PRIVATE)
    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<AppSettings> = _settings

    private fun load(): AppSettings = AppSettings(
        autoFix = prefs.getBoolean("autoFix", true),
        keepScreenOn = prefs.getBoolean("keepScreenOn", true),
        deviceAutoCheck = prefs.getBoolean("deviceAutoCheck", true),
        floatingBar = true,
        blurBars = true,
        liquidGlass = true,
        liquidGlassIntensity = 0.7f,
        blurStrength = prefs.getFloat("blurStrength", 0.6f),
        navBadges = prefs.getBoolean("navBadges", true),
        navLabels = true,
        themeMode = ThemeMode.entries.getOrElse(prefs.getInt("themeMode", 0)) { ThemeMode.SYSTEM },
        monet = true,
        keyColor = prefs.getInt("keyColor", 0xFF1A6FDB.toInt()),
        colorStyle = ColorStyle.entries.getOrElse(prefs.getInt("colorStyle", 0)) { ColorStyle.TONAL },
        uiStyle = UiStyle.MATERIAL,
        openingAnimation = prefs.getBoolean("openingAnimation", true),
        progressiveBlur = prefs.getBoolean("progressiveBlur", true),
        blurEnabled = prefs.getBoolean("blurEnabled", true),
        backgroundMode = BackgroundMode.entries.getOrElse(prefs.getInt("backgroundMode", 0)) { BackgroundMode.NONE },
        customBackgroundPath = prefs.getString("customBackgroundPath", "") ?: "",
        cornerRadius = prefs.getFloat("cornerRadius", 1f),
        onboardingDone = prefs.getBoolean("onboardingDone", false),
    )

    fun update(transform: (AppSettings) -> AppSettings) {
        val s = transform(_settings.value).copy(
            floatingBar = true, blurBars = true, liquidGlass = true,
            liquidGlassIntensity = 0.7f, navLabels = true,
            monet = true, uiStyle = UiStyle.MATERIAL,
        )
        _settings.value = s
        prefs.edit()
            .putBoolean("autoFix", s.autoFix)
            .putBoolean("keepScreenOn", s.keepScreenOn)
            .putBoolean("deviceAutoCheck", s.deviceAutoCheck)
            .putBoolean("floatingBar", s.floatingBar)
            .putBoolean("blurBars", s.blurBars)
            .putBoolean("liquidGlassV2", s.liquidGlass)
            .putFloat("liquidGlassIntensity", s.liquidGlassIntensity)
            .putFloat("blurStrength", s.blurStrength)
            .putBoolean("navBadges", s.navBadges)
            .putBoolean("navLabels", s.navLabels)
            .putInt("themeMode", s.themeMode.ordinal)
            .putBoolean("monet", s.monet)
            .putInt("keyColor", s.keyColor)
            .putInt("colorStyle", s.colorStyle.ordinal)
            .putInt("uiStyle", s.uiStyle.ordinal)
            .putBoolean("openingAnimation", s.openingAnimation)
            .putBoolean("progressiveBlur", s.progressiveBlur)
            .putBoolean("blurEnabled", s.blurEnabled)
            .putInt("backgroundMode", s.backgroundMode.ordinal)
            .putString("customBackgroundPath", s.customBackgroundPath)
            .putFloat("cornerRadius", s.cornerRadius)
            .putBoolean("onboardingDone", s.onboardingDone)
            .remove("liquidGlass")
            .apply()
    }
}
