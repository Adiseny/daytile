package com.privateplanner.ui

import android.animation.Animator
import android.animation.ObjectAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.util.StateSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.ScrollView
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign

// As the platform has it: after this long without a movement, a finger has stopped.
private const val StoppedMillis = 40L

internal fun roundedRect(colour: Int, radius: Float): GradientDrawable = GradientDrawable().apply {
    setColor(colour)
    cornerRadius = radius
}

// With a line around it, a whole number of pixels thick.
internal fun Context.outlined(colour: Int, outline: Int, radius: Float): GradientDrawable =
    roundedRect(colour, dp(radius)).apply { setStroke(ceil(dp(1f)).toInt(), outline) }

// The platform's ripple answers every change of state, a window gaining focus included,
// with a background animation that has nothing to show unless it is focused or hovered, and
// every step of that animation redraws its view: eight frames after each launch for the
// date heading alone. This one hears only of presses, focus and hover; otherwise it stays
// in the state it was made in, so an idle ripple costs no frames.
private class QuietRipple(colour: ColorStateList, mask: Drawable) : RippleDrawable(colour, null, mask) {
    override fun setState(stateSet: IntArray): Boolean = super.setState(
        if (stateSet.any {
                it == android.R.attr.state_pressed || it == android.R.attr.state_focused || it == android.R.attr.state_hovered
            }
        ) stateSet else StateSet.WILD_CARD
    )
}

// The content colour at Material's pressed opacity. Before Android 9 the platform drew
// ripples at half strength.
internal fun rippleColour(contentColour: Int): ColorStateList =
    ColorStateList.valueOf(withAlpha(contentColour, if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) 0.2f else 0.1f))

// A ripple in the content colour, confined to the mask.
internal fun ripple(contentColour: Int, mask: Drawable): RippleDrawable = QuietRipple(rippleColour(contentColour), mask)

internal fun View.rippleOver(contentColour: Int, radius: Float) {
    foreground = ripple(contentColour, roundedRect(-1, radius))
}

// Lets go of a finger that has stopped where it is. The platform goes by the last movement it
// was told of, however long ago: nothing is sent while a mouse, or a finger, is quite still.
internal open class PlannerScroll(context: Context) : ScrollView(context) {
    private var movedAt = 0L
    protected var stopped = false
        private set
    private var raising: Animator? = null

    init {
        isVerticalScrollBarEnabled = false
    }

    // Up to there, or to the end where that comes first. The platform's own smooth scroll, asked
    // twice within a quarter of a second, jumps.
    fun raiseTo(y: Int) {
        val to = min(y, getChildAt(0).height - height)
        raising?.cancel()
        if (to <= scrollY) return
        raising = ObjectAnimator.ofInt(this, "scrollY", to).apply {
            interpolator = DecelerateInterpolator()
            start()
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        raising?.cancel()
        stopped = event.eventTime - movedAt > StoppedMillis
        if (event.actionMasked != MotionEvent.ACTION_UP) movedAt = event.eventTime
        return super.dispatchTouchEvent(event)
    }

    override fun fling(velocityY: Int) {
        if (!stopped) super.fling(velocityY)
    }
}

// Children side by side, each centred in the height. Those of no width share what the others
// leave, to the pixel; with none, the run is centred as a whole. An odd pixel goes after
// rather than before: the platform's own layouts round the other way, which would move text
// by a pixel.
internal open class Flow(context: Context) : ViewGroup(context) {
    // `before` is the space to its left.
    class Cell(width: Int = WRAP_CONTENT, height: Int = WRAP_CONTENT, val before: Int = 0) : LayoutParams(width, height)

    override fun generateDefaultLayoutParams(): LayoutParams = Cell()

    private fun before(child: View): Int = (child.layoutParams as Cell).before

    // Answers the height the child takes.
    private fun measure(child: View, widthSpec: Int, heightSpec: Int): Int {
        child.measure(widthSpec, getChildMeasureSpec(heightSpec, paddingTop + paddingBottom, child.layoutParams.height))
        return child.measuredHeight
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        var used = paddingLeft + paddingRight
        var tallest = 0
        var sharing = 0
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            used += before(child)
            if (child.layoutParams.width == 0) sharing++ else {
                tallest = max(tallest, measure(child, getChildMeasureSpec(widthSpec, used, child.layoutParams.width), heightSpec))
                used += child.measuredWidth
            }
        }
        if (sharing > 0) {
            val left = max(MeasureSpec.getSize(widthSpec) - used, 0)
            val share = Math.round(left / sharing.toFloat())
            var over = left - share * sharing
            for (index in 0 until childCount) {
                val child = getChildAt(index)
                if (child.layoutParams.width != 0) continue
                val width = max(share + over.sign, 0)
                over -= over.sign
                tallest = max(tallest, measure(child, MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), heightSpec))
            }
            used = MeasureSpec.getSize(widthSpec)
        }
        setMeasuredDimension(
            resolveSize(max(used, suggestedMinimumWidth), widthSpec),
            resolveSize(max(tallest + paddingTop + paddingBottom, suggestedMinimumHeight), heightSpec)
        )
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        var spare = right - left - paddingLeft - paddingRight
        for (index in 0 until childCount) spare -= before(getChildAt(index)) + getChildAt(index).measuredWidth
        var x = paddingLeft + Math.round(max(spare, 0) / 2f)
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            x += before(child)
            val y = paddingTop + Math.round((bottom - top - paddingTop - paddingBottom - child.measuredHeight) / 2f)
            child.layout(x, y, x + child.measuredWidth, y + child.measuredHeight)
            x += child.measuredWidth
        }
    }
}

// Material's button: a pill at least 58dp wide inside a slot at least 48dp tall, which
// takes the touches. `pillHeight` (dp) makes the pill at least that tall.
internal class PlannerButton(
    context: Context,
    contentColour: Int,
    horizontalPadding: Float,
    pillHeight: Float = 40f
) : Flow(context) {
    private val fill = roundedRect(0, context.dp(1000f))

    val pill = Flow(context).apply {
        minimumWidth = context.px(58f)
        minimumHeight = context.px(pillHeight)
        setPadding(context.px(horizontalPadding), context.px(8f), context.px(horizontalPadding), context.px(8f))
        background = fill
        foreground = ripple(contentColour, roundedRect(-1, context.dp(1000f)))
        isDuplicateParentStateEnabled = true
    }

    val label = Label(context, LabelLarge, contentColour, lineBox = true)

    var container: Int = 0
        set(value) {
            if (field == value) return
            field = value
            fill.setColor(value)
        }

    init {
        isClickable = true
        // The pill's ripple shows the focus; the platform's highlight would shade the slot.
        defaultFocusHighlightEnabled = false
        minimumHeight = context.px(48f)
        pill.addView(label)
        addView(pill)
    }

    override fun getAccessibilityClassName(): CharSequence = "android.widget.Button"
}
