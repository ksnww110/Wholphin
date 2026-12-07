package com.github.damontecres.wholphin.ui.components

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput

/** Adds pointer activation to TV components that already handle keys and accessibility actions. */
@Composable
internal fun Modifier.touchActivation(
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    enabled: Boolean = true,
): Modifier {
    if (!enabled) return this
    val click by rememberUpdatedState(onClick)
    val longClick by rememberUpdatedState(onLongClick)
    val hasLongClick = onLongClick != null
    return pointerInput(hasLongClick) {
        detectTapGestures(
            onTap = { click() },
            onLongPress = if (hasLongClick) ({ longClick?.invoke() }) else null,
        )
    }
}
