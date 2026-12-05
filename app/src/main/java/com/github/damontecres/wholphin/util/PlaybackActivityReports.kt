package com.github.damontecres.wholphin.util

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.exception.InvalidStatusException
import org.jellyfin.sdk.api.client.extensions.playStateApi
import org.jellyfin.sdk.model.api.PlaybackOrder
import org.jellyfin.sdk.model.api.PlaybackProgressInfo
import org.jellyfin.sdk.model.api.PlaybackStartInfo
import org.jellyfin.sdk.model.api.PlaybackStopInfo
import org.jellyfin.sdk.model.api.RepeatMode
import org.jellyfin.sdk.model.extensions.inWholeTicks
import timber.log.Timber
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Sends reports in playback order, including when a new stream replaces a previous session.
 * Enqueue and drain on Main so pending progress can be replaced by a newer snapshot.
 */
internal class PlaybackActivityReports(
    private val api: ApiClient,
) {
    enum class Event { START, PROGRESS, STOP }

    private data class Report(
        val event: Event,
        val snapshot: PlaybackSnapshot,
        val failed: Boolean,
    )

    private val scope = CoroutineScope(WholphinDispatchers.Main)
    private val pending = ArrayDeque<Report>()
    private var worker: Job? = null

    fun enqueue(
        event: Event,
        snapshot: PlaybackSnapshot,
        failed: Boolean = false,
    ) {
        if (event == Event.PROGRESS && pending.lastOrNull()?.event == Event.PROGRESS) {
            pending.removeLast()
        }
        pending.addLast(Report(event, snapshot, failed))
        if (worker?.isActive == true) return
        worker =
            scope.launch {
                while (pending.isNotEmpty()) {
                    send(pending.removeFirst())
                }
            }
    }

    private suspend fun send(report: Report) {
        val (event, snapshot, failed) = report
        val (state, positionMs, canSeek, paused) = snapshot
        val ticks = positionMs.milliseconds.inWholeTicks
        try {
            val reported =
                withTimeoutOrNull(10.seconds) {
                    when (event) {
                        Event.START -> {
                            api.playStateApi.reportPlaybackStart(
                                PlaybackStartInfo(
                                    canSeek = canSeek,
                                    itemId = state.itemId,
                                    mediaSourceId = state.mediaSourceId,
                                    positionTicks = ticks,
                                    isPaused = paused,
                                    isMuted = false,
                                    repeatMode = RepeatMode.REPEAT_NONE,
                                    playbackOrder = PlaybackOrder.DEFAULT,
                                    playMethod = state.playMethod,
                                    audioStreamIndex = state.audioStreamIndex,
                                    subtitleStreamIndex = state.subtitleStreamIndex,
                                    playSessionId = state.playSessionId,
                                    liveStreamId = state.liveStreamId,
                                ),
                            )
                        }

                        Event.PROGRESS -> {
                            api.playStateApi.reportPlaybackProgress(
                                PlaybackProgressInfo(
                                    canSeek = canSeek,
                                    itemId = state.itemId,
                                    mediaSourceId = state.mediaSourceId,
                                    positionTicks = ticks,
                                    isPaused = paused,
                                    isMuted = false,
                                    repeatMode = RepeatMode.REPEAT_NONE,
                                    playbackOrder = PlaybackOrder.DEFAULT,
                                    playMethod = state.playMethod,
                                    audioStreamIndex = state.audioStreamIndex,
                                    subtitleStreamIndex = state.subtitleStreamIndex,
                                    playSessionId = state.playSessionId,
                                    liveStreamId = state.liveStreamId,
                                ),
                            )
                        }

                        Event.STOP -> {
                            api.playStateApi.reportPlaybackStopped(
                                PlaybackStopInfo(
                                    itemId = state.itemId,
                                    failed = failed,
                                    mediaSourceId = state.mediaSourceId,
                                    positionTicks = ticks,
                                    playSessionId = state.playSessionId,
                                    liveStreamId = state.liveStreamId,
                                ),
                            )
                        }
                    }
                }
            if (reported == null) {
                Timber.w("Jellyfin playback report timed out event=%s positionMs=%s", event, positionMs)
            } else {
                Timber.d("Jellyfin playback report sent event=%s positionMs=%s", event, positionMs)
            }
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: Exception) {
            Timber.w(
                "Jellyfin playback report failed event=%s positionMs=%s error=%s status=%s",
                event,
                positionMs,
                failure.javaClass.simpleName,
                (failure as? InvalidStatusException)?.status,
            )
        }
    }
}
