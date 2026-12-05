package com.github.damontecres.wholphin.ui.playback

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.text.CueGroup
import com.github.damontecres.wholphin.ui.playback.TrackSelectionUtils.trackFormats
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jellyfin.sdk.model.api.MediaSourceInfo
import org.jellyfin.sdk.model.api.MediaStreamType
import org.jellyfin.sdk.model.api.SubtitleDeliveryMethod
import timber.log.Timber

internal class TracksChangedListener(
    private val player: Player,
    private val scope: CoroutineScope,
    private val requestId: Long,
    private val session: String?,
    private val audioIndex: Int?,
    private val subtitleIndex: Int?,
    private val source: MediaSourceInfo,
    private val legacyExternalIds: Boolean,
    private val retainedAudioFormat: Format? = null,
    private val expectedSidecarId: String? = null,
    private val onComplete: (TrackSelectionResult, Tracks) -> Unit,
) : Player.Listener {
    private var timeout: Job? = null
    private var finished = false
    private var sidecarCueDisplayed = false

    override fun onTracksChanged(tracks: Tracks) {
        if (tracks.groups.isNotEmpty()) match(tracks, "tracks_changed")
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        if (playbackState == Player.STATE_READY) match(player.currentTracks, "ready")
        if (playbackState == Player.STATE_ENDED) close()
    }

    override fun onCues(cueGroup: CueGroup) {
        if (finished || expectedSidecarId == null || cueGroup.cues.isEmpty()) return
        val configuration =
            player.currentMediaItem
                ?.localConfiguration
                ?.subtitleConfigurations
                ?.singleOrNull()
        if (configuration?.id != expectedSidecarId) return
        val tracks = player.currentTracks
        val textGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
        // An unnamed text group can be attributed to the sidecar only when there is no competing embedded subtitle.
        if (textGroups.singleOrNull()?.isSelected == true &&
            source.mediaStreams.orEmpty().none {
                it.type == MediaStreamType.SUBTITLE && !it.isExternal &&
                    it.deliveryMethod != SubtitleDeliveryMethod.EXTERNAL
            }
        ) {
            sidecarCueDisplayed = true
            match(tracks, "sidecar_cue_output")
        }
    }

    fun close() {
        if (finished) return
        finished = true
        timeout?.cancel()
        player.removeListener(this)
    }

    private fun match(
        tracks: Tracks,
        trigger: String,
        finalAttempt: Boolean = false,
    ) {
        if (finished) return
        val result =
            TrackSelectionUtils.createTrackSelections(
                player.trackSelectionParameters,
                tracks,
                audioIndex,
                subtitleIndex,
                source,
                legacyExternalIds = legacyExternalIds,
                retainedAudioFormat = retainedAudioFormat,
                sidecarCueDisplayed = sidecarCueDisplayed,
            )
        Timber.d(
            "Track matching request=%s session=%s trigger=%s audio=%s/%s text=%s/%s final=%s state=%s " +
                "playWhenReady=%s isPlaying=%s playerError=%s",
            requestId,
            session,
            trigger,
            audioIndex,
            result.audio,
            subtitleIndex,
            result.subtitle,
            finalAttempt,
            player.playbackState,
            player.playWhenReady,
            player.isPlaying,
            player.playerError != null,
        )
        Timber.d(
            "Media3 tracks request=%s audio=%s text=%s",
            requestId,
            tracks.describe(C.TRACK_TYPE_AUDIO),
            tracks.describe(C.TRACK_TYPE_TEXT),
        )
        if ((result.bothSelected && player.playbackState == Player.STATE_READY) || finalAttempt) {
            close()
            onComplete(result, tracks)
        } else if (timeout == null) {
            Timber.d("Waiting for track discovery request=%s session=%s", requestId, session)
            timeout =
                scope.launch {
                    delay(2500)
                    match(player.currentTracks, "discovery_timeout", finalAttempt = true)
                }
        }
    }

    private fun Tracks.describe(type: Int): List<String> =
        groups.filter { it.type == type }.flatMap { group ->
            group.trackFormats.mapIndexed { index, format ->
                val id = format.id?.takeIf { it.matches(SAFE_TRACK_ID) }
                "$id/${format.sampleMimeType}/selected=${group.isTrackSelected(index)}/supported=${group.isTrackSupported(index)}"
            }
        }

    private companion object {
        val SAFE_TRACK_ID = Regex("(?:[0-9]+[:/])*e?:?[0-9]+")
    }
}
