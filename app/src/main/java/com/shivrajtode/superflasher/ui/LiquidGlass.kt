package com.shivrajtode.superflasher.ui

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import com.shivrajtode.superflasher.core.AppSettings
import com.shivrajtode.superflasher.core.UiStyle
import top.yukonga.miuix.kmp.blur.BackdropEffectScope
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.blur
import top.yukonga.miuix.kmp.blur.drawBackdrop
import top.yukonga.miuix.kmp.blur.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.blur.runtimeShaderEffect

@Stable
class BackdropState internal constructor(internal val layer: LayerBackdrop?)

@Composable
fun rememberBackdrop(enabled: Boolean = true): BackdropState {
    val layer = if (enabled && Build.VERSION.SDK_INT >= 33 && isRuntimeShaderSupported()) {
        rememberLayerBackdrop()
    } else null
    return remember(layer) { BackdropState(layer) }
}

// Capture only the page. Recording the bar would feed the moving lens back into itself.
fun Modifier.captureBackdrop(state: BackdropState): Modifier =
    state.layer?.let { layerBackdrop(it) } ?: this

@Composable
internal fun Modifier.selectionPill(
    backdrop: BackdropState,
    pillShape: Shape,
    settings: AppSettings,
): Modifier {
    val tint = MaterialTheme.colorScheme.primaryContainer
    val layer = backdrop.layer
    if (layer == null || !settings.liquidGlass || !settings.floatingBar) {
        return background(tint, pillShape)
    }

    // drawBackdrop records a padded rectangle. Clip its final output, including the
    // tint, on an isolated layer using the actual outline at the current spring size.
    return graphicsLayer {
        shape = pillShape
        clip = true
        compositingStrategy = CompositingStrategy.Offscreen
    }.drawWithCache {
        val outline = pillShape.createOutline(size, layoutDirection, this)
        val mask = Path().apply { addOutline(outline) }
        onDrawWithContent {
            clipPath(mask) { this@onDrawWithContent.drawContent() }
        }
    }.drawBackdrop(
        backdrop = layer,
        shape = { pillShape },
        effects = {
            if (size.isSpecified && !size.isEmpty()) {
                if (settings.blurBars) blur(3.dp.toPx() * settings.blurStrength.coerceIn(0f, 1f))
                lensRefraction(settings.liquidGlassIntensity, settings.uiStyle == UiStyle.MIUIX)
            }
        },
    ).background(tint.copy(alpha = 0.46f), pillShape)
}

private fun BackdropEffectScope.lensRefraction(intensity: Float, squircle: Boolean) {
    // The shader receives coordinates in the blur pass's padded, downscaled layer.
    val scale = downscaleFactor.coerceAtLeast(1).toFloat()
    val radius = size.minDimension * 0.5f / scale
    runtimeShaderEffect(
        key = "NavigationLens",
        shaderString = LENS_AGSL,
        uniformShaderName = "content",
    ) {
        setFloatUniform("halfSize", size.width / (2f * scale), size.height / (2f * scale))
        setFloatUniform("inset", padding / scale)
        setFloatUniform("bend", radius * intensity.coerceIn(0.1f, 0.7f))
        setFloatUniform("squircle", if (squircle) 1f else 0f)
    }
}

private const val LENS_AGSL = """
uniform shader content;
uniform float2 halfSize;
uniform float inset;
uniform float bend;
uniform float squircle;

half4 main(float2 coord) {
    float2 p = coord - inset - halfSize;
    float radius = min(halfSize.x, halfSize.y);
    float depth;
    float2 normal;
    if (squircle > 0.5) {
        float2 q = p / halfSize;
        float2 q2 = q * q;
        depth = 1.0 - sqrt(sqrt(dot(q2, q2)));
        normal = q2 * q / halfSize;
    } else {
        normal = sign(p) * max(abs(p) - (halfSize - radius), 0.0);
        depth = 1.0 - length(normal) / radius;
    }
    if (depth <= 0.0) return half4(0.0);
    float rim = 1.0 - smoothstep(0.0, 0.8, depth);
    float2 direction = normal / max(length(normal), 0.00001);
    return content.eval(coord - direction * (bend * rim * rim));
}
"""
