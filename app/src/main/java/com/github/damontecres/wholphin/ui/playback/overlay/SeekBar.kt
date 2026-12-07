package com.github.damontecres.wholphin.ui.playback.overlay

/*
 * Modified from https://github.com/android/tv-samples
 *
 * Copyright 2023 Google LLC
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

import android.content.pm.PackageManager
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import com.github.damontecres.wholphin.ui.playback.ControllerViewState
import com.github.damontecres.wholphin.ui.playback.calculateSeekAccelerationMultiplier
import com.github.damontecres.wholphin.ui.playback.isDpadLeft
import com.github.damontecres.wholphin.ui.playback.isDpadRight
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import timber.log.Timber
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlin.time.Duration

/**
 * This is a seek bar which seeks by a percentage of the duration instead of a fixed amount of time
 *
 * For example, if [intervals] is 10, then each seek will be 10% of total media duration
 */
@Composable
fun SteppedSeekBarImpl(
    progress: Float,
    durationMs: Long,
    bufferedProgress: Float,
    onSeek: (Long) -> Unit,
    controllerViewState: ControllerViewState,
    modifier: Modifier = Modifier,
    intervals: Int = 10,
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
    enabled: Boolean = true,
) {
    val isFocused by interactionSource.collectIsFocusedAsState()
    var hasSeeked by remember { mutableStateOf(false) }
    var seekProgress by remember { mutableFloatStateOf(progress) }
    val progressToUse = if (isFocused && hasSeeked) seekProgress else progress
    LaunchedEffect(isFocused) {
        if (!isFocused) hasSeeked = false
    }

    val offset = 1f / intervals

    val seek = { percent: Float ->
        onSeek((percent * durationMs).toLong())
    }

    SeekBarDisplay(
        enabled = enabled,
        progress = progressToUse,
        bufferedProgress = bufferedProgress,
        durationMs = durationMs,
        onLeft = { multiplier ->
            controllerViewState.pulseControls()
            seekProgress = (progressToUse - offset * multiplier).coerceAtLeast(0f)
            hasSeeked = true
            seek(seekProgress)
        },
        onRight = { multiplier ->
            controllerViewState.pulseControls()
            seekProgress = (progressToUse + offset * multiplier).coerceAtMost(1f)
            hasSeeked = true
            seek(seekProgress)
        },
        interactionSource = interactionSource,
        modifier = modifier,
    )
}

/**
 * A read-only seek bar for showing progress without taking focus or handling D-Pad input.
 *
 * This is used by overlays where seeking is handled elsewhere and the bar is only a visual indicator.
 */
@Composable
fun StaticSeekBarImpl(
    progress: Float,
    durationMs: Long,
    bufferedProgress: Float,
    modifier: Modifier = Modifier,
) {
    SeekBarDisplay(
        enabled = false,
        progress = progress,
        bufferedProgress = bufferedProgress,
        durationMs = durationMs,
        onLeft = {},
        onRight = {},
        interactionSource = remember { MutableInteractionSource() },
        modifier = modifier,
    )
}

/**
 * A seek (or scrubber) bar which seeks forward or back a fixed amount of time per move
 */
@OptIn(FlowPreview::class)
@Composable
fun IntervalSeekBarImpl(
    progress: Float,
    durationMs: Long,
    bufferedProgress: Float,
    onSeek: (Long) -> Unit,
    controllerViewState: ControllerViewState,
    seekBack: Duration,
    seekForward: Duration,
    modifier: Modifier = Modifier,
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
    enabled: Boolean = true,
) {
    val isFocused by interactionSource.collectIsFocusedAsState()
    var hasSeeked by remember { mutableStateOf(false) }
    var seekPositionMs by remember { mutableLongStateOf((progress * durationMs).toLong()) }
//    val progressToUse by remember { derivedStateOf { if (isFocused && hasSeeked) seekPositionMs else (progress * durationMs).toLong() } }
    val progressToUse =
        if (isFocused && hasSeeked) seekPositionMs else (progress * durationMs).toLong()

    LaunchedEffect(isFocused) {
        if (!isFocused) hasSeeked = false
    }

    SeekBarDisplay(
        enabled = enabled,
        progress = if (durationMs > 0L) (progressToUse.toDouble() / durationMs).toFloat() else 0f,
        bufferedProgress = bufferedProgress,
        durationMs = durationMs,
        onLeft = { multiplier ->
            controllerViewState.pulseControls()
            seekPositionMs =
                (progressToUse - seekBack.inWholeMilliseconds * multiplier).coerceAtLeast(0L)
            hasSeeked = true
            onSeek(seekPositionMs)
        },
        onRight = { multiplier ->
            controllerViewState.pulseControls()
            seekPositionMs =
                (progressToUse + seekForward.inWholeMilliseconds * multiplier)
                    .coerceAtMost(durationMs)
            hasSeeked = true
            onSeek(seekPositionMs)
        },
        onTouchSeek = { fraction ->
            controllerViewState.pulseControls()
            seekPositionMs = (fraction.toDouble() * durationMs).roundToLong()
            hasSeeked = false
            onSeek(seekPositionMs)
        },
        onTouchInteraction = { controllerViewState.pulseControls() },
        interactionSource = interactionSource,
        modifier = modifier,
    )
}

/**
 * Actually renders the seek bar. It has callbacks for when the user moves to the left or right
 *
 * @see IntervalSeekBarImpl
 * @see SteppedSeekBarImpl
 */
