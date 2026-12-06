package com.github.damontecres.wholphin.ui.playback

import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.lifecycle.SavedStateHandle
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.exoplayer.ExoPlayer
import com.github.damontecres.wholphin.data.ItemPlaybackDao
import com.github.damontecres.wholphin.data.ItemPlaybackRepository
import com.github.damontecres.wholphin.data.ServerRepository
import com.github.damontecres.wholphin.data.model.BaseItem
import com.github.damontecres.wholphin.data.model.JellyfinServer
import com.github.damontecres.wholphin.data.model.JellyfinUser
import com.github.damontecres.wholphin.data.model.Playlist
import com.github.damontecres.wholphin.data.model.PlaylistItem
import com.github.damontecres.wholphin.data.model.SeriesTrackChoiceType
import com.github.damontecres.wholphin.data.model.ServerUserConfig
import com.github.damontecres.wholphin.data.model.TrackIndex
import com.github.damontecres.wholphin.preferences.AppPreferences
import com.github.damontecres.wholphin.preferences.PlaybackPreferences
import com.github.damontecres.wholphin.preferences.ShowNextUpWhen
import com.github.damontecres.wholphin.preferences.SkipSegmentBehavior
import com.github.damontecres.wholphin.preferences.UserPreferences
import com.github.damontecres.wholphin.preferences.updatePlaybackPreferences
import com.github.damontecres.wholphin.services.DatePlayedService
import com.github.damontecres.wholphin.services.DeviceProfileService
import com.github.damontecres.wholphin.services.ImageUrlService
import com.github.damontecres.wholphin.services.MusicService
import com.github.damontecres.wholphin.services.NavigationManager
import com.github.damontecres.wholphin.services.PlayerCreation
import com.github.damontecres.wholphin.services.PlayerFactory
import com.github.damontecres.wholphin.services.PlaylistCreationResult
import com.github.damontecres.wholphin.services.PlaylistCreator
import com.github.damontecres.wholphin.services.RefreshRateService
import com.github.damontecres.wholphin.services.ScreensaverService
import com.github.damontecres.wholphin.services.StreamChoiceReason
import com.github.damontecres.wholphin.services.StreamChoiceResult
import com.github.damontecres.wholphin.services.StreamChoiceService
import com.github.damontecres.wholphin.services.UserPreferencesService
import com.github.damontecres.wholphin.test.TestTracks
import com.github.damontecres.wholphin.test.movie
import com.github.damontecres.wholphin.test.playlist
import com.github.damontecres.wholphin.ui.nav.Destination
import com.github.damontecres.wholphin.ui.successQueryResult
import com.github.damontecres.wholphin.ui.successResponse
import com.github.damontecres.wholphin.util.LoadingState
import com.github.damontecres.wholphin.util.WholphinDispatchers
import com.github.damontecres.wholphin.util.configure
import com.github.damontecres.wholphin.util.reset
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import io.mockk.verifyOrder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.mediaInfoApi
import org.jellyfin.sdk.api.client.extensions.mediaSegmentsApi
import org.jellyfin.sdk.api.client.extensions.userLibraryApi
import org.jellyfin.sdk.api.client.extensions.videosApi
import org.jellyfin.sdk.api.operations.MediaInfoApi
import org.jellyfin.sdk.api.operations.MediaSegmentsApi
import org.jellyfin.sdk.api.operations.UserLibraryApi
import org.jellyfin.sdk.api.operations.VideosApi
import org.jellyfin.sdk.model.DeviceInfo
import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.MediaSegmentDto
import org.jellyfin.sdk.model.api.MediaSegmentDtoQueryResult
import org.jellyfin.sdk.model.api.MediaSegmentType
import org.jellyfin.sdk.model.api.MediaSourceInfo
import org.jellyfin.sdk.model.api.MediaStreamType
import org.jellyfin.sdk.model.api.PlaybackInfoDto
import org.jellyfin.sdk.model.api.PlaybackInfoResponse
import org.jellyfin.sdk.model.api.PlayMethod
import org.jellyfin.sdk.model.api.SubtitleDeliveryMethod
import org.jellyfin.sdk.model.extensions.inWholeTicks
import org.jellyfin.sdk.model.extensions.ticks
import org.junit.After
import org.junit.Assert
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [30])
class PlaybackViewModelTests {
    private val testDispatcher = StandardTestDispatcher()

    private val mockContext = mockk<Context>(relaxed = true)
    private val mockApi = mockk<ApiClient>(relaxed = true)
    private val mockNavigationManager = mockk<NavigationManager>(relaxed = true)
    private val mockPlaylistCreator = mockk<PlaylistCreator>(relaxed = true)
    private val mockItemPlaybackDao = mockk<ItemPlaybackDao>(relaxed = true)
    private val mockServerRepository = mockk<ServerRepository>(relaxed = true)
    private val mockItemPlaybackRepository = mockk<ItemPlaybackRepository>(relaxed = true)
    private val mockPlayerFactory = mockk<PlayerFactory>()
    private val mockDatePlayedService = mockk<DatePlayedService>(relaxed = true)
    private val mockDeviceInfo = mockk<DeviceInfo>(relaxed = true)
    private val mockDeviceProfileService = mockk<DeviceProfileService>(relaxed = true)
    private val mockRefreshRateService = mockk<RefreshRateService>(relaxed = true)
    private val mockStreamChoiceService = mockk<StreamChoiceService>(relaxed = true)
    private val mockUserPreferencesService = mockk<UserPreferencesService>(relaxed = true)
    private val mockImageUrlService = mockk<ImageUrlService>(relaxed = true)
    private val mockScreensaverService = mockk<ScreensaverService>(relaxed = true)
    private val mockMusicService = mockk<MusicService>(relaxed = true)

    private val mockUserLibraryApi = mockk<UserLibraryApi>()
    private val mockMediaInfoApi = mockk<MediaInfoApi>()
    private val mockVideosApi = mockk<VideosApi>()
    private val mockMediaSegmentsApi = mockk<MediaSegmentsApi>()
    private val mockPlayer = mockk<ExoPlayer>(relaxed = true)

    fun create(
        destination: Destination,
        savedStateHandle: SavedStateHandle = SavedStateHandle(),
    ): PlaybackViewModel =
        PlaybackViewModel(
            context = mockContext,
            api = mockApi,
            navigationManager = mockNavigationManager,
            playlistCreator = mockPlaylistCreator,
            itemPlaybackDao = mockItemPlaybackDao,
            serverRepository = mockServerRepository,
            itemPlaybackRepository = mockItemPlaybackRepository,
            playerFactory = mockPlayerFactory,
            datePlayedService = mockDatePlayedService,
            deviceInfo = mockDeviceInfo,
            deviceProfileService = mockDeviceProfileService,
            refreshRateService = mockRefreshRateService,
            streamChoiceService = mockStreamChoiceService,
            userPreferencesService = mockUserPreferencesService,
            imageUrlService = mockImageUrlService,
            screensaverService = mockScreensaverService,
            musicService = mockMusicService,
            savedStateHandle = savedStateHandle,
            destination = destination,
        )

    private fun setupPreferences(block: PlaybackPreferences.Builder.() -> Unit) {
        val appPrefs = AppPreferences.getDefaultInstance().updatePlaybackPreferences(block)
        val prefs = UserPreferences(appPrefs, null)
        coEvery { mockUserPreferencesService.getCurrent() } returns prefs
    }

    private val serverId = UUID.randomUUID()
    private val userId = UUID.randomUUID()
    private val server =
        JellyfinServer(serverId, "test server", "http://localhost:8096", "10.11.11")
    private val user =
        JellyfinUser(
            rowId = 1,
            id = userId,
            serverId = serverId,
            name = "test-user",
            accessToken = "token",
            pin = "1234",
        )
    private val userDto =
        ServerUserConfig(
            id = userId,
            name = "test-user",
        )

    private val mediaSource =
        TestTracks
            .Builder()
            .addVideo()
            .addAudio()
            .addSubtitle()
            .buildMediaSourceInfo()

    private val playSessionId = "playsessionid12345"
    private val videoStreamUrl = "http://localhost:8096/video/stream"

