package io.github.ravindren_sm.openstream.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import io.github.ravindren_sm.openstream.data.SessionStatus
import io.github.ravindren_sm.openstream.ui.theme.Spacing
import io.github.ravindren_sm.openstream.ui.theme.Tokens

/** The portal connection state, in small type for the bottom-left corner of the screen. Hidden while no portal is configured or the app is idle. */
@Composable
fun SessionStatusLine(status: SessionStatus, modifier: Modifier = Modifier) {
    val (label, detail, color) = when (status) {
        SessionStatus.Idle -> return
        SessionStatus.Connecting -> Triple("Connecting to the portal…", null, Tokens.TextSecondary)
        is SessionStatus.Ready -> Triple("Portal connected", status.expiry?.let { "Active until $it" }, Tokens.StatusSuccess)
        SessionStatus.Degraded -> Triple("Portal connection check failed; retrying shortly.", null, Tokens.StatusWarning)
        is SessionStatus.Failed -> Triple(status.message, null, Tokens.StatusError)
    }
    val style = MaterialTheme.typography.bodyLarge.copy(fontSize = 18.sp, lineHeight = 24.sp)
    // A dark backing keeps it legible when a row of posters scrolls underneath it.
    Row(
        modifier = modifier.padding(start = Spacing.SafeHorizontal - Spacing.S1, bottom = Spacing.SafeVertical - Spacing.S1)
            .background(Tokens.BgCanvas.copy(alpha = 0.9f), RoundedCornerShape(6.dp))
            .padding(horizontal = Spacing.S1, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(Spacing.S2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = style, color = color)
        detail?.let { Text(it, style = style, color = Tokens.TextSecondary) }
    }
}
