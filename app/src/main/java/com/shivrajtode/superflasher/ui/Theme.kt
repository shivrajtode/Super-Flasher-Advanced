package com.shivrajtode.superflasher.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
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
        Card(modifier = modifier, shape = MaterialTheme.shapes.large, content = content)
    } else {
        Card(onClick = onClick, modifier = modifier, shape = MaterialTheme.shapes.large, content = content)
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
        Button(onClick = onClick, modifier = modifier, enabled = enabled) { Text(text) }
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
            primaryContainer = h(0f, 0.55f, 0.32f),
            onPrimaryContainer = h(0f, 0.7f, 0.9f),
            secondary = h(40f, 0.35f, 0.75f),
            onSecondary = h(40f, 0.5f, 0.18f),
            secondaryContainer = h(40f, 0.3f, 0.3f),
            onSecondaryContainer = h(40f, 0.4f, 0.9f),
            tertiary = h(120f, 0.45f, 0.75f),
            onTertiary = h(120f, 0.6f, 0.18f),
            tertiaryContainer = h(120f, 0.4f, 0.3f),
            onTertiaryContainer = h(120f, 0.5f, 0.9f),
            background = if (amoled) Color.Black else h(0f, 0.12f, 0.07f),
            onBackground = h(0f, 0.1f, 0.9f),
            surface = if (amoled) Color.Black else h(0f, 0.12f, 0.07f),
            onSurface = h(0f, 0.1f, 0.9f),
            surfaceVariant = h(0f, 0.14f, 0.2f),
            onSurfaceVariant = h(0f, 0.12f, 0.78f),
            surfaceContainerLowest = h(0f, 0.12f, 0.04f),
            surfaceContainerLow = h(0f, 0.12f, 0.1f),
            surfaceContainer = h(0f, 0.12f, 0.12f),
            surfaceContainerHigh = h(0f, 0.12f, 0.16f),
            surfaceContainerHighest = h(0f, 0.12f, 0.2f),
            outline = h(0f, 0.12f, 0.55f),
            outlineVariant = h(0f, 0.12f, 0.28f),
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
            background = h(0f, 0.35f, 0.97f),
            onBackground = h(0f, 0.2f, 0.1f),
            surface = h(0f, 0.35f, 0.97f),
            onSurface = h(0f, 0.2f, 0.1f),
            surfaceVariant = h(0f, 0.3f, 0.9f),
            onSurfaceVariant = h(0f, 0.18f, 0.32f),
            surfaceContainerLowest = Color.White,
            surfaceContainerLow = h(0f, 0.4f, 0.95f),
            surfaceContainer = h(0f, 0.35f, 0.93f),
            surfaceContainerHigh = h(0f, 0.32f, 0.91f),
            surfaceContainerHighest = h(0f, 0.3f, 0.89f),
            outline = h(0f, 0.15f, 0.5f),
            outlineVariant = h(0f, 0.25f, 0.8f),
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
    val r = settings.cornerRadius.coerceIn(0.4f, 1.8f)
    val shapes = if (settings.uiStyle == UiStyle.MIUIX) {
        Shapes(
            extraSmall = RoundedCornerShape((10 * r).dp),
            small = RoundedCornerShape((14 * r).dp),
            medium = RoundedCornerShape((20 * r).dp),
            large = RoundedCornerShape((26 * r).dp),
            extraLarge = RoundedCornerShape((32 * r).dp),
        )
    } else {
        Shapes(
            extraSmall = RoundedCornerShape((4 * r).dp),
            small = RoundedCornerShape((8 * r).dp),
            medium = RoundedCornerShape((12 * r).dp),
            large = RoundedCornerShape((16 * r).dp),
            extraLarge = RoundedCornerShape((28 * r).dp),
        )
    }
    val themed: @Composable () -> Unit = {
    MaterialExpressiveTheme(
        colorScheme = effectiveScheme,
        motionScheme = MotionScheme.expressive(),
        shapes = shapes,
        typography = if (settings.uiStyle == UiStyle.MIUIX) {
            Typography(
                headlineMedium = Typography().headlineMedium.copy(fontWeight = FontWeight.Bold),
                titleLarge = Typography().titleLarge.copy(fontWeight = FontWeight.Bold),
                titleMedium = Typography().titleMedium.copy(fontWeight = FontWeight.SemiBold),
            )
        } else Typography(),
        content = content,
    )
    }
    CompositionLocalProvider(LocalUiStyle provides settings.uiStyle) {
        if (miuixColors != null) {
            // Real miuix theme hosts miuix Switch/Slider/Card colours.
            MiuixTheme(colors = miuixColors) { themed() }
        } else {
            themed()
        }
    }
}
