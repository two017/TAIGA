package app.taiga

import android.content.Context
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import java.util.Calendar
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun Midnight() {
    val prefs = LocalContext.current.getSharedPreferences("midnight", Context.MODE_PRIVATE)
    var seen by remember { mutableStateOf(prefs.getBoolean("y2027", false)) }
    var due by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val from = Calendar.getInstance().apply { clear(); set(2027, Calendar.JANUARY, 1) }.timeInMillis
        val until = Calendar.getInstance().apply { clear(); set(2027, Calendar.FEBRUARY, 1) }.timeInMillis
        while (!seen) {
            val now = System.currentTimeMillis()
            if (now >= until) break
            if (now >= from) { due = true; break }
            delay(1000)
        }
    }
    if (!due || seen) return
    val t by rememberInfiniteTransition(label = "sky").animateFloat(
        0f, 1f, infiniteRepeatable(tween(2600, easing = LinearEasing)), label = "burst",
    )
    Box(
        Modifier.fillMaxSize().background(Color(0xF2000000))
            .pointerInput(Unit) { detectTapGestures { seen = true; prefs.edit().putBoolean("y2027", true).apply() } },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val colours = listOf(Color(0xFFF03222), Color(0xFFF2D93B), Color(0xFF4FA38F), Color.White)
            listOf(0.25f to 0.22f, 0.76f to 0.3f, 0.5f to 0.74f, 0.18f to 0.66f, 0.84f to 0.8f).forEachIndexed { i, (x, y) ->
                val p = (t + i * 0.21f) % 1f
                val reach = size.width * 0.28f * (1f - (1f - p) * (1f - p))
                for (k in 0 until 36) {
                    val a = k * (Math.PI.toFloat() / 18f)
                    val r = if (k % 2 == 0) reach else reach * 0.62f
                    val at = Offset(size.width * x + cos(a) * r, size.height * y + sin(a) * r + p * p * 90f)
                    drawCircle(colours[(i + k % 2) % colours.size].copy(alpha = 1f - p), 3.dp.toPx(), at)
                }
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            BasicText("2027", style = sans(900, 110.sp, Color.White, tracking = (-5).sp))
            BasicText("HAPPY NEW YEAR, ALL FOUR OF YOU.", style = sans(800, 13.sp, Color(0xFFF2D93B), tracking = 2.sp))
            Spacer(Modifier.height(28.dp))
            BasicText("tap to begin", style = sans(500, 12.sp, Color.White.copy(alpha = 0.5f)))
        }
    }
}
