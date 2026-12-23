package com.privateplanner.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Bundle
import android.text.TextPaint
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import com.privateplanner.domain.BlockLayout
import com.privateplanner.domain.PlannerBlock
import com.privateplanner.domain.TimeSnapper
import com.privateplanner.domain.blockBackgroundArgb
import java.time.LocalDate
import java.time.format.TextStyle
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

// What the week and its blocks need from the screen around them. A day is named by its
// place in the week on show, Monday 0.
internal interface WeekHost : TileHost {
    val weekScrollPx: Int
    fun dayName(day: Int): String
    fun onDayOpen(day: Int)
    fun onShowDay()
    fun onEmptyTimeTap(day: Int, minutes: Int)
}

// The colour of the band a minute of the day lies in: the colour a block starting then
// takes, as a wash over the paper.
internal fun bandColour(minutes: Int, paper: Int): Int =
    compositeOnPaper(withAlpha(blockBackgroundArgb(minutes, 0), WeekBandAlpha), paper)

// Where the seven days stand across a width, in pixels: the margin for the hours, then
// columns of one width with one gap between each.
internal class WeekColumns(private val density: Float, private val labelWidth: Int) {
    var gutter = 0
        private set
    var column = 0
        private set
    var gap = 0
        private set

    fun fit(width: Int) {
        gap = Math.round(WeekDayGap * density)
        // Room for the widest hour label at any font scale.
        gutter = max(Math.round(WeekGutter * density), labelWidth + Math.round(10f * density))
        column = max((width - gutter - Math.round(WeekEndPadding * density) - 6 * gap) / 7, 1)
    }

    fun left(day: Int): Int = gutter + day * (column + gap)

    // The day whose column, or the gap before it, a point is in; -1 in the margin.
    fun dayAt(x: Float): Int = if (x < gutter - gap) -1 else
        ((x - gutter + gap / 2f) / (column + gap)).toInt().coerceAtLeast(0).coerceAtMost(6)
}

// The week: seven days side by side down one day's hours. Each day is a stack of bands
// three hours tall, in the colour blocks take in those hours, with its blocks as views
// over them and no line anywhere. It is as tall as the day and sits in a scroll view, as
// the day does; scrolling draws nothing again. A week is a page of its own: its bands,
// its blocks and the current time's line move as one thing when the week changes, with
// the next week's page beside it, and only the margin of hours stays where it is.
internal class WeekView(context: Context, private val host: WeekHost) : PagePair<WeekView.Page>(context) {
    private val density = resources.displayMetrics.density
    private val labels = Hours(gridPaint(11f, 600), WeekBandHours * 60)
    val columns = WeekColumns(density, labels.widest)
    override val margin: Int get() = columns.gutter - columns.gap
    // The titles' text, lighter on a short tile.
    private val titles = arrayOf(gridPaint(10f, 500), gridPaint(10f, 600))
    private val bands = IntArray(24 / WeekBandHours)
    private var bandPaper = 0
    private val clip = Rect(0, 0, Unbounded, Unbounded)

    // Where the day begins beneath the heading and how tall an hour is, both given by the
    // screen: from the first hour to midnight fills what the heading leaves, where an
    // hour can then be tall enough.
    var topPx = 0
        private set
    var hourPx = WeekMinHourHeight * density
        private set
    private var bottomPx = 0

    // The tile being moved, if one is.
    var active: WeekTile? = null

    // Today's place in the week on show, or -1 on another week.
    var today: Int
        get() = page.today
        set(value) {
            page.today = value
        }

    var minute = 0
        set(value) {
            if (field == value) return
            field = value
            if (page.today >= 0) page.invalidate()
            if (paired && other.today >= 0) other.invalidate()
        }

    init {
        setWillNotDraw(false)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        contentDescription = "Week timeline"
    }

    override fun create() = Page(context)

    fun setFrame(top: Int, bottom: Int, viewport: Int) {
        val hour = max(WeekMinHourHeight * density, (viewport - top - bottom - 3f * density) / (24 - WeekFirstHour))
        if (top == topPx && bottom == bottomPx && hour == hourPx) return
        topPx = top
        bottomPx = bottom
        hourPx = hour
        scrolled()
        requestLayout()
        invalidate()
    }

