package app.taiga

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

@Composable
internal fun PersonalAdvisorCards(onHand: () -> Unit, onAdvisor: () -> Unit) = Unit

@Composable
internal fun PersonalAdvisorScreen(
    matches: List<LoggedMatch>,
    who: String?,
    verified: Boolean,
    onBack: () -> Unit,
) = Unit

@Composable
internal fun PersonalRoomAdvisorStrip(
    room: Map<String, Any?>,
    who: String,
    role: String,
    ink: Color,
) = Unit
