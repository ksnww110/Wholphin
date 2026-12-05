package com.github.damontecres.wholphin.ui.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import com.github.damontecres.wholphin.ui.indexOfFirstOrNull
import com.github.damontecres.wholphin.util.profile.Codec
import org.jellyfin.sdk.model.api.MediaSourceInfo
import org.jellyfin.sdk.model.api.MediaStream
import org.jellyfin.sdk.model.api.MediaStreamType
import org.jellyfin.sdk.model.api.SubtitleDeliveryMethod
import java.util.Locale

/**
 * Functions for selecting which audio & subtitle tracks to activate in the [androidx.media3.common.Player]
 */
object TrackSelectionUtils {
    @OptIn(UnstableApi::class)
    fun createTrackSelections(
        trackSelectionParams: TrackSelectionParameters,
        tracks: Tracks,
        audioIndex: Int?,
        subtitleIndex: Int?,
        source: MediaSourceInfo,
        legacyExternalIds: Boolean = true,
        selectSubtitle: Boolean = true,
        retainedAudioFormat: Format? = null,
        sidecarCueDisplayed: Boolean = false,
    ): TrackSelectionResult {
        val paramsBuilder = trackSelectionParams.buildUpon()
        val subtitleSelected =
            if (!selectSubtitle || sidecarCueDisplayed) {
                TrackSelected.SELECTED
            } else if (subtitleIndex != null && subtitleIndex >= 0) {
                val subtitleIsExternal = source.findExternalSubtitle(subtitleIndex) != null
                val chosenTrack =
                    if (subtitleIsExternal) {
                        val externalGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT && it.isExternal }
                        externalGroups.firstOrNull { group ->
                            subtitleIndex in group.externalIds
                        } ?: externalGroups.singleOrNull().takeIf { legacyExternalIds }
                    } else {
                        val playerIndex =
                            getPlayerIndex(subtitleIndex, source, MediaStreamType.SUBTITLE)
                        if (playerIndex != null) {
                            tracks.groups
                                .filter { group ->
                                    group.type == C.TRACK_TYPE_TEXT &&
                                        group.length >= 1 &&
                                        !group.isExternal
                                }
                                // TODO why are exoplayer tracks out of order sometimes?
                                .sortedById()
                                .getOrNull(playerIndex)
                        } else {
                            null
                        }
                    }
                val supportedIndex = chosenTrack?.let { group -> (0 until group.length).firstOrNull { group.isTrackSupported(it) } }
                when {
                    chosenTrack != null && supportedIndex != null -> {
                        paramsBuilder
                            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                            .setOverrideForType(
                                TrackSelectionOverride(chosenTrack.mediaTrackGroup, supportedIndex),
                            )
                        TrackSelected.SELECTED
                    }

                    chosenTrack != null && !chosenTrack.isSupported -> {
                        TrackSelected.UNSUPPORTED
                    }

                    else -> {
                        TrackSelected.NOT_FOUND
                    }
                }
            } else {
                paramsBuilder
                    .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                TrackSelected.SELECTED
            }

