package com.shivrajtode.superflasher.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.Shapes
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.shivrajtode.superflasher.core.AppSettings
import com.shivrajtode.superflasher.core.ColorStyle
import com.shivrajtode.superflasher.core.UiStyle
import com.shivrajtode.superflasher.core.isAmoled
import com.shivrajtode.superflasher.core.isDarkTheme
import top.yukonga.miuix.kmp.basic.Button as MiuixButton
import top.yukonga.miuix.kmp.basic.ButtonDefaults as MiuixButtonDefaults
import top.yukonga.miuix.kmp.basic.Card as MiuixCard
import top.yukonga.miuix.kmp.basic.RadioButton as MiuixRadioButton
import top.yukonga.miuix.kmp.basic.Slider as MiuixSlider
import top.yukonga.miuix.kmp.basic.Switch as MiuixSwitch
import top.yukonga.miuix.kmp.basic.Text as MiuixText
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.darkColorScheme as miuixDarkColors
import top.yukonga.miuix.kmp.theme.lightColorScheme as miuixLightColors

/** Active UI style, so shared controls render in the chosen design language. */
val LocalUiStyle = compositionLocalOf { UiStyle.MATERIAL }


/**
 * vc51 recognizability: white theme cards get a real shadow, dark/AMOLED
 * cards get a clear outline (shadow is invisible on black). Cheap: static
 * elevation + 1dp border, no blur/render-effect cost on low-end phones.
 */
@Composable
fun appCardElevation(): Dp =
    if (MaterialTheme.colorScheme.background.luminance() > 0.5f) 3.dp else 1.dp

@Composable
fun appCardBorder(): BorderStroke {
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.background.luminance() <= 0.5f
    return BorderStroke(
        if (dark) 1.dp else 0.75.dp,
        scheme.outlineVariant.copy(alpha = if (dark) 0.9f else 0.65f),
    )
}

private fun blend(a: Color, b: Color, f: Float): Color = Color(
    a.red + (b.red - a.red) * f,
    a.green + (b.green - a.green) * f,
    a.blue + (b.blue - a.blue) * f,
)

/**
 * vc51: whatever palette source is active (seed / wallpaper Monet / Miuix),
 * force clear surface steps + readable secondary text + visible outlines so
 * every card/section is recognizable at a glance in white, dark and AMOLED.
 */
fun recognizableScheme(scheme: ColorScheme, dark: Boolean, amoled: Boolean): ColorScheme {
    return if (!dark) {
        // vc55: user ordered the vc53/vc54 peach/cream tint reverted —
        // his recognizability complaint was about BLACK + AMOLED, not
        // white. Back to the original clean white theme (vc51): slightly
        // grey page, white cards with shadow + outline, neutral steps.
        // No warm tint anywhere in light theme.
        scheme.copy(
            background = Color(0xFFF2F2F6),
            surface = Color.White,
            surfaceContainerLowest = Color.White,
            surfaceContainerLow = Color.White,
            surfaceContainer = Color(0xFFF7F7FA),
            surfaceContainerHigh = Color(0xFFF0F0F4),
            surfaceContainerHighest = Color(0xFFE8E8EE),
            surfaceVariant = Color(0xFFE8E8EE),
            outline = blend(scheme.outline, scheme.onSurface, 0.25f),
            outlineVariant = blend(Color(0xFFD8D8E0), scheme.onSurface, 0.30f),
            onSurfaceVariant = blend(scheme.onSurfaceVariant, scheme.onSurface, 0.35f),
        )
    } else if (amoled) {
        // vc55: proper dark tonal cards on pure black — user said the
        // light grey-white blocks looked bad in black/AMOLED. Cards stay
        // DARK, recognizability comes from the clear outline + step.
        scheme.copy(
            background = Color.Black,
            surface = Color.Black,
            surfaceContainerLowest = Color.Black,
            surfaceContainerLow = Color(0xFF101010),
            surfaceContainer = Color(0xFF161616),
            surfaceContainerHigh = Color(0xFF1E1E1E),
            surfaceContainerHighest = Color(0xFF262626),
            surfaceVariant = Color(0xFF222222),
            outline = Color(0xFF5A5A5A),
            outlineVariant = Color(0xFF3D3D3D),
            onSurface = Color(0xFFF2F2F2),
            onSurfaceVariant = Color(0xFFC8C8C8),
        )
    } else {
        // vc55: black/dark theme proper dark tonal surfaces, NOT light
        // grey-white blocks. Fixed dark steps whatever the palette
        // source (seed/Monet/Miuix); clear outline does the separating.
        scheme.copy(
            background = Color(0xFF0C0C10),
            surface = Color(0xFF121218),
            surfaceContainerLowest = Color(0xFF0A0A0E),
            surfaceContainerLow = Color(0xFF17171F),
            surfaceContainer = Color(0xFF1D1D26),
            surfaceContainerHigh = Color(0xFF24242F),
            surfaceContainerHighest = Color(0xFF2C2C38),
            surfaceVariant = Color(0xFF262632),
            outline = Color(0xFF626272),
            outlineVariant = Color(0xFF40404E),
            onSurface = Color(0xFFF2F2F6),
            onSurfaceVariant = Color(0xFFC9C9D4),
        )
    }
}


