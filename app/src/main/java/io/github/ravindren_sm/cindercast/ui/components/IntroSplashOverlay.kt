package io.github.ravindren_sm.cindercast.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import io.github.ravindren_sm.cindercast.R
import io.github.ravindren_sm.cindercast.ui.theme.Spacing
import io.github.ravindren_sm.cindercast.ui.theme.Tokens
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

const val INTRO_SPLASH_TAG = "intro-splash-overlay"
const val INTRO_DURATION_MS = 1_350L
const val INTRO_FADE_OUT_MS = 280

private val INTRO_EASE = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

/**
 * Brief living-room launch intro shown while profiles and the portal session initialize in parallel.
 * Uses only GPU-friendly alpha/scale animations and a single radial ember wash — zero extra assets or threads.
 * Pressing Select, Enter, Space, or Back skips straight into Profiles/Home without exiting the app.
 */
@Composable
fun IntroSplashOverlay(
    onFinished: () -> Unit,
    durationMs: Long = INTRO_DURATION_MS,
    modifier: Modifier = Modifier,
) {
    val latestOnFinished by rememberUpdatedState(onFinished)
    val requester = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    val enterProgress = remember { Animatable(0f) }
    val barProgress = remember { Animatable(0f) }
    val containerAlpha = remember { Animatable(1f) }
    var finished by remember { mutableStateOf(false) }

    fun dismiss(immediate: Boolean = false) {
        if (finished) return
        finished = true
        if (immediate) {
            latestOnFinished()
        } else {
            scope.launch {
                containerAlpha.animateTo(0f, tween(INTRO_FADE_OUT_MS, easing = INTRO_EASE))
                latestOnFinished()
            }
        }
    }

    LaunchedEffect(Unit) {
        runCatching { requester.requestFocus() }
        launch { enterProgress.animateTo(1f, tween(420, easing = INTRO_EASE)) }
        launch { barProgress.animateTo(1f, tween(480, easing = INTRO_EASE)) }
        delay(durationMs)
        if (!finished) {
            finished = true
            containerAlpha.animateTo(0f, tween(INTRO_FADE_OUT_MS, easing = INTRO_EASE))
            latestOnFinished()
        }
    }

    BackHandler(enabled = true) { dismiss(immediate = true) }

    val glowColor = Tokens.AccentPrimary
    Box(
        modifier = modifier
            .testTag(INTRO_SPLASH_TAG)
            .fillMaxSize()
            .graphicsLayer { alpha = containerAlpha.value }
            .background(Tokens.BgCanvas)
            .background(
                Brush.radialGradient(
                    colors = listOf(
                        glowColor.copy(alpha = 0.16f * enterProgress.value),
                        Color.Transparent,
                    ),
                ),
            )
            .focusRequester(requester)
            .focusable()
            .onPreviewKeyEvent { e ->
                val isSkipKey = e.key == Key.DirectionCenter ||
                    e.key == Key.Enter ||
                    e.key == Key.NumPadEnter ||
                    e.key == Key.Spacebar ||
                    e.key == Key.Back
                if (!isSkipKey) return@onPreviewKeyEvent false
                if (e.type == KeyEventType.KeyUp) {
                    dismiss(immediate = true)
                }
                true
            },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.graphicsLayer {
                val p = enterProgress.value
                alpha = p
                val s = 0.88f + 0.12f * p
                scaleX = s
                scaleY = s
            },
        ) {
            Image(
                painter = painterResource(R.drawable.ic_launcher),
                contentDescription = "Cindercast",
                modifier = Modifier.size(108.dp),
            )
            Spacer(Modifier.height(Spacing.S3))
            Text(
                text = "Cindercast",
                style = Tokens.Display,
                color = Tokens.TextPrimary,
                maxLines = 1,
            )
            Spacer(Modifier.height(Spacing.S2))
            Box(
                Modifier
                    .width(72.dp)
                    .height(3.dp)
                    .graphicsLayer { scaleX = barProgress.value.coerceAtLeast(0.01f) }
                    .background(Tokens.AccentPrimary, RoundedCornerShape(999.dp)),
            )
        }

        Text(
            text = "Press Select to skip",
            style = Tokens.Body,
            color = Tokens.TextSecondary.copy(alpha = 0.65f),
            maxLines = 1,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = Spacing.SafeVertical)
                .graphicsLayer { alpha = enterProgress.value },
        )
    }
}