        val audioSelected =
            if (retainedAudioFormat != null) {
                val match =
                    tracks.groups.firstNotNullOfOrNull { group ->
                        if (group.type != C.TRACK_TYPE_AUDIO) return@firstNotNullOfOrNull null
                        group.trackFormats.indices
                            .firstOrNull { index ->
                                group.isTrackSupported(index) && group.getTrackFormat(index).matchesRetainedAudio(retainedAudioFormat)
                            }?.let { group to it }
                    }
                if (match == null) {
                    if (tracks.hasSelectedSupportedAudio()) TrackSelected.SELECTED else TrackSelected.NOT_FOUND
                } else {
                    val (group, index) = match
                    if (!group.isTrackSelected(index)) {
                        paramsBuilder
                            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, index))
                    }
                    TrackSelected.SELECTED
                }
            } else if (audioIndex != null && audioIndex >= 0) {
                val chosenTrack = findAudioGroup(tracks, source, audioIndex)
                val supportedIndex = chosenTrack?.let { group -> (0 until group.length).firstOrNull { group.isTrackSupported(it) } }
                when {
                    chosenTrack != null && supportedIndex != null -> {
                        paramsBuilder
                            .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                            .setOverrideForType(
                                TrackSelectionOverride(chosenTrack.mediaTrackGroup, supportedIndex),
                            )
                        TrackSelected.SELECTED
                    }

                    chosenTrack != null && !chosenTrack.isSupported -> {
                        TrackSelected.UNSUPPORTED
                    }

                    else -> {
                        TrackSelected.NOT_FOUND
                    }
                }
            } else {
                TrackSelected.SELECTED
            }
        return TrackSelectionResult(paramsBuilder.build(), audioSelected, subtitleSelected)
    }

    private fun Format.matchesRetainedAudio(previous: Format): Boolean =
        this == previous || (id != null && id == previous.id && sampleMimeType == previous.sampleMimeType)

    internal fun Tracks.hasSelectedSupportedAudio(): Boolean =
        groups.any { group ->
            group.type == C.TRACK_TYPE_AUDIO &&
                (0 until group.length).any { group.isTrackSelected(it) && group.isTrackSupported(it) }
        }

    private fun findAudioGroup(
        tracks: Tracks,
        source: MediaSourceInfo,
        index: Int,
    ): Tracks.Group? {
        val streams =
            source.mediaStreams
                .orEmpty()
                .filter { it.type == MediaStreamType.AUDIO }
                .sortedBy { it.index }
        val ordinal = streams.indexOfFirst { it.index == index }
        val requested = streams.getOrNull(ordinal) ?: return null
        val groups = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO && it.length > 0 }.sortedById()
        val positional = groups.getOrNull(ordinal)
        val matching = groups.filter { group -> group.trackFormats.any { format -> requested.matchesAudioMetadata(format) } }
        val codecMatches = matching.filter { group -> group.trackFormats.any { requested.matchesAudioCodec(it) } }
        return when {
            codecMatches.size == 1 -> codecMatches.single()
            matching.size == 1 -> matching.single()
            groups.size == streams.size -> positional
            else -> null
        }
    }

    private fun MediaStream.matchesAudioMetadata(format: Format): Boolean {
        val expected = language?.let(::normalizeLanguage)
        val actual = format.language?.let(::normalizeLanguage)
        val channelsMatch = channels == null || format.channelCount <= 0 || channels == format.channelCount
        return channelsMatch && if (expected != null && actual != null) expected == actual else matchesAudioCodec(format)
    }

    private fun MediaStream.matchesAudioCodec(format: Format): Boolean =
        when (codec?.lowercase(Locale.ROOT)) {
            Codec.Audio.AAC, Codec.Audio.AAC_LATM -> format.sampleMimeType == MimeTypes.AUDIO_AAC
            Codec.Audio.AC3 -> format.sampleMimeType == MimeTypes.AUDIO_AC3
            Codec.Audio.EAC3 -> format.sampleMimeType in setOf(MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_E_AC3_JOC)
            Codec.Audio.DTS -> format.sampleMimeType in setOf(MimeTypes.AUDIO_DTS, MimeTypes.AUDIO_DTS_HD)
            Codec.Audio.FLAC -> format.sampleMimeType == MimeTypes.AUDIO_FLAC
            Codec.Audio.TRUEHD -> format.sampleMimeType == MimeTypes.AUDIO_TRUEHD
            Codec.Audio.OPUS -> format.sampleMimeType == MimeTypes.AUDIO_OPUS
            Codec.Audio.VORBIS -> format.sampleMimeType == MimeTypes.AUDIO_VORBIS
            Codec.Audio.MP3 -> format.sampleMimeType == MimeTypes.AUDIO_MPEG
            else -> false
        }

    private fun normalizeLanguage(language: String): String {
        val locale = Locale.forLanguageTag(language.replace('_', '-'))
        return runCatching { locale.getISO3Language() }.getOrDefault(language.lowercase(Locale.ROOT))
    }

    private fun getPlayerIndex(
        serverIndex: Int,
        source: MediaSourceInfo,
        type: MediaStreamType,
    ): Int? {
        val playerIndex =
            source.mediaStreams
                .orEmpty()
                .filter { it.type == type }
                .let {
                    if (type == MediaStreamType.SUBTITLE) {
                        it.filter { it.deliveryMethod == SubtitleDeliveryMethod.EMBED || it.deliveryMethod == SubtitleDeliveryMethod.HLS }
                    } else {
                        it
                    }
                }.indexOfFirstOrNull { it.index == serverIndex }
        return playerIndex
    }

    val Tracks.Group.trackFormats: List<Format>
        @OptIn(UnstableApi::class)
        get() =
            (0..<mediaTrackGroup.length)
                .mapNotNull {
                    getTrackFormat(it)
                }

    private val Tracks.Group.externalIds: List<Int>
        get() =
            (trackFormats.mapNotNull { it.id } + mediaTrackGroup.id)
                .mapNotNull {
                    EXTERNAL_ID
                        .find(it)
                        ?.groupValues
                        ?.get(1)
                        ?.toIntOrNull()
                }

    private val Tracks.Group.isExternal: Boolean get() = externalIds.isNotEmpty()

    private val EXTERNAL_ID = Regex("(?:^|[:/])e:(\\d+)(?:$|[:/])")

    private fun Iterable<Tracks.Group>.sortedById(): List<Tracks.Group> =
        sortedWith(
            compareBy<Tracks.Group> {
                it.trackFormats
                    .firstOrNull()
                    ?.id
                    ?.substringBefore(':')
                    ?.substringBefore('/')
                    ?.toIntOrNull()
                    ?: Int.MAX_VALUE
            }.thenBy {
                it.trackFormats
                    .firstOrNull()
                    ?.id
                    ?.split(':', '/')
                    ?.getOrNull(1)
                    ?.toIntOrNull() ?: Int.MAX_VALUE
            },
        )
}

