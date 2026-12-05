package com.github.damontecres.wholphin.util

import androidx.media3.common.FlagSet
import androidx.media3.common.Player
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.HttpMethod
import org.jellyfin.sdk.api.client.RawResponse
import org.jellyfin.sdk.api.client.exception.InvalidStatusException
import org.jellyfin.sdk.api.client.extensions.playStateApi
import org.jellyfin.sdk.api.operations.PlayStateApi
import org.jellyfin.sdk.model.api.PlayMethod
import org.jellyfin.sdk.model.api.PlaybackProgressInfo
import org.jellyfin.sdk.model.api.PlaybackStartInfo
import org.jellyfin.sdk.model.api.PlaybackStopInfo
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [30])
@OptIn(ExperimentalCoroutinesApi::class)
class TrackActivityPlaybackListenerTest {
    private val dispatcher = StandardTestDispatcher()
    private val api = mockk<ApiClient>()
    private val reports = PlaybackActivityReports(api)
    private val calls = mutableListOf<Pair<String, Any>>()
    private val listeners = mutableListOf<TrackActivityPlaybackListener>()
    private val player = mockk<Player>(relaxed = true)
    private var positionMs = 60_000L
    private var playbackState = Player.STATE_READY
    private var playWhenReady = true
    private var item =
        PlaybackItemState(
            itemId = UUID.randomUUID(),
            playMethod = PlayMethod.DIRECT_PLAY,
            playSessionId = "session",
            mediaSourceId = "source",
        )

    @Before
    fun setup() {
        WholphinDispatchers.configure(dispatcher)
        every { api.playStateApi } returns PlayStateApi(api)
        every { player.currentPosition } answers { positionMs }
        every { player.duration } returns 600_000L
        every { player.playbackState } answers { playbackState }
        every { player.playWhenReady } answers { playWhenReady }
        every { player.isPlaying } answers { playWhenReady && playbackState == Player.STATE_READY }
        every { player.isCurrentMediaItemSeekable } returns true
    }

    @After
    fun tearDown() {
        WholphinDispatchers.reset()
    }

    @Test
    fun periodicProgressStillReachesJellyfinAfterStartFails() =
        testPlayback {
            stubReports { path -> if (path == START) 503 else 204 }
            val listener = createListener { item }
            listener.notify(Player.EVENT_IS_PLAYING_CHANGED)
            runCurrent()

            positionMs = 65_000
            advanceTimeBy(5_001)
            val progress = calls.last().second as PlaybackProgressInfo
            assertEquals(listOf(START, PROGRESS), calls.map { it.first })
            assertEquals(650_000_000L, progress.positionTicks)
            assertEquals(item.itemId, progress.itemId)
            assertEquals(item.playSessionId, progress.playSessionId)
            assertEquals(item.mediaSourceId, progress.mediaSourceId)

            positionMs = 67_000
            listener.release()
            advanceTimeBy(5_001)
            assertEquals(listOf(START, PROGRESS, STOP), calls.map { it.first })
            assertEquals(670_000_000L, (calls.last().second as PlaybackStopInfo).positionTicks)
        }

    @Test
    fun slowStartCannotOvertakePauseStopOrReplacementStream() =
        testPlayback {
            stubReports { path ->
                if (path == START) delay(2_000L)
                204
            }
            val first = item
            val listener = createListener { first }
            listener.notify(Player.EVENT_IS_PLAYING_CHANGED)
            runCurrent()
            val start = calls.single().second as PlaybackStartInfo
            assertEquals(600_000_000L, start.positionTicks)
            assertEquals(first.mediaSourceId, start.mediaSourceId)

            positionMs = 70_000
            playWhenReady = false
            listener.notify(Player.EVENT_PLAY_WHEN_READY_CHANGED)
            positionMs = 75_000
            listener.release()
            listener.release()

            item = first.copy(playSessionId = "replacement", mediaSourceId = "other-source")
            positionMs = 75_000
            playWhenReady = true
            val replacement = createListener { item }
            replacement.notify(Player.EVENT_IS_PLAYING_CHANGED)
            runCurrent()
            assertEquals(listOf(START), calls.map { it.first })

            advanceTimeBy(2_001)
            assertEquals(listOf(START, PROGRESS, STOP, START), calls.map { it.first })
            val pause = calls[1].second as PlaybackProgressInfo
            val stop = calls[2].second as PlaybackStopInfo
            assertTrue(pause.isPaused)
            assertEquals(700_000_000L, pause.positionTicks)
            assertEquals(first.playSessionId, stop.playSessionId)
            assertEquals(first.mediaSourceId, stop.mediaSourceId)
            assertEquals(750_000_000L, stop.positionTicks)
            assertEquals(item.playSessionId, (calls[3].second as PlaybackStartInfo).playSessionId)
            replacement.release()
            advanceTimeBy(2_000)
        }

    @Test
    fun seekAndSubtitleSwitchUpdateTheExistingSessionBeforeCompletion() =
        testPlayback {
            stubReports { 204 }
            val listener = createListener { item }
            listener.notify(Player.EVENT_IS_PLAYING_CHANGED)
            runCurrent()

            item = item.copy(subtitleStreamIndex = 7)
            positionMs = 120_000
            listener.notify(Player.EVENT_TRACKS_CHANGED, Player.EVENT_POSITION_DISCONTINUITY)
            runCurrent()
            val seek = calls[1].second as PlaybackProgressInfo
            assertEquals(1_200_000_000L, seek.positionTicks)
            assertEquals(7, seek.subtitleStreamIndex)
            assertEquals(item.playSessionId, seek.playSessionId)

            playbackState = Player.STATE_ENDED
            positionMs = 598_000
            listener.notify(Player.EVENT_PLAYBACK_STATE_CHANGED)
            listener.release()
            runCurrent()
            assertEquals(listOf(START, PROGRESS, PROGRESS, STOP), calls.map { it.first })
            assertEquals(6_000_000_000L, (calls[2].second as PlaybackProgressInfo).positionTicks)
            assertEquals(6_000_000_000L, (calls[3].second as PlaybackStopInfo).positionTicks)
        }

    private fun testPlayback(block: suspend TestScope.() -> Unit) =
        runTest(dispatcher) {
            try {
                block()
            } finally {
                listeners.forEach { it.release() }
                runCurrent()
            }
        }

    private fun createListener(getState: () -> PlaybackItemState) =
        TrackActivityPlaybackListener(player, reports, getState).also { listeners.add(it) }

    private fun TrackActivityPlaybackListener.notify(vararg events: Int) {
        onEvents(player, Player.Events(FlagSet.Builder().addAll(*events).build()))
    }

    private fun stubReports(status: suspend (String) -> Int) {
        coEvery { api.request(HttpMethod.POST, any(), any(), any(), any()) } coAnswers {
            val path = secondArg<String>()
            calls.add(path to arg<Any>(4))
            val responseStatus = status(path)
            if (responseStatus != 204) throw InvalidStatusException(responseStatus)
            RawResponse(byteArrayOf(), responseStatus, emptyMap())
        }
    }

    private companion object {
        const val START = "/Sessions/Playing"
        const val PROGRESS = "/Sessions/Playing/Progress"
        const val STOP = "/Sessions/Playing/Stopped"
    }
}