    @OptIn(ExperimentalCoroutinesApi::class)
    @Before
    fun setUp() {
        WholphinDispatchers.configure(testDispatcher)

        every { mockApi.userLibraryApi } returns mockUserLibraryApi
        every { mockApi.mediaInfoApi } returns mockMediaInfoApi
        every { mockApi.videosApi } returns mockVideosApi
        every { mockApi.mediaSegmentsApi } returns mockMediaSegmentsApi

        coEvery { mockMediaInfoApi.getPostedPlaybackInfo(any(), any()) } returns
            successResponse(
                PlaybackInfoResponse(
                    mediaSources = listOf(mediaSource),
                    playSessionId = playSessionId,
                ),
            )

        every {
            mockVideosApi.getVideoStreamUrl(
                itemId = any(),
                mediaSourceId = mediaSource.id,
                static = true,
                tag = mediaSource.eTag,
                playSessionId = playSessionId,
            )
        } returns videoStreamUrl

        coEvery { mockServerRepository.currentUser } returns user
        coEvery { mockServerRepository.currentUserDto } returns userDto

        coEvery { mockItemPlaybackDao.getItem(user, any()) } returns null
        coEvery { mockStreamChoiceService.chooseSource(any(), any()) } returns mediaSource
        coEvery {
            mockStreamChoiceService.getSeriesTrackChoices(
                any<BaseItemDto>(),
                any<SeriesTrackChoiceType>(),
            )
        } returns emptyList()
        coEvery { mockPlayerFactory.createVideoPlayer(any(), any()) } returns
            PlayerCreation(mockPlayer)
        every { mockPlayerFactory.createMediaSession(any()) } returns mockk(relaxed = true)

        coEvery {
            mockStreamChoiceService.chooseAudioStream(
                source = mediaSource,
                any(),
                any(),
                any(),
                any(),
            )
        } returns
            StreamChoiceResult(
                mediaSource.mediaStreams!!.first { it.type == MediaStreamType.AUDIO },
                StreamChoiceReason.Unknown,
            )

        coEvery {
            mockStreamChoiceService.chooseSubtitleStream(
                item = any(),
                source = mediaSource,
                audioStream = any(),
                itemPlayback = any(),
                stc = any(),
                prefs = any(),
            )
        } returns
            StreamChoiceResult(
                mediaSource.mediaStreams!!.first { it.type == MediaStreamType.SUBTITLE },
                StreamChoiceReason.Unknown,
            )
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @After
    fun tearDown() {
        WholphinDispatchers.reset()
    }

    // Test data
    val playlist = playlist()
    val movie = movie(name = "Test Movie 1")
    val movie2 = movie(name = "Test Movie 2")
    val movie3 = movie(name = "Test Movie 3")
    val intro = movie(name = "Test Intro")
    val playlistItems =
        Playlist.fromMedia(listOf(BaseItem(movie), BaseItem(movie2), BaseItem(movie3)))
    val introSegmentMovie2 =
        MediaSegmentDto(
            id = UUID.randomUUID(),
            itemId = movie2.id,
            type = MediaSegmentType.INTRO,
            startTicks = 5.seconds.inWholeTicks,
            endTicks = 10.seconds.inWholeTicks,
        )
    val segments =
        MediaSegmentDtoQueryResult(
            items = listOf(introSegmentMovie2),
            totalRecordCount = 1,
            startIndex = 0,
        )
    // END test data

    /**
     * Create the [PlaybackViewModel] and wait for its init job to complete
     *
     * Throws an exception if the job throws one
     */
    @OptIn(InternalCoroutinesApi::class)
    private suspend fun TestScope.createViewModel(
        destination: Destination,
        savedStateHandle: SavedStateHandle = SavedStateHandle(),
    ): PlaybackViewModel {
        val viewModel = create(destination, savedStateHandle)
        testScheduler.advanceUntilIdle()
        viewModel.initJob.join()
        viewModel.setPlaybackInForeground(true)
        viewModel.initJob
            .getCancellationException()
            .cause
            ?.let { throw it }
        return viewModel
    }

    private var activeItem: MediaItem? = null
    private var playerTracks = Tracks.EMPTY
    private var trackParameters = TrackSelectionParameters.DEFAULT
    private val playerListeners = mutableListOf<Player.Listener>()

    private fun capturePlayingSession() {
        every { mockPlayer.currentMediaItem } answers { activeItem }
        every { mockPlayer.currentTracks } answers { playerTracks }
        every { mockPlayer.trackSelectionParameters } answers { trackParameters }
        every { mockPlayer.trackSelectionParameters = any() } answers { trackParameters = firstArg() }
        every { mockPlayer.setMediaItem(any<MediaItem>(), any<Long>()) } answers { activeItem = firstArg() }
        every { mockPlayer.playbackState } returns Player.STATE_READY
        every { mockPlayer.isPlaying } returns false // Also covers a paused but healthy session.
        every { mockPlayer.playerError } returns null
        every { mockPlayer.addListener(any()) } answers {
            playerListeners.add(firstArg())
            Unit
        }
        every { mockPlayer.removeListener(any()) } answers {
            playerListeners.remove(firstArg())
            Unit
        }
    }

    private fun exposeTracks(vararg groups: Tracks.Group) {
        playerTracks = Tracks(groups.toList())
        playerListeners.toList().forEach { it.onTracksChanged(playerTracks) }
    }

    private fun track(
        id: String?,
        mime: String,
        selected: Boolean = false,
    ): Tracks.Group =
        Tracks.Group(
            TrackGroup(
                Format
                    .Builder()
                    .setId(id)
                    .setSampleMimeType(mime)
                    .build(),
            ),
            false,
            intArrayOf(C.FORMAT_HANDLED),
            booleanArrayOf(selected),
        )

    private fun serve(source: MediaSourceInfo) {
        every {
            mockVideosApi.getVideoStreamUrl(
                itemId = movie.id,
                mediaSourceId = source.id,
                static = true,
                tag = source.eTag,
                playSessionId = any(),
            )
        } returns videoStreamUrl
        coEvery { mockUserLibraryApi.getItem(movie.id) } returns successResponse(movie)
        coEvery { mockStreamChoiceService.chooseSource(any(), any()) } returns source
        coEvery { mockStreamChoiceService.chooseAudioStream(source, any(), any(), any(), any()) } returns
            StreamChoiceResult(source.mediaStreams!!.first { it.type == MediaStreamType.AUDIO }, StreamChoiceReason.Unknown)
        coEvery { mockStreamChoiceService.chooseSubtitleStream(any(), source, any(), any(), any(), any()) } returns
            StreamChoiceResult(source.mediaStreams!!.first { it.type == MediaStreamType.SUBTITLE }, StreamChoiceReason.Unknown)
        coEvery { mockMediaInfoApi.getPostedPlaybackInfo(movie.id, any()) } returns
            successResponse(PlaybackInfoResponse(mediaSources = listOf(source), playSessionId = playSessionId))
    }

    @Test
    fun `unmatched automatic audio keeps the selected audio and the playing session`() =
        runTest(testDispatcher) {
            setupPreferences { cinemaMode = false }
            capturePlayingSession()
            val source =
                mediaSource.copy(
                    mediaStreams =
                        mediaSource.mediaStreams.orEmpty().map {
                            if (it.type == MediaStreamType.AUDIO) it.copy(index = 8) else it
                        },
                )
            serve(source)
            // Initial metadata requests audio 1, but PlaybackInfo describes it as Jellyfin index 8.
            coEvery { mockStreamChoiceService.chooseAudioStream(source, any(), any(), any(), any()) } returns
                StreamChoiceResult(mediaSource.mediaStreams!!.first { it.type == MediaStreamType.AUDIO }, StreamChoiceReason.Unknown)
            val vm = createViewModel(Destination.Playback(movie.id, 0))
            val original = activeItem
            val audio = track(null, "audio/mp4a-latm", selected = true)
            exposeTracks(audio, track("0:4", "text/vtt", selected = true))
            testScheduler.advanceUntilIdle()
            Assert.assertSame(original, activeItem)
            Assert.assertEquals(LoadingState.Success, vm.state.value.loading)
            Assert.assertTrue(playerTracks.groups.first().isSelected)
            Assert.assertNull(vm.state.value.streamNotice)
            Assert.assertEquals(
                playSessionId,
                vm.state.value.currentPlayback
                    ?.playSessionId,
            )
            verify(exactly = 0) { mockPlayer.stop() }
            coVerify(exactly = 1) { mockMediaInfoApi.getPostedPlaybackInfo(movie.id, any()) }
        }

    @Test
    fun `external subtitle discovery waits for the correct Media3 track without restarting playback`() =
        runTest(testDispatcher) {
            setupPreferences { cinemaMode = false }
            capturePlayingSession()
            val source =
                mediaSource.copy(
                    mediaStreams =
                        mediaSource.mediaStreams.orEmpty().map {
                            if (it.type == MediaStreamType.SUBTITLE) {
                                it.copy(
                                    isExternal = true,
                                    deliveryMethod = SubtitleDeliveryMethod.EXTERNAL,
                                    codec = "srt",
                                    deliveryUrl = "/Subtitles/2/Stream.srt",
                                )
                            } else {
                                it
                            }
                        },
                )
            serve(source)
            every { mockApi.createUrl("/Subtitles/2/Stream.srt") } returns "http://localhost:8096/Subtitles/2/Stream.srt"
            every { mockPlayerFactory.readVideoSubtitle(any(), MimeTypes.APPLICATION_SUBRIP) } returns
                Uri.parse("data:application/x-subrip,valid")
            val vm = createViewModel(Destination.Playback(movie.id, 0))
            val original = activeItem
            Assert.assertEquals(
                "e:2",
                original!!
                    .localConfiguration!!
                    .subtitleConfigurations
                    .single()
                    .id,
            )
            val audio = track("0:1", "audio/mp4a-latm", selected = true)
            exposeTracks(audio)
            testScheduler.advanceTimeBy(1000)
            Assert.assertEquals(LoadingState.Success, vm.state.value.loading)
            exposeTracks(audio, track("1:e:3", "text/vtt"), track("2:e:2", "text/vtt"))
            testScheduler.advanceUntilIdle()
            val selected = trackParameters.overrides.keys.single { it.type == C.TRACK_TYPE_TEXT }
            Assert.assertEquals("2:e:2", selected.getFormat(0).id)
            Assert.assertSame(original, activeItem)
            verify(exactly = 1) { mockPlayer.setMediaItem(any<MediaItem>(), any<Long>()) }
            coVerify(exactly = 1) { mockMediaInfoApi.getPostedPlaybackInfo(movie.id, any()) }
        }

    @Test
    fun `direct play only never negotiates a fallback for missing tracks`() =
        runTest(testDispatcher) {
            setupPreferences {
                cinemaMode = false
                disableTranscodeFallback = true
            }
            capturePlayingSession()
            serve(mediaSource)
            val vm = createViewModel(Destination.Playback(movie.id, 0))
            exposeTracks(track("0:0", "video/avc", selected = true))
            testScheduler.advanceUntilIdle()
            Assert.assertEquals(LoadingState.Success, vm.state.value.loading)
            verify(exactly = 0) { mockPlayer.stop() }
            coVerify(exactly = 1) { mockMediaInfoApi.getPostedPlaybackInfo(movie.id, any()) }
        }

    @Test
    fun `default automatic discovery never requests a replacement video when the desired tracks are missing`() =
        runTest(testDispatcher) {
            setupPreferences { cinemaMode = false }
            capturePlayingSession()
            serve(mediaSource)
            val vm = createViewModel(Destination.Playback(movie.id, 0))
            val original = activeItem
            exposeTracks(track("0:0", MimeTypes.VIDEO_H264, selected = true))
            testScheduler.advanceUntilIdle()
            exposeTracks(track("0:0", MimeTypes.VIDEO_H264, selected = true))
            testScheduler.advanceUntilIdle()
            Assert.assertEquals(LoadingState.Success, vm.state.value.loading)
            Assert.assertNull(vm.state.value.streamNotice)
            Assert.assertSame(original, activeItem)
            coVerify(exactly = 1) { mockMediaInfoApi.getPostedPlaybackInfo(movie.id, any()) }
        }

    @Test
    fun `failed playback quality request retains the active media and asks for direct play only`() =
        runTest(testDispatcher) {
            setupPreferences { cinemaMode = false }
            capturePlayingSession()
            serve(mediaSource)
            val vm = createViewModel(Destination.Playback(movie.id, 0))
            val original = activeItem
            val request = slot<PlaybackInfoDto>()
            val unusable = mediaSource.copy(supportsDirectPlay = false, transcodingUrl = null)
            coEvery { mockMediaInfoApi.getPostedPlaybackInfo(movie.id, capture(request)) } returns
                successResponse(PlaybackInfoResponse(mediaSources = listOf(unusable), playSessionId = "fallback"))
            vm.changeMaxBitrate(100)
            testScheduler.advanceUntilIdle()
            Assert.assertNotNull(vm.state.value.streamNotice)
            Assert.assertEquals(true, request.captured.enableDirectPlay)
            Assert.assertEquals(false, request.captured.enableDirectStream)
            Assert.assertEquals(false, request.captured.enableTranscoding)
            Assert.assertEquals(LoadingState.Success, vm.state.value.loading)
            Assert.assertEquals(
                playSessionId,
                vm.state.value.currentPlayback
                    ?.playSessionId,
            )
            Assert.assertSame(original, activeItem)
            verify(exactly = 1) { mockPlayer.prepare() }
            coVerify(exactly = 2) { mockMediaInfoApi.getPostedPlaybackInfo(movie.id, any()) }
        }

    @Test
    fun `old failure cannot replace the newer successful session`() =
        runTest(testDispatcher) {
            setupPreferences { cinemaMode = false }
            capturePlayingSession()
            serve(mediaSource)
            val vm = createViewModel(Destination.Playback(movie.id, 0))
            val oldStarted = CompletableDeferred<Unit>()
            val oldResponse = CompletableDeferred<Unit>()
            coEvery { mockMediaInfoApi.getPostedPlaybackInfo(movie.id, any()) } coAnswers {
                if (secondArg<PlaybackInfoDto>().maxStreamingBitrate == 100) {
                    oldStarted.complete(Unit)
                    oldResponse.await()
                    successResponse(PlaybackInfoResponse(mediaSources = emptyList(), playSessionId = "old"))
                } else {
                    successResponse(PlaybackInfoResponse(mediaSources = listOf(mediaSource), playSessionId = "new"))
                }
            }
            vm.changeMaxBitrate(100)
            oldStarted.await()
            vm.changeMaxBitrate(200)
            testScheduler.advanceUntilIdle()
            Assert.assertEquals(
                "new",
                vm.state.value.currentPlayback
                    ?.playSessionId,
            )
            oldResponse.complete(Unit)
            testScheduler.advanceUntilIdle()
            Assert.assertEquals(LoadingState.Success, vm.state.value.loading)
            Assert.assertEquals(
                "new",
                vm.state.value.currentPlayback
                    ?.playSessionId,
            )
            Assert.assertEquals(200L, vm.state.value.maxBitrate)
            verify(exactly = 2) { mockPlayer.setMediaItem(any<MediaItem>(), any<Long>()) }
        }

    @Test
    fun `disabling subtitles does not require matching the existing audio track`() =
        runTest(testDispatcher) {
            setupPreferences { cinemaMode = false }
            capturePlayingSession()
            serve(mediaSource)
            val vm = createViewModel(Destination.Playback(movie.id, 0))
            val original = activeItem
            vm.changeSubtitleStream(TrackIndex.DISABLED)
            testScheduler.advanceUntilIdle()
            Assert.assertEquals(
                TrackIndex.DISABLED,
                vm.state.value.currentPlayback
                    ?.subtitleIndex,
            )
            Assert.assertTrue(C.TRACK_TYPE_TEXT in trackParameters.disabledTrackTypes)
            Assert.assertSame(original, activeItem)
            verify(exactly = 1) { mockPlayer.prepare() }
            coVerify(exactly = 1) { mockMediaInfoApi.getPostedPlaybackInfo(movie.id, any()) }
        }

    @Test
    fun `disabling a burned in subtitle requests an explicit replacement and retains playback if it fails`() =
        runTest(testDispatcher) {
            setupPreferences { cinemaMode = false }
            capturePlayingSession()
            val source =
                mediaSource.copy(
                    supportsDirectPlay = false,
                    supportsDirectStream = false,
                    transcodingUrl = "/Videos/transcode.m3u8",
                    mediaStreams =
                        mediaSource.mediaStreams.orEmpty().map {
                            if (it.type == MediaStreamType.SUBTITLE) it.copy(deliveryMethod = SubtitleDeliveryMethod.ENCODE) else it
                        },
                )
            serve(source)
            every { mockApi.createUrl("/Videos/transcode.m3u8") } returns "http://localhost:8096/Videos/transcode.m3u8"
            val vm = createViewModel(Destination.Playback(movie.id, 0, forceTranscoding = true))
            val original = activeItem
            val request = slot<PlaybackInfoDto>()
            coEvery { mockMediaInfoApi.getPostedPlaybackInfo(movie.id, capture(request)) } returns
                successResponse(PlaybackInfoResponse(mediaSources = emptyList(), playSessionId = "replacement"))

            vm.changeSubtitleStream(TrackIndex.DISABLED)
            testScheduler.advanceUntilIdle()
            Assert.assertEquals(TrackIndex.DISABLED, request.captured.subtitleStreamIndex)
            Assert.assertEquals(LoadingState.Success, vm.state.value.loading)
            Assert.assertEquals(
                2,
                vm.state.value.currentPlayback
                    ?.subtitleIndex,
            )
            Assert.assertSame(original, activeItem)
        }

    @Test
    fun `audio selection uses current supported groups and leaves the video item unchanged`() =
        runTest(testDispatcher) {
            setupPreferences { cinemaMode = false }
            capturePlayingSession()
            val originalAudio = mediaSource.mediaStreams.orEmpty().first { it.type == MediaStreamType.AUDIO }
            val source = mediaSource.copy(mediaStreams = mediaSource.mediaStreams.orEmpty() + originalAudio.copy(index = 17))
            serve(source)
            val vm = createViewModel(Destination.Playback(movie.id, 42000))
            val original = activeItem
            exposeTracks(track("0:4", MimeTypes.AUDIO_AAC, true), track("0:8", MimeTypes.AUDIO_AC3), track("0:9", MimeTypes.TEXT_VTT))
            testScheduler.advanceUntilIdle()
            vm.changeAudioStream(17)
            testScheduler.advanceUntilIdle()
            Assert.assertSame(original, activeItem)
            Assert.assertEquals(
                17,
                vm.state.value.currentPlayback
                    ?.audioIndex,
            )
            val audio = trackParameters.overrides.keys.single { it.type == C.TRACK_TYPE_AUDIO }
            Assert.assertEquals("0:8", audio.getFormat(0).id)
            verify(exactly = 1) { mockPlayer.setMediaItem(any<MediaItem>(), 42000) }
            coVerify(exactly = 1) { mockMediaInfoApi.getPostedPlaybackInfo(movie.id, any()) }
        }

    @Test
    fun `sidecar switch preserves media audio override position and session even after a failed download`() =
        runTest(testDispatcher) {
            setupPreferences { cinemaMode = false }
            capturePlayingSession()
            val embedded = mediaSource.mediaStreams.orEmpty().first { it.type == MediaStreamType.SUBTITLE }
            val external =
                embedded.copy(
                    index = 12,
                    deliveryMethod = SubtitleDeliveryMethod.EXTERNAL,
                    isExternal = true,
                    codec = "SRT",
                    deliveryUrl = "/Subtitles/12/Stream.srt",
                )
            val alternateAudio =
                mediaSource.mediaStreams
                    .orEmpty()
                    .first { it.type == MediaStreamType.AUDIO }
                    .copy(index = 3)
            val source = mediaSource.copy(mediaStreams = mediaSource.mediaStreams.orEmpty() + listOf(alternateAudio, external))
            serve(source)
            every { mockApi.createUrl("/Subtitles/12/Stream.srt") } returns "http://localhost:8096/Subtitles/12/Stream.srt"
            every { mockApi.baseUrl } returns "http://localhost:8096"
            every { mockApi.accessToken } returns "test-token"
            every { mockPlayerFactory.readVideoSubtitleBytes(any()) } throws IOException("404")
            var position = 42_000L
            every { mockPlayer.currentPosition } answers { position }
            val vm = createViewModel(Destination.Playback(movie.id, 0))
            val original = activeItem!!
            val defaultAudio = track("0:1", MimeTypes.AUDIO_AAC, true)
            val audio = track("0:3", MimeTypes.AUDIO_AAC, true)
            val embeddedGroup = track("0:2", MimeTypes.TEXT_VTT, true)
            exposeTracks(defaultAudio, audio, embeddedGroup)
            testScheduler.advanceUntilIdle()
            vm.changeAudioStream(alternateAudio.index)
            testScheduler.advanceUntilIdle()
            exposeTracks(track("0:1", MimeTypes.AUDIO_AAC), audio, embeddedGroup)
            val originalAudioOverride = trackParameters.overrides.getValue(audio.mediaTrackGroup)
            val originalParameters = trackParameters

            vm.changeSubtitleStream(12)
            testScheduler.advanceUntilIdle()
            Assert.assertSame(original, activeItem)
            Assert.assertEquals(
                embedded.index,
                vm.state.value.currentPlayback
                    ?.subtitleIndex,
            )
            Assert.assertEquals(LoadingState.Success, vm.state.value.loading)
            Assert.assertEquals(audio, playerTracks.groups.single { it.type == C.TRACK_TYPE_AUDIO && it.isSelected })
            verify(exactly = 1) { mockPlayer.prepare() }

            Assert.assertEquals(originalParameters, trackParameters)
            every { mockPlayerFactory.readVideoSubtitleBytes(any()) } returns
                "1\n00:00:41,000 --> 00:00:44,000\nExternal subtitle\n".encodeToByteArray()
            vm.changeSubtitleStream(12)
            testScheduler.advanceUntilIdle()

            Assert.assertSame(original, activeItem)
            Assert.assertEquals(
                playSessionId,
                vm.state.value.currentPlayback
                    ?.playSessionId,
            )
            Assert.assertEquals(
                12,
                vm.state.value.currentPlayback
                    ?.subtitleIndex,
            )
            Assert.assertEquals(originalAudioOverride, trackParameters.overrides[audio.mediaTrackGroup])
            Assert.assertTrue(C.TRACK_TYPE_TEXT in trackParameters.disabledTrackTypes)
            Assert.assertNull(vm.state.value.streamNotice)
            Assert.assertEquals(
                "External subtitle",
                vm.state.value.subtitleCues
                    .single()
                    .text
                    .toString(),
            )

            val embeddedCue = CueGroup(listOf(Cue.Builder().setText("Stale embedded subtitle").build()), 1000)
            vm.onCues(embeddedCue)
            Assert.assertEquals(
                "External subtitle",
                vm.state.value.subtitleCues
                    .single()
                    .text
                    .toString(),
            )

            val discontinuity = mockk<Player.PositionInfo>()
            position = 65_000
            vm.onPositionDiscontinuity(discontinuity, discontinuity, Player.DISCONTINUITY_REASON_SEEK)
            Assert.assertTrue(
                vm.state.value.subtitleCues
                    .isEmpty(),
            )
            position = 42_000
            vm.onPositionDiscontinuity(discontinuity, discontinuity, Player.DISCONTINUITY_REASON_SEEK)
            Assert.assertEquals(
                "External subtitle",
                vm.state.value.subtitleCues
                    .single()
                    .text
                    .toString(),
            )

            vm.changeSubtitleStream(embedded.index)
            testScheduler.advanceUntilIdle()
            vm.onCues(embeddedCue)
            Assert.assertEquals(
                embedded.index,
                vm.state.value.currentPlayback
                    ?.subtitleIndex,
            )
            Assert.assertEquals(
                "Stale embedded subtitle",
                vm.state.value.subtitleCues
                    .single()
                    .text
                    .toString(),
            )
            Assert.assertEquals(originalAudioOverride, trackParameters.overrides[audio.mediaTrackGroup])

            vm.changeSubtitleStream(TrackIndex.DISABLED)
            testScheduler.advanceUntilIdle()
            Assert.assertTrue(
                vm.state.value.subtitleCues
                    .isEmpty(),
            )
            Assert.assertEquals(
                TrackIndex.DISABLED,
                vm.state.value.currentPlayback
                    ?.subtitleIndex,
            )
            Assert.assertEquals(originalAudioOverride, trackParameters.overrides[audio.mediaTrackGroup])
            Assert.assertSame(original, activeItem)
            verify(exactly = 1) { mockPlayer.setMediaItem(any<MediaItem>(), any<Long>()) }
            verify(exactly = 1) { mockPlayer.prepare() }
            verify(exactly = 0) { mockPlayer.stop() }
            Assert.assertEquals(
                alternateAudio.index,
                vm.state.value.currentPlayback
                    ?.audioIndex,
            )
            verify(exactly = 0) { mockPlayer.playWhenReady = any() }
            verify(exactly = 0) { mockPlayer.seekTo(any<Long>()) }
            verify(exactly = 2) {
                mockPlayerFactory.readVideoSubtitleBytes(Uri.parse("http://localhost:8096/Subtitles/12/Stream.srt?api_key=test-token"))
            }
            coVerify(exactly = 1) { mockMediaInfoApi.getPostedPlaybackInfo(movie.id, any()) }
        }

    @Test
    fun `the newest external subtitle selection wins when requests overlap`() =
        runTest(testDispatcher) {
            setupPreferences { cinemaMode = false }
            capturePlayingSession()
            val embedded = mediaSource.mediaStreams.orEmpty().first { it.type == MediaStreamType.SUBTITLE }
            val first =
                embedded.copy(
                    index = 12,
                    isExternal = true,
                    codec = "srt",
                    deliveryMethod = SubtitleDeliveryMethod.EXTERNAL,
                    deliveryUrl = "http://localhost:8096/first.srt",
                )
            val second = first.copy(index = 13, deliveryUrl = "http://localhost:8096/second.srt")
            serve(mediaSource.copy(mediaStreams = mediaSource.mediaStreams.orEmpty() + listOf(first, second)))
            every { mockApi.baseUrl } returns "http://localhost:8096"
            every { mockApi.accessToken } returns null
            every { mockPlayer.currentPosition } returns 1_500L
            every { mockPlayerFactory.readVideoSubtitleBytes(Uri.parse(second.deliveryUrl)) } returns
                "1\n00:00:01,000 --> 00:00:02,000\nNewest selection\n".encodeToByteArray()
            // Start the first request, then supersede it before its I/O block runs.
            val vm = createViewModel(Destination.Playback(movie.id, 0))
            exposeTracks(track("0:1", MimeTypes.AUDIO_AAC, true), track("0:2", MimeTypes.TEXT_VTT, true))
            testScheduler.advanceUntilIdle()
            every { mockPlayerFactory.readVideoSubtitleBytes(Uri.parse(first.deliveryUrl)) } returns
                "1\n00:00:01,000 --> 00:00:02,000\nOld selection\n".encodeToByteArray()
            vm.changeSubtitleStream(first.index)
            vm.changeSubtitleStream(second.index)
            testScheduler.advanceUntilIdle()

            Assert.assertEquals(
                second.index,
                vm.state.value.currentPlayback
                    ?.subtitleIndex,
            )
            Assert.assertEquals(
                "Newest selection",
                vm.state.value.subtitleCues
                    .single()
                    .text
                    .toString(),
            )
            Assert.assertNull(vm.state.value.streamNotice)
            verify(exactly = 1) { mockPlayer.setMediaItem(any<MediaItem>(), any<Long>()) }
            verify(exactly = 1) { mockPlayer.prepare() }
        }

    @Test
    fun `webvtt overlapping cues follow the current position in both directions`() {
        val bytes =
            (
                "WEBVTT\n\n00:01.000 --> 00:04.000\nFirst\n\n" +
                    "00:02.000 --> 00:03.000\nSecond\n"
            ).encodeToByteArray()
        val timeline = ExternalSubtitleTimeline.parse(bytes, MimeTypes.TEXT_VTT)
        Assert.assertEquals(setOf("First", "Second"), timeline.cuesAt(2_000_000).map { it.text.toString() }.toSet())
        Assert.assertEquals(
            "First",
            timeline
                .cuesAt(3_000_000)
                .single()
                .text
                .toString(),
        )
        Assert.assertTrue(timeline.cuesAt(4_000_000).isEmpty())
        Assert.assertEquals(
            "First",
            timeline
                .cuesAt(1_000_000)
                .single()
                .text
                .toString(),
        )
        Assert.assertTrue(timeline.cuesAt(999_999).isEmpty())
    }

    @Test
    fun `a manual mismatch keeps the previous track choices and media`() =
        runTest(testDispatcher) {
            setupPreferences { cinemaMode = false }
            capturePlayingSession()
            serve(mediaSource)
            val vm = createViewModel(Destination.Playback(movie.id, 0))
            val audioIndex =
                vm.state.value.currentPlayback!!
                    .audioIndex
            vm.changeAudioStream(99)
            testScheduler.advanceUntilIdle()
            Assert.assertEquals(
                audioIndex,
                vm.state.value.currentPlayback
                    ?.audioIndex,
            )
            Assert.assertEquals(LoadingState.Success, vm.state.value.loading)
            verify(exactly = 1) { mockPlayer.setMediaItem(any<MediaItem>(), any<Long>()) }
            coVerify(exactly = 1) { mockMediaInfoApi.getPostedPlaybackInfo(movie.id, any()) }
        }

    @Test
    fun `initial playback without a media address stops the player and reports an error`() =
        runTest(testDispatcher) {
            setupPreferences { cinemaMode = false }
            capturePlayingSession()
            serve(mediaSource.copy(supportsDirectPlay = false, transcodingUrl = null))
            every { mockContext.getString(com.github.damontecres.wholphin.R.string.playback_no_media_url) } returns "missing media"
            val vm = createViewModel(Destination.Playback(movie.id, 0))
            Assert.assertEquals("missing media", (vm.state.value.loading as LoadingState.Error).message)
            verify(exactly = 1) { mockPlayer.stop() }
            verify(exactly = 0) { mockPlayer.prepare() }
        }

    @Test
    fun `changing subtitle font and style does not negotiate or reload media`() =
        runTest(testDispatcher) {
            setupPreferences { cinemaMode = false }
            capturePlayingSession()
            serve(mediaSource)
            var preferences = AppPreferences.getDefaultInstance()
            coEvery { mockUserPreferencesService.updateAppPreferences(any()) } answers {
                preferences = firstArg<(AppPreferences) -> AppPreferences>()(preferences)
                preferences
            }
            val vm = createViewModel(Destination.Playback(movie.id, 0))
            val original = activeItem
            vm.editSubtitleStyle(false) {
                fontId = "custom-font"
                verticalOffset = -50
                shadowEnabled = true
            }
            testScheduler.advanceUntilIdle()
            val style = preferences.interfacePreferences.subtitlesPreferences
            Assert.assertEquals("custom-font", style.fontId)
            Assert.assertEquals(-50, style.verticalOffset)
            Assert.assertTrue(style.shadowEnabled)
            Assert.assertSame(original, activeItem)
            verify(exactly = 1) { mockPlayer.setMediaItem(any<MediaItem>(), any<Long>()) }
            verify(exactly = 1) { mockPlayer.prepare() }
            coVerify(exactly = 1) { mockMediaInfoApi.getPostedPlaybackInfo(movie.id, any()) }
        }

    @Test
    fun `Direct play only disables all automatic transcoding and retains playback errors`() =
        runTest(testDispatcher) {
            setupPreferences {
                cinemaMode = false
                disableTranscodeFallback = true
            }
            coEvery { mockUserLibraryApi.getItem(movie.id) } returns successResponse(movie)
            capturePlayingSession()
            val request = slot<PlaybackInfoDto>()
            coEvery { mockMediaInfoApi.getPostedPlaybackInfo(movie.id, capture(request)) } returns
                successResponse(PlaybackInfoResponse(mediaSources = listOf(mediaSource), playSessionId = playSessionId))

            val viewModel = createViewModel(Destination.Playback(movie.id, positionMs = 0))
            Assert.assertEquals(true, request.captured.enableDirectPlay)
            Assert.assertEquals(false, request.captured.enableDirectStream)
            Assert.assertEquals(false, request.captured.enableTranscoding)
            Assert.assertEquals(false, request.captured.autoOpenLiveStream)
            Assert.assertEquals(false, request.captured.allowAudioStreamCopy)
            Assert.assertEquals(false, request.captured.allowVideoStreamCopy)

            val error =
                PlaybackException(
                    "Direct Play failed",
                    IOException("Response code: 302"),
                    PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
                )
            every { (mockPlayer as Player).playerError } returns error
            viewModel.onPlayerError(error)
            testScheduler.advanceUntilIdle()

            val loading = viewModel.state.value.loading as LoadingState.Error
            Assert.assertSame(error, loading.exception)
            verify(exactly = 1) { mockPlayer.stop() }
            coVerify(exactly = 1) { mockMediaInfoApi.getPostedPlaybackInfo(movie.id, any()) }
        }

    @Test
    fun `Direct play only declines an offered transcode URL`() =
        runTest(testDispatcher) {
            setupPreferences {
                cinemaMode = false
                disableTranscodeFallback = true
            }
            coEvery { mockUserLibraryApi.getItem(movie.id) } returns successResponse(movie)
            val transcoding =
                mediaSource.copy(
                    supportsDirectPlay = false,
                    supportsTranscoding = true,
                    transcodingUrl = "/Videos/id/master.m3u8",
                )
            coEvery { mockMediaInfoApi.getPostedPlaybackInfo(movie.id, any()) } returns
                successResponse(PlaybackInfoResponse(mediaSources = listOf(transcoding), playSessionId = playSessionId))

            val viewModel = createViewModel(Destination.Playback(movie.id, positionMs = 0))
            Assert.assertTrue(viewModel.state.value.loading is LoadingState.Error)
            verify(exactly = 0) { mockPlayer.setMediaItem(any<MediaItem>(), any<Long>()) }
            verify(exactly = 0) { mockPlayer.prepare() }
        }

    @Test
    fun `enabled fallback tries direct playback and accepts the server transcode offer`() =
        runTest(testDispatcher) {
            setupPreferences { cinemaMode = false }
            capturePlayingSession()
            val fallbackUrl = "http://localhost:8096/Videos/id/master.m3u8"
            val transcodable =
                mediaSource.copy(
                    supportsDirectPlay = false,
                    supportsDirectStream = false,
                    supportsTranscoding = true,
                    transcodingUrl = "/Videos/id/master.m3u8",
                )
            serve(transcodable)
            every { mockApi.createUrl("/Videos/id/master.m3u8") } returns fallbackUrl
            val request = slot<PlaybackInfoDto>()
            coEvery { mockMediaInfoApi.getPostedPlaybackInfo(movie.id, capture(request)) } returns
                successResponse(PlaybackInfoResponse(mediaSources = listOf(transcodable), playSessionId = playSessionId))

            val viewModel = createViewModel(Destination.Playback(movie.id, positionMs = 0))

            Assert.assertEquals(true, request.captured.enableDirectPlay)
            Assert.assertEquals(true, request.captured.enableDirectStream)
            Assert.assertEquals(true, request.captured.enableTranscoding)
            Assert.assertEquals(PlayMethod.TRANSCODE, viewModel.state.value.currentPlayback?.playMethod)
            Assert.assertEquals(fallbackUrl, activeItem?.localConfiguration?.uri.toString())
            Assert.assertEquals(LoadingState.Success, viewModel.state.value.loading)
        }

    @Test
    fun `unusable preferred source retries with server selected source and tracks`() =
        runTest(testDispatcher) {
            setupPreferences { cinemaMode = false }
            capturePlayingSession()
            serve(mediaSource)
            val alternate =
                mediaSource.copy(
                    id = "alternate-source",
                    supportsDirectPlay = true,
                    supportsDirectStream = false,
                    supportsTranscoding = false,
                )
            coEvery { mockStreamChoiceService.chooseAudioStream(alternate, any(), any(), any(), any()) } returns
                StreamChoiceResult(
                    alternate.mediaStreams!!.first { it.type == MediaStreamType.AUDIO },
                    StreamChoiceReason.Unknown,
                )
            coEvery {
                mockStreamChoiceService.chooseSubtitleStream(any(), alternate, any(), any(), any(), any())
            } returns
                StreamChoiceResult(
                    alternate.mediaStreams!!.first { it.type == MediaStreamType.SUBTITLE },
                    StreamChoiceReason.Unknown,
                )
            every {
                mockVideosApi.getVideoStreamUrl(
                    itemId = movie.id,
                    mediaSourceId = alternate.id,
                    liveStreamId = alternate.liveStreamId,
                    static = true,
                    tag = alternate.eTag,
                    playSessionId = any(),
                )
            } returns videoStreamUrl
            val requests = mutableListOf<PlaybackInfoDto>()
            coEvery { mockMediaInfoApi.getPostedPlaybackInfo(movie.id, any()) } coAnswers {
                val request = secondArg<PlaybackInfoDto>()
                requests += request
                val responseSource =
                    if (request.mediaSourceId == null) {
                        alternate
                    } else {
                        mediaSource.copy(
                            supportsDirectPlay = false,
                            supportsDirectStream = false,
                            supportsTranscoding = false,
                        )
                    }
                successResponse(PlaybackInfoResponse(mediaSources = listOf(responseSource), playSessionId = playSessionId))
            }

            val viewModel = createViewModel(Destination.Playback(movie.id, positionMs = 0))

            Assert.assertEquals(2, requests.size)
            Assert.assertEquals(mediaSource.id, requests[0].mediaSourceId)
            Assert.assertNull(requests[1].mediaSourceId)
            Assert.assertNull(requests[1].audioStreamIndex)
            Assert.assertNull(requests[1].subtitleStreamIndex)
            Assert.assertEquals(alternate.id, viewModel.state.value.currentPlayback?.mediaSourceInfo?.id)
            Assert.assertEquals(
                alternate.mediaStreams!!.first { it.type == MediaStreamType.AUDIO }.index,
                viewModel.state.value.currentPlayback?.audioIndex,
            )
            Assert.assertEquals(
                alternate.mediaStreams!!.first { it.type == MediaStreamType.SUBTITLE }.index,
                viewModel.state.value.currentPlayback?.subtitleIndex,
            )
            Assert.assertEquals(videoStreamUrl, activeItem?.localConfiguration?.uri.toString())
            Assert.assertEquals(LoadingState.Success, viewModel.state.value.loading)
        }

    @Test
    fun `background pause checkpoints playback position and track choices for recreation`() =
        runTest(testDispatcher) {
            setupPreferences { cinemaMode = false }
            capturePlayingSession()
            val source = mediaSource.copy(id = "checkpoint-source")
            serve(source)
            val itemWithSource = movie.copy(mediaSources = listOf(source))
            coEvery { mockUserLibraryApi.getItem(movie.id) } returns successResponse(itemWithSource)
            var positionMs = 98_765L
            var playIntent = false
            every { mockPlayer.currentPosition } answers { positionMs }
            every { mockPlayer.playWhenReady } answers { playIntent }
            every { mockPlayer.play() } answers { playIntent = true }
            every { mockPlayer.pause() } answers { playIntent = false }
            val savedState = SavedStateHandle()

            val firstViewModel = createViewModel(Destination.Playback(movie.id, positionMs = 0), savedState)
            firstViewModel.setPlaybackInForeground(false)

            val checkpoint = savedState.get<Bundle>("playbackCheckpoint")
            Assert.assertNotNull(checkpoint)
            Assert.assertEquals(movie.id.toString(), checkpoint?.getString("itemId"))
            Assert.assertEquals(source.id, checkpoint?.getString("sourceId"))
            Assert.assertEquals(positionMs, checkpoint?.getLong("positionMs"))
            Assert.assertEquals(true, checkpoint?.getBoolean("playWhenReady"))
            Assert.assertFalse(playIntent)

            val recreatedState = SavedStateHandle(mapOf("playbackCheckpoint" to Bundle(checkNotNull(checkpoint))))
            val request = slot<PlaybackInfoDto>()
            coEvery { mockMediaInfoApi.getPostedPlaybackInfo(movie.id, capture(request)) } returns
                successResponse(PlaybackInfoResponse(mediaSources = listOf(source), playSessionId = "restored-session"))
            val restoredViewModel = createViewModel(Destination.Playback(movie.id, positionMs = 0), recreatedState)

            Assert.assertEquals(source.id, request.captured.mediaSourceId)
            Assert.assertEquals(source.id, restoredViewModel.state.value.currentPlayback?.mediaSourceInfo?.id)
            Assert.assertEquals("restored-session", restoredViewModel.state.value.currentPlayback?.playSessionId)
            Assert.assertEquals(request.captured.audioStreamIndex, restoredViewModel.state.value.currentPlayback?.audioIndex)
            Assert.assertEquals(request.captured.subtitleStreamIndex, restoredViewModel.state.value.currentPlayback?.subtitleIndex)
            Assert.assertTrue(playIntent)
            verify(exactly = 1) { mockPlayer.setMediaItem(any<MediaItem>(), positionMs) }
            verify(exactly = 1) { mockPlayer.setMediaItem(any<MediaItem>(), 0L) }
        }

    @Test
    fun `background recreation keeps a user paused session paused`() =
        runTest(testDispatcher) {
            setupPreferences { cinemaMode = false }
            capturePlayingSession()
            serve(mediaSource)
            val savedState = SavedStateHandle()
            var playIntent = false
            every { mockPlayer.playWhenReady } answers { playIntent }
            every { mockPlayer.play() } answers { playIntent = true }
            every { mockPlayer.pause() } answers { playIntent = false }

            val firstViewModel = createViewModel(Destination.Playback(movie.id, positionMs = 0), savedState)
            playIntent = false
            firstViewModel.setPlaybackInForeground(false)
            val checkpoint = savedState.get<Bundle>("playbackCheckpoint")
            Assert.assertNotNull(checkpoint)
            Assert.assertFalse(checkNotNull(checkpoint).getBoolean("playWhenReady"))

            val restoredState = SavedStateHandle(mapOf("playbackCheckpoint" to Bundle(checkNotNull(checkpoint))))
            createViewModel(Destination.Playback(movie.id, positionMs = 0), restoredState)

            Assert.assertFalse(playIntent)
            verify(exactly = 1) { mockPlayer.play() }
        }

    @Test
    fun `Direct play includes the opened live stream ID`() =
        runTest(testDispatcher) {
            setupPreferences { cinemaMode = false }
            val liveStreamId = "opened-live-stream"
            val liveSource = mediaSource.copy(liveStreamId = liveStreamId)
            coEvery { mockUserLibraryApi.getItem(movie.id) } returns successResponse(movie)
            coEvery { mockMediaInfoApi.getPostedPlaybackInfo(any(), any()) } returns
                successResponse(
                    PlaybackInfoResponse(
                        mediaSources = listOf(liveSource),
                        playSessionId = playSessionId,
                    ),
                )
            every {
                mockVideosApi.getVideoStreamUrl(
                    itemId = movie.id,
                    mediaSourceId = liveSource.id,
                    liveStreamId = liveSource.liveStreamId,
                    static = true,
                    tag = liveSource.eTag,
                    playSessionId = playSessionId,
                )
            } returns videoStreamUrl

            createViewModel(Destination.Playback(movie.id, 0L))

            val mediaItem = slot<MediaItem>()
            verify(exactly = 1) { mockPlayer.setMediaItem(capture(mediaItem), any<Long>()) }
            val playbackUri = mediaItem.captured.localConfiguration?.uri
            Assert.assertEquals(videoStreamUrl, playbackUri.toString())
            verify(exactly = 1) {
                mockVideosApi.getVideoStreamUrl(
                    itemId = movie.id,
                    mediaSourceId = liveSource.id,
                    liveStreamId = liveStreamId,
                    static = true,
                    tag = liveSource.eTag,
                    playSessionId = playSessionId,
                )
            }
        }

    @Test
    fun `Play intro first`() =
        runTest(testDispatcher) {
            setupPreferences {
                cinemaMode = true
            }
            coEvery { mockUserLibraryApi.getItem(movie.id) } returns successResponse(movie)
            coEvery { mockUserLibraryApi.getIntros(movie.id, any()) } returns
                successQueryResult(listOf(intro))

            val viewModel = createViewModel(Destination.Playback(movie.id, 0L))

            val mediaItem = slot<MediaItem>()
            verify(exactly = 1) { mockPlayer.setMediaItem(capture(mediaItem), any<Long>()) }
            // Should be playing the intro
            Assert.assertEquals(intro.id.toString(), mediaItem.captured.mediaId)
            val state = viewModel.state.value
            Assert.assertEquals(LoadingState.Success, state.loading)
            Assert.assertEquals(mediaSource.id, state.currentMediaInfo.sourceId)
        }

    @Test
    fun `Play two intros first`() =
        runTest(testDispatcher) {
            val movie = movie()
            val intro = movie()
            val intro2 = movie()
            setupPreferences {
                cinemaMode = true
            }
            coEvery { mockUserLibraryApi.getItem(movie.id) } returns successResponse(movie)
            coEvery { mockUserLibraryApi.getIntros(movie.id, any()) } returns
                successQueryResult(listOf(intro, intro2))

            val viewModel = createViewModel(Destination.Playback(movie.id, 0L))

            val mediaItem = slot<MediaItem>()
            verify(exactly = 1) { mockPlayer.setMediaItem(capture(mediaItem), any<Long>()) }
            // Should be playing the first intro
            Assert.assertEquals(intro.id.toString(), mediaItem.captured.mediaId)
            val state = viewModel.state.value
            Assert.assertEquals(LoadingState.Success, state.loading)
            Assert.assertEquals(mediaSource.id, state.currentMediaInfo.sourceId)
            val playlist = state.playlist.items
            Assert.assertEquals(2, playlist.size)
            Assert.assertEquals(intro.id, playlist[0].id)
            Assert.assertEquals(intro2.id, playlist[1].id)
        }

    @Test
    fun `Don't play intro`() =
        runTest(testDispatcher) {
            val movie = movie()
            setupPreferences {
                cinemaMode = false
            }
            coEvery { mockUserLibraryApi.getItem(movie.id) } returns successResponse(movie)

            val viewModel = createViewModel(Destination.Playback(movie.id, 0L))

            coVerify(exactly = 0) { mockUserLibraryApi.getIntros(any(), any()) }
            val mediaItem = slot<MediaItem>()
            verify(exactly = 1) { mockPlayer.setMediaItem(capture(mediaItem), any<Long>()) }
            Assert.assertEquals(movie.id.toString(), mediaItem.captured.mediaId)
            viewModel.state.value.also { state ->
                Assert.assertEquals(LoadingState.Success, state.loading)
                Assert.assertEquals(mediaSource.id, state.currentMediaInfo.sourceId)
            }
        }

    private fun setupForPlaylist() {
        coEvery { mockUserLibraryApi.getItem(playlist.id, any()) } returns
            successResponse(playlist)
        coEvery {
            mockPlaylistCreator.createFrom(
                item = playlist,
                startIndex = any(),
                sortAndDirection = any(),
                shuffled = any(),
                recursive = any(),
                filter = any(),
            )
        } returns PlaylistCreationResult.Success(playlistItems)
    }

    @Test
    fun `Play next up`() =
        runTest(testDispatcher) {
            setupForPlaylist()

            val viewModel = createViewModel(Destination.PlaybackList(playlist.id))

            viewModel.state.value.also { state ->
                Assert.assertEquals(playlistItems.items, state.playlist.items)
                Assert.assertEquals(0, state.playlistIndex)
            }

            viewModel.playNextUp()
            testScheduler.advanceUntilIdle()

            viewModel.state.value.also { state ->
                Assert.assertEquals(1, state.playlistIndex)
            }

            val mediaItem = slot<MediaItem>()
            val mediaItem2 = slot<MediaItem>()
            verifyOrder {
                mockPlayer.setMediaItem(capture(mediaItem), any<Long>())
                mockPlayer.setMediaItem(capture(mediaItem2), any<Long>())
            }
            Assert.assertEquals(movie.id.toString(), mediaItem.captured.mediaId)
            Assert.assertEquals(movie2.id.toString(), mediaItem2.captured.mediaId)
        }

    @Test
    fun `Play previous`() =
        runTest(testDispatcher) {
            setupForPlaylist()

            val viewModel = createViewModel(Destination.PlaybackList(playlist.id))

            viewModel.state.value.also { state ->
                Assert.assertEquals(playlistItems.items, state.playlist.items)
                Assert.assertEquals(0, state.playlistIndex)
            }

            viewModel.playNextUp()
            testScheduler.advanceUntilIdle()
            viewModel.playNextUp()
            testScheduler.advanceUntilIdle()

            viewModel.state.value.also { state ->
                Assert.assertEquals(2, state.playlistIndex)
            }

            viewModel.playPrevious()
            testScheduler.advanceUntilIdle()

            viewModel.state.value.also { state ->
                Assert.assertEquals(1, state.playlistIndex)
            }

            val mediaItems = mutableListOf<MediaItem>()
            verify(exactly = 4) {
                mockPlayer.setMediaItem(withArg { mediaItems.add(it) }, any<Long>())
            }
            Assert.assertEquals(4, mediaItems.size)
            Assert.assertEquals(movie.id.toString(), mediaItems[0].mediaId)
            Assert.assertEquals(movie2.id.toString(), mediaItems[1].mediaId)
            Assert.assertEquals(movie3.id.toString(), mediaItems[2].mediaId)
            Assert.assertEquals(movie2.id.toString(), mediaItems[3].mediaId)
        }

    @OptIn(InternalCoroutinesApi::class)
    @Test
    fun `Show next up at end of playback`() =
        runTest(testDispatcher) {
            setupForPlaylist()
            setupPreferences {
                showNextUpWhen = ShowNextUpWhen.END_OF_PLAYBACK
            }

            val viewModel = createViewModel(Destination.PlaybackList(playlist.id))

            viewModel.state.value.also { state ->
                Assert.assertEquals(playlistItems.items, state.playlist.items)
                Assert.assertEquals(0, state.playlistIndex)
                Assert.assertNull(state.nextUp)
            }

            viewModel.onPlaybackStateChanged(Player.STATE_ENDED)
            testScheduler.advanceUntilIdle()

            viewModel.state.value.also { state ->
                Assert.assertEquals(movie2, state.nextUp?.data)
            }
        }

    @Test
    fun `Show next up never with automatic play`() =
        runTest(testDispatcher) {
            setupForPlaylist()
            setupPreferences {
                showNextUpWhen = ShowNextUpWhen.NEXT_UP_NEVER
                autoPlayNext = true
            }

            val viewModel = createViewModel(Destination.PlaybackList(playlist.id))

            viewModel.state.value.also { state ->
                Assert.assertEquals(playlistItems.items, state.playlist.items)
                Assert.assertEquals(0, state.playlistIndex)
                Assert.assertNull(state.nextUp)
            }

            viewModel.onPlaybackStateChanged(Player.STATE_ENDED)
            testScheduler.advanceUntilIdle()

            viewModel.state.value.also { state ->
                Assert.assertNull(state.nextUp)
                Assert.assertTrue(state.hasNext)
            }
            verify(exactly = 0) { mockNavigationManager.goBack() }
        }

    @Test
    fun `Show next up never without automatic play`() =
        runTest(testDispatcher) {
            setupForPlaylist()
            setupPreferences {
                showNextUpWhen = ShowNextUpWhen.NEXT_UP_NEVER
                autoPlayNext = false
            }

            val viewModel = createViewModel(Destination.PlaybackList(playlist.id))

            viewModel.state.value.also { state ->
                Assert.assertEquals(playlistItems.items, state.playlist.items)
                Assert.assertEquals(0, state.playlistIndex)
                Assert.assertNull(state.nextUp)
            }

            viewModel.onPlaybackStateChanged(Player.STATE_ENDED)
            testScheduler.advanceUntilIdle()

            viewModel.state.value.also { state ->
                Assert.assertNull(state.nextUp)
                Assert.assertTrue(state.hasNext)
            }
            verify(exactly = 1) { mockNavigationManager.goBack() }
        }

    @Test
    fun `Playback ends with no next up`() =
        runTest(testDispatcher) {
            setupForPlaylist()
            setupPreferences {
                showNextUpWhen = ShowNextUpWhen.END_OF_PLAYBACK
                autoPlayNext = false
            }

            val viewModel = createViewModel(Destination.PlaybackList(playlist.id))

            viewModel.state.value.also { state ->
                Assert.assertEquals(playlistItems.items, state.playlist.items)
                Assert.assertEquals(0, state.playlistIndex)
                Assert.assertNull(state.nextUp)
            }
            viewModel.playNextUp()
            viewModel.playNextUp()
            testScheduler.advanceUntilIdle()

            viewModel.onPlaybackStateChanged(Player.STATE_ENDED)
            testScheduler.advanceUntilIdle()

            viewModel.state.value.also { state ->
                Assert.assertNull(state.nextUp)
                Assert.assertFalse(state.hasNext)
            }
            verify(exactly = 1) { mockNavigationManager.goBack() }
        }

    @Test
    fun `Intro playback ends always play next`() =
        runTest(testDispatcher) {
            setupPreferences {
                cinemaMode = true
                showNextUpWhen = ShowNextUpWhen.NEXT_UP_NEVER
                autoPlayNext = false
            }
            setupForPlaylist()
            coEvery { mockUserLibraryApi.getItem(movie.id) } returns successResponse(movie)
            coEvery { mockUserLibraryApi.getIntros(movie.id, any()) } returns
                successQueryResult(listOf(intro))

            val viewModel = createViewModel(Destination.PlaybackList(playlist.id))

            viewModel.state.value.also { state ->
                Assert.assertEquals(
                    listOf(PlaylistItem.Intro(BaseItem(intro))) + playlistItems.items,
                    state.playlist.items,
                )
                Assert.assertEquals(0, state.playlistIndex)
                Assert.assertNull(state.nextUp)
            }

            viewModel.onPlaybackStateChanged(Player.STATE_ENDED)
            testScheduler.advanceUntilIdle()

            viewModel.state.value.also { state ->
                Assert.assertEquals(1, state.playlistIndex)
                Assert.assertNull(state.nextUp)
            }
            verify(exactly = 0) { mockNavigationManager.goBack() }

            val mediaItems = mutableListOf<MediaItem>()
            verify(exactly = 2) {
                mockPlayer.setMediaItem(withArg { mediaItems.add(it) }, any<Long>())
            }
            Assert.assertEquals(2, mediaItems.size)
            Assert.assertEquals(intro.id.toString(), mediaItems[0].mediaId)
            Assert.assertEquals(movie.id.toString(), mediaItems[1].mediaId)
        }

    @Test
    fun playItemInPlaylist() =
        runTest(testDispatcher) {
            setupForPlaylist()
            setupPreferences {
            }

            val viewModel = createViewModel(Destination.PlaybackList(playlist.id))

            viewModel.state.value.also { state ->
                Assert.assertEquals(playlistItems.items, state.playlist.items)
                Assert.assertEquals(0, state.playlistIndex)
                Assert.assertNull(state.nextUp)
            }

            viewModel.playItemInPlaylist(BaseItem(movie3))
            testScheduler.advanceUntilIdle()

            viewModel.state.value.also { state ->
                Assert.assertEquals(2, state.playlistIndex)
                Assert.assertNull(state.nextUp)
            }
            val mediaItem = slot<MediaItem>()
            val mediaItem2 = slot<MediaItem>()
            verifyOrder {
                mockPlayer.setMediaItem(capture(mediaItem), any<Long>())
                mockPlayer.setMediaItem(capture(mediaItem2), any<Long>())
            }
            Assert.assertEquals(movie.id.toString(), mediaItem.captured.mediaId)
            Assert.assertEquals(movie3.id.toString(), mediaItem2.captured.mediaId)
        }

    @Test
    fun `Media segments auto skip`() =
        runTest(testDispatcher, timeout = 8.seconds) {
            setupForPlaylist()
            setupPreferences {
                skipIntros = SkipSegmentBehavior.AUTO_SKIP
            }

            coEvery { mockMediaSegmentsApi.getItemSegments(movie.id) } returns
                successResponse(MediaSegmentDtoQueryResult(emptyList(), 0, 0))
            coEvery { mockMediaSegmentsApi.getItemSegments(movie2.id) } returns
                successResponse(segments)

            val viewModel = createViewModel(Destination.PlaybackList(playlist.id))

            viewModel.state.value.also { state ->
                Assert.assertNull(state.currentSegment)
            }

            every { mockPlayer.currentPosition } returns 5.5.seconds.inWholeMilliseconds

            try {
                // TODO better testability
                // This will start an infinite loop
                viewModel.playNextUp()
                testScheduler.advanceTimeBy(1500.milliseconds)

                viewModel.state.value.also { state ->
                    Assert.assertEquals(introSegmentMovie2, state.currentSegment?.segment)
                    Assert.assertTrue(state.currentSegment?.interacted == true)
                }
                verify(exactly = 1) {
                    // Verify only skipping a single time
                    mockPlayer.seekTo(introSegmentMovie2.endTicks.ticks.inWholeMilliseconds + 1)
                }
            } finally {
                viewModel.segmentJob?.cancel()
            }
        }

    @Test
    fun `Media segment ask to skip`() =
        runTest(testDispatcher, timeout = 8.seconds) {
            setupForPlaylist()
            setupPreferences {
                skipIntros = SkipSegmentBehavior.ASK_TO_SKIP
            }

            coEvery { mockMediaSegmentsApi.getItemSegments(movie.id) } returns
                successResponse(MediaSegmentDtoQueryResult(emptyList(), 0, 0))
            coEvery { mockMediaSegmentsApi.getItemSegments(movie2.id) } returns
                successResponse(segments)

            val viewModel = createViewModel(Destination.PlaybackList(playlist.id))

            viewModel.state.value.also { state ->
                Assert.assertNull(state.currentSegment)
            }

            every { mockPlayer.currentPosition } returns 5.5.seconds.inWholeMilliseconds

            try {
                // TODO better testability
                // This will start an infinite loop
                viewModel.playNextUp()
                testScheduler.advanceTimeBy(1000.milliseconds)

                viewModel.state.value.also { state ->
                    Assert.assertEquals(introSegmentMovie2, state.currentSegment?.segment)
                    Assert.assertTrue(state.currentSegment?.interacted == false)
                }
                verify(exactly = 0) { mockPlayer.seekTo(any()) }
            } finally {
                viewModel.segmentJob?.cancel()
            }
        }

    @Test
    fun `Media segment ask to skip and clicked`() =
        runTest(testDispatcher, timeout = 8.seconds) {
            setupForPlaylist()
            setupPreferences {
                skipIntros = SkipSegmentBehavior.ASK_TO_SKIP
            }

            coEvery { mockMediaSegmentsApi.getItemSegments(movie.id) } returns
                successResponse(MediaSegmentDtoQueryResult(emptyList(), 0, 0))
            coEvery { mockMediaSegmentsApi.getItemSegments(movie2.id) } returns
                successResponse(segments)

            val viewModel = createViewModel(Destination.PlaybackList(playlist.id))

            viewModel.state.value.also { state ->
                Assert.assertNull(state.currentSegment)
            }

            every { mockPlayer.currentPosition } returns 5.5.seconds.inWholeMilliseconds

            try {
                // TODO better testability
                // This will start an infinite loop
                viewModel.playNextUp()
                testScheduler.advanceTimeBy(1000.milliseconds)

                viewModel.state.value.also { state ->
                    Assert.assertEquals(introSegmentMovie2, state.currentSegment?.segment)
                    Assert.assertTrue(state.currentSegment?.interacted == false)
                }
                verify(exactly = 0) { mockPlayer.seekTo(any()) }

                viewModel.updateSegment(introSegmentMovie2.id, false)
                every { mockPlayer.currentPosition } returns introSegmentMovie2.endTicks.ticks.inWholeMilliseconds + 1
                testScheduler.advanceTimeBy(10.milliseconds)
                viewModel.state.value.also { state ->
                    Assert.assertNull(state.currentSegment)
                }
                verify(exactly = 1) {
                    // Verify only skipping a single time
                    mockPlayer.seekTo(introSegmentMovie2.endTicks.ticks.inWholeMilliseconds + 1)
                }
            } finally {
                viewModel.segmentJob?.cancel()
            }
        }

    @Test
    fun `Media segment ask to skip and dismissed`() =
        runTest(testDispatcher, timeout = 8.seconds) {
            setupForPlaylist()
            setupPreferences {
                skipIntros = SkipSegmentBehavior.ASK_TO_SKIP
            }

            coEvery { mockMediaSegmentsApi.getItemSegments(movie.id) } returns
                successResponse(MediaSegmentDtoQueryResult(emptyList(), 0, 0))
            coEvery { mockMediaSegmentsApi.getItemSegments(movie2.id) } returns
                successResponse(segments)

            val viewModel = createViewModel(Destination.PlaybackList(playlist.id))

            viewModel.state.value.also { state ->
                Assert.assertNull(state.currentSegment)
            }

            every { mockPlayer.currentPosition } returns 5.5.seconds.inWholeMilliseconds

            try {
                // TODO better testability
                // This will start an infinite loop
                viewModel.playNextUp()
                testScheduler.advanceTimeBy(1000.milliseconds)

                viewModel.state.value.also { state ->
                    Assert.assertEquals(introSegmentMovie2, state.currentSegment?.segment)
                    Assert.assertTrue(state.currentSegment?.interacted == false)
                }

                viewModel.updateSegment(introSegmentMovie2.id, true)
                testScheduler.advanceTimeBy(10.milliseconds)
                viewModel.state.value.also { state ->
                    Assert.assertEquals(introSegmentMovie2, state.currentSegment?.segment)
                    Assert.assertTrue(state.currentSegment?.interacted == true)
                }

                // Never skipped
                verify(exactly = 0) { mockPlayer.seekTo(any()) }
            } finally {
                viewModel.segmentJob?.cancel()
            }
        }

    @Test
    fun `Media segment ignore`() =
        runTest(testDispatcher, timeout = 8.seconds) {
            setupForPlaylist()
            setupPreferences {
                skipIntros = SkipSegmentBehavior.IGNORE
            }

            coEvery { mockMediaSegmentsApi.getItemSegments(movie.id) } returns
                successResponse(MediaSegmentDtoQueryResult(emptyList(), 0, 0))
            coEvery { mockMediaSegmentsApi.getItemSegments(movie2.id) } returns
                successResponse(segments)

            val viewModel = createViewModel(Destination.PlaybackList(playlist.id))

            viewModel.state.value.also { state ->
                Assert.assertNull(state.currentSegment)
            }

            every { mockPlayer.currentPosition } returns 5.5.seconds.inWholeMilliseconds

            try {
                // TODO better testability
                // This will start an infinite loop
                viewModel.playNextUp()
                testScheduler.advanceTimeBy(1000.milliseconds)

                viewModel.state.value.also { state ->
                    Assert.assertNull(state.currentSegment)
                }
                verify(exactly = 0) { mockPlayer.seekTo(any()) }
            } finally {
                viewModel.segmentJob?.cancel()
            }
        }

    @Test
    fun `Media segment not at current position`() =
        runTest(testDispatcher, timeout = 8.seconds) {
            setupForPlaylist()
            setupPreferences {
                skipIntros = SkipSegmentBehavior.AUTO_SKIP
            }

            coEvery { mockMediaSegmentsApi.getItemSegments(movie.id) } returns
                successResponse(MediaSegmentDtoQueryResult(emptyList(), 0, 0))
            coEvery { mockMediaSegmentsApi.getItemSegments(movie2.id) } returns
                successResponse(segments)

            val viewModel = createViewModel(Destination.PlaybackList(playlist.id))

            viewModel.state.value.also { state ->
                Assert.assertNull(state.currentSegment)
            }

            every { mockPlayer.currentPosition } returns 2.5.seconds.inWholeMilliseconds

            try {
                // TODO better testability
                // This will start an infinite loop
                viewModel.playNextUp()
                testScheduler.advanceTimeBy(1000.milliseconds)

                viewModel.state.value.also { state ->
                    Assert.assertNull(state.currentSegment)
                }
                verify(exactly = 0) { mockPlayer.seekTo(any()) }
            } finally {
                viewModel.segmentJob?.cancel()
            }
        }
}
