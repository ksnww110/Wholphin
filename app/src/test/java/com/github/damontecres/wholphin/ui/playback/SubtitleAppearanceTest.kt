package com.github.damontecres.wholphin.ui.playback

import com.github.damontecres.wholphin.preferences.EdgeStyle
import com.github.damontecres.wholphin.preferences.PlaybackPreferences
import com.github.damontecres.wholphin.preferences.SubtitlePreferences
import com.github.damontecres.wholphin.ui.preferences.subtitle.adjustSubtitleNumber
import com.github.damontecres.wholphin.ui.preferences.subtitle.effectiveOutline
import com.github.damontecres.wholphin.ui.preferences.subtitle.effectiveShadow
import com.github.damontecres.wholphin.ui.preferences.subtitle.effectiveShadowX
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleAppearanceTest {
    @Test
    fun keepsSignedAdjustmentsAndGuardsIntegerOverflow() {
        val limits = Int.MIN_VALUE..Int.MAX_VALUE
        assertEquals(-8, adjustSubtitleNumber(0, -4, 2, limits))
        assertEquals(Int.MIN_VALUE, adjustSubtitleNumber(Int.MIN_VALUE, -10, 2, limits))
        assertEquals(Int.MAX_VALUE, adjustSubtitleNumber(Int.MAX_VALUE, 10, 2, limits))
        val style =
            SubtitlePreferences
                .newBuilder()
                .setVerticalOffset(-132)
                .setFontSizeOffset(-12)
                .setShadowOffsetX(-32)
                .setShadowDistance(-240)
                .build()
        val restored = SubtitlePreferences.parseFrom(style.toByteArray())
        assertEquals(-132, restored.verticalOffset)
        assertEquals(-12, restored.fontSizeOffset)
        assertEquals(-32, restored.effectiveShadowX)
        assertEquals(-240, restored.shadowDistance)
    }

    @Test
    fun interpretsLegacyEdgeStyleAndAllowsOutlineAndShadowTogether() {
        val old = SubtitlePreferences.newBuilder().setEdgeStyle(EdgeStyle.EDGE_SHADOW).build()
        assertTrue(old.effectiveShadow)
        assertFalse(old.effectiveOutline)
        val updated =
            SubtitlePreferences.parseFrom(
                old
                    .toBuilder()
                    .setOutlineEnabled(true)
                    .build()
                    .toByteArray(),
            )
        assertTrue(updated.effectiveShadow)
        assertTrue(updated.effectiveOutline)
    }

    @Test
    fun oldPreferencesKeepAutomaticFallbackAvailable() {
        assertFalse(PlaybackPreferences.parseFrom(byteArrayOf()).disableTranscodeFallback)
        val updated = PlaybackPreferences.newBuilder().setDisableTranscodeFallback(true).build()
        assertTrue(PlaybackPreferences.parseFrom(updated.toByteArray()).disableTranscodeFallback)
    }
}
