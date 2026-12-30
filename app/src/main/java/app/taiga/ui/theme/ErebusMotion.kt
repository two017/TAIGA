package app.taiga

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

internal fun erebusTabTransition(): ContentTransform =
    (fadeIn(tween(220, easing = FastOutSlowInEasing)) +
        slideInVertically(tween(240, easing = FastOutSlowInEasing)) { it / 24 })
        .togetherWith(
            fadeOut(tween(150, easing = FastOutSlowInEasing)) +
                slideOutVertically(tween(160, easing = FastOutSlowInEasing)) { -it / 36 },
        )

@Composable
internal fun <S> ErebusAnimatedSection(
    targetState: S,
    label: String,
    modifier: Modifier = Modifier,
    content: @Composable (S) -> Unit,
) {
    AnimatedContent(
        targetState = targetState,
        transitionSpec = { erebusTabTransition() },
        label = label,
        modifier = modifier,
    ) { state ->
        content(state)
    }
}

@Composable
internal fun rememberErebusColor(target: Color, label: String): Color {
    val color by animateColorAsState(
        targetValue = target,
        animationSpec = tween(200, easing = FastOutSlowInEasing),
        label = label,
    )
    return color
}

/** Avionics corner-bracket reticle frame + optional slow diagonal telemetry sheen sweep. */
@Composable
internal fun Modifier.tacticalFrame(
    bracketColor: Color,
    sheenColor: Color = Color.Transparent,
    showSheen: Boolean = false,
    bracketSize: Dp = 9.dp,
): Modifier {
    val sweep = if (showSheen) {
        val transition = rememberInfiniteTransition(label = "tactical-sheen")
        transition.animateFloat(
            initialValue = -0.35f,
            targetValue = 1.65f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 4200, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "sheen-x",
        ).value
    } else {
        -1f
    }

    return this.drawWithContent {
        drawContent()
        val w = size.width
        val h = size.height
        if (showSheen && sheenColor.alpha > 0f && sweep in -0.25f..1.35f) {
            val band = w * 0.28f
            val cx = w * sweep
            drawRect(
                brush = Brush.linearGradient(
                    colors = listOf(Color.Transparent, sheenColor, Color.Transparent),
                    start = Offset(cx - band, 0f),
                    end = Offset(cx + band, h),
                ),
            )
        }
        val b = bracketSize.toPx().coerceAtMost(minOf(w, h) * 0.35f)
        val sw = 1.6.dp.toPx()
        val pad = sw * 0.5f
        drawLine(bracketColor, Offset(pad, pad), Offset(pad + b, pad), sw)
        drawLine(bracketColor, Offset(pad, pad), Offset(pad, pad + b), sw)
        drawLine(bracketColor, Offset(w - pad, pad), Offset(w - pad - b, pad), sw)
        drawLine(bracketColor, Offset(w - pad, pad), Offset(w - pad, pad + b), sw)
        drawLine(bracketColor, Offset(pad, h - pad), Offset(pad + b, h - pad), sw)
        drawLine(bracketColor, Offset(pad, h - pad), Offset(pad, h - pad - b), sw)
        drawLine(bracketColor, Offset(w - pad, h - pad), Offset(w - pad - b, h - pad), sw)
        drawLine(bracketColor, Offset(w - pad, h - pad), Offset(w - pad, h - pad - b), sw)
    }
}

/** Live telemetry beacon: solid core with an expanding concentric radar pulse ring. */
@Composable
internal fun HudPulseDot(
    color: Color,
    modifier: Modifier = Modifier,
    dotSize: Dp = 7.dp,
    active: Boolean = true,
) {
    val pulse = if (active) {
        val transition = rememberInfiniteTransition(label = "hud-pulse")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1700, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "hud-ring",
        ).value
    } else {
        0f
    }

    Canvas(modifier.size(dotSize * 2.1f)) {
        val coreR = dotSize.toPx() * 0.45f
        if (active) {
            val ringR = coreR + (size.minDimension * 0.5f - coreR) * pulse
            drawCircle(
                color = color.copy(alpha = (1f - pulse) * 0.55f),
                radius = ringR,
                center = center,
                style = Stroke(width = 1.4.dp.toPx()),
            )
        }
        drawCircle(color = color, radius = coreR, center = center)
    }
}

/** Mechanical 220ms cipher-decode readout that locks into [text] whenever [scrambleKey] changes. */
@Composable
internal fun CipherHudText(
    text: String,
    style: TextStyle,
    modifier: Modifier = Modifier,
    scrambleKey: Any = text,
) {
    var scrambling by remember(scrambleKey) { mutableStateOf(true) }
    var revealCount by remember(scrambleKey) { mutableIntStateOf(0) }
    var frame by remember(scrambleKey) { mutableIntStateOf(0) }

    LaunchedEffect(scrambleKey) {
        scrambling = true
        revealCount = 0
        val total = text.length.coerceAtLeast(1)
        val steps = 8
        for (s in 1..steps) {
            frame = s
            revealCount = (total * s) / steps
            delay(28L)
        }
        scrambling = false
    }

    val shown = if (!scrambling) {
        text
    } else {
        val glyphs = "0123456789ABCDEF/:"
        buildString(text.length) {
            for (i in text.indices) {
                val ch = text[i]
                if (i < revealCount || ch == ' ' || ch == '#' || ch == '/') {
                    append(ch)
                } else {
                    append(glyphs[(i * 7 + frame * 5) % glyphs.length])
                }
            }
        }
    }
    BasicText(shown, modifier = modifier, style = style, maxLines = 1)
}

@Composable
internal fun ErebusAnimatedBar(
    fraction: Float,
    fillColor: Color,
    trackColor: Color,
    modifier: Modifier = Modifier,
    height: Dp = 5.dp,
    label: String = "erebus-bar",
) {
    val animated by animateFloatAsState(
        targetValue = fraction.coerceIn(0f, 1f),
        animationSpec = tween(360, easing = FastOutSlowInEasing),
        label = label,
    )
    val glint = rememberInfiniteTransition(label = "$label-glint").animateFloat(
        initialValue = -0.3f,
        targetValue = 1.4f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "$label-glint-x",
    ).value

    Box(
        modifier
            .fillMaxWidth()
            .height(height)
            .clip(CircleShape)
            .background(trackColor),
    ) {
        if (animated > 0.001f) {
            Box(
                Modifier
                    .fillMaxWidth(animated)
                    .fillMaxHeight()
                    .clip(CircleShape)
                    .background(fillColor)
                    .drawWithContent {
                        drawContent()
                        if (glint in -0.2f..1.2f) {
                            val cx = size.width * glint
                            val half = size.width * 0.22f
                            drawRect(
                                brush = Brush.horizontalGradient(
                                    colors = listOf(Color.Transparent, Paper.copy(alpha = 0.28f), Color.Transparent),
                                    startX = cx - half,
                                    endX = cx + half,
                                ),
                            )
                        }
                    },
            )
        }
    }
}
