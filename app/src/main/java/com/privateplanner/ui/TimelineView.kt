package com.privateplanner.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.Bundle
import android.util.LongSparseArray
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import com.privateplanner.domain.BlockLayout
import com.privateplanner.domain.OverlapLayoutCalculator
import com.privateplanner.domain.PlannerBlock
import com.privateplanner.domain.TimeFormatter
import com.privateplanner.domain.TimeSnapper
import com.privateplanner.domain.sameBlockTimes
import java.util.Arrays
import java.util.Collections
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

// What the day and its blocks need from the screen around them.
internal interface TimelineHost : TileHost {
    val scrollPx: Int
    val viewportHeightPx: Int
    // The bottom of the fade beneath the heading, where pinned titles rest: clear of the tint.
    val headerFadeBottomPx: Int
    // When the day last scrolled, by the clock touches are timed by.
    val lastScrollMillis: Long
    fun onEmptyTimeTap(minutes: Int)
    // Blocks lifted together: whether they have room that many minutes on, to move them
    // there, and that which are lifted has changed.
    fun canShift(ids: LongArray, deltaMinutes: Int): Boolean
    fun onBlocksShift(ids: LongArray, deltaMinutes: Int)
    fun onLiftedChanged()
    fun onShowWeek()
}

// System clock digits have no spans or line breaks. Cache their actual advances
// and font metrics instead of building a paragraph for every time marking.
internal class Hours(private val paint: Paint, step: Int, private val offset: Int = 0) {
    private val labels = Array(1440 / step) { TimeFormatter.time(it * step + offset) }
    private val widths = IntArray(labels.size) { ceil(paint.measureText(labels[it])).toInt() }
    val widest = widths.maxOrNull()!!
    private val metrics = paint.fontMetricsInt
    val halfHeight = (metrics.descent - metrics.ascent) / 2f
    private val baseline = halfHeight - metrics.descent

    fun draw(canvas: Canvas, index: Int, right: Float, centre: Float, colour: Int) {
        paint.color = colour
        canvas.drawText(labels[index], right - widths[index], centre + baseline, paint)
    }

    fun drawGrid(canvas: Canvas, density: Float, first: Int, last: Int, hidden: Int?, colour: Int) {
        val scale = min(1f, (TimelineGutter - 12f) * density / widest)
        val right = (TimelineGutter - 8f) * density / scale
        val hourHeight = HourHeight * density / scale
        canvas.save()
        canvas.scale(scale, scale)
        for (i in first..last) {
            if (hidden == i * 60 + offset) continue
            val centre = if (offset != 0) (i + 0.5f) * hourHeight else max(i * hourHeight, HourLabelHeight * density / (2 * scale))
            draw(canvas, i, right, centre, colour)
        }
        canvas.restore()
    }
}

private class GridLabels(context: Context) {
    val density = context.resources.displayMetrics.density
    val fontScale = context.resources.configuration.fontScale
    val hours = Hours(context.textPaint(16f, 600), 60)
    val halves = Hours(context.textPaint(12f, 600), 60, 30)
}

@Volatile private var preparedGridLabels: GridLabels? = null

internal fun Context.prepareGridLabels() {
    preparedGridLabels = GridLabels(this)
}

private const val HourLabelCollisionMinutes = 14
private const val HalfHourLabelCollisionMinutes = 13

internal fun hiddenGridLabelMinutes(currentTimeMinutes: Int?): Int? {
    val current = currentTimeMinutes ?: return null
    val nearestHalfHour = ((current + 15) / 30) * 30
    if (nearestHalfHour !in 0 until TimeSnapper.MinutesPerDay) return null
    val collisionMinutes = if (nearestHalfHour % 60 == 0) {
        HourLabelCollisionMinutes
    } else {
        HalfHourLabelCollisionMinutes
    }
    return nearestHalfHour.takeIf { abs(current - nearestHalfHour) <= collisionMinutes }
}

internal fun heightForMinutes(minutes: Int): Float = HourHeight * (minutes / 60f)

internal fun centredTouchTop(top: Float, contentHeight: Float): Float {
    val touchHeight = max(contentHeight, MinimumTouchTarget)
    return (top - (touchHeight - contentHeight) / 2).coerceAtLeast(0f).coerceAtMost(max(DayHeight - touchHeight, 0f))
}

private val NoBlocks = LongArray(0)
private val TileLayoutParams = ViewGroup.LayoutParams(0, 0)