@Composable
private fun SeekBarDisplay(
    progress: Float,
    bufferedProgress: Float,
    durationMs: Long,
    onLeft: (Int) -> Unit,
    onRight: (Int) -> Unit,
    interactionSource: MutableInteractionSource,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onTouchSeek: ((Float) -> Unit)? = null,
    onTouchInteraction: () -> Unit = {},
) {
    val color = MaterialTheme.colorScheme.border
    val onSurface = MaterialTheme.colorScheme.onSurface

    val isFocused by interactionSource.collectIsFocusedAsState()
    var leftHandledByRepeat by remember { mutableStateOf(false) }
    var rightHandledByRepeat by remember { mutableStateOf(false) }
    val animatedIndicatorHeight by animateDpAsState(
        targetValue = 6.dp.times((if (isFocused) 2f else 1f)),
    )
    val packageManager = LocalContext.current.packageManager
    val hasTouchscreen = remember(packageManager) { packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN) }
    val touchEnabled = enabled && durationMs > 0L && hasTouchscreen && onTouchSeek != null
    val seekByTouch by rememberUpdatedState(onTouchSeek)
    val pulseControls by rememberUpdatedState(onTouchInteraction)
    var touchProgress by remember { mutableFloatStateOf(Float.NaN) }
    var touchDragging by remember { mutableStateOf(false) }
    LaunchedEffect(touchDragging, touchProgress) {
        if (!touchDragging && !touchProgress.isNaN()) {
            delay(1000L)
            touchProgress = Float.NaN
        }
    }
    val touchModifier =
        if (touchEnabled) {
            Modifier.pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    pulseControls()
                    var dragging = false
                    var committed = false
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (change.isConsumed || event.changes.any { it.id != down.id && it.pressed }) break
                            if (!change.pressed) {
                                val fraction = (change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                                change.consume()
                                touchProgress = fraction
                                seekByTouch?.invoke(fraction)
                                committed = true
                                break
                            }
                            if (!dragging) {
                                val movement = change.position - down.position
                                val slop = viewConfiguration.touchSlop
                                if (abs(movement.y) > slop && abs(movement.y) >= abs(movement.x)) break
                                if (abs(movement.x) <= slop) continue
                                dragging = true
                                touchDragging = true
                            }
                            change.consume()
                            touchProgress = (change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                            pulseControls()
                        }
                    } finally {
                        if (dragging) {
                            touchDragging = false
                            if (!committed) touchProgress = Float.NaN
                        }
                    }
                }
            }
        } else {
            Modifier
        }

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Canvas(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(if (touchEnabled) 28.dp else animatedIndicatorHeight)
                    .padding(horizontal = 4.dp)
                    .then(touchModifier)
                    .onPreviewKeyEvent { event ->
                        if (!isDpadLeft(event) && !isDpadRight(event)) {
                            Timber.v("Ignoring %s", event)
                            return@onPreviewKeyEvent false
                        }
                        if (isDpadLeft(event)) {
                            when (event.type) {
                                KeyEventType.KeyDown -> {
                                    val repeatCount = event.nativeKeyEvent.repeatCount
                                    if (repeatCount > 0) {
                                        leftHandledByRepeat = true
                                        onLeft.invoke(
                                            calculateSeekAccelerationMultiplier(
                                                repeatCount = repeatCount,
                                                durationMs = durationMs,
                                            ),
                                        )
                                    } else {
                                        leftHandledByRepeat = false
                                    }
                                }

                                KeyEventType.KeyUp -> {
                                    if (!leftHandledByRepeat) {
                                        onLeft.invoke(1)
                                    }
                                    leftHandledByRepeat = false
                                }

                                else -> {
                                    return@onPreviewKeyEvent false
                                }
                            }
                            return@onPreviewKeyEvent true
                        } else {
                            when (event.type) {
                                KeyEventType.KeyDown -> {
                                    val repeatCount = event.nativeKeyEvent.repeatCount
                                    if (repeatCount > 0) {
                                        rightHandledByRepeat = true
                                        onRight.invoke(
                                            calculateSeekAccelerationMultiplier(
                                                repeatCount = repeatCount,
                                                durationMs = durationMs,
                                            ),
                                        )
                                    } else {
                                        rightHandledByRepeat = false
                                    }
                                }

                                KeyEventType.KeyUp -> {
                                    if (!rightHandledByRepeat) {
                                        onRight.invoke(1)
                                    }
                                    rightHandledByRepeat = false
                                }

                                else -> {
                                    return@onPreviewKeyEvent false
                                }
                            }
                            return@onPreviewKeyEvent true
                        }
                    }.focusable(enabled = enabled, interactionSource = interactionSource),
            onDraw = {
                val yOffset = size.height.div(2)
                val thickness = animatedIndicatorHeight.toPx()
                val displayProgress = if (touchProgress.isNaN()) progress else touchProgress
                drawLine(
                    color = onSurface.copy(alpha = 0.25f),
                    start = Offset(x = 0f, y = yOffset),
                    end = Offset(x = size.width, y = yOffset),
                    strokeWidth = thickness,
                    cap = StrokeCap.Round,
                )
                drawLine(
                    color = onSurface.copy(alpha = .65f),
                    start = Offset(x = 0f, y = yOffset),
                    end =
                        Offset(
                            x = size.width.times(bufferedProgress),
                            y = yOffset,
                        ),
                    strokeWidth = thickness,
                    cap = StrokeCap.Round,
                )
                drawLine(
                    color = color,
                    start = Offset(x = 0f, y = yOffset),
                    end =
                        Offset(
                            x = size.width.times(displayProgress),
                            y = yOffset,
                        ),
                    strokeWidth = thickness,
                    cap = StrokeCap.Round,
                )
                drawCircle(
                    color = Color.White,
                    radius = thickness + 2,
                    center =
                        Offset(
                            x = size.width.times(displayProgress),
                            y = yOffset,
                        ),
                )
            },
        )
    }
}
