package com.github.damontecres.wholphin.ui.preferences.subtitle

import com.github.damontecres.wholphin.preferences.EdgeStyle
import com.github.damontecres.wholphin.preferences.SubtitlePreferences

internal val SubtitlePreferences.effectiveShadow
    get() = if (hasShadowEnabled()) shadowEnabled else edgeStyle == EdgeStyle.EDGE_SHADOW

internal val SubtitlePreferences.effectiveOutline
    get() = if (hasOutlineEnabled()) outlineEnabled else edgeStyle == EdgeStyle.EDGE_SOLID

internal val SubtitlePreferences.effectiveShadowColor
    get() = if (hasShadowColor()) shadowColor else edgeColor

internal val SubtitlePreferences.effectiveShadowOpacity
    get() = if (hasShadowOpacity()) shadowOpacity else fontOpacity

internal val SubtitlePreferences.effectiveShadowX
    get() = if (hasShadowOffsetX()) shadowOffsetX else 2

internal val SubtitlePreferences.effectiveShadowY
    get() = if (hasShadowOffsetY()) shadowOffsetY else 2

internal val SubtitlePreferences.effectiveShadowRadius
    get() = if (hasShadowRadius()) shadowRadius else 2

internal fun adjustSubtitleNumber(
    value: Int,
    direction: Int,
    step: Int,
    limits: IntRange,
): Int = (value.toLong() + direction.toLong() * step).coerceIn(limits.first.toLong(), limits.last.toLong()).toInt()