// One day's blocks and the tiles there are for them, between two minutes of the day.
internal class TileWindow<T : BlockTile> : LongSparseArray<T>(0) {
    var blocks: List<PlannerBlock> = Collections.emptyList()
    // Each block's BlockLayout, in their order.
    var layouts = IntArray(0)
    var start = 0
    var end = -1

    override fun clear() {
        super.clear()
        blocks = Collections.emptyList()
    }
}

// The blocks of one day, or of a week's seven side by side, as views on a page that moves as one.
internal abstract class TilePage<T : BlockTile>(context: Context, count: Int) : ViewGroup(context) {
    val days = Array(count) { TileWindow<T>() }

    protected abstract fun create(block: PlannerBlock, columns: BlockLayout, day: Int): T
    protected abstract fun place(tile: T)
    protected abstract fun held(id: Long): Boolean

    // A day whose list is the one already shown costs nothing.
    abstract fun setDay(day: Int, blocks: List<PlannerBlock>)

    // Only a crowded day's tiles depend on what is on show.
    fun scrolled() {
        for (day in days.indices) if (days[day].blocks.size > 64) setDay(day, days[day].blocks)
    }

    // A hold in waiting as well as a move under way.
    fun cancelGesture() {
        for (tiles in days) for (index in 0 until tiles.size()) tiles.valueAt(index).cancelGesture()
    }

    fun repaint() {
        invalidate()
        for (tiles in days) for (index in 0 until tiles.size()) tiles.valueAt(index).invalidate()
    }

    fun clear() {
        removeAllViewsInLayout()
        for (tiles in days) tiles.clear()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        for (tiles in days) for (index in 0 until tiles.size()) place(tiles.valueAt(index))
    }

    // A crowded day, more than 64 blocks, has tiles only for what is on show and half an hour
    // either side, renewed at half-hour boundaries. `scroll` and `height` are what is on show.
    protected fun show(day: Int, blocks: List<PlannerBlock>, scroll: Int, height: Int, hourPx: Float) {
        if (blocks.size <= 64) return sync(day, blocks, 0, TimeSnapper.MinutesPerDay)
        val start = (max(scroll, 0) / hourPx * 2).toInt() * 30 - 30
        sync(day, blocks, start, start + ceil(height / hourPx * 60).toInt() + 90)
    }

    // Data edits reconcile by ID. Scrolling skips all blocks already in both
    // windows, including long blocks which began before either window.
    private fun sync(day: Int, blocks: List<PlannerBlock>, start: Int, end: Int) {
        val tiles = days[day]
        val changed = tiles.blocks !== blocks
        if (!changed && start == tiles.start && end == tiles.end) return
        if (changed) {
            if (!sameBlockTimes(tiles.blocks, blocks)) tiles.layouts = OverlapLayoutCalculator.calculate(blocks)
            tiles.blocks = blocks
        }
        var added = false
        val empty = tiles.size() == 0
        var position = -1
        for (index in blocks.indices) {
            val block = blocks[index]
            if (block.startMinutes > end || block.endMinutes < start) {
                if (!changed || !held(block.id)) continue
            }
            position++
            if (!changed && block.startMinutes <= tiles.end && block.endMinutes >= tiles.start) continue
            val tile = if (empty) null else tiles[block.id]
            if (tile != null) {
                tile.retained = changed
                if (changed) tile.bind(block, BlockLayout(tiles.layouts[index]))
            } else {
                val child = create(block, BlockLayout(tiles.layouts[index]), day)
                child.retained = !empty && changed
                tiles.put(block.id, child)
                // Adjacent day tiles can share a pixel after rounding. Insert
                // earlier arrivals in time order so the same edge wins either way.
                val at = if (days.size == 1 && !changed && start < tiles.start) position else -1
                addViewInLayout(child, at, TileLayoutParams, true)
                if (width != 0) place(child)
                added = true
            }
        }
        tiles.start = start
        tiles.end = end
        // valueAt compacts on the first access after a deletion. Defer all
        // deletions so that even a large jump only compacts the array once.
        var stale: ArrayList<T>? = null
        if (!empty) for (index in 0 until tiles.size()) {
            val tile = tiles.valueAt(index)
            val block = tile.block
            if (tile.retained) tile.retained = false
            else if (changed || ((block.startMinutes > end || block.endMinutes < start) && !held(block.id))) {
                (stale ?: ArrayList<T>().also { stale = it }).add(tile)
            }
        }
        if (stale != null) for (tile in stale) {
            tiles.remove(tile.block.id)
            removeViewInLayout(tile)
        }
        if (added || stale != null) invalidate()
    }
}

