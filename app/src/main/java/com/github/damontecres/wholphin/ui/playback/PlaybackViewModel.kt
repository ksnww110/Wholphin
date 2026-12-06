package com.github.damontecres.wholphin.ui.playback

import android.content.Context
import android.media.MediaCodecList
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.annotation.VisibleForTesting
import androidx.compose.ui.unit.Density
import androidx.core.net.toUri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.DecoderCounters
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.session.MediaSession
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.size.Size
import com.github.damontecres.wholphin.R
import com.github.damontecres.wholphin.data.ItemPlaybackDao
import com.github.damontecres.wholphin.data.ItemPlaybackRepository
import com.github.damontecres.wholphin.data.ServerRepository
import com.github.damontecres.wholphin.data.model.BaseItem
import com.github.damontecres.wholphin.data.model.Chapter
import com.github.damontecres.wholphin.data.model.Playlist
import com.github.damontecres.wholphin.data.model.PlaylistItem
import com.github.damontecres.wholphin.data.model.SeriesTrackChoice
import com.github.damontecres.wholphin.data.model.SeriesTrackChoiceType
import com.github.damontecres.wholphin.data.model.TrackIndex
import com.github.damontecres.wholphin.mpv.MPVLib
import com.github.damontecres.wholphin.mpv.MpvPlayer
import com.github.damontecres.wholphin.preferences.AppPreference
import com.github.damontecres.wholphin.preferences.PlayerBackend
import com.github.damontecres.wholphin.preferences.ShowNextUpWhen
import com.github.damontecres.wholphin.preferences.SkipSegmentBehavior
import com.github.damontecres.wholphin.preferences.SubtitlePreferences
import com.github.damontecres.wholphin.preferences.UserPreferences
import com.github.damontecres.wholphin.services.DatePlayedService
import com.github.damontecres.wholphin.services.DeviceProfileService
import com.github.damontecres.wholphin.services.ImageUrlService
import com.github.damontecres.wholphin.services.MusicService
import com.github.damontecres.wholphin.services.NavigationManager
import com.github.damontecres.wholphin.services.PlayerFactory
import com.github.damontecres.wholphin.services.PlaylistCreationResult
import com.github.damontecres.wholphin.services.PlaylistCreator
import com.github.damontecres.wholphin.services.RefreshRateService
import com.github.damontecres.wholphin.services.ScreensaverService
import com.github.damontecres.wholphin.services.StreamChoiceService
import com.github.damontecres.wholphin.services.UserPreferencesService
import com.github.damontecres.wholphin.services.isReleased
import com.github.damontecres.wholphin.ui.formatBitrate
import com.github.damontecres.wholphin.ui.isNotNullOrBlank
import com.github.damontecres.wholphin.ui.launchDefault
import com.github.damontecres.wholphin.ui.launchIO
import com.github.damontecres.wholphin.ui.nav.Destination
import com.github.damontecres.wholphin.ui.onMain
import com.github.damontecres.wholphin.ui.playback.TrackSelectionUtils.hasSelectedSupportedAudio
import com.github.damontecres.wholphin.ui.preferences.subtitle.SubtitleFontLibrary
import com.github.damontecres.wholphin.ui.preferences.subtitle.SubtitleSettings.applyToMpv
import com.github.damontecres.wholphin.ui.seekBack
import com.github.damontecres.wholphin.ui.seekForward
import com.github.damontecres.wholphin.ui.showToast
import com.github.damontecres.wholphin.util.ExceptionHandler
import com.github.damontecres.wholphin.util.LoadingState
import com.github.damontecres.wholphin.util.PlaybackActivityReports
import com.github.damontecres.wholphin.util.PlaybackItemState
import com.github.damontecres.wholphin.util.TrackActivityPlaybackListener
import com.github.damontecres.wholphin.util.WholphinDispatchers
import com.github.damontecres.wholphin.util.checkForSupport
import com.github.damontecres.wholphin.util.mpv.mpvDeviceProfile
import com.github.damontecres.wholphin.util.profile.Codec
import com.github.damontecres.wholphin.util.subtitleMimeTypes
import com.github.damontecres.wholphin.util.supportItemKinds
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.peerless2012.ass.media.AssHandler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.mediaInfoApi
import org.jellyfin.sdk.api.client.extensions.mediaSegmentsApi
import org.jellyfin.sdk.api.client.extensions.sessionApi
import org.jellyfin.sdk.api.client.extensions.subtitleApi
import org.jellyfin.sdk.api.client.extensions.trickplayApi
import org.jellyfin.sdk.api.client.extensions.userLibraryApi
import org.jellyfin.sdk.api.client.extensions.videosApi
import org.jellyfin.sdk.api.sockets.subscribe
import org.jellyfin.sdk.model.DeviceInfo
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.ImageType
import org.jellyfin.sdk.model.api.MediaSegmentType
import org.jellyfin.sdk.model.api.MediaSourceInfo
import org.jellyfin.sdk.model.api.MediaStream
import org.jellyfin.sdk.model.api.MediaStreamType
import org.jellyfin.sdk.model.api.MediaType
import org.jellyfin.sdk.model.api.PlayMethod
import org.jellyfin.sdk.model.api.PlaybackInfoDto
import org.jellyfin.sdk.model.api.PlaybackInfoResponse
import org.jellyfin.sdk.model.api.PlaystateCommand
import org.jellyfin.sdk.model.api.PlaystateMessage
import org.jellyfin.sdk.model.api.PlaystateRequest
import org.jellyfin.sdk.model.api.SubtitleDeliveryMethod
import org.jellyfin.sdk.model.api.TrickplayInfo
import org.jellyfin.sdk.model.api.VideoRange
import org.jellyfin.sdk.model.api.VideoRangeType
import org.jellyfin.sdk.model.extensions.inWholeTicks
import org.jellyfin.sdk.model.extensions.ticks
import org.jellyfin.sdk.model.serializer.toUUIDOrNull
import timber.log.Timber
import java.io.File
import java.io.IOException
import java.util.Date
import java.util.UUID
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * This [ViewModel] is responsible for playing media including moving through playlists (including next up episodes)
 */