/**
 * vc52: every tappable row clips its touch feedback to a rounded shape.
 * A bare clickable() draws a transparent RECTANGLE ripple over the row
 * (user's Tools-bar bug); clipping first keeps the ripple inside the
 * card/row corners everywhere in the app.
 */
fun Modifier.appClickable(enabled: Boolean = true, onClick: () -> Unit): Modifier =
    this.clip(RoundedCornerShape(14.dp)).clickable(enabled = enabled, onClick = onClick)

@Composable
fun AppCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (LocalUiStyle.current == UiStyle.MIUIX) {
        if (onClick == null) {
            MiuixCard(modifier = modifier, content = content)
        } else {
            MiuixCard(modifier = modifier, onClick = onClick, content = content)
        }
    } else if (onClick == null) {
        Card(modifier = modifier, shape = MaterialTheme.shapes.large,
            elevation = CardDefaults.cardElevation(defaultElevation = appCardElevation()),
            border = appCardBorder(), content = content)
    } else {
        Card(onClick = onClick, modifier = modifier, shape = MaterialTheme.shapes.large,
            elevation = CardDefaults.cardElevation(defaultElevation = appCardElevation()),
            border = appCardBorder(), content = content)
    }
}

@Composable
fun AppButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    if (LocalUiStyle.current == UiStyle.MIUIX) {
        MiuixButton(
            onClick = onClick, modifier = modifier, enabled = enabled,
            colors = MiuixButtonDefaults.buttonColorsPrimary(),
        ) { MiuixText(text, fontWeight = FontWeight.SemiBold) }
    } else {
        Button(onClick = onClick, modifier = modifier, enabled = enabled,
            shape = RoundedCornerShape(14.dp)) { Text(text, fontWeight = FontWeight.SemiBold) }
    }
}

@Composable
internal fun <T> AppChoiceGroup(
    options: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    label: (T) -> String,
) {
    val miuix = LocalUiStyle.current == UiStyle.MIUIX
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // Stack choices when a segmented row would crowd the labels.
        if (miuix || maxWidth < 80.dp * options.size * LocalDensity.current.fontScale) {
            Column(Modifier.selectableGroup()) {
                options.forEach { option ->
                    val checked = selected == option
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .selectable(checked, role = Role.RadioButton, onClick = { onSelect(option) })
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(label(option), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                        if (miuix) MiuixRadioButton(selected = checked, onClick = null)
                        else RadioButton(selected = checked, onClick = null)
                    }
                }
            }
        } else {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                options.forEachIndexed { index, option ->
                    SegmentedButton(
                        selected = selected == option,
                        onClick = { onSelect(option) },
                        shape = SegmentedButtonDefaults.itemShape(index, options.size),
                    ) { Text(label(option), style = MaterialTheme.typography.labelMedium) }
                }
            }
        }
    }
}

