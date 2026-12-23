package com.privateplanner.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

// A text style in one number: its size and line height in sp and its weight in hundreds, a
// byte each. HeadlineMedium and BodySmall are the timeline heading's title and date line,
// LabelLarge a button's label, MessageText a snackbar's and ChevronText the date sheet's arrows.
internal const val HeadlineMedium = 22 shl 16 or (27 shl 8) or 6
internal const val TitleMedium = 18 shl 16 or (24 shl 8) or 6
internal const val BodyMedium = 14 shl 16 or (18 shl 8) or 4
internal const val TodoText = 16 shl 16 or (20 shl 8) or 6
internal const val BodySmall = 12 shl 16 or (15 shl 8) or 4
internal const val LabelLarge = 15 shl 16 or (20 shl 8) or 6
internal const val MessageText = 14 shl 16 or (18 shl 8) or 6
internal const val ChevronText = 28 shl 16 or (22 shl 8) or 4

internal fun Context.dp(value: Float): Float = value * resources.displayMetrics.density

internal fun Context.px(value: Float): Int = Math.round(value * resources.displayMetrics.density)

internal fun Context.sp(value: Float): Float =
    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics)

private val Typefaces = arrayOfNulls<Typeface>(10)

// The system sans serif at a weight; before Android 9 only regular and bold exist.
internal fun typeface(weight: Int): Typeface = Typefaces[weight / 100] ?: (
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        Typeface.create(Typeface.create("sans-serif", Typeface.NORMAL), weight, false)
    } else {
        Typeface.create("sans-serif", if (weight >= 600) Typeface.BOLD else Typeface.NORMAL)
    }
    ).also { Typefaces[weight / 100] = it }

// Its colour is set by whoever draws with it.
internal fun Context.textPaint(size: Float, weight: Int): TextPaint =
    TextPaint(Paint.ANTI_ALIAS_FLAG).also {
        it.density = resources.displayMetrics.density
        it.textSize = sp(size)
        it.typeface = typeface(weight)
        it.hinting = Paint.HINTING_ON
    }

internal fun Context.textPaint(style: Int): TextPaint = textPaint((style ushr 16).toFloat(), (style and 0xFF) * 100)

// Laid-out text and where it draws within its own box.
internal class TextBlock(private val layout: StaticLayout, private val top: Int, val width: Int, val height: Int, val maxLines: Int) {
    private val clipped = layout.height + top > height

    fun draw(canvas: Canvas, x: Float, y: Float, colour: Int, scale: Float = 1f) {
        if (height == 0) return
        layout.paint.color = colour
        canvas.save()
        canvas.translate(x, y)
        if (scale != 1f) canvas.scale(scale, scale)
        if (clipped) canvas.clipRect(0, 0, width, height)
        if (top != 0) canvas.translate(0f, top.toFloat())
        layout.draw(canvas)
        canvas.restore()
    }
}

internal const val Unbounded = 1 shl 24

// Text as wide as it needs up to maxWidth (or exactly maxWidth when fill is set), cut to
// complete lines that fit maxHeight, with an ellipsis where asked. Zero height if none fit.
// With a line height every line is that tall and the text centred in it, whatever its script.
// A line shorter than the font would cut its glyphs, so the block grows by the difference.
internal fun textBlock(
    text: String,
    paint: TextPaint,
    lineHeight: Float,
    maxWidth: Int,
    maxLines: Int = Int.MAX_VALUE,
    ellipsis: Boolean = false,
    maxHeight: Int = Unbounded,
    fill: Boolean = false,
    centred: Boolean = false,
    // A word too long for its line is divided at a syllable, with a hyphen.
    hyphenate: Boolean = false
): TextBlock {
    val natural = paint.fontMetricsInt.run { descent - ascent }
    val line = if (lineHeight > 0f) ceil(lineHeight).toInt() else natural
    val slack = line - natural
    val lines = max(min(maxLines, (maxHeight + min(slack, 0)) / line), 1)
    val available = max(maxWidth, 0)
    val width = if (fill) available else min(ceil(Layout.getDesiredWidth(text, paint)).toInt(), available)
    val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
        .setAlignment(if (centred) Layout.Alignment.ALIGN_CENTER else Layout.Alignment.ALIGN_NORMAL)
        .setIncludePad(false)
        .setLineSpacing(slack.toFloat(), 1f)
        .setMaxLines(lines)
        .setEllipsize(if (ellipsis) TextUtils.TruncateAt.END else null)
        // BREAK_STRATEGY_SIMPLE is the platform builder's default.
        .setHyphenationFrequency(if (hyphenate) Layout.HYPHENATION_FREQUENCY_NORMAL else Layout.HYPHENATION_FREQUENCY_NONE)
        .apply { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) setUseLineSpacingFromFallbacks(lineHeight == 0f) }
        .build()
    val height = layout.height + max(slack, 0)
    return TextBlock(layout, max(slack / 2, 0), width, if (height <= maxHeight) height else 0, lines)
}

// Text in one style. It is as large as its text unless the parent says otherwise, and
// centres the text in any extra height and, where asked, in the width.
internal open class Label(
    context: Context,
    style: Int,
    colour: Int,
    private val maxLines: Int = Int.MAX_VALUE,
    private val ellipsis: Boolean = false,
    private val centred: Boolean = false,
    // Whether every line is the style's line height tall, the text centred in it, or the
    // text keeps its font's own height.
    lineBox: Boolean = false
) : View(context) {
    private val paint = context.textPaint(style)
    private val lineHeight = if (lineBox) context.sp((style ushr 8 and 0xFF).toFloat()) else 0f
    private var block: TextBlock? = null
    private var blockWidth = -1

    var text: String = ""
        set(value) {
            if (field == value) return
            field = value
            block = null
            requestLayout()
            invalidate()
        }

    var colour: Int = colour
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    private fun blockFor(width: Int, fill: Boolean): TextBlock {
        val key = if (fill) width else -width - 1
        return block?.takeIf { blockWidth == key } ?: textBlock(
            text, paint, lineHeight, width, maxLines, ellipsis, fill = fill, centred = centred
        ).also {
            block = it
            blockWidth = key
        }
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val horizontal = paddingLeft + paddingRight
        val exact = MeasureSpec.getMode(widthSpec) == MeasureSpec.EXACTLY
        val available = if (MeasureSpec.getMode(widthSpec) == MeasureSpec.UNSPECIFIED) Unbounded
        else MeasureSpec.getSize(widthSpec) - horizontal
        val laidOut = blockFor(available, fill = exact && centred)
        setMeasuredDimension(
            if (exact) MeasureSpec.getSize(widthSpec) else max(laidOut.width + horizontal, suggestedMinimumWidth),
            resolveSize(max(laidOut.height + paddingTop + paddingBottom, suggestedMinimumHeight), heightSpec)
        )
    }

    override fun onDraw(canvas: Canvas) {
        val laidOut = block ?: return
        val spare = (height - paddingTop - paddingBottom - laidOut.height).coerceAtLeast(0)
        laidOut.draw(canvas, paddingLeft.toFloat(), (paddingTop + Math.round(spare / 2f)).toFloat(), colour)
    }

    override fun getAccessibilityClassName(): CharSequence = "android.widget.TextView"

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.text = text
    }
}
