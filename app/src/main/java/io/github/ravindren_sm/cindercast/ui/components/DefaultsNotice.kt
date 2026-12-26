package io.github.ravindren_sm.cindercast.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.tv.material3.Text
import io.github.ravindren_sm.cindercast.ui.focus.FocusMemory
import io.github.ravindren_sm.cindercast.ui.theme.Spacing
import io.github.ravindren_sm.cindercast.ui.theme.Tokens

const val DEFAULTS_NOTICE_ID = "defaults-notice"

/** The saved search defaults narrowing a browse screen: what they are, whether the viewer has set them aside, and the switch. */
class DefaultsNoticeState(val summary: String, val setAside: Boolean, val onToggle: () -> Unit)

/**
 * Says that a list is narrowed by the saved search defaults and lifts them with one press. Without it a viewer sees only
 * English categories, say, and concludes that there is nothing else.
 */
@Composable
fun DefaultsNotice(state: DefaultsNoticeState, memory: FocusMemory) {
    OsFocusable(
        id = DEFAULTS_NOTICE_ID, memory = memory, variant = FocusVariant.ROW,
        modifier = Modifier.fillMaxWidth().padding(bottom = Spacing.S1), onSelect = state.onToggle,
    ) { _ ->
        Column(Modifier.padding(horizontal = Spacing.S2, vertical = Spacing.S1)) {
            Text(
                if (state.setAside) "Showing everything" else "Showing only: ${state.summary}",
                style = Tokens.Body, color = Tokens.TextSecondary, maxLines = 2,
            )
            Text(if (state.setAside) "Use my filters again" else "Show everything", style = Tokens.BodyLarge, color = Tokens.AccentPrimary, maxLines = 1)
        }
    }
}
