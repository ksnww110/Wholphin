package com.github.damontecres.wholphin.ui.playback.overlay

import android.media.AudioManager
import android.os.Build
import android.provider.Settings
import android.view.Window
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.media3.common.Player
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.github.damontecres.wholphin.R
import com.github.damontecres.wholphin.services.isReleased
import com.github.damontecres.wholphin.ui.findActivity
import kotlinx.coroutines.delay
import timber.log.Timber
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign

private enum class PlaybackAdjustment { BRIGHTNESS, VOLUME }

@Composable
internal fun PlaybackTouchOverlay(
    player: Player,
    enabled: Boolean,
    onTap: () -> Unit,
    onInteraction: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val window = context.findActivity()?.window
    val audioManager = remember(context) { context.getSystemService(AudioManager::class.java) }
    val tap by rememberUpdatedState(onTap)
    val interact by rememberUpdatedState(onInteraction)
    var adjustedBrightness by remember(window) { mutableStateOf<Float?>(null) }
    var adjustment by remember { mutableStateOf(PlaybackAdjustment.BRIGHTNESS) }
    var level by remember { mutableFloatStateOf(0f) }
    var dragging by remember { mutableStateOf(false) }
    var showIndicator by remember { mutableStateOf(false) }

    if (window != null) {
        LifecycleResumeEffect(window) {
            val originalBrightness = window.attributes.screenBrightness
            adjustedBrightness?.let(window::setPlaybackBrightness)
            onPauseOrDispose {
                if (adjustedBrightness != null) window.setPlaybackBrightness(originalBrightness)
                showIndicator = false
            }
        }
    }

    LaunchedEffect(dragging, showIndicator) {
        if (!dragging && showIndicator) {
            delay(850)
            showIndicator = false
        }
    }

    Box(modifier = modifier) {
        if (enabled) {
            Box(
                Modifier.fillMaxSize().pointerInput(player, window, audioManager) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        if (down.type != PointerType.Touch && down.type != PointerType.Stylus && down.type != PointerType.Mouse) {
                            return@awaitEachGesture
                        }
                        interact()
                        val brightness = down.position.x < size.width / 2f
                        val slop = viewConfiguration.touchSlop
                        var previousY = down.position.y
                        var usePlayerVolume = false
                        var deviceVolume: MediaVolume? = null
                        var active = false
                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (change.isConsumed || event.changes.any { it.id != down.id && it.pressed }) break
                                if (!change.pressed) {
                                    if (!active && change.uptimeMillis - down.uptimeMillis < viewConfiguration.longPressTimeoutMillis) {
                                        change.consume()
                                        tap()
                                    }
                                    break
                                }
                                if (!active) {
                                    val movement = change.position - down.position
                                    if (abs(movement.x) > slop && abs(movement.x) >= abs(movement.y)) break
                                    if (abs(movement.y) <= slop) continue
                                    if (down.type == PointerType.Mouse) break
                                    level =
                                        if (brightness) {
                                            val windowBrightness = window?.attributes?.screenBrightness ?: break
                                            if (windowBrightness >= 0f) {
                                                windowBrightness.coerceIn(0f, 1f)
                                            } else {
                                                Settings.System
                                                    .getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128)
                                                    .coerceIn(0, 255) / 255f
                                            }
                                        } else {
                                            if (player.isReleased) break
                                            usePlayerVolume =
                                                player.isCommandAvailable(Player.COMMAND_GET_VOLUME) &&
                                                player.isCommandAvailable(Player.COMMAND_SET_VOLUME)
                                            if (usePlayerVolume) {
                                                player.volume.coerceIn(0f, 1f)
                                            } else {
                                                val volume = audioManager?.let(MediaVolume::from) ?: break
                                                deviceVolume = volume
                                                volume.level
                                            }
                                        }
                                    adjustment = if (brightness) PlaybackAdjustment.BRIGHTNESS else PlaybackAdjustment.VOLUME
                                    previousY += sign(movement.y) * slop
                                    active = true
                                    dragging = true
                                    showIndicator = true
                                }
                                change.consume()
                                val delta = (previousY - change.position.y) / (size.height.coerceAtLeast(1) * .65f)
                                previousY = change.position.y
                                val next = (level + delta).coerceIn(if (brightness) .02f else 0f, 1f)
                                if (next == level) continue
                                if (brightness) {
                                    window?.setPlaybackBrightness(next)
                                    adjustedBrightness = next
                                } else if (usePlayerVolume) {
                                    if (player.isReleased || !player.isCommandAvailable(Player.COMMAND_SET_VOLUME)) break
                                    player.volume = next
                                } else if (deviceVolume?.setLevel(next) != true) {
                                    showIndicator = false
                                    break
                                }
                                level = next
                            }
                        } finally {
                            if (active) dragging = false
                        }
                    }
                },
            )
        }

        AnimatedVisibility(
            visible = enabled && showIndicator,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier =
                Modifier
                    .align(if (adjustment == PlaybackAdjustment.BRIGHTNESS) AbsoluteAlignment.CenterLeft else AbsoluteAlignment.CenterRight)
                    .padding(horizontal = 24.dp),
        ) {
            Column(
                modifier = Modifier.background(Color.Black.copy(alpha = .7f), RoundedCornerShape(16.dp)).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                val shape = RoundedCornerShape(50)
                Box(Modifier.size(width = 10.dp, height = 90.dp).clip(shape).background(Color.White.copy(alpha = .3f))) {
                    Box(
                        Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .fillMaxHeight(level)
                            .background(Color.White, shape),
                    )
                }
                Text(
                    text =
                        stringResource(
                            if (adjustment ==
                                PlaybackAdjustment.BRIGHTNESS
                            ) {
                                R.string.brightness
                            } else {
                                R.string.playback_volume
                            },
                        ),
                    color = Color.White,
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
    }
}

private fun Window.setPlaybackBrightness(level: Float) {
    val params = attributes
    if (params.screenBrightness == level) return
    params.screenBrightness = level
    attributes = params
}

private class MediaVolume(
    private val audioManager: AudioManager,
    private val min: Int,
    private val max: Int,
) {
    private var step = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
    val level get() = ((step - min).toFloat() / (max - min)).coerceIn(0f, 1f)

    fun setLevel(level: Float): Boolean {
        val target = min + (level * (max - min)).roundToInt()
        if (step == target) return true
        try {
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
        } catch (e: SecurityException) {
            Timber.w(e, "Device media volume could not be changed")
            return false
        }
        step = target
        return true
    }

    companion object {
        fun from(audioManager: AudioManager): MediaVolume? {
            if (audioManager.isVolumeFixed) return null
            val min = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) audioManager.getStreamMinVolume(AudioManager.STREAM_MUSIC) else 0
            val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            return if (max > min) MediaVolume(audioManager, min, max) else null
        }
    }
}