/**
 * Returns the number of external subtitle streams there are
 */
val MediaSourceInfo.externalSubtitlesCount: Int
    get() =
        mediaStreams
            ?.count { it.type == MediaStreamType.SUBTITLE && it.isExternal } ?: 0

/**
 * Returns the number of embedded subtitle streams there are
 */
val MediaSourceInfo.embeddedSubtitleCount: Int
    get() =
        mediaStreams
            ?.count { it.type == MediaStreamType.SUBTITLE && !it.isExternal } ?: 0

/**
 * Returns the number of video streams there are
 */
val MediaSourceInfo.videoStreamCount: Int
    get() =
        mediaStreams
            ?.count { it.type == MediaStreamType.VIDEO } ?: 0

/**
 * Returns the number of audio streams there are
 */
val MediaSourceInfo.audioStreamCount: Int
    get() =
        mediaStreams
            ?.count { it.type == MediaStreamType.AUDIO } ?: 0

/**
 * Returns the [MediaStream] for the given subtitle index iff it is delivered external
 */
fun MediaSourceInfo.findExternalSubtitle(subtitleIndex: Int?): MediaStream? = mediaStreams?.findExternalSubtitle(subtitleIndex)

fun List<MediaStream>.findExternalSubtitle(subtitleIndex: Int?): MediaStream? =
    subtitleIndex?.let {
        firstOrNull {
            it.type == MediaStreamType.SUBTITLE &&
                (it.deliveryMethod == SubtitleDeliveryMethod.EXTERNAL || it.isExternal) &&
                it.index == subtitleIndex
        }
    }

/**
 * The result of [TrackSelectionUtils.createTrackSelections]
 */
data class TrackSelectionResult(
    val trackSelectionParameters: TrackSelectionParameters,
    val audio: TrackSelected,
    val subtitle: TrackSelected,
) {
    val audioSelected: Boolean get() = audio == TrackSelected.SELECTED

    val subtitleSelected: Boolean get() = subtitle == TrackSelected.SELECTED

    val bothSelected: Boolean get() = audioSelected && subtitleSelected
}

enum class TrackSelected {
    SELECTED,
    NOT_FOUND,
    UNSUPPORTED,
}
