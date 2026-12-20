package com.eugenebednik.odyssey.ui

import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.eugenebednik.odyssey.theme.Nocturne

/**
 * A text field's state kept in step with a plain `String` on a model. The model owns the text
 * (it clears the location field when the sheet opens, fills the prompt from a suggestion), and
 * the field owns the cursor. Each change goes one way at a time, so neither echoes the other.
 */
@Composable
internal fun rememberModelTextFieldState(value: String, onValueChange: (String) -> Unit): TextFieldState {
    val state = rememberTextFieldState(value)
    // Model → field.
    LaunchedEffect(value) {
        if (state.text.toString() != value) state.setTextAndPlaceCursorAtEnd(value)
    }
    // Field → model.
    val latest by rememberUpdatedState(onValueChange)
    LaunchedEffect(state) {
        snapshotFlow { state.text.toString() }.collect { latest(it) }
    }
    return state
}

/**
 * "Remove animations" in the phone's accessibility settings sets the animator scale to 0: the
 * Android counterpart of Reduce Motion. Read once per composition; the setting rarely changes
 * while a screen is up.
 */
@Composable
internal fun rememberReducedMotion(): Boolean {
    val resolver = LocalContext.current.contentResolver
    return remember(resolver) {
        Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }
}

/** `.fadeUp()`: fades in while rising 6dp, once, on first appearance (no rise with reduced motion). */
@Composable
internal fun FadeUp(modifier: Modifier = Modifier, index: Int = 0, content: @Composable () -> Unit) {
    val reduceMotion = rememberReducedMotion()
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        progress.animateTo(
            1f,
            if (reduceMotion) {
                tween(200)
            } else {
                tween(Nocturne.Motion.FADE_UP_MILLIS, delayMillis = index * Nocturne.Motion.STAGGER_MILLIS, easing = Nocturne.Motion.sheet)
            },
        )
    }
    Box(
        modifier.graphicsLayer {
            alpha = progress.value
            translationY = if (reduceMotion) 0f else (1f - progress.value) * 6.dp.toPx()
        },
    ) { content() }
}