    // Text that stands in the grid, an hour's label or a block's title, follows the
    // system's text size down and not up. Seven columns on a screen hold a short word to
    // a line at the size given and less at any larger, and wider labels would only narrow
    // them: the day, a pinch away, is where a title is as large as is asked for.
    private fun gridPaint(size: Float, weight: Int): TextPaint =
        context.textPaint(size, weight).also { it.textSize = min(it.textSize, size * density) }

    fun titlePaint(tall: Boolean): TextPaint = titles[if (tall) 1 else 0]

    fun paletteChanged() {
        invalidate()
        page.repaint()
        other.repaint()
    }

    // One day of the week on show.
    fun setDay(day: Int, blocks: List<PlannerBlock>) = page.setDay(day, blocks)

    // The week is drawn from beneath its dates down and nowhere above: the heading and the
    // dates stand on the bare paper, at rest and while the week comes and goes. The margin
    // reaches half a label higher, for the label of the hour it opens at.
    fun scrolled() {
        clip.top = host.weekScrollPx + topPx
        page.clipBounds = clip
        other.clipBounds = clip
        clip.top -= Math.round(7f * density)
        clipBounds = clip
        page.scrolled()
        if (paired) other.scrolled()
    }

    fun cancelGesture() = page.cancelGesture()

    fun openOther(days: Array<List<PlannerBlock>>, today: Int) {
        showOther()
        other.today = today
        for (day in 0..6) other.setDay(day, days[day])
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthSpec), topPx + Math.round(24 * hourPx) + bottomPx + Math.round(3f * density))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        columns.fit(right - left)
        super.onLayout(changed, left, top, right, bottom)
    }

    // A tile within its day's column, beside whatever overlaps it, a pixel short of the
    // block that follows it. Every length is rounded to pixels on its own.
    fun place(tile: WeekTile) {
        val block = tile.block
        val count = max(tile.columns.columnCount, 1)
        val inset = Math.round(WeekTileInset * density)
        val between = Math.round(WeekTileGap * density)
        val width = max((columns.column - 2 * inset - (count - 1) * between) / count, 1)
        val x = columns.left(tile.day) + inset + tile.columns.columnIndex * (width + between)
        val y = topPx + Math.round(block.startMinutes / 60f * hourPx)
        val height = max(Math.round(tile.displayedDurationMinutes / 60f * hourPx) - Math.round(density), Math.round(3f * density))
        tile.layout(x, y, x + width, y + height)
    }

    // The margin alone: a label where the colour of the bands changes, and a tick for each
    // hour between.
    override fun onDraw(canvas: Canvas) {
        val colours = host.palette
        TilePaint.strokeWidth = GridStrokeWidth * density
        TilePaint.color = colours.HourLine
        val labelRight = columns.gutter - 8f * density
        for (hour in 0 until 24) {
            val y = Math.round(topPx + hour * hourPx).toFloat()
            if (hour % WeekBandHours != 0) {
                canvas.drawLine(labelRight, y, columns.gutter - 3f * density, y, TilePaint)
            } else {
                labels.draw(canvas, hour / WeekBandHours, labelRight, max(y, topPx + labels.halfHeight), colours.TimeText)
            }
        }
    }

    // The quarter hour a height lies in.
    private fun minutesAt(y: Float): Int =
        ((y - topPx) / hourPx * 60).toInt().coerceAtLeast(0).coerceAtMost(TimeSnapper.MinutesPerDay - 1) /
            WeekSnapMinutes * WeekSnapMinutes

    // A tap that no block took is on empty time. A scroll or a week swipe takes the
    // gesture away before it lifts.
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_UP && event.y >= topPx) {
            val day = columns.dayAt(event.x)
            if (day >= 0) host.onEmptyTimeTap(day, minutesAt(event.y))
        }
        return true
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.addAction(AccessibilityAction(WeekAction, "Show day"))
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        if (action != WeekAction) return super.performAccessibilityAction(action, arguments)
        host.onShowDay()
        return true
    }

    // One week: its seven columns of bands, its blocks over them and, where today is in
    // it, the current time's line.
    inner class Page(context: Context) : TilePage<WeekTile>(context, 7) {
        override fun create(block: PlannerBlock, columns: BlockLayout, day: Int) =
            WeekTile(context, host, this@WeekView, block, columns, day)

        override fun place(tile: WeekTile) = this@WeekView.place(tile)

        override fun held(id: Long) = active?.block?.id == id

        // Nothing is drawn behind the heading. The first visible task is at
        // scrollY + topPx, with topPx also being the grid's midnight.
        override fun setDay(day: Int, blocks: List<PlannerBlock>) {
            val viewport = host.visibleBottomPx.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
            show(day, blocks, host.weekScrollPx, max(viewport - topPx, 0), hourPx)
        }

        // Today's place in this week, or -1.
        var today = -1
            set(value) {
                if (field == value) return
                field = value
                invalidate()
            }

        init {
            setWillNotDraw(false)
        }

        // The current time's line and the dot it starts from, across today's column and over
        // its blocks, carried ones too.
        override fun dispatchDraw(canvas: Canvas) {
            super.dispatchDraw(canvas)
            if (today < 0) return
            val x = columns.left(today).toFloat()
            val y = topPx + Math.round(minute / 60f * hourPx).toFloat()
            canvas.nowLine(x, y, x + columns.column, 3.5f * density, density, host.palette.Delete)
        }

        // A pixel of paper above and below each band keeps one from the next.
        override fun onDraw(canvas: Canvas) {
            val paper = host.palette.Paper
            if (bandPaper != paper) {
                bandPaper = paper
                for (band in bands.indices) bands[band] = bandColour(band * WeekBandHours * 60, paper)
            }
            val radius = WeekBandRadius * density
            val bandHeight = WeekBandHours * hourPx
            for (day in 0..6) {
                val left = columns.left(day).toFloat()
                for (band in bands.indices) {
                    canvas.box(
                        left, Math.round(topPx + band * bandHeight) + density, left + columns.column,
                        Math.round(topPx + (band + 1) * bandHeight) - density, radius, bands[band]
                    )
                }
            }
        }
    }
}