// A page and, while the day or the week changes, a second one beside it: the one arriving or,
// once that is the one on show, the one leaving.
internal abstract class PagePair<T : View>(context: Context) : ViewGroup(context) {
    protected var page = create()
    protected var other = create()
    protected var paired = false
        private set

    // The edge of the hours' margin, which stays where it is.
    protected abstract val margin: Int

    init {
        other.visibility = INVISIBLE
        addView(page)
        addView(other)
    }

    // Called before anything of the view's own is ready.
    protected abstract fun create(): T

    protected fun showOther() {
        paired = true
        other.visibility = VISIBLE
    }

    // The arriving page is the one on show from here, and the one that was is the one leaving.
    fun swap() {
        val held = page
        page = other
        other = held
    }

    // Only moves the two: nothing is laid out or drawn again.
    fun slide(selected: Float, leaving: Float) {
        page.translationX = selected
        other.translationX = leaving
    }

    fun closeOther() {
        other.visibility = INVISIBLE
        (other as? TilePage<*>)?.clear()
        paired = false
        slide(0f, 0f)
    }

    // One on its way in or out passes behind the hours' margin, not over it.
    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
        if (!paired || child !== page && child !== other) return super.drawChild(canvas, child, drawingTime)
        canvas.save()
        canvas.clipRect(margin, 0, width, height)
        val more = super.drawChild(canvas, child, drawingTime)
        canvas.restore()
        return more
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        page.layout(0, 0, right - left, bottom - top)
        other.layout(0, 0, right - left, bottom - top)
    }
}

// The whole day: the grid and its labels, one view per block, and the current time. It is
// as tall as the day and sits in the scroll view; scrolling re-draws nothing.
internal class DayView(context: Context, private val host: TimelineHost) : PagePair<DayView.Page>(context) {
    private val density = resources.displayMetrics.density
    private val hourPx = HourHeight * density
    private val topPx = Math.round(TimelineTopClearance * density)
    private val gutterPx = TimelineGutter * density
    override val margin: Int get() = Math.round(gutterPx)
    // Each a run of separate lines, four numbers to a line: hours, half hours, quarters and
    // five minutes. As lines the renderer draws them in one batch; as paths it would trace
    // each one's outline again for every frame that scrolls.
    private val grid = arrayOf(FloatArray(25 * 4), FloatArray(24 * 4), FloatArray(48 * 4), FloatArray(192 * 4))
    private val tiles: TileWindow<TimeBlockView> get() = page.days[0]
    private val nowBadge = NowBadge(context)
    private val labelClip = Rect()

    // Kept through a dense day's windowing while its gesture runs.
    var activeBlockId = 0L

    // Blocks lifted to be moved together. Two held at once are lifted and stay so when let
    // go; then a tap lifts another or puts one down, a hold on any carries them all, and a
    // tap on empty time puts them down where they were.
    var lifted = NoBlocks
        private set
    // How many minutes the lifted blocks have been carried, while one of them is held.
    var carried = 0
        private set
    // A touch that has had two fingers: nothing in it is a tap.
    var manyFingers = false

    val hasLifted: Boolean get() = lifted.size != 0

    fun isLifted(id: Long): Boolean = Arrays.binarySearch(lifted, id) >= 0

    private fun setLifted(ids: LongArray) {
        val before = lifted
        Arrays.sort(ids)
        lifted = ids
        for (id in before) tiles[id]?.invalidate()
        for (id in ids) tiles[id]?.invalidate()
        host.onLiftedChanged()
    }

    fun lift(id: Long) {
        if (isLifted(id)) return
        val ids = Arrays.copyOf(lifted, lifted.size + 1)
        ids[ids.size - 1] = id
        setLifted(ids)
    }

    fun toggle(id: Long) {
        if (isLifted(id)) setLifted(without(id, lifted)) else lift(id)
    }

    private fun without(id: Long, ids: LongArray): LongArray {
        val left = LongArray(ids.size - 1)
        var index = 0
        for (other in ids) if (other != id) left[index++] = other
        return left
    }

    fun putDownAll() {
        if (hasLifted) setLifted(NoBlocks)
    }

    // The block being held, lifted with another held after it: unless the first is already
    // on its way somewhere, which the second then leaves alone.
    fun liftWith(id: Long): Boolean {
        val first = tiles[activeBlockId] ?: return false
        if (!first.heldStill) return false
        first.cancelGesture()
        lift(first.block.id)
        lift(id)
        return true
    }