/** Switch in the active design language (real miuix Switch in Miuix style). */
@androidx.compose.runtime.Composable
fun AppSwitch(checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    if (LocalUiStyle.current == UiStyle.MIUIX) {
        MiuixSwitch(checked = checked, onCheckedChange = onCheckedChange)
    } else {
        androidx.compose.material3.Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

/** Slider in the active design language (real miuix Slider in Miuix style). */
@androidx.compose.runtime.Composable
fun AppSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    modifier: Modifier = Modifier,
) {
    if (LocalUiStyle.current == UiStyle.MIUIX) {
        MiuixSlider(value = value, onValueChange = onValueChange, valueRange = valueRange, modifier = modifier)
    } else {
        androidx.compose.material3.Slider(
            value = value, onValueChange = onValueChange,
            valueRange = valueRange, modifier = modifier,
        )
    }
}

private fun hsl(hue: Float, sat: Float, light: Float): Color {
    val h = ((hue % 360f) + 360f) % 360f / 360f
    val c = (1f - kotlin.math.abs(2f * light - 1f)) * sat
    val x = c * (1f - kotlin.math.abs((h * 6f) % 2f - 1f))
    val m = light - c / 2f
    val (r, g, b) = when {
        h < 1f / 6f -> Triple(c, x, 0f)
        h < 2f / 6f -> Triple(x, c, 0f)
        h < 3f / 6f -> Triple(0f, c, x)
        h < 4f / 6f -> Triple(0f, x, c)
        h < 5f / 6f -> Triple(x, 0f, c)
        else -> Triple(c, 0f, x)
    }
    return Color(r + m, g + m, b + m)
}

private fun hueOf(color: Color): Float {
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(color.toArgb(), hsv)
    return hsv[0]
}

fun seedColorScheme(seed: Int, dark: Boolean, style: ColorStyle = ColorStyle.TONAL, amoled: Boolean = false): ColorScheme {
    val hue = hueOf(Color(seed))
    val satMul = when (style) {
        ColorStyle.TONAL -> 1f
        ColorStyle.EXPRESSIVE -> 1.25f
        ColorStyle.VIBRANT -> 1.5f
        ColorStyle.NEUTRAL -> 0.35f
    }
    fun h(hueShift: Float, sat: Float, light: Float) = hsl(hue + hueShift, (sat * satMul).coerceIn(0f, 1f), light)
    return if (dark) {
        darkColorScheme(
            primary = h(0f, 0.65f, 0.78f),
            onPrimary = h(0f, 0.8f, 0.18f),
            primaryContainer = h(0f, 0.60f, 0.38f),
            onPrimaryContainer = h(0f, 0.7f, 0.9f),
            secondary = h(40f, 0.35f, 0.75f),
            onSecondary = h(40f, 0.5f, 0.18f),
            secondaryContainer = h(40f, 0.35f, 0.36f),
            onSecondaryContainer = h(40f, 0.4f, 0.9f),
            tertiary = h(120f, 0.45f, 0.75f),
            onTertiary = h(120f, 0.6f, 0.18f),
            tertiaryContainer = h(120f, 0.4f, 0.3f),
            onTertiaryContainer = h(120f, 0.5f, 0.9f),
            background = if (amoled) Color.Black else h(0f, 0.12f, 0.05f),
            onBackground = h(0f, 0.1f, 0.95f),
            surface = if (amoled) Color.Black else h(0f, 0.12f, 0.07f),
            onSurface = h(0f, 0.1f, 0.95f),
            surfaceVariant = h(0f, 0.14f, 0.24f),
            onSurfaceVariant = h(0f, 0.12f, 0.85f),
            surfaceContainerLowest = h(0f, 0.12f, 0.04f),
            surfaceContainerLow = h(0f, 0.12f, 0.12f),
            surfaceContainer = h(0f, 0.12f, 0.15f),
            surfaceContainerHigh = h(0f, 0.12f, 0.19f),
            surfaceContainerHighest = h(0f, 0.12f, 0.24f),
            outline = h(0f, 0.12f, 0.65f),
            outlineVariant = h(0f, 0.12f, 0.40f),
        )
    } else {
        lightColorScheme(
            primary = h(0f, 0.75f, 0.42f),
            onPrimary = Color.White,
            primaryContainer = h(0f, 0.85f, 0.88f),
            onPrimaryContainer = h(0f, 0.8f, 0.16f),
            secondary = h(40f, 0.4f, 0.42f),
            onSecondary = Color.White,
            secondaryContainer = h(40f, 0.5f, 0.88f),
            onSecondaryContainer = h(40f, 0.5f, 0.18f),
            tertiary = h(120f, 0.55f, 0.4f),
            onTertiary = Color.White,
            tertiaryContainer = h(120f, 0.65f, 0.87f),
            onTertiaryContainer = h(120f, 0.6f, 0.16f),
            background = h(0f, 0.30f, 0.925f),
            onBackground = h(0f, 0.2f, 0.1f),
            surface = h(0f, 0.30f, 0.95f),
            onSurface = h(0f, 0.2f, 0.1f),
            surfaceVariant = h(0f, 0.3f, 0.88f),
            onSurfaceVariant = h(0f, 0.18f, 0.27f),
            surfaceContainerLowest = Color.White,
            surfaceContainerLow = Color.White,
            surfaceContainer = h(0f, 0.35f, 0.975f),
            surfaceContainerHigh = h(0f, 0.32f, 0.955f),
            surfaceContainerHighest = h(0f, 0.3f, 0.925f),
            outline = h(0f, 0.15f, 0.42f),
            outlineVariant = h(0f, 0.20f, 0.68f),
        )
    }
}

@Composable
fun SuperFlasherTheme(settings: AppSettings, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val dark = isDarkTheme(settings.themeMode, isSystemInDarkTheme())
    val amoled = isAmoled(settings.themeMode)
    val scheme = remember(settings.monet, settings.keyColor, dark, settings.colorStyle, amoled) {
        if (settings.monet && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val base = if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            if (amoled) base.copy(background = Color.Black, surface = Color.Black,
                surfaceContainerLowest = Color.Black, surfaceContainerLow = Color(0xFF0A0A0A),
                surfaceContainer = Color(0xFF101010), surfaceContainerHigh = Color(0xFF161616),
                surfaceContainerHighest = Color(0xFF1C1C1C)) else base
        } else {
            seedColorScheme(settings.keyColor, dark, settings.colorStyle, amoled)
        }
    }
    // Keep Material content in sync with the active Miuix palette.
    val miuixColors = if (settings.uiStyle == UiStyle.MIUIX) {
        if (dark) miuixDarkColors(primary = Color(settings.keyColor))
        else miuixLightColors(primary = Color(settings.keyColor))
    } else null
    val effectiveScheme = if (miuixColors != null) {
        scheme.copy(
            primary = miuixColors.primary,
            onPrimary = miuixColors.onPrimary,
            primaryContainer = miuixColors.primaryContainer,
            onPrimaryContainer = miuixColors.onPrimaryContainer,
            secondary = miuixColors.secondary,
            onSecondary = miuixColors.onSecondary,
            secondaryContainer = miuixColors.secondaryContainer,
            onSecondaryContainer = miuixColors.onSecondaryContainer,
            error = miuixColors.error,
            onError = miuixColors.onError,
            errorContainer = miuixColors.errorContainer,
            onErrorContainer = miuixColors.onErrorContainer,
            background = if (amoled) Color.Black else miuixColors.background,
            onBackground = miuixColors.onBackground,
            surface = if (amoled) Color.Black else miuixColors.surface,
            onSurface = miuixColors.onSurface,
            surfaceVariant = miuixColors.surfaceVariant,
            onSurfaceVariant = miuixColors.onSurfaceVariantSummary,
            surfaceContainerLowest = miuixColors.surface,
            surfaceContainerLow = miuixColors.surfaceContainer,
            surfaceContainer = miuixColors.surfaceContainer,
            surfaceContainerHigh = miuixColors.surfaceContainerHigh,
            surfaceContainerHighest = miuixColors.surfaceContainerHighest,
            outline = miuixColors.outline,
            outlineVariant = miuixColors.dividerLine,
        )
    } else scheme
    val finalScheme = remember(effectiveScheme, dark, amoled) {
        recognizableScheme(effectiveScheme, dark, amoled)
    }
    val r = settings.cornerRadius.coerceIn(0.4f, 1.8f)
    // vc53 AppBackup/M3-Expressive shapes: generous radii (28dp cards and
    // search fields, 20dp rows) instead of tight generic corners.
    val shapes = Shapes(
        extraSmall = RoundedCornerShape((8 * r).dp),
        small = RoundedCornerShape((14 * r).dp),
        medium = RoundedCornerShape((20 * r).dp),
        large = RoundedCornerShape((28 * r).dp),
        extraLarge = RoundedCornerShape((32 * r).dp),
    )
    val themed: @Composable () -> Unit = {
    MaterialExpressiveTheme(
        colorScheme = finalScheme,
        motionScheme = MotionScheme.expressive(),
        shapes = shapes,
        // vc52 human/professional type scale: tight headings, calm body,
        // clear hierarchy instead of generic default-everything.
        typography = Typography(
            headlineMedium = TextStyle(fontSize = 27.sp, lineHeight = 32.sp,
                fontWeight = FontWeight.Bold, letterSpacing = (-0.4).sp),
            headlineSmall = TextStyle(fontSize = 22.sp, lineHeight = 27.sp,
                fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp),
            titleLarge = TextStyle(fontSize = 20.sp, lineHeight = 25.sp,
                fontWeight = FontWeight.Bold, letterSpacing = (-0.2).sp),
            titleMedium = TextStyle(fontSize = 16.sp, lineHeight = 21.sp,
                fontWeight = FontWeight.SemiBold, letterSpacing = (-0.1).sp),
            titleSmall = TextStyle(fontSize = 14.sp, lineHeight = 19.sp,
                fontWeight = FontWeight.SemiBold),
            bodyLarge = TextStyle(fontSize = 15.5.sp, lineHeight = 22.sp),
            bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
            bodySmall = TextStyle(fontSize = 12.5.sp, lineHeight = 17.sp),
            labelLarge = TextStyle(fontSize = 14.sp, lineHeight = 18.sp,
                fontWeight = FontWeight.SemiBold),
            labelMedium = TextStyle(fontSize = 12.sp, lineHeight = 16.sp,
                fontWeight = FontWeight.SemiBold, letterSpacing = 0.3.sp),
        ),
        content = content,
    )
    }
    CompositionLocalProvider(LocalUiStyle provides settings.uiStyle) {
        if (miuixColors != null) {
            // Real miuix theme hosts miuix Switch/Slider/Card colours.
            MiuixTheme(colors = miuixColors.copy(
                background = finalScheme.background,
                surface = finalScheme.surface,
                surfaceContainer = finalScheme.surfaceContainerLow,
                surfaceContainerHigh = finalScheme.surfaceContainerHigh,
                surfaceContainerHighest = finalScheme.surfaceContainerHighest,
            )) { themed() }
        } else {
            themed()
        }
    }
}
