package com.privateplanner.ui

import android.content.Context
import android.graphics.drawable.InsetDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.widget.LinearLayout
import android.widget.Scroller
import com.privateplanner.domain.PlannerBlock
import java.util.Collections
import java.util.function.Consumer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign

// Lengths in dp. A row is its tile and half the space to the next on either side, so a touch
// between two tiles is one of them.
private const val RowHeight = 52f
private const val RowInset = 3f
private const val TileMargin = 14f
private const val TilePadding = 16f
private const val TileRadius = 13f
// Past the first few rows the list leaves this much more of the day in sight, so that an hour
// just put there stands clear of the heading, its title too.
private const val TodoFewRows = 3
private const val TodoDayInSight = HourHeight + 8f

private const val MoveMillis = 180L
private const val LeaveMillis = 120L
private const val SettleMillis = 250
// A tile let go this share of the screen along, or flicked (dp a second), is deleted.
private const val LeaveShare = 0.35f
private const val LeaveSpeed = 600f

// What is still to be done, as tiles on the dimmed day above the text box, the newest first.
// A tap puts one on the day and a swipe to either side deletes it. Few stand just above the
// box; more fill the height there is, from a top that is a limit to the edge of the box, which
// the rest go behind, and which shows that there are some. It always comes to rest on whole
// tiles, flat and outlined as the day's own, with none part way out. Nothing else is drawn: the
// day shows wherever the tiles are not. A tile is made once within a screen of being seen, so a
// long list opens as fast as a short one.
internal class TodoList(
    context: Context,
    private val colours: PlannerPalette,
    private val onPlan: Consumer<PlannerBlock>,
    private val onDelete: Consumer<PlannerBlock>,
    private val onMoved: Runnable
) : PlannerScroll(context) {
    private val rows = LinearLayout(context)
    // How fast a glide starts, where 1 is an even speed all the way. It always slows to a stop.
    private var pace = 0f
    private val glide = Scroller(context) { it * (pace * (1 - it) * (1 - it) + it * (3 - 2 * it)) }
    // What a wheel has turned short of a whole notch.
    private var wheel = 0f
    private var shown: List<PlannerBlock> = Collections.emptyList()
    private var moved = false

    private var downX = 0f
    private var downY = 0f
    private var decided = false
    private var swiped: Row? = null
    private var speed: VelocityTracker? = null

    init {
        overScrollMode = OVER_SCROLL_NEVER
        isFillViewport = true
        rows.orientation = LinearLayout.VERTICAL
        rows.gravity = Gravity.BOTTOM
        addView(rows)
    }

    // One row's height as last laid out: a row that has only just arrived has none of its own.
    private var step = context.px(RowHeight)
    // Where the first row on show stands once at rest.
    val firstTop: Int get() = top + max(rows.getChildAt(0).top - scrollY, 0)

    fun show(todos: List<PlannerBlock>) {
        if (todos === shown) return
        for (index in rows.childCount - 1 downTo 0) {
            val row = rows.getChildAt(index) as Row
            if (row.isLaidOut) row.from = row.top - scrollY + row.translationY
            if (todos.none { it.id == row.todo.id }) rows.removeViewAt(index)
        }
        var index = 0
        while (index < rows.childCount) {
            if ((rows.getChildAt(index) as Row).todo.id != todos[index].id) {
                rows.addView(Row(context, todos[index]), index)
                // A new one is seen where it lands.
                if (index == 0) {
                    glide.abortAnimation()
                    scrollTo(0, 0)
                }
            }
            index++
        }
        moved = shown.isNotEmpty()
        shown = todos
        makeRows()
    }

    private fun makeRows() {
        val near = min((scrollY + resources.displayMetrics.heightPixels) / step + 1, shown.size)
        while (rows.childCount < near) rows.addView(Row(context, shown[rows.childCount]))
    }

    // As many whole rows as the height allows, however few there are to fill them.
    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val first = rows.getChildAt(0)
        first.measure(widthSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        step = first.measuredHeight
        // The space to the box is that between two tiles, so the next one starts at its edge.
        val space = context.px(RowInset)
        rows.setPadding(0, 0, 0, space + (shown.size - rows.childCount) * step)
        val room = MeasureSpec.getSize(heightSpec) - space
        val fit = max(max((room - context.px(TodoDayInSight)) / step, min(room / step, TodoFewRows)), 1)
        super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(fit * step + space, MeasureSpec.EXACTLY))
    }

    // Tiles that a change has moved travel from where they were, and a new one fades in.
    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        post(onMoved)
        if (!moved) return
        moved = false
        for (index in 0 until rows.childCount) {
            val row = rows.getChildAt(index) as Row
            if (row.from.isNaN()) {
                row.alpha = 0f
                row.animate().alpha(1f).duration = MoveMillis
            } else if (row.from != row.top - scrollY + row.translationY) {
                row.translationY = row.from - row.top + scrollY
                row.animate().translationY(0f).duration = MoveMillis
            }
        }
    }

    // --- Touch ----------------------------------------------------------------------

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            downX = event.x
            downY = event.y
            swiped = null
            // A touch on the list as it moves stops it, and is no tap. All but there, it is one.
            decided = !glide.isFinished && abs(glide.finalY - scrollY) > context.px(RowInset)
            if (decided) glide.abortAnimation()
        } else {
            decide(event)
        }
        return super.onInterceptTouchEvent(event) || decided
    }

    // A finger that has gone well further across than down has hold of the row that is, or is
    // on its way to being, where it came down. Any other scrolls, and neither is a tap.
    private fun decide(event: MotionEvent) {
        if (decided || event.actionMasked != MotionEvent.ACTION_MOVE) return
        val dx = abs(event.x - downX)
        val dy = abs(event.y - downY)
        val slop = ViewConfiguration.get(context).scaledTouchSlop
        if (dx * dx + dy * dy <= slop * slop) return
        decided = true
        glide.abortAnimation()
        if (dx <= 2 * dy) return
        swiped = rows.getChildAt((downY.toInt() + scrollY - rows.getChildAt(0).top) / step) as Row?
        speed = VelocityTracker.obtain()
        downX = event.x
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        decide(event)
        val action = event.actionMasked
        val ended = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
        val row = swiped
        if (row == null) {
            // Above the tiles is the dimmed day, which closes the sheet.
            if (action == MotionEvent.ACTION_DOWN && event.y < firstTop - top) return false
            val taken = rows.height == height || super.onTouchEvent(event)
            if (ended && glide.isFinished) settle(0)
            return taken
        }
        val tracker = speed ?: return true
        tracker.addMovement(event)
        val dx = event.x - downX
        if (!ended) {
            row.translationX = dx
            row.alpha = 1f - min(abs(dx) / width, 1f)
            return true
        }
        tracker.computeCurrentVelocity(1000)
        val flicked = !stopped && abs(tracker.xVelocity) > context.dp(LeaveSpeed) && tracker.xVelocity.sign == dx.sign
        tracker.recycle()
        speed = null
        if (action == MotionEvent.ACTION_UP && (flicked || abs(dx) > width * LeaveShare)) {
            row.animate().translationX(dx.sign * width).alpha(0f).setDuration(LeaveMillis).withEndAction { onDelete.accept(row.todo) }
        } else {
            row.animate().translationX(0f).alpha(1f).duration = MoveMillis
        }
        return true
    }

    override fun fling(velocityY: Int) = settle(if (stopped) 0 else velocityY)

    // Let go, it stops at the whole row nearest to where the platform's own fling would.
    private fun settle(velocity: Int) {
        glide.fling(0, scrollY, 0, velocity, 0, 0, Int.MIN_VALUE, Int.MAX_VALUE)
        glideTo(glide.finalY, velocity, max(glide.duration, SettleMillis))
    }

    // To the whole row nearest there in one movement, which starts at the speed it is let go
    // at (px a second) and slows to a stop.
    private fun glideTo(y: Int, velocity: Int, longest: Int) {
        val by = max(min(Math.round(y / step.toFloat()) * step, rows.height - height), 0) - scrollY
        val slowing = 3000f * by / velocity
        val millis = if (slowing > 0) min(slowing, longest.toFloat()) else longest.toFloat()
        pace = velocity * millis / 1000 / by
        glide.startScroll(0, scrollY, 0, by, millis.toInt())
        postInvalidateOnAnimation()
    }

    // A notch of a mouse's wheel is a row, and the day behind never turns with it.
    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.actionMasked != MotionEvent.ACTION_SCROLL) return super.onGenericMotionEvent(event)
        wheel -= event.getAxisValue(MotionEvent.AXIS_VSCROLL)
        val by = wheel.toInt() * step
        wheel %= 1f
        if (by != 0) glideTo((if (glide.isFinished) scrollY else glide.finalY) + by, by * 3000 / SettleMillis, SettleMillis)
        return true
    }

    override fun onScrollChanged(left: Int, top: Int, oldLeft: Int, oldTop: Int) {
        super.onScrollChanged(left, top, oldLeft, oldTop)
        makeRows()
        onMoved.run()
    }

    override fun computeScroll() {
        if (glide.computeScrollOffset()) {
            scrollTo(0, glide.currY)
            postInvalidateOnAnimation()
        } else {
            super.computeScroll()
        }
    }

    private inner class Row(context: Context, val todo: PlannerBlock) :
        Label(context, TodoText, colours.PrimaryText, maxLines = 1, ellipsis = true) {
        // Where it stood before a change to the list, or nowhere.
        var from = Float.NaN

        init {
            val margin = context.px(TileMargin)
            val inset = context.px(RowInset)
            fun tile(colour: Int, outline: Int) = InsetDrawable(
                context.outlined(colour, outline, TileRadius), margin, inset, margin, inset
            )
            text = todo.title
            minimumHeight = context.px(RowHeight)
            background = tile(todoTile(colours), withAlpha(colours.PrimaryText, 0.30f))
            foreground = ripple(colours.PrimaryText, tile(-1, -1))
            val side = margin + context.px(TilePadding)
            setPadding(side, context.px(10f), side, context.px(10f))
            setOnClickListener { onPlan.accept(todo) }
        }

        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            info.addAction(AccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, "Add to the day"))
            info.addAction(AccessibilityAction(DeleteAction, "Delete"))
        }

        override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
            if (action != DeleteAction) return super.performAccessibilityAction(action, arguments)
            onDelete.accept(todo)
            return true
        }
    }
}
