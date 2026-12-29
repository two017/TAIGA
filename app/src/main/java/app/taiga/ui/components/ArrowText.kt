package app.taiga

import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.em

private val ARROWS = mapOf('→' to Dir.E, '←' to Dir.W, '↓' to Dir.S)

/** Text whose arrows are the app's drawn one rather than whatever the font carries. */
@Composable
fun ArrowText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = TextStyle.Default,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
    softWrap: Boolean = true,
) {
    val marked = buildAnnotatedString {
        text.forEach { c -> if (c in ARROWS) appendInlineContent(c.toString(), c.toString()) else append(c) }
    }
    val inline = ARROWS.mapKeys { it.key.toString() }.mapValues { (_, deg) ->
        InlineTextContent(Placeholder(1.1.em, 1.1.em, PlaceholderVerticalAlign.TextCenter)) {
            val side = with(LocalDensity.current) { (style.fontSize * 1.1f).toDp() }
            Arrow(deg, side, style.color)
        }
    }
    BasicText(marked, modifier, style, overflow = overflow, softWrap = softWrap, maxLines = maxLines, inlineContent = inline)
}