    // As far as the lifted blocks can go that way with all of them still in the day.
    fun clampCarry(deltaMinutes: Int): Int {
        var earliest = TimeSnapper.MinutesPerDay
        var latest = 0
        for (block in tiles.blocks) if (isLifted(block.id)) {
            earliest = min(earliest, block.startMinutes)
            latest = max(latest, block.endMinutes)
        }
        return deltaMinutes.coerceAtLeast(-earliest).coerceAtMost(TimeSnapper.MinutesPerDay - latest)
    }

    // The lifted blocks follow the one that is held.
    fun carry(minutes: Int) {
        carried = minutes
        for (id in lifted) {
            val tile = tiles[id] ?: continue
            tile.translationY = minutes / 60f * hourPx
            tile.translationZ = if (minutes != 0) 2f else 0f
            tile.carried()
        }
    }

    var showsNow = false
        set(value) {
            if (field == value) return
            field = value
            nowBadge.visibility = if (value) VISIBLE else GONE
            placeNow()
            invalidate()
        }

    // The grid draws again with the line: once a minute, and only on today.
    var minute = -1
        set(value) {
            if (field == value) return
            field = value
            nowBadge.time = TimeFormatter.time(value)
            placeNow()
            if (showsNow) invalidate()
        }

    init {
        setWillNotDraw(false)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        nowBadge.visibility = GONE
        addView(nowBadge)
    }

    override fun create() = Page(context)

    fun paletteChanged() {
        invalidate()
        nowBadge.invalidate()
        page.repaint()
        other.repaint()
    }

    fun setBlocks(value: List<PlannerBlock>) {
        if (tiles.blocks === value) return
        page.setDay(0, value)
        // A lifted block that is no longer of this day, and so has no tile, is no longer lifted.
        var kept = lifted
        for (id in lifted) if (tiles[id] == null) kept = without(id, kept)
        if (kept !== lifted) setLifted(kept)
    }

    fun cancelGesture() = page.cancelGesture()

    fun openOther(value: List<PlannerBlock>) {
        showOther()
        other.setDay(0, value)
    }

