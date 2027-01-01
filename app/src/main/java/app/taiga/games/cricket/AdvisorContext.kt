package app.taiga

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

internal object AdvisorContext {
    var matches by mutableStateOf<List<LoggedMatch>>(emptyList())
}