@HiltViewModel(assistedFactory = PlaybackViewModel.Factory::class)
@OptIn(markerClass = [UnstableApi::class])
class PlaybackViewModel
    @AssistedInject
    constructor(
        @param:ApplicationContext internal val context: Context,
        internal val api: ApiClient,
        val navigationManager: NavigationManager,
        private val playlistCreator: PlaylistCreator,
        private val itemPlaybackDao: ItemPlaybackDao,
        internal val serverRepository: ServerRepository,
        internal val itemPlaybackRepository: ItemPlaybackRepository,
        private val playerFactory: PlayerFactory,
        private val datePlayedService: DatePlayedService,
        private val deviceInfo: DeviceInfo,
        private val deviceProfileService: DeviceProfileService,
        private val refreshRateService: RefreshRateService,
        val streamChoiceService: StreamChoiceService,
        private val userPreferencesService: UserPreferencesService,
        private val imageUrlService: ImageUrlService,
        private val screensaverService: ScreensaverService,
        private val musicService: MusicService,
        private val savedStateHandle: SavedStateHandle,
        @Assisted private val destination: Destination,
    ) : ViewModel(),
        Player.Listener,
        AnalyticsListener {
        @AssistedFactory
        interface Factory {
            fun create(destination: Destination): PlaybackViewModel
        }

        val currentPlayer = MutableStateFlow<PlayerInstance?>(null)

        internal lateinit var player: Player

        private var mediaSession: MediaSession? = null

        // Mutex & Job for changing playlist index
        private val playlistMutex = Mutex()
        private var playlistJob: Job? = null

        val controllerViewState =
            ControllerViewState(
                AppPreference.ControllerTimeout.defaultValue,
                true,
            )

        private val _state = MutableStateFlow(PlaybackState())
        val state: StateFlow<PlaybackState> = _state

        internal lateinit var preferences: UserPreferences
        internal lateinit var itemId: UUID
        internal lateinit var currentItem: PlaylistItem
        internal var forceTranscoding: Boolean = false
        private val directPlayOnly: Boolean
            get() = !forceTranscoding && preferences.appPreferences.playbackPreferences.disableTranscodeFallback

        private var inForeground = false
        private var resumeOnForeground = false
        private var closed = false

        private data class PlaybackCheckpoint(
            val itemId: UUID,
            val sourceId: String?,
            val positionMs: Long,
            val audioIndex: Int,
            val subtitleIndex: Int,
            val playWhenReady: Boolean,
        )

        private val playbackCheckpointKey = "playbackCheckpoint"

        // Mutated on the application thread. Request revisions also cover in-place changes.
        private var streamRequest = 0L
        private var installedStreamRequest = 0L
        private var installedPlaySession: String? = null
        private var startingMedia = false
        private var pendingTrackSwitch: PendingTrackSwitch? = null
        private var externalSubtitle: ExternalSubtitle? = null
        private var externalSubtitleJob: Job? = null
        private val mpvSubtitleFiles = mutableListOf<File>()
        private var mpvSubtitleTrackId: String? = null

        private sealed interface ExternalSubtitle {
            data class Text(
                val timeline: ExternalSubtitleTimeline,
            ) : ExternalSubtitle

            data class Ass(
                val handler: AssHandler,
            ) : ExternalSubtitle
        }

        private data class SubtitleRequest(
            val uri: Uri,
            val mimeType: String,
        )

        private data class PendingTrackSwitch(
            val playback: CurrentPlayback,
            val media: MediaItem,
            val parameters: TrackSelectionParameters,
            val maxBitrate: Long,
            val wasPlaying: Boolean,
            val externalSubtitle: ExternalSubtitle?,
            var onReady: (() -> Unit)? = null,
        )

        internal val subtitleFontLibrary = SubtitleFontLibrary(context, userPreferencesService)
        internal val appPreferences = userPreferencesService.appPreferences

        internal fun editSubtitleStyle(
            hdr: Boolean,
            change: SubtitlePreferences.Builder.() -> Unit,
        ) {
            viewModelScope.launch(ExceptionHandler()) { subtitleFontLibrary.editStyle(hdr, change) }
        }

        private val activityReports = PlaybackActivityReports(api)
        private var activityListener: TrackActivityPlaybackListener? = null
        private var trackChangeListener: TracksChangedListener? = null
        private val jobs = mutableListOf<Job>()
        private var subscribeJob: Job? = null

        private val isPlaylist = destination is Destination.PlaybackList

        val subtitleSearchState = MutableStateFlow(SubtitleSearchState())

        val currentUserDto = serverRepository.currentUserDtoFlow

        @VisibleForTesting
        val initJob: Job

        init {
            val checkpoint = readPlaybackCheckpoint()
            initJob = viewModelScope.launchIO { init(checkpoint) }
        }

        override fun onCleared() {
            release()
            super.onCleared()
        }

        private fun disconnectPlayer() {
            val activePlayer = currentPlayer.value?.player
            if (activePlayer != null) {
                if (!activePlayer.isReleased) {
                    activePlayer.removeListener(this@PlaybackViewModel)
                    (activePlayer as? ExoPlayer)?.removeAnalyticsListener(this@PlaybackViewModel)
                }
                stopReportingPlayback()
                clearTrackListener()
                clearPendingTrackSwitch()
                setExternalSubtitle(null)
                mpvSubtitleFiles.forEach { it.delete() }
                mpvSubtitleFiles.clear()
                mpvSubtitleTrackId = null
                installedStreamRequest = 0L
                installedPlaySession = null
                currentPlayer.value?.assHandler?.release()
                mediaSession?.release()
                mediaSession = null
                if (!activePlayer.isReleased) activePlayer.release()
                currentPlayer.value = null
            }
            jobs.forEach { it.cancel() }
            jobs.clear()
            subscribeJob?.cancel()
            subscribeJob = null
        }

        private suspend fun createPlayer(
            request: Long,
            isHdr: Boolean,
            is4k: Boolean,
        ): Boolean = onMain {
            if (closed || request != streamRequest) return@onMain false
            val softwareDecoding =
                !preferences.appPreferences.playbackPreferences.mpvOptions.enableHardwareDecoding
            val requestBackend =
                (destination as? Destination.Playback)?.backend
                    ?: preferences.appPreferences.playbackPreferences.playerBackend
            val playerBackend =
                when (requestBackend) {
                    PlayerBackend.UNRECOGNIZED,
                    PlayerBackend.EXO_PLAYER,
                    -> PlayerBackend.EXO_PLAYER

                    PlayerBackend.MPV -> PlayerBackend.MPV

                    PlayerBackend.PREFER_MPV -> if (isHdr || (is4k && softwareDecoding)) PlayerBackend.EXO_PLAYER else PlayerBackend.MPV

                    PlayerBackend.EXTERNAL_PLAYER -> throw IllegalStateException("Cannot use this for external playback")
                }

            Timber.d("Selected backend: %s", playerBackend)
            if (currentPlayer.value?.backend != playerBackend) {
                Timber.i("Switching player backend to %s", playerBackend)
                disconnectPlayer()

                val playerCreation =
                    playerFactory.createVideoPlayer(
                        playerBackend,
                        preferences.appPreferences,
                    )
                if (closed || request != streamRequest) {
                    playerCreation.assHandler?.release()
                    if (!playerCreation.player.isReleased) playerCreation.player.release()
                    return@onMain false
                }
                this@PlaybackViewModel.player = playerCreation.player
                currentPlayer.value = PlayerInstance(playerCreation.player, playerBackend, playerCreation.assHandler)
                configurePlayer()
            }
            true
        }

        private fun configurePlayer() {
            player.addListener(this)
            (player as? ExoPlayer)?.addAnalyticsListener(this)
            subscribeToWebSocket()
            jobs.add(listenForTranscodeReason())
            val sessionPlayer =
                MediaSessionPlayer(
                    player,
                    preferences.appPreferences.playbackPreferences,
                )
            mediaSession = playerFactory.createMediaSession(sessionPlayer)
        }

        /**
         * Initialize from the UI to start playback
         */
        private suspend fun init(checkpoint: PlaybackCheckpoint?) {
            musicService.stop()
            this.preferences = userPreferencesService.getCurrent()
            val maxBitrate =
                preferences.appPreferences.playbackPreferences.maxBitrate
                    .takeIf { it > 0 } ?: AppPreference.DEFAULT_BITRATE
            _state.update {
                it.copy(
                    nextUp = null,
                    maxBitrate = maxBitrate,
                )
            }
            if (preferences.appPreferences.playbackPreferences.refreshRateSwitching) {
                addCloseable { refreshRateService.resetRefreshRate() }
            }
            controllerViewState.hideMilliseconds =
                preferences.appPreferences.playbackPreferences.controllerTimeoutMs
            this.forceTranscoding =
                (destination as? Destination.Playback)?.forceTranscoding ?: false
            val positionMs: Long
            val forceTranscoding: Boolean

            val itemId =
                when (val d = destination) {
                    is Destination.Playback -> {
                        positionMs = d.positionMs
                        forceTranscoding = d.forceTranscoding
                        d.itemId
                    }

                    is Destination.PlaybackList -> {
                        positionMs = 0
                        forceTranscoding = false
                        d.itemId
                    }

                    else -> {
                        throw IllegalArgumentException("Destination not supported: $destination")
                    }
                }
            this.itemId = itemId
            val queriedItem = api.userLibraryApi.getItem(itemId).content
            val playlistItem =
                if (queriedItem.type.playable) {
                    PlaylistItem.Media(BaseItem(queriedItem, false))
                } else {
                    val playlistResult =
                        if (destination is Destination.PlaybackList) {
                            playlistCreator.createFrom(
                                item = queriedItem,
                                startIndex = destination.startIndex ?: 0,
                                sortAndDirection = destination.sortAndDirection,
                                shuffled = destination.shuffle,
                                recursive = destination.recursive,
                                filter = destination.filter,
                            )
                        } else {
                            val shuffled =
                                if (destination is Destination.Playback) {
                                    destination.shuffle
                                } else {
                                    false
                                }
                            // Try to create a playlist
                            playlistCreator.createFrom(
                                item = queriedItem,
                                recursive = true,
                                shuffled = shuffled,
                            )
                        }
                    when (val r = playlistResult) {
                        is PlaylistCreationResult.Error -> {
                            _state.update { it.copy(loading = LoadingState.Error(r.message, r.ex)) }
                            return
                        }

                        is PlaylistCreationResult.Success -> {
                            if (r.playlist.items.isEmpty()) {
                                showToast(context, "Playlist is empty", Toast.LENGTH_SHORT)
                                navigationManager.goBack()
                                return
                            }
                            _state.update {
                                it.copy(playlist = r.playlist)
                            }
                            r.playlist.items.first()
                        }
                    }
                }

            val resumedItem =
                checkpoint?.let { saved ->
                    if (saved.itemId == playlistItem.id) {
                        playlistItem
                    } else {
                        state.value.playlist.items.firstOrNull { it.id == saved.itemId }
                            ?: runCatching { api.userLibraryApi.getItem(saved.itemId).content }
                                .getOrElse { failure ->
                                    if (failure is CancellationException) throw failure
                                    Timber.w("Could not restore previous playback item: %s", failure.javaClass.simpleName)
                                    null
                                }?.takeIf { it.type.playable }?.let { PlaylistItem.Media(BaseItem(it, false)) }
                    }
                }
            val restoredIndex = state.value.playlist.items.indexOfFirst { it.id == resumedItem?.id }
            if (restoredIndex >= 0) _state.update { it.copy(playlistIndex = restoredIndex) }

            viewModelScope.launch(ExceptionHandler()) { controllerViewState.observe() }

            val intros =
                // If not resuming playback & cinema mode is enabled, get potential intros
                if (resumedItem == null && positionMs == 0L && preferences.appPreferences.playbackPreferences.cinemaMode) {
                    api.userLibraryApi
                        .getIntros(
                            itemId = playlistItem.id,
                            userId = serverRepository.currentUser?.id,
                        ).content.items
                        .map {
                            PlaylistItem.Intro(BaseItem(it))
                        }
                } else {
                    emptyList()
                }
            val firstItem =
                if (intros.isNotEmpty()) {
                    Timber.v("Got %s intros", intros.size)
                    _state.update {
                        it.copy(playlist = Playlist(intros + it.playlist.items))
                    }
                    intros.first()
                } else {
                    resumedItem ?: playlistItem
                }

            val resume = checkpoint.takeIf { resumedItem != null }
            val played =
                play(
                    firstItem,
                    resume?.positionMs ?: positionMs,
                    forceTranscoding,
                    resume,
                )
            if (!played && checkpoint == null) {
                playNextUp()
            }

            if (!isPlaylist) {
                val result = playlistCreator.createFrom(queriedItem)
                if (result is PlaylistCreationResult.Success && result.playlist.items.isNotEmpty()) {
                    _state.update {
                        val items = it.playlist.items + result.playlist.items
                        val index = items.indexOfFirst { entry -> entry.id == resumedItem?.id }
                        it.copy(playlist = Playlist(items), playlistIndex = index.takeIf { value -> value >= 0 } ?: it.playlistIndex)
                    }
                }
            }
        }

        internal fun updateCurrentPlayback(block: (CurrentPlayback?) -> CurrentPlayback?) {
            _state.update {
                it.copy(currentPlayback = block.invoke(it.currentPlayback))
            }
        }

        /**
         * Play an item
         *
         * @param currentItem the item to play
         * @param positionMs the starting playback position in milliseconds
         * @param itemPlayback the parameters for playback such chosen subtitle or audio streams
         * @param forceTranscoding whether the user has requested to force playback via transcoding
         */
        private suspend fun play(
            playlistItem: PlaylistItem,
            positionMs: Long,
            forceTranscoding: Boolean = this.forceTranscoding,
            checkpoint: PlaybackCheckpoint? = null,
        ): Boolean =
            withContext(WholphinDispatchers.IO) {
                val item =
                    when (playlistItem) {
                        is PlaylistItem.Intro -> playlistItem.item
                        is PlaylistItem.Media -> playlistItem.item
                    }

                Timber.i("Playing ${item.id}")

                // New item, so we can clear the media segment tracker & subtitle cues
                resetSegmentState()
                _state.update { it.copy(subtitleCues = emptyList(), streamNotice = null) }

                viewModelScope.launchIO {
                    // Starting playback, so want to invalidate the last played timestamp for this item
                    datePlayedService.invalidate(item)
                }

                if (item.type !in supportItemKinds) {
                    showToast(
                        context,
                        "Unsupported type '${item.type}', skipping...",
                        Toast.LENGTH_SHORT,
                    )
                    return@withContext false
                }
                val request =
                    onMain {
                        if (closed) return@onMain null
                        startingMedia = true
                        clearPendingTrackSwitch()
                        clearTrackListener()
                        ++streamRequest
                    } ?: return@withContext false
                this@PlaybackViewModel.currentItem = playlistItem
                this@PlaybackViewModel.itemId = item.id

                val isLiveTv = item.type == BaseItemKind.TV_CHANNEL
                val base = item.data

                // Use the provided playback parameters or else check if the database has some
                val itemPlayback =
                    serverRepository.currentUser?.let { user ->
                        itemPlaybackDao.getItem(user, base.id)?.let {
                            Timber.v("Fetched itemPlayback from DB: %s", it)
                            if (it.sourceId != null) {
                                it
                            } else {
                                null
                            }
                        }
                    }
                val restoredSource = checkpoint?.sourceId?.let { savedSourceId ->
                    base.mediaSources?.firstOrNull { it.id == savedSourceId }
                }
                val mediaSource =
                    if (!isLiveTv) {
                        restoredSource ?: streamChoiceService.chooseSource(base, itemPlayback)
                    } else {
                        null
                    }

                val audioStc =
                    streamChoiceService.getSeriesTrackChoices(
                        base,
                        SeriesTrackChoiceType.AUDIO,
                    )
                val subtitleStc =
                    streamChoiceService.getSeriesTrackChoices(
                        base,
                        SeriesTrackChoiceType.SUBTITLE,
                    )

                if (mediaSource == null && !isLiveTv) {
                    onMain { if (request == streamRequest) startingMedia = false }
                    showToast(
                        context,
                        "Item has no media sources, skipping...",
                        Toast.LENGTH_SHORT,
                    )
                    return@withContext false
                }

                val videoStream =
                    mediaSource
                        ?.mediaStreams
                        ?.firstOrNull { it.type == MediaStreamType.VIDEO }
                        ?.let {
                            val isHdr =
                                it.videoRange == VideoRange.HDR ||
                                    (it.videoRangeType != VideoRangeType.SDR && it.videoRangeType != VideoRangeType.UNKNOWN)
                            // Often times 4k movies have a wider aspect ratio so the height is lower even though the width is still 3840
                            val is4k = (it.width ?: 0) > 2560 || (it.height ?: 0) > 1440
                            SimpleVideoStream(it.index, isHdr, is4k)
                        }

                // Create the correct player for the media
                if (!createPlayer(request, videoStream?.hdr == true, videoStream?.is4k == true)) return@withContext false

                val subtitleStreams = mediaSource?.let { getSubtitleStreams(mediaSource) }.orEmpty()
                val audioStreams = mediaSource?.let { getAudioStreams(mediaSource) }.orEmpty()
                val audioResult =
                    mediaSource?.let {
                        streamChoiceService
                            .chooseAudioStream(
                                source = mediaSource,
                                item = base,
                                itemPlayback = itemPlayback,
                                stc = audioStc,
                                prefs = preferences,
                            )
                    }
                val audioIndex =
                    checkpoint?.audioIndex?.takeIf { restoredSource != null && it >= 0 }
                        ?: audioResult?.stream?.index

                val subtitleIndex =
                    checkpoint?.subtitleIndex?.takeIf { restoredSource != null && it != TrackIndex.UNSPECIFIED }
                        ?: mediaSource?.let {
                        streamChoiceService
                            .chooseSubtitleStream(
                                item = base,
                                source = mediaSource,
                                audioStream = audioResult?.stream,
                                itemPlayback = itemPlayback,
                                stc = subtitleStc,
                                prefs = preferences,
                            )?.stream
                            ?.index
                    }
                Timber.d(
                    "Selected mediaSource=%s, audioIndex=%s, subtitleIndex=%s",
                    mediaSource?.id,
                    audioIndex,
                    subtitleIndex,
                )

                val trickPlayInfo =
                    mediaSource?.id?.let { sourceId ->
                        item.data.trickplay
                            ?.get(sourceId)
                            ?.values
                            ?.firstOrNull()
                    }

                trickPlayInfo?.let { trickplayInfo ->
                    mediaSource.runTimeTicks?.ticks?.let { duration ->
                        viewModelScope.launchIO {
                            prefetchTrickplay(
                                duration,
                                trickplayInfo,
                                mediaSource.id?.toUUIDOrNull(),
                            )
                        }
                    }
                }

                val chapters = Chapter.fromDto(base)
                val played = onMain {
                    if (closed || request != streamRequest) return@onMain false
                    _state.update {
                        it.copy(
                            currentItemPlayback = itemPlayback,
                            currentMediaInfo =
                                CurrentMediaInfo(
                                    sourceId = mediaSource?.id,
                                    videoStream = videoStream,
                                    audioStreams = audioStreams,
                                    subtitleStreams = subtitleStreams,
                                    chapters = chapters,
                                    trickPlayInfo = trickPlayInfo,
                                ),
                        )
                    }
                    changeStreams(
                        reason = StreamChangeReason.INITIAL,
                        initialRequest = request,
                        updatedSource = mediaSource,
                        item = item,
                        audioIndex = audioIndex,
                        subtitleIndex = subtitleIndex,
                        positionMs = positionMs.takeIf { checkpoint != null || it > 0 } ?: C.TIME_UNSET,
                        sourceId = mediaSource?.id,
                        enableDirectPlay = !forceTranscoding,
                        enableDirectStream = !forceTranscoding,
                        startPlaying = checkpoint?.playWhenReady ?: true,
                        allowAlternateSource =
                            checkpoint == null && itemPlayback?.sourceId == null && mediaSource?.id != null && !forceTranscoding,
                        audioTrackChoices = audioStc,
                        subtitleTrackChoices = subtitleStc,
                    )
                }
                if (played && onMain { request == streamRequest && state.value.loading == LoadingState.Success }) {
                    listenForSegments(item.id)
                }
                return@withContext played || onMain { request == streamRequest && state.value.loading is LoadingState.Error }
            }

        internal suspend fun changeStreams(
            item: BaseItem,
            sourceId: String?,
            audioIndex: Int?,
            subtitleIndex: Int?,
            reason: StreamChangeReason,
            positionMs: Long = C.TIME_UNSET,
            enableDirectPlay: Boolean = !forceTranscoding,
            enableDirectStream: Boolean = !forceTranscoding,
            maxBitrate: Long = state.value.maxBitrate,
            initialRequest: Long? = null,
            saveIndex: Int? = null,
            expectedPlayback: CurrentPlayback? = null,
            updatedSource: MediaSourceInfo? = null,
            startPlaying: Boolean = true,
            allowAlternateSource: Boolean = false,
            audioTrackChoices: List<SeriesTrackChoice>? = null,
            subtitleTrackChoices: List<SeriesTrackChoice>? = null,
        ): Boolean =
            onMain {
                if (closed) return@onMain false
                val current = state.value.currentPlayback
                if (expectedPlayback != null && !matchesPlayback(expectedPlayback)) return@onMain false
                if (reason != StreamChangeReason.INITIAL && (startingMedia || current?.itemId != item.id)) return@onMain false
                if (initialRequest != null && initialRequest != streamRequest) return@onMain false
                val activePlayer = player
                Timber.d("Track request reason=%s audio=%s subtitle=%s", reason, audioIndex, subtitleIndex)
                if (activePlayer.playerError != null && reason != StreamChangeReason.INITIAL &&
                    reason != StreamChangeReason.PLAYER_ERROR
                ) {
                    return@onMain false
                }
                val request = initialRequest ?: ++streamRequest
                if (reason != StreamChangeReason.INITIAL) {
                    restoreTrackSwitch(request, notify = false)
                }
                val previous = state.value.currentPlayback
                val directOnly = directPlayOnly || (!forceTranscoding && reason != StreamChangeReason.INITIAL)
                val directPlay = directOnly || enableDirectPlay
                val directStream = !directOnly && enableDirectStream
                val backend = currentPlayer.value!!.backend
                val selectedSubtitle =
                    if (subtitleIndex == TrackIndex.ONLY_FORCED) {
                        val source = previous?.mediaSourceInfo ?: return@onMain false
                        withContext(WholphinDispatchers.IO) {
                            streamChoiceService.resolveSubtitleIndex(source, audioIndex, item.data, subtitleIndex, preferences)
                        }
                    } else {
                        subtitleIndex
                    }
                if (request != streamRequest) return@onMain false

                val playingSameItem =
                    reason != StreamChangeReason.INITIAL && previous != null &&
                        hasActiveMedia(previous, activePlayer)
                val trackChange =
                    reason == StreamChangeReason.AUDIO || reason == StreamChangeReason.SUBTITLE ||
                        reason == StreamChangeReason.DOWNLOADED_SUBTITLE
                val changingSubtitle = reason == StreamChangeReason.SUBTITLE || reason == StreamChangeReason.DOWNLOADED_SUBTITLE
                if (playingSameItem && previous != null && changingSubtitle && !previous.hasBurnedInSubtitle()) {
                    val source = updatedSource ?: previous.mediaSourceInfo
                    val stream = source.findExternalSubtitle(selectedSubtitle)
                    if (stream != null) {
                        return@onMain changeExternalSubtitle(request, previous, source, stream, reason, saveIndex)
                    }
                }
                if (playingSameItem && trackChange && previous != null && reason != StreamChangeReason.DOWNLOADED_SUBTITLE &&
                    (
                        previous.playMethod == PlayMethod.DIRECT_PLAY ||
                            (
                                changingSubtitle && !previous.hasBurnedInSubtitle() &&
                                    (
                                        selectedSubtitle == TrackIndex.DISABLED ||
                                            activePlayer.currentTracks.isTypeSupported(C.TRACK_TYPE_TEXT)
                                    )
                            )
                    )
                ) {
                    val keepSubtitle = reason == StreamChangeReason.AUDIO && selectedSubtitle == previous.subtitleIndex
                    run {
                        val tracks = activePlayer.currentTracks
                        val result =
                            TrackSelectionUtils.createTrackSelections(
                                activePlayer.trackSelectionParameters,
                                tracks,
                                audioIndex.takeIf { reason == StreamChangeReason.AUDIO },
                                selectedSubtitle,
                                previous.mediaSourceInfo,
                                legacyExternalIds = activePlayer is MpvPlayer,
                                selectSubtitle = !keepSubtitle,
                            )
                        Timber.d(
                            "In-place track request=%s reason=%s audio=%s/%s subtitle=%s/%s",
                            request,
                            reason,
                            audioIndex,
                            result.audio,
                            selectedSubtitle,
                            result.subtitle,
                        )
                        if (result.bothSelected) {
                            clearTrackListener()
                            activePlayer.trackSelectionParameters = result.trackSelectionParameters
                            if (changingSubtitle) {
                                setExternalSubtitle(null)
                                _state.update { it.copy(subtitleCues = emptyList()) }
                                clearMpvSubtitleTrack()
                            }
                            updateCurrentPlayback {
                                it?.copy(
                                    audioIndex = audioIndex ?: it.audioIndex,
                                    subtitleIndex = selectedSubtitle ?: it.subtitleIndex,
                                )
                            }
                            finishTrackSelection(request, item, reason, saveIndex)
                            return@onMain true
                        }
                        if (previous.playMethod == PlayMethod.DIRECT_PLAY) {
                            val message =
                                if (reason == StreamChangeReason.AUDIO && result.audio == TrackSelected.UNSUPPORTED) {
                                    R.string.playback_audio_decoder_unavailable
                                } else {
                                    R.string.playback_track_change_failed
                                }
                            streamFailure(
                                request,
                                reason,
                                activePlayer,
                                message,
                                "in-place track mismatch: audio=${result.audio}, text=${result.subtitle}",
                            )
                            return@onMain false
                        }
                    }
                }

                if (trackChange && directOnly && !playingSameItem) {
                    streamFailure(request, reason, activePlayer, R.string.playback_track_change_failed, "track groups not ready")
                    return@onMain false
                }

                val itemId = item.id
                Timber.i(
                    "PlaybackInfo request=%s reason=%s session=%s media=%s audio=%s subtitle=%s " +
                        "enableDirectPlay=%s enableDirectStream=%s enableTranscoding=%s",
                    request,
                    reason,
                    previous?.playSessionId,
                    itemId,
                    audioIndex,
                    selectedSubtitle,
                    directPlay,
                    directStream,
                    !directOnly,
                )
                try {
                    suspend fun requestPlaybackInfo(alternate: Boolean) =
                        withContext(WholphinDispatchers.IO) {
                            val info by api.mediaInfoApi.getPostedPlaybackInfo(
                                itemId,
                                PlaybackInfoDto(
                                    startTimeTicks = null,
                                    deviceProfile =
                                        if (backend == PlayerBackend.EXO_PLAYER) {
                                            deviceProfileService.getOrCreateDeviceProfile(
                                                preferences.appPreferences,
                                                serverRepository.currentServer?.serverVersion,
                                            )
                                        } else {
                                            mpvDeviceProfile
                                        },
                                    maxAudioChannels = null,
                                    audioStreamIndex = audioIndex.takeUnless { directOnly || alternate },
                                    subtitleStreamIndex = selectedSubtitle.takeUnless { alternate },
                                    mediaSourceId = sourceId.takeUnless { alternate },
                                    alwaysBurnInSubtitleWhenTranscoding = false,
                                    maxStreamingBitrate = maxBitrate.toInt(),
                                    enableDirectPlay = directPlay,
                                    enableDirectStream = directStream,
                                    allowVideoStreamCopy = directStream,
                                    allowAudioStreamCopy = directStream,
                                    enableTranscoding = !directOnly,
                                    // Opening a live source triggers a second negotiation in Jellyfin 10.11.
                                    autoOpenLiveStream = !directOnly,
                                ),
                            )
                            info
                        }
                    var alternate = false
                    var response = requestPlaybackInfo(alternate)
                    if (request != streamRequest) return@onMain false
                    val failureMessage = if (directOnly) R.string.direct_play_unavailable else R.string.playback_no_media_url
                    if (response.errorCode != null && !allowAlternateSource) {
                        streamFailure(
                            request,
                            reason,
                            activePlayer,
                            failureMessage,
                            "PlaybackInfo error: ${response.errorCode?.serialName}",
                            detail = response.errorCode?.serialName,
                        )
                        return@onMain false
                    }

                    fun findOffer() =
                        response.mediaSources.asSequence()
                            .filter { alternate || sourceId == null || it.id == sourceId }
                            .sortedBy { if (it.id == sourceId) 0 else 1 }
                            .firstNotNullOfOrNull { source ->
                                val method =
                                    when {
                                        directPlay && source.supportsDirectPlay && (!directOnly || !source.requiresOpening) -> {
                                            PlayMethod.DIRECT_PLAY
                                        }

                                        directStream && source.supportsDirectStream -> {
                                            PlayMethod.DIRECT_STREAM
                                        }

                                        !directOnly && source.supportsTranscoding -> {
                                            PlayMethod.TRANSCODE
                                        }

                                        else -> {
                                            null
                                        }
                                    }
                                val url =
                                    when (method) {
                                        PlayMethod.DIRECT_PLAY -> {
                                            if (source.isRemote && source.path?.isPlayableHttpUrl() == true) {
                                                source.path
                                            } else {
                                                api.videosApi.getVideoStreamUrl(
                                                    itemId = itemId,
                                                    mediaSourceId = source.id,
                                                    liveStreamId = source.liveStreamId,
                                                    static = true,
                                                    tag = source.eTag,
                                                    playSessionId = response.playSessionId,
                                                )
                                            }
                                        }

                                        PlayMethod.DIRECT_STREAM, PlayMethod.TRANSCODE -> {
                                            source.transcodingUrl?.takeIf { it.isNotBlank() }?.let(api::createUrl)
                                        }

                                        null -> {
                                            null
                                        }
                                    }
                                Timber.i(
                                    "PlaybackInfo reply request=%s session=%s directPlay=%s directStream=%s " +
                                        "transcode=%s hasMediaUrl=%s chosen=%s sourceProtocol=%s container=%s bitrate=%s " +
                                        "requiresOpening=%s hasTranscodeUrl=%s",
                                    request,
                                    response.playSessionId,
                                    source.supportsDirectPlay,
                                    source.supportsDirectStream,
                                    source.supportsTranscoding,
                                    url?.isPlayableHttpUrl() == true,
                                    method,
                                    source.protocol,
                                    source.container,
                                    source.bitrate,
                                    source.requiresOpening,
                                    source.transcodingUrl?.isNotBlank() == true,
                                )
                                if (url == null || !url.isPlayableHttpUrl() || method == null) null else Triple(source, url, method)
                            }
                    var offer = findOffer()
                    if (offer == null && allowAlternateSource) {
                        Timber.i("Retrying PlaybackInfo without a source or track indices request=%s", request)
                        alternate = true
                        response = requestPlaybackInfo(alternate)
                        if (request != streamRequest) return@onMain false
                        offer = findOffer()
                    }
                    if (offer == null) {
                        Timber.w(
                            "No usable PlaybackInfo source request=%s item=%s requestedSource=%s alternateSource=%s " +
                                "strictDirectPlay=%s responseError=%s sources=%s",
                            request,
                            itemId,
                            sourceId,
                            alternate,
                            directOnly,
                            response.errorCode?.serialName,
                            response.mediaSources.map {
                                listOf(
                                    it.id,
                                    it.protocol,
                                    it.container,
                                    it.bitrate,
                                    it.supportsDirectPlay,
                                    it.supportsDirectStream,
                                    it.supportsTranscoding,
                                    it.requiresOpening,
                                    it.transcodingUrl?.isNotBlank() == true,
                                )
                            },
                        )
                        val message =
                            when {
                                directOnly -> R.string.direct_play_unavailable
                                reason == StreamChangeReason.INITIAL -> R.string.playback_no_media_url
                                else -> R.string.playback_no_compatible_source
                            }
                        streamFailure(
                            request,
                            reason,
                            activePlayer,
                            message,
                            "no usable PlaybackInfo source",
                            detail = response.errorCode?.serialName ?: context.getString(message),
                        )
                        return@onMain false
                    }
                    val (offeredSource, mediaUrl, transcodeType) = offer
                    val knownSource = updatedSource ?: previous?.mediaSourceInfo
                    val supplemental =
                        knownSource?.takeIf { it.id == offeredSource.id }?.mediaStreams.orEmpty().filter { stream ->
                            stream.type == MediaStreamType.SUBTITLE && stream.isExternal &&
                                offeredSource.mediaStreams.orEmpty().none {
                                    it.type == stream.type && it.index == stream.index
                                }
                        }
                    val source = offeredSource.copy(mediaStreams = offeredSource.mediaStreams.orEmpty() + supplemental)
                    if (request != streamRequest) return@onMain false
                    val alternateAudio =
                        if (alternate && transcodeType == PlayMethod.DIRECT_PLAY) {
                            streamChoiceService.chooseAudioStream(source, item.data, null, audioTrackChoices, preferences)
                        } else {
                            null
                        }
                    val playbackAudioIndex =
                        if (transcodeType != PlayMethod.DIRECT_PLAY) {
                            source.defaultAudioStreamIndex ?: audioIndex.takeUnless { alternate }
                        } else if (alternate) {
                            alternateAudio?.stream?.index ?: source.defaultAudioStreamIndex
                        } else {
                            audioIndex
                        }
                    val playbackSubtitleIndex =
                        if (alternate && transcodeType == PlayMethod.DIRECT_PLAY) {
                            streamChoiceService.chooseSubtitleStream(
                                item.data,
                                source,
                                alternateAudio?.stream,
                                null,
                                subtitleTrackChoices,
                                preferences,
                            )?.stream?.index
                        } else if (alternate) {
                            source.defaultSubtitleStreamIndex
                        } else {
                            selectedSubtitle
                        }
                    if (alternate) {
                        Timber.i(
                            "Selected alternate media source requested=%s selected=%s audio=%s subtitle=%s",
                            sourceId,
                            source.id,
                            playbackAudioIndex,
                            playbackSubtitleIndex,
                        )
                    }
                    val externalSubtitle =
                        source.findExternalSubtitle(playbackSubtitleIndex)?.let {
                            loadExternalSubtitle(item, source, it, backend)
                        }
                    if (trackChange && source.findExternalSubtitle(playbackSubtitleIndex) != null && externalSubtitle == null) {
                        streamFailure(
                            request,
                            reason,
                            activePlayer,
                            R.string.playback_subtitle_unavailable,
                            "external subtitle could not be read",
                        )
                        return@onMain false
                    }

                    val mediaItem =
                        MediaItem
                            .Builder()
                            .setMediaId(itemId.toString())
                            .setMediaMetadata(
                                item.toMediaMetadata(
                                    imageUrlService.getItemImageUrl(
                                        item,
                                        ImageType.PRIMARY,
                                        useSeriesForPrimary = true,
                                    ),
                                ),
                            ).setUri(mediaUrl.toUri())
                            .setSubtitleConfigurations(listOfNotNull(externalSubtitle))
                            .apply {
                                when (source.container) {
                                    Codec.Container.HLS -> setMimeType(MimeTypes.APPLICATION_M3U8)
                                    Codec.Container.DASH -> setMimeType(MimeTypes.APPLICATION_MPD)
                                }
                            }.build()

                    val playback =
                        CurrentPlayback(
                            item = item,
                            tracks = listOf(),
                            backend = backend,
                            playMethod = transcodeType,
                            playSessionId = response.playSessionId,
                            liveStreamId = source.liveStreamId,
                            mediaSourceInfo = source,
                            audioIndex = playbackAudioIndex ?: TrackIndex.DISABLED,
                            subtitleIndex =
                                if (source.findExternalSubtitle(playbackSubtitleIndex) != null && externalSubtitle == null) {
                                    TrackIndex.DISABLED
                                } else {
                                    playbackSubtitleIndex ?: TrackIndex.DISABLED
                                },
                        )

                    preferences.appPreferences.playbackPreferences.let { prefs ->
                        source.mediaStreams
                            ?.firstOrNull { it.type == MediaStreamType.VIDEO }
                            ?.let { stream ->
                                refreshRateService.changeRefreshRate(
                                    stream = stream,
                                    switchRefreshRate = prefs.refreshRateSwitching,
                                    switchResolution = prefs.resolutionSwitching,
                                )
                            }
                    }
                    if (request != streamRequest || player !== activePlayer) return@onMain false
                    val oldMedia = activePlayer.currentMediaItem
                    val keepPlayWhenReady = activePlayer.playWhenReady
                    val startPosition =
                        when {
                            reason == StreamChangeReason.INITIAL -> positionMs
                            oldMedia?.mediaId == itemId.toString() -> activePlayer.currentPosition
                            else -> positionMs
                        }
                    pendingTrackSwitch =
                        if (trackChange && playingSameItem && previous != null && oldMedia != null) {
                            pendingTrackSwitch
                                ?: PendingTrackSwitch(
                                    previous,
                                    oldMedia,
                                    activePlayer.trackSelectionParameters,
                                    state.value.maxBitrate,
                                    keepPlayWhenReady,
                                    externalSubtitle = this@PlaybackViewModel.externalSubtitle,
                                )
                        } else {
                            null
                        }
                    clearTrackListener()
                    activePlayer.trackSelectionParameters =
                        activePlayer.trackSelectionParameters
                            .buildUpon()
                            .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                            .build()
                    installStream(request, playback, mediaItem, maxBitrate, startPosition)
                    val localAudio = playbackAudioIndex.takeIf { transcodeType == PlayMethod.DIRECT_PLAY }
                    if (localAudio != null || transcodeType == PlayMethod.DIRECT_PLAY || externalSubtitle != null) {
                        watchTracks(request, playback, localAudio, trackChange, expectedSidecarId = externalSubtitle?.id) {
                            acceptTrackSwitch(request, item, reason, saveIndex)
                        }
                    } else {
                        acceptTrackSwitch(request, item, reason, saveIndex)
                    }
                    activePlayer.prepare()
                    setPlayIntent(if (reason == StreamChangeReason.INITIAL) startPlaying else keepPlayWhenReady || resumeOnForeground)
                    true
                } catch (failure: CancellationException) {
                    throw failure
                } catch (failure: Exception) {
                    streamFailure(
                        request,
                        reason,
                        activePlayer,
                        R.string.playback_failed,
                        "negotiation failed: ${failure.javaClass.simpleName}",
                        failure,
                    )
                    false
                } finally {
                    if (reason == StreamChangeReason.INITIAL && request == streamRequest) startingMedia = false
                }
            }

        private suspend fun changeExternalSubtitle(
            request: Long,
            previous: CurrentPlayback,
            source: MediaSourceInfo,
            stream: MediaStream,
            reason: StreamChangeReason,
            saveIndex: Int?,
        ): Boolean {
            val activePlayer = player
            val installed = activePlayer.currentMediaItem ?: return false
            if (source.id != previous.mediaSourceInfo.id) return false
            val nativeAss = currentPlayer.value?.assHandler
            var localSubtitle: ExternalSubtitle? = null
            var mpvFile: File? = null
            try {
                withContext(WholphinDispatchers.IO) {
                    val subtitle =
                        resolveExternalSubtitle(previous.item, source, stream)
                            ?: throw IOException("No usable subtitle URL")
                    val bytes = playerFactory.readVideoSubtitleBytes(subtitle.uri)
                    if (activePlayer is MpvPlayer) {
                        val extension =
                            when (subtitle.mimeType) {
                                MimeTypes.TEXT_SSA -> ".ass"
                                MimeTypes.TEXT_VTT -> ".vtt"
                                MimeTypes.APPLICATION_TTML -> ".ttml"
                                MimeTypes.APPLICATION_PGS -> ".sup"
                                MimeTypes.APPLICATION_SUBRIP -> ".srt"
                                else -> throw IOException("Unsupported MPV subtitle file")
                            }
                        val file = File.createTempFile("subtitle-", extension, context.cacheDir)
                        mpvFile = file
                        file.writeBytes(bytes)
                    } else {
                        localSubtitle =
                            if (nativeAss != null && subtitle.mimeType == MimeTypes.TEXT_SSA) {
                                createExternalAss(bytes, nativeAss)
                            } else {
                                ExternalSubtitle.Text(ExternalSubtitleTimeline.parse(bytes, subtitle.mimeType))
                            }
                    }
                }
                if (request != streamRequest || player !== activePlayer || activePlayer.currentMediaItem != installed ||
                    !hasActiveMedia(previous, activePlayer)
                ) {
                    return false
                }
                if (activePlayer is MpvPlayer) {
                    val file = checkNotNull(mpvFile)
                    val oldId = MPVLib.getPropertyString("sid")
                    MPVLib.command(
                        arrayOf("sub-add", file.absolutePath, "select", stream.title ?: "External subtitles", stream.language.orEmpty()),
                    )
                    val newId =
                        MPVLib.getPropertyString("sid")?.takeIf { it.toIntOrNull() != null && it != oldId }
                            ?: throw IOException("MPV did not select the subtitle")
                    clearMpvSubtitleTrack()
                    mpvSubtitleTrackId = newId
                    mpvSubtitleFiles.add(file)
                    mpvFile = null
                } else {
                    val params = activePlayer.trackSelectionParameters
                    val textDisabled =
                        params
                            .buildUpon()
                            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                            .build()
                    if (textDisabled != params) activePlayer.trackSelectionParameters = textDisabled
                }
                clearTrackListener()
                _state.update {
                    it.copy(
                        currentPlayback = it.currentPlayback?.copy(mediaSourceInfo = source, subtitleIndex = stream.index),
                        subtitleCues = emptyList(),
                        streamNotice = null,
                    )
                }
                setExternalSubtitle(localSubtitle)
                localSubtitle = null
                finishTrackSelection(request, previous.item, reason, saveIndex)
                return true
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                streamFailure(
                    request,
                    reason,
                    activePlayer,
                    R.string.playback_subtitle_unavailable,
                    "external subtitle could not be selected: ${failure.javaClass.simpleName}",
                )
                return false
            } finally {
                (localSubtitle as? ExternalSubtitle.Ass)?.handler?.release()
                mpvFile?.delete()
            }
        }

        private fun createExternalAss(
            bytes: ByteArray,
            nativeAss: AssHandler,
        ): ExternalSubtitle.Ass {
            val handler = AssHandler(nativeAss.renderType, nativeAss.config)
            try {
                val format =
                    Format
                        .Builder()
                        .setId("external-ass")
                        .setSampleMimeType(MimeTypes.TEXT_SSA)
                        .build()
                val track = handler.createTrack(format)
                track.readBuffer(bytes)
                if (track.getEvents().isNullOrEmpty()) throw IOException("ASS subtitle has no events")
                handler.render?.setTrack(track)
                return ExternalSubtitle.Ass(handler)
            } catch (failure: Exception) {
                handler.release()
                throw failure
            }
        }

        private fun clearMpvSubtitleTrack() {
            mpvSubtitleTrackId?.let { MPVLib.command(arrayOf("sub-remove", it)) }
            mpvSubtitleTrackId = null
        }

        private fun setExternalSubtitle(subtitle: ExternalSubtitle?) {
            val old = externalSubtitle
            if (old === subtitle) return
            externalSubtitle = subtitle
            if (old !== pendingTrackSwitch?.externalSubtitle) (old as? ExternalSubtitle.Ass)?.handler?.release()
            _state.update { it.copy(externalAss = (subtitle as? ExternalSubtitle.Ass)?.handler, subtitleCues = emptyList()) }
            refreshExternalSubtitle()
        }

        private fun clearPendingTrackSwitch() {
            val old = pendingTrackSwitch?.externalSubtitle
            pendingTrackSwitch = null
            if (old !== externalSubtitle) (old as? ExternalSubtitle.Ass)?.handler?.release()
        }

        private fun refreshExternalSubtitle() {
            updateExternalSubtitleCues()
            externalSubtitleJob?.cancel()
            externalSubtitleJob =
                if (externalSubtitle is ExternalSubtitle.Text && player.isPlaying) {
                    viewModelScope.launch(WholphinDispatchers.Main) {
                        while (player.isPlaying && externalSubtitle is ExternalSubtitle.Text) {
                            delay(40)
                            updateExternalSubtitleCues()
                        }
                    }
                } else {
                    null
                }
        }

        private fun updateExternalSubtitleCues() {
            val timeline = (externalSubtitle as? ExternalSubtitle.Text)?.timeline ?: return
            val position = player.currentPosition
            val cues =
                if (position >= 0 && player.playbackState != Player.STATE_ENDED) timeline.cuesAt(position * 1_000) else emptyList()
            if (state.value.subtitleCues != cues) _state.update { it.copy(subtitleCues = cues) }
        }

        private fun resolveExternalSubtitle(
            item: BaseItem,
            source: MediaSourceInfo,
            stream: MediaStream,
        ): SubtitleRequest? {
            val codec = stream.codec?.lowercase()
            val mime = subtitleMimeTypes[codec] ?: subtitleMimeTypes[stream.path?.substringAfterLast('.')?.lowercase()] ?: return null
            val delivery = stream.deliveryUrl?.takeIf(String::isNotBlank)
            val url =
                if (delivery != null && delivery.isPlayableHttpUrl()) {
                    delivery
                } else if (delivery != null) {
                    api.createUrl(delivery)
                } else {
                    val sourceId = source.id ?: return null
                    api.subtitleApi.getSubtitleUrl(item.id, sourceId, stream.index, codec ?: "srt")
                }
            val subtitleUrl = url.toHttpUrlOrNull() ?: return null
            val server = api.baseUrl?.toHttpUrlOrNull()
            val token = api.accessToken
            val authenticated =
                if (server != null && token.isNotNullOrBlank() &&
                    subtitleUrl.scheme == server.scheme && subtitleUrl.host == server.host && subtitleUrl.port == server.port &&
                    subtitleUrl.queryParameterNames.none { it.equals("api_key", ignoreCase = true) }
                ) {
                    subtitleUrl.newBuilder().addQueryParameter("api_key", token).build()
                } else {
                    subtitleUrl
                }
            return SubtitleRequest(authenticated.toString().toUri(), mime)
        }

        private suspend fun loadExternalSubtitle(
            item: BaseItem,
            source: MediaSourceInfo,
            stream: MediaStream,
            backend: PlayerBackend,
        ): MediaItem.SubtitleConfiguration? =
            withContext(WholphinDispatchers.IO) {
                val subtitle = resolveExternalSubtitle(item, source, stream) ?: return@withContext null
                val uri =
                    try {
                        if (backend == PlayerBackend.MPV) subtitle.uri else playerFactory.readVideoSubtitle(subtitle.uri, subtitle.mimeType)
                    } catch (failure: IOException) {
                        Timber.w(
                            "Sidecar read failed source=%s subtitle=%s cause=%s",
                            source.id,
                            stream.index,
                            failure.javaClass.simpleName,
                        )
                        return@withContext null
                    }
                MediaItem.SubtitleConfiguration
                    .Builder(uri)
                    .setId("e:${stream.index}")
                    .setMimeType(subtitle.mimeType)
                    .setLanguage(stream.language)
                    .setLabel(stream.title)
                    .setSelectionFlags(C.SELECTION_FLAG_DEFAULT or if (stream.isForced) C.SELECTION_FLAG_FORCED else 0)
                    .build()
            }

        private fun String.isPlayableHttpUrl() = toUri().let { it.scheme in setOf("http", "https") && !it.host.isNullOrBlank() }

        private fun watchTracks(
            request: Long,
            playback: CurrentPlayback,
            audioIndex: Int?,
            explicit: Boolean,
            expectedSidecarId: String? = null,
            onAccepted: () -> Unit,
        ) {
            val activePlayer = player
            trackChangeListener =
                TracksChangedListener(
                    activePlayer,
                    CoroutineScope(viewModelScope.coroutineContext + WholphinDispatchers.Main),
                    request,
                    playback.playSessionId,
                    audioIndex,
                    playback.subtitleIndex,
                    playback.mediaSourceInfo,
                    legacyExternalIds = activePlayer is MpvPlayer,
                    expectedSidecarId = expectedSidecarId,
                ) { result, tracks ->
                    if (installedStreamRequest != request || player !== activePlayer ||
                        activePlayer.currentMediaItem?.mediaId != playback.itemId.toString() || activePlayer.playerError != null
                    ) {
                        return@TracksChangedListener
                    }
                    trackChangeListener = null
                    val audioUsable = result.audioSelected || tracks.hasSelectedSupportedAudio()
                    if ((!result.subtitleSelected || !audioUsable) && explicit && request == streamRequest &&
                        restoreTrackSwitch(request)
                    ) {
                        return@TracksChangedListener
                    }
                    if (activePlayer.trackSelectionParameters != result.trackSelectionParameters) {
                        activePlayer.trackSelectionParameters = result.trackSelectionParameters
                    }
                    if (!result.audioSelected) {
                        updateCurrentPlayback { it?.copy(audioIndex = TrackIndex.UNSPECIFIED) }
                        if (!audioUsable && !explicit) Timber.w("No decodable selected audio session=%s", playback.playSessionId)
                    }
                    if (!result.subtitleSelected) updateCurrentPlayback { it?.copy(subtitleIndex = TrackIndex.DISABLED) }
                    if (request == streamRequest && result.subtitleSelected && audioUsable) onAccepted()
                }.also(activePlayer::addListener)
        }

        private fun clearTrackListener() {
            trackChangeListener?.close()
            trackChangeListener = null
        }

        internal fun setPlaybackInForeground(foreground: Boolean) {
            if (closed || inForeground == foreground) return
            inForeground = foreground
            val activePlayer = currentPlayer.value?.player ?: return
            if (foreground) {
                val shouldResume = resumeOnForeground
                resumeOnForeground = false
                if (shouldResume && !activePlayer.isReleased && activePlayer.playerError == null &&
                    activePlayer.playbackState != Player.STATE_ENDED
                ) {
                    activePlayer.play()
                }
            } else {
                resumeOnForeground = activePlayer.playWhenReady && activePlayer.playbackState != Player.STATE_ENDED
                savePlaybackCheckpoint(activePlayer)
                activePlayer.pause()
            }
        }

        private fun setPlayIntent(play: Boolean) {
            resumeOnForeground = !inForeground && play
            val activePlayer = currentPlayer.value?.player ?: return
            if (inForeground && play) activePlayer.play() else activePlayer.pause()
            if (!inForeground) savePlaybackCheckpoint(activePlayer)
        }

        private fun savePlaybackCheckpoint(activePlayer: Player) {
            val playback = state.value.currentPlayback ?: return
            if (activePlayer.isReleased || activePlayer.currentMediaItem?.mediaId != playback.itemId.toString()) return
            if (activePlayer.playbackState == Player.STATE_ENDED) {
                savedStateHandle.remove<Bundle>(playbackCheckpointKey)
                return
            }
            savedStateHandle[playbackCheckpointKey] =
                Bundle().apply {
                    putString("itemId", playback.itemId.toString())
                    putString("sourceId", playback.mediaSourceInfo.id)
                    putLong("positionMs", activePlayer.currentPosition.coerceAtLeast(0))
                    putInt("audioIndex", playback.audioIndex)
                    putInt("subtitleIndex", playback.subtitleIndex)
                    putBoolean("playWhenReady", resumeOnForeground)
                }
        }

        private fun readPlaybackCheckpoint(): PlaybackCheckpoint? {
            val checkpoint = savedStateHandle.get<Bundle>(playbackCheckpointKey) ?: return null
            val checkpointItemId = checkpoint.getString("itemId")?.toUUIDOrNull() ?: return null
            return PlaybackCheckpoint(
                itemId = checkpointItemId,
                sourceId = checkpoint.getString("sourceId"),
                positionMs = checkpoint.getLong("positionMs").coerceAtLeast(0),
                audioIndex = checkpoint.getInt("audioIndex", TrackIndex.UNSPECIFIED),
                subtitleIndex = checkpoint.getInt("subtitleIndex", TrackIndex.UNSPECIFIED),
                playWhenReady = checkpoint.getBoolean("playWhenReady"),
            ).also { savedStateHandle.remove<Bundle>(playbackCheckpointKey) }
        }

        private fun installStream(
            request: Long,
            playback: CurrentPlayback,
            media: MediaItem,
            maxBitrate: Long,
            positionMs: Long,
        ) {
            clearTrackListener()
            setExternalSubtitle(null)
            mpvSubtitleTrackId = null
            stopReportingPlayback()
            installedStreamRequest = request
            installedPlaySession = playback.playSessionId
            _state.update {
                it.copy(
                    loading = LoadingState.Success,
                    currentPlayback = playback,
                    maxBitrate = maxBitrate,
                    subtitleCues = emptyList(),
                )
            }
            Timber.i(
                "Installing media request=%s session=%s source=%s audio=%s subtitle=%s",
                request,
                playback.playSessionId,
                playback.mediaSourceInfo.id,
                playback.audioIndex,
                playback.subtitleIndex,
            )
            player.setMediaItem(media, positionMs)
            activityListener =
                TrackActivityPlaybackListener(player, activityReports) {
                    state.value.currentPlayback?.let(::PlaybackItemState)
                }.also(player::addListener)
            startingMedia = false
        }

        private fun CurrentPlayback.hasBurnedInSubtitle(): Boolean =
            playMethod == PlayMethod.TRANSCODE &&
                mediaSourceInfo.mediaStreams.orEmpty().any {
                    it.type == MediaStreamType.SUBTITLE && it.index == subtitleIndex && it.deliveryMethod == SubtitleDeliveryMethod.ENCODE
                }

        private fun hasActiveMedia(
            playback: CurrentPlayback,
            player: Player,
        ): Boolean =
            state.value.loading == LoadingState.Success && installedStreamRequest != 0L &&
                installedPlaySession == playback.playSessionId && player.currentMediaItem?.mediaId == playback.itemId.toString() &&
                player.playerError == null &&
                player.playbackState in setOf(Player.STATE_BUFFERING, Player.STATE_READY)

        private suspend fun streamFailure(
            request: Long,
            reason: StreamChangeReason,
            activePlayer: Player,
            message: Int,
            cause: String,
            exception: Throwable? = null,
            detail: String? = null,
        ) {
            val auxiliary = reason != StreamChangeReason.INITIAL && reason != StreamChangeReason.PLAYER_ERROR
            if (request != streamRequest || activePlayer !== player) {
                Timber.d("Ignoring superseded failure request=%s current=%s reason=%s cause=%s", request, streamRequest, reason, cause)
                return
            }
            val current = state.value.currentPlayback
            val retain = auxiliary && current != null && hasActiveMedia(current, activePlayer)
            Timber.w(
                "Playback failure request=%s reason=%s session=%s cause=%s state=%s playing=%s playerError=%s retainSession=%s",
                request,
                reason,
                current?.playSessionId,
                cause,
                activePlayer.playbackState,
                activePlayer.isPlaying,
                activePlayer.playerError != null,
                retain,
            )
            if (!auxiliary) {
                clearTrackListener()
                clearPendingTrackSwitch()
                setExternalSubtitle(null)
                stopReportingPlayback()
                activePlayer.stop()
                _state.update {
                    it.copy(loading = LoadingState.Error(detail ?: context.getString(message), exception))
                }
            } else {
                _state.update { it.copy(streamNotice = StreamNotice(request, message)) }
            }
        }

        private fun restoreTrackSwitch(
            request: Long,
            notify: Boolean = true,
        ): Boolean {
            val previous = pendingTrackSwitch ?: return false
            pendingTrackSwitch = null
            Timber.w("Restoring previous tracks request=%s session=%s", request, previous.playback.playSessionId)
            val position = player.currentPosition
            player.trackSelectionParameters = previous.parameters
            val sameVideo =
                player.currentMediaItem?.localConfiguration?.uri == previous.media.localConfiguration?.uri &&
                    installedPlaySession == previous.playback.playSessionId
            if (sameVideo) {
                clearTrackListener()
                installedStreamRequest = request
                _state.update { it.copy(currentPlayback = previous.playback, subtitleCues = emptyList()) }
                player.setMediaItem(previous.media, position)
            } else {
                installStream(request, previous.playback, previous.media, previous.maxBitrate, position)
            }
            setExternalSubtitle(previous.externalSubtitle)
            player.prepare()
            setPlayIntent(previous.wasPlaying || resumeOnForeground)
            if (notify) {
                _state.update { it.copy(streamNotice = StreamNotice(request, R.string.playback_track_change_failed)) }
            }
            return true
        }

        internal fun consumeStreamNotice(notice: StreamNotice) {
            _state.update { if (it.streamNotice == notice) it.copy(streamNotice = null) else it }
        }

        internal fun matchesPlayback(playback: CurrentPlayback): Boolean =
            !startingMedia && state.value.currentPlayback?.let {
                it.itemId == playback.itemId && it.playSessionId == playback.playSessionId &&
                    it.mediaSourceInfo.id == playback.mediaSourceInfo.id
            } == true

        private fun acceptTrackSwitch(
            request: Long,
            item: BaseItem,
            reason: StreamChangeReason,
            saveIndex: Int?,
        ) {
            val pending = pendingTrackSwitch
            if (pending == null || player.playbackState == Player.STATE_READY) {
                clearPendingTrackSwitch()
                finishTrackSelection(request, item, reason, saveIndex)
            } else {
                pending.onReady = { finishTrackSelection(request, item, reason, saveIndex) }
            }
        }

        private fun finishTrackSelection(
            request: Long,
            item: BaseItem,
            reason: StreamChangeReason,
            saveIndex: Int?,
        ) {
            viewModelScope.launch(WholphinDispatchers.Main + ExceptionHandler()) {
                if (request != streamRequest || state.value.currentPlayback?.itemId != item.id) return@launch
                if (saveIndex != null) {
                    val type = if (reason == StreamChangeReason.AUDIO) MediaStreamType.AUDIO else MediaStreamType.SUBTITLE
                    saveTrackSelection(saveIndex, type, item, request)
                }
                if (request == streamRequest) loadSubtitleDelay()
            }
        }

        fun changeAudioStream(index: Int) {
            changeTrack(index, StreamChangeReason.AUDIO)
        }

        fun changeSubtitleStream(index: Int): Job = changeTrack(index, StreamChangeReason.SUBTITLE)

        private fun changeTrack(
            index: Int,
            reason: StreamChangeReason,
        ): Job =
            viewModelScope.launch(WholphinDispatchers.Main + ExceptionHandler()) {
                val current = state.value.currentPlayback ?: return@launch
                changeStreams(
                    item = current.item,
                    sourceId = current.mediaSourceInfo.id,
                    audioIndex = if (reason == StreamChangeReason.AUDIO) index else current.audioIndex,
                    subtitleIndex = if (reason == StreamChangeReason.SUBTITLE) index else current.subtitleIndex,
                    reason = reason,
                    saveIndex = index,
                )
            }

        fun changeMaxBitrate(newMaxBitrate: Long) {
            viewModelScope.launch(WholphinDispatchers.Main + ExceptionHandler()) {
                val current = state.value.currentPlayback ?: return@launch
                changeStreams(
                    current.item,
                    current.mediaSourceInfo.id,
                    current.audioIndex,
                    current.subtitleIndex,
                    StreamChangeReason.BITRATE,
                    maxBitrate = newMaxBitrate,
                )
            }
        }

        private suspend fun saveTrackSelection(
            trackIndex: Int,
            type: MediaStreamType,
            item: BaseItem,
            request: Long,
        ) {
            val previous = state.value.currentItemPlayback
            val saved =
                withContext(WholphinDispatchers.IO) {
                    itemPlaybackRepository.saveTrackSelection(item, previous, trackIndex, type)
                }
            if (request == streamRequest && state.value.currentPlayback?.itemId == item.id) {
                _state.update { it.copy(currentItemPlayback = saved) }
            }
        }

        private suspend fun prefetchTrickplay(
            duration: Duration,
            trickplayInfo: TrickplayInfo,
            mediaSourceId: UUID?,
        ) {
            val tilesPerImage = trickplayInfo.tileWidth * trickplayInfo.tileHeight
            val totalCount =
                (duration.inWholeMilliseconds / trickplayInfo.interval).toInt() / tilesPerImage + 1
            (0..<totalCount).forEach {
                val url = getTrickplayUrl(it, trickplayInfo, mediaSourceId)
                context.imageLoader.enqueue(
                    ImageRequest
                        .Builder(context)
                        .data(url)
                        .size(Size.ORIGINAL)
                        .build(),
                )
            }
        }

        fun getTrickplayUrl(
            index: Int,
            trickPlayInfo: TrickplayInfo? = state.value.currentMediaInfo.trickPlayInfo,
            mediaSourceId: UUID? =
                state.value.currentPlayback
                    ?.mediaSourceInfo
                    ?.id
                    ?.toUUIDOrNull(),
        ): String? =
            trickPlayInfo?.let {
                val itemId = currentItem.id
                return api.trickplayApi.getTrickplayTileImageUrl(
                    itemId,
                    trickPlayInfo.width,
                    index,
                    mediaSourceId,
                )
            }

        override fun onPlaybackStateChanged(playbackState: Int) {
            updateExternalSubtitleCues()
            if (playbackState == Player.STATE_READY) {
                pendingTrackSwitch?.onReady?.let { accept ->
                    clearPendingTrackSwitch()
                    accept()
                }
            }
            if (playbackState == Player.STATE_ENDED) {
                Timber.v("Playback state is STATE_ENDED")
                viewModelScope.launchDefault {
                    when (val nextItem = state.value.nextItem()) {
                        is PlaylistItem.Intro -> {
                            Timber.v("Next item is intro, so playing immediately")
                            playNextUp()
                        }

                        is PlaylistItem.Media -> {
                            val prefs = preferences.appPreferences.playbackPreferences
                            when {
                                currentItem is PlaylistItem.Intro -> {
                                    Timber.v("Current item is intro, so playing next up immediately")
                                    playNextUp()
                                }

                                prefs.showNextUpWhen == ShowNextUpWhen.NEXT_UP_NEVER && !prefs.autoPlayNext -> {
                                    Timber.v("Never show or auto play next up, returning")
                                    navigationManager.goBack()
                                }

                                prefs.showNextUpWhen != ShowNextUpWhen.NEXT_UP_NEVER -> {
                                    Timber.v("Setting next up to ${nextItem.id}")
                                    _state.update { it.copy(nextUp = nextItem.item) }
                                }

                                else -> {
                                    controllerViewState.showControls()
                                }
                            }
                        }

                        null -> {
                            Timber.v("No next up")
                            navigationManager.goBack()
                        }
                    }
                }
            }
        }

        // Variables for tracking segment state
        @VisibleForTesting
        internal var segmentJob: Job? = null
        private val autoSkippedSegments = mutableSetOf<UUID>()
        private val outroShownSegments = mutableSetOf<UUID>()

        /**
         * Cancels listening for segments and clears current segment state
         */
        private fun resetSegmentState() {
            segmentJob?.cancel()
            autoSkippedSegments.clear()
            outroShownSegments.clear()
            _state.update { it.copy(currentSegment = null) }
        }

        /**
         * This sets up a coroutine to periodically check whether the current playback progress is within a media segment (intro, outro, etc)
         */
        private fun listenForSegments(itemId: UUID) {
            segmentJob?.cancel()
            segmentJob =
                viewModelScope.launchIO {
                    val prefs = preferences.appPreferences.playbackPreferences
                    val segments by api.mediaSegmentsApi.getItemSegments(itemId)
                    if (segments.items.isNotEmpty()) {
                        while (isActive) {
                            delay(500L)
                            val currentTicks =
                                onMain { player.currentPosition.milliseconds.inWholeTicks }
                            val currentSegment =
                                segments.items
                                    .firstOrNull {
                                        it.type != MediaSegmentType.UNKNOWN && currentTicks >= it.startTicks && currentTicks < it.endTicks
                                    }
                            if (currentSegment != null &&
                                currentSegment.itemId == this@PlaybackViewModel.itemId
                            ) {
                                if (currentSegment.id !=
                                    state.value.currentSegment
                                        ?.segment
                                        ?.id
                                ) {
                                    Timber.d(
                                        "Found media segment for %s: %s, %s",
                                        currentSegment.itemId,
                                        currentSegment.id,
                                        currentSegment.type,
                                    )
                                }
                                val state = state.value

                                if (currentSegment.type == MediaSegmentType.OUTRO &&
                                    prefs.showNextUpWhen == ShowNextUpWhen.DURING_CREDITS &&
                                    state.hasNext &&
                                    outroShownSegments.add(currentSegment.id)
                                ) {
                                    val nextItem = state.nextItem()
                                    if (nextItem is PlaylistItem.Media) {
                                        Timber.v("Setting next up during outro to ${nextItem?.id}")
                                        _state.update { it.copy(nextUp = nextItem.item) }
                                    }
                                } else {
                                    val behavior =
                                        when (currentSegment.type) {
                                            MediaSegmentType.COMMERCIAL -> prefs.skipCommercials
                                            MediaSegmentType.PREVIEW -> prefs.skipPreviews
                                            MediaSegmentType.RECAP -> prefs.skipRecaps
                                            MediaSegmentType.OUTRO -> prefs.skipOutros
                                            MediaSegmentType.INTRO -> prefs.skipIntros
                                            MediaSegmentType.UNKNOWN -> SkipSegmentBehavior.IGNORE
                                        }
                                    withContext(WholphinDispatchers.Main) {
                                        val newSegment =
                                            when (behavior) {
                                                SkipSegmentBehavior.AUTO_SKIP -> {
                                                    if (autoSkippedSegments.add(currentSegment.id)) {
                                                        onMain { player.seekTo(currentSegment.endTicks.ticks.inWholeMilliseconds + 1) }
                                                    }
                                                    MediaSegmentState(currentSegment, true)
                                                }

                                                SkipSegmentBehavior.ASK_TO_SKIP -> {
                                                    MediaSegmentState(
                                                        currentSegment,
                                                        autoSkippedSegments.contains(currentSegment.id),
                                                    )
                                                }

                                                else -> {
                                                    null
                                                }
                                            }
                                        _state.update { it.copy(currentSegment = newSegment) }
                                    }
                                }
                            } else if (currentSegment == null) {
                                _state.update { it.copy(currentSegment = null) }
                            }
                        }
                    }
                }
        }

        fun updateSegment(
            segmentId: UUID?,
            dismissed: Boolean,
        ) {
            viewModelScope.launchDefault {
                val segment = state.value.currentSegment?.segment
                if (segment != null && segment.id == segmentId) {
                    autoSkippedSegments.add(segment.id)
                    if (dismissed) {
                        _state.update { it.copy(currentSegment = it.currentSegment?.copy(interacted = true)) }
                    } else {
                        _state.update { it.copy(currentSegment = null) }
                        onMain { player.seekTo(segment.endTicks.ticks.inWholeMilliseconds + 1) }
                    }
                }
            }
        }

        private fun listenForTranscodeReason(): Job =
            viewModelScope.launchIO {
                state.map { it.currentPlayback }.collectLatest {
                    if (it != null && it.playMethod == PlayMethod.TRANSCODE && it.transcodeInfo == null) {
                        try {
                            var transcodeInfo = it.transcodeInfo
                            while (isActive && transcodeInfo == null) {
                                delay(2.seconds)
                                transcodeInfo =
                                    api.sessionApi
                                        .getSessions(deviceId = deviceInfo.id)
                                        .content
                                        .firstOrNull()
                                        ?.transcodingInfo
                                if (transcodeInfo == null) delay(3.seconds)
                            }
                            Timber.v("transcodeInfo=$transcodeInfo")
                            updateCurrentPlayback { current ->
                                current?.copy(transcodeInfo = transcodeInfo)
                            }
                        } catch (ex: Exception) {
                            if (ex !is CancellationException) {
                                Timber.w(ex, "Exception trying to get session info")
                                updateCurrentPlayback { current ->
                                    current?.copy(transcodeInfo = null)
                                }
                            }
                        }
                    }
                }
            }

        private var lastInteractionDate: Date = Date()

        /**
         * Tracks interactions with the UI for passout protection
         */
        fun reportInteraction() {
//            Timber.v("reportInteraction")
            lastInteractionDate = Date()
        }

        fun shouldAutoPlayNextUp(): Boolean =
            preferences.appPreferences.playbackPreferences.let {
                it.autoPlayNext &&
                    if (it.passOutProtectionMs > 0) {
                        (Date().time - lastInteractionDate.time) < it.passOutProtectionMs
                    } else {
                        true
                    }
            }

        fun playNextUp() {
            viewModelScope.launchDefault {
                playlistMutex.withLock {
                    val state = state.value
                    if (state.hasNext) {
                        cancelUpNextEpisode()
                        val nextIndex = state.playlistIndex + 1
                        val item = state.playlist.items[nextIndex]
                        _state.update { it.copy(playlistIndex = nextIndex) }
                        playlistJob?.cancel()
                        playlistJob =
                            viewModelScope.launchDefault {
                                val played = play(item, 0)
                                if (!played) {
                                    playNextUp()
                                }
                            }
                    } else {
                        Timber.w("Attempting to play next, but there are no more items")
                        return@launchDefault
                    }
                }
            }
        }

        fun playPrevious() {
            viewModelScope.launchDefault {
                playlistMutex.withLock {
                    val state = state.value
                    if (state.hasPrevious) {
                        cancelUpNextEpisode()
                        val previousIndex = state.playlistIndex - 1
                        val item = state.playlist.items[previousIndex]
                        _state.update { it.copy(playlistIndex = previousIndex) }
                        playlistJob?.cancel()
                        playlistJob =
                            viewModelScope.launchDefault {
                                val played = play(item, 0)
                                if (!played) {
                                    playPrevious()
                                }
                            }
                    } else {
                        Timber.w("Attempting to play previous, but there is none")
                        return@launchDefault
                    }
                }
            }
        }

        suspend fun cancelUpNextEpisode() {
            _state.update { it.copy(nextUp = null) }
        }

        fun playItemInPlaylist(item: BaseItem) {
            viewModelScope.launchDefault {
                playlistMutex.withLock {
                    val state = state.value
                    val index = state.playlist.items.indexOfFirst { it.id == item.id }
                    if (index in state.playlist.items.indices) {
                        val toPlay = state.playlist.items[index]
                        _state.update { it.copy(playlistIndex = index) }
                        playlistJob?.cancel()
                        playlistJob =
                            viewModelScope.launchDefault {
                                val played = play(toPlay, 0)
                                if (!played) {
                                    playNextUp()
                                }
                            }
                    } else {
                        Timber.w("Item not found in playlist %s", item.id)
                        return@launchDefault
                    }
                }
            }
        }

        override fun onTracksChanged(tracks: Tracks) {
            updateCurrentPlayback {
                it?.copy(
                    tracks = checkForSupport(tracks),
                )
            }
        }

        override fun onCues(cueGroup: CueGroup) {
            if (externalSubtitle == null) _state.update { it.copy(subtitleCues = cueGroup.cues) }
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            updateExternalSubtitleCues()
        }

        override fun onPlayerError(error: PlaybackException) {
            val failedMedia = installedStreamRequest
            viewModelScope.launch(WholphinDispatchers.Main + ExceptionHandler()) {
                if (failedMedia != installedStreamRequest || startingMedia) return@launch
                if (player.playerError?.let { it !== error } == true) return@launch
                val request = ++streamRequest
                clearTrackListener()
                Timber.w(
                    "Media3 playback error request=%s code=%s cause=%s",
                    request,
                    error.errorCodeName,
                    error.cause?.javaClass?.simpleName,
                )
                if (restoreTrackSwitch(request)) return@launch

                streamFailure(request, StreamChangeReason.PLAYER_ERROR, player, R.string.playback_failed, error.errorCodeName, error)
            }
        }

        fun release() {
            if (closed) return
            closed = true
            Timber.v("release")
            ++streamRequest
            initJob.cancel()
            playlistJob?.cancel()
            segmentJob?.cancel()
            savedStateHandle.remove<Bundle>(playbackCheckpointKey)
            screensaverService.keepScreenOn(false)
            disconnectPlayer()
        }

        private fun stopReportingPlayback() {
            activityListener?.release()
            activityListener = null
        }

        fun subscribeToWebSocket() {
            subscribeJob?.cancel()
            try {
                subscribeJob =
                    viewModelScope.launch {
                        coroutineScope {
                            api.webSocket
                                .subscribe<PlaystateMessage>()
                                .onEach { message ->
                                    message.data?.let { request ->
                                        Timber.v("Received playstate request: %s", request)
                                        withContext(WholphinDispatchers.Main) {
                                            handlePlaystateRequest(request)
                                        }
                                    }
                                }.catch { ex ->
                                    Timber.e(ex, "Error in websocket subscription")
                                }.launchIn(this)
                        }
                    }
            } catch (ex: CancellationException) {
                throw ex
            } catch (ex: Exception) {
                Timber.e(ex, "Error in playback websocket subscription")
                if (viewModelScope.isActive) {
                    subscribeToWebSocket()
                }
            }
        }

        private suspend fun handlePlaystateRequest(request: PlaystateRequest) =
            withContext(WholphinDispatchers.Main) {
                when (request.command) {
                    PlaystateCommand.STOP -> {
                        release()
                        navigationManager.goBack()
                    }

                    PlaystateCommand.PAUSE -> setPlayIntent(false)

                    PlaystateCommand.UNPAUSE -> setPlayIntent(true)

                    PlaystateCommand.NEXT_TRACK -> {
                        playNextUp()
                    }

                    PlaystateCommand.PREVIOUS_TRACK -> {
                        playPrevious()
                    }

                    PlaystateCommand.SEEK -> {
                        request.seekPositionTicks?.ticks?.let {
                            player.seekTo(it.inWholeMilliseconds)
                        }
                    }

                    PlaystateCommand.REWIND -> {
                        player.seekBack(
                            preferences.appPreferences.playbackPreferences.skipBackMs.milliseconds,
                        )
                    }

                    PlaystateCommand.FAST_FORWARD -> {
                        player.seekForward(
                            preferences.appPreferences.playbackPreferences.skipForwardMs.milliseconds,
                        )
                    }

                    PlaystateCommand.PLAY_PAUSE ->
                        if (inForeground) {
                            Util.handlePlayPauseButtonAction(player)
                        } else {
                            setPlayIntent(!resumeOnForeground)
                        }
                }
            }

        /**
         * Atomically update [currentMediaInfo]
         */
        internal suspend fun updateCurrentMedia(block: (CurrentMediaInfo) -> CurrentMediaInfo) =
            withContext(WholphinDispatchers.Default) {
                _state.update {
                    it.copy(currentMediaInfo = block.invoke(it.currentMediaInfo))
                }
            }

        private fun updateDecoder(
            decoderName: String,
            type: MediaType,
        ) {
            viewModelScope.launchDefault {
                val codecInfo =
                    MediaCodecList(MediaCodecList.ALL_CODECS)
                        .codecInfos
                        .firstOrNull { !it.isEncoder && it.name == decoderName }
                val decoderString =
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        if (codecInfo?.isHardwareAccelerated == true) {
                            "$decoderName (HW)"
                        } else {
                            decoderName
                        }
                    } else {
                        decoderName
                    }
                updateCurrentPlayback {
                    when (type) {
                        MediaType.VIDEO -> it?.copy(videoDecoder = decoderString)
                        MediaType.AUDIO -> it?.copy(audioDecoder = decoderString)
                        else -> throw IllegalArgumentException("Unsupported type: $type")
                    }
                }
            }
        }

        override fun onVideoDecoderInitialized(
            eventTime: AnalyticsListener.EventTime,
            decoderName: String,
            initializedTimestampMs: Long,
            initializationDurationMs: Long,
        ) {
            Timber.v("onVideoDecoderInitialized: decoder=$decoderName")
            updateDecoder(decoderName, MediaType.VIDEO)
        }

        override fun onVideoDisabled(
            eventTime: AnalyticsListener.EventTime,
            decoderCounters: DecoderCounters,
        ) {
            Timber.d("onVideoDisabled")
            updateCurrentPlayback { it?.copy(videoDecoder = null) }
        }

        override fun onVideoInputFormatChanged(
            eventTime: AnalyticsListener.EventTime,
            format: Format,
            decoderReuseEvaluation: DecoderReuseEvaluation?,
        ) {
            decoderReuseEvaluation?.let { decoder ->
                if (decoder.result != DecoderReuseEvaluation.REUSE_RESULT_NO) {
                    Timber.d("onVideoInputFormatChanged: decoder=${decoder.decoderName}")
                    updateDecoder(decoder.decoderName, MediaType.VIDEO)
                }
            }
        }

        override fun onAudioDecoderInitialized(
            eventTime: AnalyticsListener.EventTime,
            decoderName: String,
            initializedTimestampMs: Long,
            initializationDurationMs: Long,
        ) {
            Timber.d("decoder: onAudioDecoderInitialized: decoder=$decoderName")
            updateDecoder(decoderName, MediaType.AUDIO)
        }

        override fun onAudioInputFormatChanged(
            eventTime: AnalyticsListener.EventTime,
            format: Format,
            decoderReuseEvaluation: DecoderReuseEvaluation?,
        ) {
            decoderReuseEvaluation?.let { decoder ->
                if (decoder.result != DecoderReuseEvaluation.REUSE_RESULT_NO) {
                    Timber.d("decoder: onAudioInputFormatChanged: decoder=${decoder.decoderName}")
                    updateDecoder(decoder.decoderName, MediaType.AUDIO)
                }
            }
        }

        override fun onAudioDisabled(
            eventTime: AnalyticsListener.EventTime,
            decoderCounters: DecoderCounters,
        ) {
            Timber.d("decoder: onAudioDisabled")
            updateCurrentPlayback { it?.copy(audioDecoder = null) }
        }

        private var subtitleDelaySaveJob: Job? = null

        fun updateSubtitleDelay(delta: Duration) {
            subtitleDelaySaveJob?.cancel()
            updateCurrentPlayback {
                it?.let {
                    val newDelay = it.subtitleDelay + delta
                    val result = it.copy(subtitleDelay = it.subtitleDelay + delta)
                    subtitleDelaySaveJob =
                        viewModelScope.launchIO {
                            // Debounce & save
                            state.value.currentItemPlayback?.let { item ->
                                delay(1500)
                                itemPlaybackRepository.saveTrackModifications(
                                    item.itemId,
                                    item.subtitleIndex,
                                    newDelay,
                                )
                            }
                        }
                    result
                }
            }
        }

        suspend fun loadSubtitleDelay() {
            state.value.currentPlayback?.let {
                if (it.subtitleIndexEnabled) {
                    val result =
                        withContext(WholphinDispatchers.IO) { itemPlaybackRepository.getTrackModifications(it.item.id, it.subtitleIndex) }
                    if (result != null) {
                        Timber.v(
                            "Loading subtitle delay %s for track=%s, itemId=%s",
                            result.delayMs,
                            it.subtitleIndex,
                            it.item.id,
                        )
                        updateCurrentPlayback { current ->
                            if (current?.itemId == it.itemId && current.playSessionId == it.playSessionId &&
                                current.subtitleIndex == it.subtitleIndex
                            ) {
                                current.copy(subtitleDelay = result.delayMs.milliseconds)
                            } else {
                                current
                            }
                        }
                    }
                }
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            screensaverService.keepScreenOn(isPlaying)
            if (externalSubtitle is ExternalSubtitle.Text) refreshExternalSubtitle()
        }

        override fun onAvailableCommandsChanged(availableCommands: Player.Commands) {
            val player = this@PlaybackViewModel.player
            if (availableCommands.contains(Player.COMMAND_PREPARE) && player is MpvPlayer) {
                // MpvPlayer is initialized, so configure subtitles
                Timber.i("Applying subtitle config to MPV")
                viewModelScope.launchDefault {
                    val configuration = context.resources.configuration
                    val density = Density(context.resources.displayMetrics.density)
                    preferences.appPreferences.interfacePreferences.subtitlesPreferences.applyToMpv(
                        configuration,
                        density,
                    )
                }
            }
        }

        fun updateDensity(density: Density) {
            Timber.d("Density changed")
            viewModelScope.launchDefault {
                val availableCommands = onMain { player.availableCommands }
                if (availableCommands.contains(Player.COMMAND_PREPARE) && player is MpvPlayer) {
                    Timber.i("Applying density change for subtitle config to MPV")
                    val configuration = context.resources.configuration
                    preferences.appPreferences.interfacePreferences.subtitlesPreferences.applyToMpv(
                        configuration,
                        density,
                    )
                }
            }
        }

        override fun onBandwidthEstimate(
            eventTime: AnalyticsListener.EventTime,
            totalLoadTimeMs: Int,
            totalBytesLoaded: Long,
            bitrateEstimate: Long,
        ) {
            Timber.v(
                "onBandwidthEstimate: totalLoadTimeMs=%s, totalBytesLoaded=%s, bitrateEstimate=%s",
                totalLoadTimeMs,
                totalBytesLoaded,
                bitrateEstimate,
            )
            if (totalLoadTimeMs > 0 && totalBytesLoaded > 0) {
                _state.update {
                    it.copy(
                        analyticsState =
                            it.analyticsState.copy(
                                bitrate = formatBitrate((totalBytesLoaded.toDouble() / (totalLoadTimeMs / 1000.0) * 8).roundToInt()),
                                bitrateEstimate = formatBitrate(bitrateEstimate.toInt()),
                            ),
                    )
                }
            }
        }

        override fun onDroppedVideoFrames(
            eventTime: AnalyticsListener.EventTime,
            droppedFrames: Int,
            elapsedMs: Long,
        ) {
            _state.update {
                it.copy(
                    analyticsState =
                        it.analyticsState.copy(
                            droppedFrames = it.analyticsState.droppedFrames + droppedFrames,
                        ),
                )
            }
        }
    }
