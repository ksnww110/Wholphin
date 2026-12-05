@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package com.github.damontecres.wholphin.ui.preferences.subtitle

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.SpannableString
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.UnderlineSpan
import android.util.TypedValue
import android.view.View
import androidx.media3.common.text.Cue
import com.github.damontecres.wholphin.preferences.BackgroundStyle
import com.github.damontecres.wholphin.preferences.SubtitlePreferences
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.roundToInt

/** Draws Media3 text cues in the window's coordinates, including the letterbox. */
internal class TextSubtitleView(
    context: Context,
) : View(context) {
    private var style = SubtitlePreferences.getDefaultInstance()
    private var cues = emptyList<Cue>()
    private var typeface: Typeface? = null
    private var captions = emptyList<Caption>()
    private val background = Paint(Paint.ANTI_ALIAS_FLAG)

    fun update(
        cues: List<Cue>,
        style: SubtitlePreferences,
        typeface: Typeface?,
    ) {
        if (this.cues == cues && this.style == style && this.typeface == typeface) return
        this.cues = cues
        this.style = style
        this.typeface = typeface
        rebuild()
    }

    override fun onSizeChanged(
        w: Int,
        h: Int,
        oldw: Int,
        oldh: Int,
    ) {
        rebuild()
    }

    private fun rebuild() {
        captions = if (width > 0 && height > 0) cues.mapNotNull(::layoutCue) else emptyList()
        invalidate()
    }

    private fun layoutCue(cue: Cue): Caption? {
        val rawText = cue.text ?: return null
        if (rawText.isEmpty()) return null
        val text = SpannableString(rawText)
        // Keep emphasis from SRT/WebVTT. Color and sizing come from the active subtitle profile.
        text.getSpans(0, text.length, Any::class.java).forEach {
            if (it !is StyleSpan && it !is UnderlineSpan && it !is StrikethroughSpan) text.removeSpan(it)
        }
        val faceStyle = (if (style.fontBold) Typeface.BOLD else 0) or (if (style.fontItalic) Typeface.ITALIC else 0)
        val textSize =
            TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP,
                (style.fontSize.toLong() + style.fontSizeOffset).toFloat(),
                resources.displayMetrics,
            )
        val paint =
            TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
                typeface = Typeface.create(this@TextSubtitleView.typeface ?: Typeface.DEFAULT, faceStyle)
                this.textSize = textSize.coerceIn(1f, maxOf(width, height).toFloat())
                strokeJoin = Paint.Join.ROUND
            }
        val padding = ceil(paint.textSize / 8f)
        val availableWidth = (width - padding * 2).roundToInt().coerceAtLeast(1)
        val lineWidth =
            if (cue.size == Cue.DIMEN_UNSET) {
                min(availableWidth.toFloat(), ceil(Layout.getDesiredWidth(text, paint))).toInt()
            } else {
                (availableWidth * cue.size).roundToInt()
            }
        val layout =
            StaticLayout.Builder
                .obtain(text, 0, text.length, paint, lineWidth.coerceIn(1, availableWidth))
                .setAlignment(cue.textAlignment ?: Layout.Alignment.ALIGN_CENTER)
                .setIncludePad(true)
                .build()
        val x =
            if (cue.position == Cue.DIMEN_UNSET) {
                (width - layout.width) / 2f
            } else {
                (cue.position * width - anchor(layout.width, cue.positionAnchor))
                    .coerceIn(0f, (width - layout.width).toFloat())
            }
        val y =
            when {
                cue.line == Cue.DIMEN_UNSET -> height - layout.height - height * (style.margin / 100f)
                cue.lineType == Cue.LINE_TYPE_FRACTION -> cue.line * height - anchor(layout.height, cue.lineAnchor)
                cue.line < 0 -> height + (cue.line + 1f) * layout.getLineBottom(0) - layout.height
                else -> cue.line * layout.getLineBottom(0)
            } - dp(style.verticalOffset)
        return Caption(layout, paint, x, y, padding)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val shadowOn = style.effectiveShadow
        val outlineOn = style.effectiveOutline
        val shadowColor = combine(style.effectiveShadowColor, style.effectiveShadowOpacity)
        val outlineColor = combine(style.edgeColor, style.fontOpacity)
        val textColor = combine(style.fontColor, style.fontOpacity)
        val blur = dp(style.effectiveShadowRadius).coerceIn(0f, MAX_BLUR_PX)
        val distance = style.shadowDistance.toDouble() / kotlin.math.sqrt(2.0)
        val shadowX = dp(style.effectiveShadowX) + dp(distance)
        val shadowY = dp(style.effectiveShadowY) + dp(distance)
        val outline = (dp(style.edgeThickness) / 2f).coerceIn(0f, maxOf(width, height).toFloat())

        for ((layout, paint, x, y, padding) in captions) {
            val textVisible = intersectsViewport(layout, x, y, maxOf(outline, padding))
            val shadowLeft = x + shadowX
            val shadowTop = y + shadowY
            val shadowVisible =
                shadowOn && Color.alpha(shadowColor) != 0 &&
                    intersectsViewport(layout, shadowLeft, shadowTop, blur * 3)
            if (textVisible) {
                canvas.save()
                canvas.translate(x, y)
                drawBackground(canvas, layout, padding)
                canvas.restore()
            }
            if (shadowVisible) {
                canvas.save()
                canvas.translate(shadowLeft, shadowTop)
                paint.style = Paint.Style.FILL
                if (blur == 0f) {
                    paint.color = shadowColor
                    layout.draw(canvas)
                } else {
                    // Use the shadow's own alpha so transparent fill leaves only the shadow pass.
                    val color = if (Color.alpha(shadowColor) == 255) shadowColor and 0xFEFFFFFF.toInt() else shadowColor
                    paint.color = Color.TRANSPARENT
                    paint.setShadowLayer(blur, 0f, 0f, color)
                    layout.draw(canvas)
                    paint.clearShadowLayer()
                }
                canvas.restore()
            }
            if (textVisible) {
                canvas.save()
                canvas.translate(x, y)
                if (outlineOn && outline > 0f) {
                    paint.color = outlineColor
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = outline
                    layout.draw(canvas)
                }
                paint.color = textColor
                paint.style = Paint.Style.FILL
                layout.draw(canvas)
                canvas.restore()
            }
        }
    }

    private fun intersectsViewport(
        layout: StaticLayout,
        x: Float,
        y: Float,
        padding: Float,
    ): Boolean =
        x - padding <= width && y - padding <= height &&
            x + layout.width + padding >= 0 && y + layout.height + padding >= 0

    private fun drawBackground(
        canvas: Canvas,
        layout: StaticLayout,
        padding: Float,
    ) {
        background.color = combine(style.backgroundColor, style.backgroundOpacity)
        when (style.backgroundStyle) {
            BackgroundStyle.BG_BOXED -> {
                canvas.drawRect(-padding, 0f, layout.width + padding, layout.height.toFloat(), background)
            }

            BackgroundStyle.BG_WRAP -> {
                repeat(layout.lineCount) { line ->
                    canvas.drawRect(
                        layout.getLineLeft(line) - padding,
                        layout.getLineTop(line).toFloat(),
                        layout.getLineRight(line) + padding,
                        layout.getLineBottom(line).toFloat(),
                        background,
                    )
                }
            }

            else -> {
                Unit
            }
        }
    }

    private fun dp(value: Number) = (value.toDouble() * resources.displayMetrics.density).toFloat()

    private data class Caption(
        val layout: StaticLayout,
        val paint: TextPaint,
        val x: Float,
        val y: Float,
        val padding: Float,
    )

    private companion object {
        // Blur affects the size of Skia's glyph masks. Keep the raster allocation bounded.
        const val MAX_BLUR_PX = 128f

        fun anchor(
            size: Int,
            type: Int,
        ): Float =
            when (type) {
                Cue.ANCHOR_TYPE_MIDDLE -> size / 2f
                Cue.ANCHOR_TYPE_END -> size.toFloat()
                else -> 0f
            }

        fun combine(
            color: Int,
            opacity: Int,
        ): Int = (color and 0xFFFFFF) or ((opacity.coerceIn(0, 100) * 255 / 100) shl 24)
    }
}
