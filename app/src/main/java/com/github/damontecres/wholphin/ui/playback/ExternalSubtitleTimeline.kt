package com.github.damontecres.wholphin.ui.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.text.Cue
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.text.CuesWithTiming
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser
import java.io.IOException

/** Keeps an independent subtitle track aligned to the existing player's position, including seeks. */
@OptIn(UnstableApi::class)
internal class ExternalSubtitleTimeline private constructor(
    private val groups: List<CuesWithTiming>,
    private val replace: Boolean,
) {
    private val latestEnd =
        LongArray(groups.size).apply {
            var end = 0L
            groups.forEachIndexed { index, group ->
                end = maxOf(end, group.endTimeUs.takeUnless { it == C.TIME_UNSET } ?: Long.MAX_VALUE)
                this[index] = end
            }
        }

    fun cuesAt(positionUs: Long): List<Cue> {
        var low = 0
        var high = groups.size
        while (low < high) {
            val middle = (low + high) / 2
            if (groups[middle].startTimeUs <= positionUs) low = middle + 1 else high = middle
        }
        if (low == 0) return emptyList()
        if (replace) {
            val group = groups[low - 1]
            return if (group.contains(positionUs)) group.cues else emptyList()
        }
        var first = low - 1
        while (first > 0 && latestEnd[first - 1] > positionUs) first--
        return buildList {
            for (index in first until low) {
                val group = groups[index]
                if (group.contains(positionUs)) addAll(group.cues)
            }
        }
    }

    private fun CuesWithTiming.contains(positionUs: Long): Boolean = endTimeUs == C.TIME_UNSET || positionUs < endTimeUs

    companion object {
        fun parse(
            bytes: ByteArray,
            mimeType: String,
        ): ExternalSubtitleTimeline {
            val factory = DefaultSubtitleParserFactory()
            val format = Format.Builder().setSampleMimeType(mimeType).build()
            if (!factory.supportsFormat(format)) throw IOException("Unsupported standalone subtitle format")
            val parser = factory.create(format)
            val groups = mutableListOf<CuesWithTiming>()
            parser.parse(bytes, SubtitleParser.OutputOptions.allCues()) { if (it.startTimeUs != C.TIME_UNSET) groups.add(it) }
            if (groups.none { it.cues.isNotEmpty() }) throw IOException("Subtitle has no timed cues")
            return ExternalSubtitleTimeline(
                groups.sortedBy { it.startTimeUs },
                factory.getCueReplacementBehavior(format) == Format.CUE_REPLACEMENT_BEHAVIOR_REPLACE,
            )
        }
    }
}