// One block of the week: its tile, which is all of it there is to touch. A tap opens its
// actions, a hold moves it, to another time or to another day, and a hold on its lower
// edge lengthens or shortens it.
internal class WeekTile(
    context: Context,
    override val host: WeekHost,
    private val week: WeekView,
    block: PlannerBlock,
    columns: BlockLayout,
    val day: Int
) : BlockTile(context, block, columns) {
    override val spokenDay: String get() = host.dayName(day)
    override val step: Int get() = WeekSnapMinutes

    var title: TextBlock? = null
        private set
    private var titleY = 0

    override fun place() = week.place(this)

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        contentStale = true
    }

    // The title alone, in as many lines as the tile is tall: the time is read from the
    // margin. A tile too short for a line, or too narrow for a few letters as one of two
    // side by side is, is its colour.
    private fun layOut() {
        contentStale = false
        val paint = week.titlePaint(height >= 48f * density)
        val line = ceil(paint.textSize * 1.2f).toInt()
        val inset = Math.round(WeekTitleInset * density)
        val lines = height / line
        val text = if (lines > 0 && width - 2 * inset >= paint.textSize * 2.4f) {
            textBlock(
                block.title, paint, line.toFloat(), width - 2 * inset, maxLines = lines,
                ellipsis = true, maxHeight = height, fill = true, hyphenate = true
            ).takeIf { it.height > 0 }
        } else null
        title = text
        // Short tiles centre a line; taller ones leave the title at the top.
        titleY = if (text?.maxLines == 1) (height - text.height) / 2 else min(inset, max((height - (text?.height ?: 0)) / 2, 0))
    }

    // In one pass and in this order: fill, title, handle, border, as the day's tiles are
    // drawn. The handle is there only while the lower edge is held: at this size one on
    // every tile would be half the week's ink.
    override fun onDraw(canvas: Canvas) {
        if (contentStale) layOut()
        val moving = phase == Moving
        val ink = tileInkFor(host.palette)
        val w = width.toFloat()
        val h = height.toFloat()
        val radius = min(WeekTileRadius * density, min(w, h) / 2f)
        fill(canvas, w, h, radius, moving)
        title?.draw(canvas, Math.round(WeekTitleInset * density).toFloat(), titleY.toFloat(), ink)
        if (phase == Resizing) {
            // Mark the lower border, leaving exactly the same room for text while held.
            val handleHeight = min(density, h / 3f)
            handle(canvas, w, h - handleHeight, min(WeekHandleWidth * density, w / 2f), handleHeight, ink)
        }
        border(canvas, w, h, radius, ink, moving)
    }

    // --- Gestures -------------------------------------------------------------------

    private var lastDay = 0
    private var savableDay = 0

    override fun tap() = host.onBlockTap(block)

    // The hold has lasted: the tile is its own timer for it.
    override fun run() {
        if (phase != Pending) return
        if (outsideHold()) return finish(cancelled = true)
        parent.requestDisallowInterceptTouchEvent(true)
        initialScroll = host.weekScrollPx
        initialPointerViewportY = top - initialScroll + downY
        week.active = this
        translationZ = 2f
        // The week's hours are shorter than the day's, so its edges scroll as much slower.
        var speed = week.hourPx / (HourHeight * density)
        if (downY >= height - min(WeekResizeEdge * density, height * 0.4f)) {
            // By its lower edge: nothing lifts and nothing buzzes, as on the day.
            phase = Resizing
            lastSnapped = block.durationMinutes
            lastSavable = lastSnapped
            speed *= ResizeScrollSpeed
        } else {
            host.haptic(HapticFeedbackConstants.LONG_PRESS)
            phase = Moving
            lastDay = day
            lastSnapped = block.startMinutes
            savableDay = day
            lastSavable = block.startMinutes
        }
        invalidate()
        autoScroll = EdgeAutoScroll(host, density, this, speed)
    }

    // The tile stands on the day its middle is over and at the quarter hour its drag has
    // reached, keeping the minutes it began with.
    override fun moveTo() {
        val hourPx = week.hourPx
        val steps = Math.round((totalDy + host.weekScrollPx - initialScroll) / hourPx * 60 / WeekSnapMinutes)
        val start = TimeSnapper.clampStart(block.startMinutes + steps * WeekSnapMinutes, block.durationMinutes)
        val to = week.columns.dayAt(left + width / 2f + totalDx).coerceAtLeast(0)
        if (to == lastDay && start == lastSnapped) return
        translationX = ((to - day) * (week.columns.column + week.columns.gap)).toFloat()
        translationY = (start - block.startMinutes) / 60f * hourPx
        lastDay = to
        lastSnapped = start
        if (ticks(dateOn(to), start, block.durationMinutes)) {
            savableDay = to
            lastSavable = start
        }
    }

    private fun dateOn(to: Int): LocalDate = block.date.plusDays((to - day).toLong())

    // The edge follows the drag a quarter hour at a time from the length the block began
    // with.
    override fun resizeTo() {
        val steps = Math.round((totalDy + host.weekScrollPx - initialScroll) / week.hourPx * 60 / WeekSnapMinutes)
        val duration = TimeSnapper.clampDuration(block.startMinutes, block.durationMinutes + steps * WeekSnapMinutes)
        if (duration == lastSnapped) return
        lastSnapped = duration
        week.place(this)
        descriptionChanged()
        if (ticks(block.date, block.startMinutes, duration)) lastSavable = duration
    }

    override fun dropped(was: Int, cancelled: Boolean) {
        week.active = null
        translationX = 0f
        translationY = 0f
        translationZ = 0f
        invalidate()
        if (was == Resizing) {
            // As it is stored again, until the screen is told otherwise.
            week.place(this)
            descriptionChanged()
            if (!cancelled && lastSavable != block.durationMinutes) host.onBlockResize(block, lastSavable)
        } else if (!cancelled && (savableDay != day || lastSavable != block.startMinutes)) {
            host.onBlockMove(block, dateOn(savableDay), lastSavable)
        }
    }
}