    // Called as the day scrolls: only a crowded day's tiles and pinned titles depend on it.
    fun scrolled() {
        page.scrolled()
        if (paired) other.scrolled()
        for (index in 0 until tiles.size()) tiles.valueAt(index).scrolled()
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthSpec), topPx + Math.round(DayHeight * density))
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        val filled = IntArray(4)
        for (step in 0..288) {
            val tick = step % 12
            val hourY = Math.round(step / 12 * hourPx).toFloat()
            val y = Math.round(hourY + hourPx * tick / 12f).toFloat()
            val kind = if (tick == 0) 0 else if (tick == 6) 1 else if (tick % 3 == 0) 2 else 3
            val lines = grid[kind]
            val at = filled[kind]
            filled[kind] = at + 4
            lines[at] = gutterPx
            lines[at + 1] = y
            lines[at + 2] = when (kind) {
                2 -> gutterPx + QuarterHourTickLength * density
                3 -> gutterPx + FiveMinuteTickLength * density
                else -> width.toFloat()
            }
            lines[at + 3] = y
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        placeNow()
    }

    // The touch target, at least 48dp tall and centred on a shorter tile, and the visual
    // tile within it. Every length is rounded to pixels on its own, as it always was.
    fun place(tile: TimeBlockView) {
        fun px(dp: Float) = Math.round(dp * density)
        val block = tile.block
        val columnWidth = max(width / density - TimelineGutter - TimelineEndPadding, 1f) / max(tile.columns.columnCount, 1)
        val left = TimelineGutter + columnWidth * tile.columns.columnIndex
        val tileWidth = max(columnWidth - BlockColumnGap, MinimumTouchTarget)
        val baseTop = heightForMinutes(block.startMinutes)
        val baseHeight = heightForMinutes(block.durationMinutes)
        val touchTop = centredTouchTop(baseTop, baseHeight)
        val visualHeight = heightForMinutes(tile.displayedDurationMinutes)
        val visualOffset = baseTop - touchTop
        val touchHeight = min(
            max(max(baseHeight, MinimumTouchTarget), visualOffset + visualHeight),
            max(DayHeight - touchTop, MinimumTouchTarget)
        )
        tile.setVisual(tileWidth, visualHeight, px(visualOffset), px(visualHeight))
        val x = px(left)
        val y = topPx + px(touchTop)
        tile.layout(x, y, x + px(tileWidth), y + px(touchHeight))
    }

    private fun nowY(): Float = HourHeight * (minute / 60f)

    private fun placeNow() {
        if (!showsNow) return
        val y = topPx + Math.round(max(nowY() - HourLabelHeight / 2, 0f) * density)
        val x = Math.round(6f * density)
        nowBadge.layout(x, y, x + Math.round(58f * density), y + Math.round(HourLabelHeight * density))
    }

    override fun onDraw(canvas: Canvas) {
        val colours = host.palette
        val hidden = if (showsNow) hiddenGridLabelMinutes(minute) else null
        val labels = preparedGridLabels?.takeIf {
            it.density == density && it.fontScale == resources.configuration.fontScale
        } ?: GridLabels(context).also { preparedGridLabels = it }
        canvas.save()
        canvas.translate(0f, topPx.toFloat())
        TilePaint.strokeWidth = GridStrokeWidth * density
        for (kind in grid.indices) {
            TilePaint.color = when (kind) {
                0 -> colours.HourLine
                1 -> colours.HalfHourLine
                2 -> colours.QuarterTick
                else -> withAlpha(colours.QuarterTick, FiveMinuteTickAlpha)
            }
            canvas.drawLines(grid[kind], TilePaint)
        }
        canvas.getClipBounds(labelClip)
        val first = max((labelClip.top / hourPx).toInt() - 1, 0)
        val last = min((labelClip.bottom / hourPx).toInt() + 1, 23)
        labels.hours.drawGrid(canvas, density, first, last, hidden, colours.TimeText)
        labels.halves.drawGrid(canvas, density, first, last, hidden, colours.MutedText)
        canvas.restore()
    }

    // The current time's line and dot, over the blocks; its badge is a child above them too.
    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (!showsNow) return
        val lineY = topPx + Math.round(nowY() * density).toFloat()
        canvas.nowLine(gutterPx, lineY, width.toFloat(), 4f * density, density, host.palette.Delete)
    }

    // A tap that no block took is on empty time. A scroll or a day swipe takes the gesture
    // away before it lifts.
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_UP && event.y >= topPx && !manyFingers) {
            // With blocks lifted, it puts them down.
            if (hasLifted) putDownAll() else host.onEmptyTimeTap(TimeSnapper.minutesFromY(event.y - topPx, hourPx))
        }
        return true
    }

    // The time a screen reader's "add" lands on: where the current time sits at launch.
    private fun focusMinutes(): Int = TimeSnapper.minutesFromY(
        max(host.scrollPx + host.viewportHeightPx * CurrentTimeViewportFraction - topPx, 0f),
        hourPx
    )

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        val time = TimeFormatter.time(focusMinutes())
        info.contentDescription = "Day timeline, $time"
        info.isClickable = true
        info.addAction(AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, "Add block at $time"))
        info.addAction(AccessibilityNodeInfo.AccessibilityAction(WeekAction, "Show week"))
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        if (action == WeekAction) {
            host.onShowWeek()
            return true
        }
        if (action != AccessibilityNodeInfo.ACTION_CLICK) return super.performAccessibilityAction(action, arguments)
        host.onEmptyTimeTap(focusMinutes())
        return true
    }

    // One day's blocks.
    inner class Page(context: Context) : TilePage<TimeBlockView>(context, 1) {
        override fun create(block: PlannerBlock, columns: BlockLayout, day: Int) =
            TimeBlockView(context, host, this@DayView, block, columns)

        override fun place(tile: TimeBlockView) = this@DayView.place(tile)

        override fun held(id: Long) = id == activeBlockId || isLifted(id)

        override fun setDay(day: Int, blocks: List<PlannerBlock>) {
            val height = host.viewportHeightPx.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
            show(day, blocks, host.scrollPx - topPx, height, hourPx)
        }
    }

    // The time badge in the gutter beside the line.
    private inner class NowBadge(context: Context) : View(context) {
        private val textPaint = context.textPaint(13f, 600)
        private var block: TextBlock? = null

        var time = ""
            set(value) {
                if (field == value) return
                field = value
                block = null
                contentDescription = "Current time, $value"
                invalidate()
            }

        override fun onDraw(canvas: Canvas) {
            val colours = host.palette
            val radius = 7f * density
            canvas.box(0f, 0f, width.toFloat(), height.toFloat(), radius, colours.Sheet)
            canvas.outline(0f, 0f, width.toFloat(), height.toFloat(), radius, density, withAlpha(colours.Delete, 0.35f))
            val text = block ?: textBlock(time, textPaint, context.sp(15f), Unbounded, maxLines = 1).also { block = it }
            val scale = min(1f, min((width - 8f * density) / text.width, (height - 4f * density) / text.height))
            text.draw(
                canvas,
                Math.round((width - text.width * scale) / 2f).toFloat(),
                Math.round((height - text.height * scale) / 2f).toFloat(),
                colours.Delete, scale
            )
        }
    }
}
