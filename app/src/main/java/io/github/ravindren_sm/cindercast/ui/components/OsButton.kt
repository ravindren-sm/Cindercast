package io.github.ravindren_sm.cindercast.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import io.github.ravindren_sm.cindercast.ui.focus.FocusMemory
import io.github.ravindren_sm.cindercast.ui.theme.Radii
import io.github.ravindren_sm.cindercast.ui.theme.Spacing
import io.github.ravindren_sm.cindercast.ui.theme.Tokens

/**
 * A text button built on [OsFocusable]. A disabled button still takes focus (so the D-pad does not
 * skip over it and the user can see it) but ignores Select and is drawn dimmed.
 * With [primary], renders as the view's single filled primary action.
 */
@Composable
fun OsButton(
    id: String,
    memory: FocusMemory,
    text: String,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    primary: Boolean = false,
) {
    OsFocusable(id = id, memory = memory, modifier = modifier, variant = FocusVariant.BUTTON, onSelect = { if (enabled) onSelect() }) { focused ->
        val fillMod = if (primary && enabled) Modifier.background(Tokens.AccentPrimary, RoundedCornerShape(Radii.Sm)) else Modifier
        Text(
            text,
            style = MaterialTheme.typography.titleMedium,
            color = when {
                !enabled -> Tokens.TextSecondary.copy(alpha = 0.5f)
                primary -> Tokens.BgCanvas
                focused -> Tokens.TextPrimary
                else -> Tokens.AccentPrimary
            },
            modifier = fillMod.padding(horizontal = Spacing.S3, vertical = Spacing.S2),
        )
    }
}