// The week's seven days beneath the heading: a weekday over its date, each above its
// column, on the bare paper: the week is not drawn behind them. A tap opens the day. Like the
// week's page, a week's dates are a row of their own that travels with it when the week
// changes, the next week's row beside it.
internal class WeekDays(context: Context, private val host: WeekHost, private val columns: WeekColumns) :
    PagePair<WeekDays.Row>(context) {
    override val margin: Int get() = columns.gutter - columns.gap
    private val density = resources.displayMetrics.density
    private val namePaint = context.textPaint(12f, 600)
    private val numbers = DayNumbers(context.textPaint(20f, 600))
    private val nameLine = Math.round(context.sp(15f))
    private val dateLine = Math.round(context.sp(24f))

    // Where the heading ends and the days begin.
    var topPx = 0
        set(value) {
            if (field == value) return
            field = value
            requestLayout()
        }

    // The bottom edge, which the week scrolls beneath and its first hour opens against.
    val solidBottom: Int get() = topPx + Math.round(3f * density) + nameLine + dateLine + Math.round(11f * density)

    override fun create() = Row(context)

    // The week on show: its Monday, and today's place in it or -1.
    fun show(monday: LocalDate, today: Int) = page.bind(monday, today)

    fun openOther(monday: LocalDate, today: Int) {
        showOther()
        other.bind(monday, today)
    }

    // Each step redraws the days in its colours; only a flip of light and dark changes the ink
    // their ripples are made in.
    fun paletteChanged(flipped: Boolean) {
        page.repaint(flipped)
        other.repaint(flipped)
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthSpec), solidBottom)
    }

    // One week's seven dates.
    inner class Row(context: Context) : ViewGroup(context) {
        private var monday: LocalDate? = null
        private var today = -1

        fun bind(monday: LocalDate, today: Int) {
            if (monday == this.monday && today == this.today) return
            this.monday = monday
            this.today = today
            val locale = resources.configuration.locales[0]
            for (day in 0..6) {
                val date = monday.plusDays(day.toLong())
                val head = getChildAt(day) as Head? ?: Head(context, day, date.dayOfWeek.getDisplayName(TextStyle.SHORT, locale))
                    .also {
                        addView(it)
                        place(it, day)
                    }
                head.bind(date.dayOfMonth.toString(), date.format(dateFormatter(FullDate, locale)), day == today)
            }
        }

        fun repaint(flipped: Boolean) {
            for (day in 0 until childCount) {
                val head = getChildAt(day)
                if (flipped) head.rippleOver(host.palette.PrimaryText, 8f * density)
                head.invalidate()
            }
        }

        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
            for (day in 0 until childCount) place(getChildAt(day), day)
        }

        // A row may already have its final size when its dates are first requested.
        private fun place(head: View, day: Int) {
            val y = topPx + Math.round(3f * density)
            val x = columns.left(day)
            head.layout(x, y, x + columns.column, y + nameLine + dateLine)
        }
    }

    // One day's weekday and date, which open it.
    private inner class Head(context: Context, day: Int, weekday: String) : View(context) {
        private val name = textBlock(weekday, namePaint, 0f, Unbounded)
        private var date = ""
        private var today = false

        init {
            isClickable = true
            // Its own ripple shows the focus, as the heading's does.
            defaultFocusHighlightEnabled = false
            rippleOver(host.palette.PrimaryText, 8f * density)
            setOnClickListener { host.onDayOpen(day) }
        }

        fun bind(date: String, spoken: String, today: Boolean) {
            this.today = today
            this.date = date
            contentDescription = if (today) "Open today, $spoken" else "Open $spoken"
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val colours = host.palette
            name.draw(
                canvas, Math.round((width - name.width) / 2f).toFloat(), Math.round((nameLine - name.height) / 2f).toFloat(),
                if (today) colours.Delete else colours.MutedText
            )
            numbers.draw(canvas, date, width, nameLine, dateLine, if (today) colours.Delete else colours.TimeText)
        }

        override fun getAccessibilityClassName(): CharSequence = "android.widget.Button"
    }
}
