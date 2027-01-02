package app.taiga

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.runtime.getValue
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.LinearEasing
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer

/**
 * Reeded glass: the picture seen through a sheet of vertical ribs, each rib a small cylindrical lens.
 * [k] is how much of the picture each rib shows: 1 is clear glass (no change), near 0 is heavily
 * ribbed and smeared. [offset] slides the picture sideways behind the ribs, in pixels.
 *
 * AGSL needs Android 13. Below that, or if the shader fails to compile, the modifier does nothing and
 * the picture is simply shown clear. Nothing else in the app depends on it.
 */
private const val REEDED = """
uniform shader img;
uniform float2 size;
uniform float count;
uniform float k;
uniform float off;
half4 main(float2 p) {
    float w = size.x / count;
    float cell = floor(p.x / w);
    float lens = (fract(p.x / w) - 0.5) * 2.0;
    float x = (cell + 0.5) * w + lens * w * 0.5 * k + off;
    return img.eval(float2(clamp(x, 0.0, size.x - 1.0), p.y));
}
"""

@Composable
fun Modifier.reeded(ribs: Float = 24f, k: () -> Float, offset: () -> Float = { 0f }): Modifier =
    if (Build.VERSION.SDK_INT >= 33) reededApi33(ribs, k, offset) else this

@RequiresApi(33)
@Composable
private fun Modifier.reededApi33(ribs: Float, k: () -> Float, offset: () -> Float): Modifier {
    val shader = remember { runCatching { RuntimeShader(REEDED) }.getOrNull() } ?: return this
    return graphicsLayer {
        shader.setFloatUniform("size", size.width, size.height)
        shader.setFloatUniform("count", ribs)
        shader.setFloatUniform("k", k().coerceIn(0.02f, 1f))
        shader.setFloatUniform("off", offset())
        renderEffect = RenderEffect.createRuntimeShaderEffect(shader, "img").asComposeRenderEffect()
    }
}


private const val HUD_SCANLINE = """
uniform shader img;
uniform float2 size;
uniform float phase;
uniform float3 tint;
uniform float intensity;
half4 main(float2 p) {
    half4 base = img.eval(p);
    float h = max(size.y, 1.0);
    float yNorm = p.y / h;
    float dist = abs(yNorm - phase);
    float beam = exp(-dist * 26.0) * intensity;
    float scan = (0.5 + 0.5 * sin(p.y * 1.15)) * (intensity * 0.22);
    float glow = clamp(beam + scan, 0.0, 0.35);
    half3 col = mix(base.rgb, half3(tint), half(glow));
    return half4(col, base.a);
}
"""

/**
 * Subtle Theme-Studio-synced futuristic scanline sweep.
 * Uses Android 13+ AGSL RuntimeShader when available, with a lightweight Compose Canvas fallback below API 33.
 */
@Composable
fun Modifier.hudScanline(accent: Color = Orange, intensity: Float = 0.12f): Modifier {
    val inf = rememberInfiniteTransition(label = "hud-scanline")
    val phase by inf.animateFloat(
        initialValue = -0.15f,
        targetValue = 1.15f,
        animationSpec = infiniteRepeatable(tween(4200, easing = LinearEasing), RepeatMode.Restart),
        label = "hud-scan-phase",
    )
    return if (Build.VERSION.SDK_INT >= 33) {
        hudScanlineApi33(accent, phase, intensity)
    } else {
        drawWithContent {
            drawContent()
            val y = size.height * phase
            if (y in -40f..(size.height + 40f)) {
                drawRect(
                    brush = Brush.verticalGradient(
                        listOf(Color.Transparent, accent.copy(alpha = intensity * 0.8f), Color.Transparent),
                        startY = (y - 34f).coerceAtLeast(0f),
                        endY = (y + 34f).coerceAtMost(size.height),
                    ),
                    topLeft = Offset(0f, (y - 34f).coerceAtLeast(0f)),
                    size = Size(size.width, 68f),
                )
            }
        }
    }
}

@RequiresApi(33)
@Composable
private fun Modifier.hudScanlineApi33(accent: Color, phase: Float, intensity: Float): Modifier {
    val shader = remember { runCatching { RuntimeShader(HUD_SCANLINE) }.getOrNull() } ?: return this
    return graphicsLayer {
        shader.setFloatUniform("size", size.width.coerceAtLeast(1f), size.height.coerceAtLeast(1f))
        shader.setFloatUniform("phase", phase)
        shader.setFloatUniform("tint", accent.red, accent.green, accent.blue)
        shader.setFloatUniform("intensity", intensity.coerceIn(0f, 0.35f))
        renderEffect = RenderEffect.createRuntimeShaderEffect(shader, "img").asComposeRenderEffect()
    }
}
