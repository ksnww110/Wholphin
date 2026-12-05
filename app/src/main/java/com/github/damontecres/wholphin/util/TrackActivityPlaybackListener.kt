package com.github.damontecres.wholphin.util

import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.github.damontecres.wholphin.ui.playback.CurrentPlayback
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jellyfin.sdk.model.api.PlayMethod
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

/**
 * Takes playback snapshots on the player's application thread. The report queue can finish
 * sending them after the player and its UI have been disposed.
 */
@OptIn(UnstableApi::class)
internal class TrackActivityPlaybackListener(
    private val player: Player,
    private val reports: PlaybackActivityReports,
    private val getState: () -> PlaybackItemState?,
) : Player.Listener {
    private val scope = CoroutineScope(WholphinDispatchers.Main)
    private var progressJob: Job? = null
    private var lastSnapshot: PlaybackSnapshot? = null
    private var released = false

    override fun onEvents(
        player: Player,
        events: Player.Events,
    ) {
        if (events.containsAny(
                Player.EVENT_IS_PLAYING_CHANGED,
                Player.EVENT_PLAY_WHEN_READY_CHANGED,
                Player.EVENT_PLAYBACK_STATE_CHANGED,
                Player.EVENT_MEDIA_ITEM_TRANSITION,
                Player.EVENT_POSITION_DISCONTINUITY,
                Player.EVENT_TRACKS_CHANGED,
            )
        ) {
            update()
        }
    }

    override fun onPositionDiscontinuity(
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int,
    ) {
        val previous = lastSnapshot ?: return
        if (oldPosition.mediaItem?.mediaId == previous.state.itemId.toString() &&
            oldPosition.mediaItem?.mediaId != newPosition.mediaItem?.mediaId
        ) {
            lastSnapshot = previous.copy(positionMs = oldPosition.positionMs.takeIf { it >= 0 } ?: previous.positionMs)
        }
    }

    private fun update(periodic: Boolean = false) {
        if (released) return
        val state = getState()
        val previous = lastSnapshot
        if (previous != null && (state == null || !previous.state.sameSessionAs(state))) {
            reports.enqueue(PlaybackActivityReports.Event.STOP, previous)
            lastSnapshot = null
        }
        if (state == null) return
        if (lastSnapshot == null && !player.isPlaying) return

        val current = snapshot(state, lastSnapshot)
        if (lastSnapshot == null) {
            reports.enqueue(PlaybackActivityReports.Event.START, current)
            if (progressJob == null) {
                progressJob =
                    scope.launch {
                        while (true) {
                            delay(5.seconds)
                            update(periodic = true)
                        }
                    }
            }
        } else if (current != lastSnapshot || (periodic && player.playbackState != Player.STATE_ENDED)) {
            reports.enqueue(PlaybackActivityReports.Event.PROGRESS, current)
        }
        lastSnapshot = current
    }

    private fun snapshot(
        state: PlaybackItemState,
        previous: PlaybackSnapshot?,
    ): PlaybackSnapshot {
        val ended = player.playbackState == Player.STATE_ENDED
        val position = if (ended && player.duration >= 0) player.duration else player.currentPosition
        return PlaybackSnapshot(
            state = state,
            positionMs = position.takeIf { it >= 0 } ?: previous?.positionMs ?: 0,
            canSeek = player.isCurrentMediaItemSeekable,
            paused = ended || !player.playWhenReady,
        )
    }

    fun release() {
        if (released) return
        released = true
        progressJob?.cancel()
        player.removeListener(this)
        val previous = lastSnapshot
        val state = getState()
        if (previous != null) {
            val finalSnapshot =
                if (state != null && previous.state.sameSessionAs(state)) snapshot(state, previous) else previous
            reports.enqueue(PlaybackActivityReports.Event.STOP, finalSnapshot)
        } else if (state != null && (state.liveStreamId != null || state.playMethod != PlayMethod.DIRECT_PLAY)) {
            // Close server-side streaming resources even if playback never began.
            reports.enqueue(PlaybackActivityReports.Event.STOP, snapshot(state, null), failed = true)
        }
        lastSnapshot = null
    }
}

internal data class PlaybackItemState(
    val itemId: UUID,
    val playMethod: PlayMethod,
    val audioStreamIndex: Int? = null,
    val subtitleStreamIndex: Int? = null,
    val playSessionId: String? = null,
    val liveStreamId: String? = null,
    val mediaSourceId: String? = null,
) {
    fun sameSessionAs(other: PlaybackItemState): Boolean = itemId == other.itemId && playSessionId == other.playSessionId

    constructor(
        playback: CurrentPlayback,
    ) : this(
        itemId = playback.item.id,
        playMethod = playback.playMethod,
        audioStreamIndex = playback.audioIndex.takeIf { it >= 0 },
        subtitleStreamIndex = playback.subtitleIndex.takeIf { it >= 0 },
        playSessionId = playback.playSessionId,
        liveStreamId = playback.liveStreamId,
        mediaSourceId = playback.mediaSourceInfo.id,
    )
}

internal data class PlaybackSnapshot(
    val state: PlaybackItemState,
    val positionMs: Long,
    val canSeek: Boolean,
    val paused: Boolean,
)
