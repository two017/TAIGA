package app.taiga

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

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
                    .background(fillColor),
            )
        }
    }
}
