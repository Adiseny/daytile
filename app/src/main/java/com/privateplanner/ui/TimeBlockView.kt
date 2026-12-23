package com.privateplanner.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Bundle
import android.os.SystemClock
import android.text.TextPaint
import android.util.LongSparseArray
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import com.privateplanner.domain.BlockLayout
import com.privateplanner.domain.MovePlacement
import com.privateplanner.domain.OverlapPolicy
import com.privateplanner.domain.PlannerBlock
import com.privateplanner.domain.TimeFormatter
import com.privateplanner.domain.TimeSnapper
import com.privateplanner.domain.blockBackgroundArgb
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

private const val DurationVisibleMinWidthDp = 112f
private const val DurationMaxReserveFraction = 0.34f

// One ink per palette in both views. The wash is lighter by day and deeper at night,
// keeping every time colour above normal-text contrast without flipping a tile's ink.
internal fun compositedTileBackground(background: Int, palette: PlannerPalette, active: Boolean): Int =
    compositeOnPaper(withAlpha(background, if (palette.LightBackground) {
        if (active) 0.70f else 0.86f
    } else {
        if (active) 0.55f else 0.65f
    }), palette.Paper)

internal fun tileInkFor(palette: PlannerPalette): Int =
    if (palette.LightBackground) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()

internal fun durationReserveDp(
    tileWidthDp: Float,
    fontScale: Float
): Float {
    if (tileWidthDp < DurationVisibleMinWidthDp) return 0f
    // Seven characters cover every duration up to 24h, at the largest label size.
    // The same bounded column survives hour boundaries and changes of tile style.
    return min(tileWidthDp * DurationMaxReserveFraction, 7 * 14f * fontScale * 0.58f + 12f)
}

// How far a long tile's title slides down to stay just below the heading's fade. Lengths in
// dp except where named px.
internal fun titleFollowOffsetPx(
    density: Float,
    scrollPx: Int,
    blockTop: Float,
    visualHeight: Float,
    headerBottomPx: Int
): Int {
    if (headerBottomPx <= 0) return 0
    val desiredTitleTop = scrollPx + headerBottomPx + 6f * density - TimelineTopClearance * density - blockTop * density
    val maxOffset = max(visualHeight - 56f, 0f) * density
    return Math.round((desiredTitleTop - 8f * density).coerceAtLeast(0f).coerceAtMost(maxOffset))
}

// Views draw one at a time on the main thread, each setting what it needs, so they share one paint.
internal val TilePaint = Paint(Paint.ANTI_ALIAS_FLAG)

internal fun Canvas.box(left: Float, top: Float, right: Float, bottom: Float, radius: Float, colour: Int) {
    TilePaint.style = Paint.Style.FILL
    TilePaint.color = colour
    drawRoundRect(left, top, right, bottom, radius, radius, TilePaint)
}

// Just inside a box's edge: a whole number of pixels thick, its corners smaller by half of that.
internal fun Canvas.outline(left: Float, top: Float, right: Float, bottom: Float, radius: Float, thickness: Float, colour: Int) {
    val stroke = min(ceil(thickness), ceil(min(right - left, bottom - top) / 2))
    val half = stroke / 2
    val corner = max(radius - half, 0f)
    TilePaint.style = Paint.Style.STROKE
    TilePaint.strokeWidth = stroke
    TilePaint.color = colour
    drawRoundRect(left + half, top + half, right - half, bottom - half, corner, corner, TilePaint)
}

// The current time's line and the dot it starts from.
internal fun Canvas.nowLine(x: Float, y: Float, right: Float, dot: Float, density: Float, colour: Int) {
    TilePaint.style = Paint.Style.FILL
    TilePaint.strokeWidth = 2f * density
    TilePaint.color = colour
    drawLine(x, y, right, y, TilePaint)
    drawCircle(x, y, dot, TilePaint)
}

private val TextPaints = LongSparseArray<TextPaint>()

// Tiles share a text paint per size and weight; each sets its ink as it draws.
internal fun Context.tilePaint(size: Float, weight: Int): TextPaint {
    val key = (sp(size) * 64f).toLong() * 1000 + weight
    return TextPaints[key] ?: textPaint(size, weight).also { TextPaints.put(key, it) }
}

// What a block offers accessibility services beyond a tap. A service names a custom action
// by its id alone, and these lie where an app's own ids do, apart from every platform action.
internal const val RenameAction = 0x7f000001
internal const val DeleteAction = 0x7f000002
internal const val EarlierAction = 0x7f000003
internal const val LaterAction = 0x7f000004
internal const val ShortenAction = 0x7f000005
internal const val LengthenAction = 0x7f000006
internal const val PreviousDayAction = 0x7f000007
internal const val NextDayAction = 0x7f000008
// Between the day and the week, for a service that cannot pinch.
internal const val WeekAction = 0x7f000009

// What the blocks of both views ask of the screen.
internal interface TileHost {
    val palette: PlannerPalette
    // The bottom edge of the heading's solid part, where the top scroll zone begins.
    val headerHeightPx: Int
    // The viewport's bottom edge above the navigation bar.
    val visibleBottomPx: Int
    fun scrollTimelineBy(delta: Float): Boolean
    fun haptic(constant: Int)
    fun overlapPolicy(date: LocalDate, blockId: Long): OverlapPolicy
    fun onBlockTap(block: PlannerBlock)
    fun onBlockRename(block: PlannerBlock)
    fun onBlockDelete(block: PlannerBlock)
    fun onBlockMove(block: PlannerBlock, date: LocalDate, startMinutes: Int): Boolean
    fun onBlockResize(block: PlannerBlock, durationMinutes: Int): Boolean
}

// Most tiles are never queried by an accessibility service. Build their spoken text
// only when requested, including the current resize preview in both nodes and events.
internal abstract class BlockTile(context: Context, block: PlannerBlock, columns: BlockLayout) :
    View(context), Runnable {
    protected abstract val host: TileHost
    // The minutes an accessibility action moves or resizes by.
    protected open val step: Int get() = TimeSnapper.SnapMinutes
    protected val density = resources.displayMetrics.density
    var block = block
        private set
    var columns = columns
        private set
    var retained = false
    val displayedDurationMinutes: Int get() = if (phase == Resizing) lastSnapped else block.durationMinutes
    protected open val spokenDay: String? get() = null

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    private fun spokenDescription(): String {
        val duration = displayedDurationMinutes
        return buildString {
            append(block.title).append(", ")
            spokenDay?.let { append(it).append(", ") }
            append(TimeFormatter.range(block.startMinutes, duration, " to ")).append(", ")
            append(TimeFormatter.duration(duration)).append(". Actions: Rename, Delete.")
        }
    }

    override fun onInitializeAccessibilityEvent(event: AccessibilityEvent) {
        super.onInitializeAccessibilityEvent(event)
        event.contentDescription = spokenDescription()
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.contentDescription = spokenDescription()
        info.isClickable = true
        info.addAction(AccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, "Open actions"))
        info.addAction(AccessibilityAction(RenameAction, "Rename"))
        info.addAction(AccessibilityAction(DeleteAction, "Delete"))
        if (this is WeekTile) {
            info.addAction(AccessibilityAction(PreviousDayAction, "Move to the day before"))
            info.addAction(AccessibilityAction(NextDayAction, "Move to the day after"))
        }
        info.addAction(AccessibilityAction(EarlierAction, "Move earlier $step minutes"))
        info.addAction(AccessibilityAction(LaterAction, "Move later $step minutes"))
        info.addAction(AccessibilityAction(ShortenAction, "Shorten $step minutes"))
        info.addAction(AccessibilityAction(LengthenAction, "Lengthen $step minutes"))
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        when (action) {
            AccessibilityNodeInfo.ACTION_CLICK -> host.onBlockTap(block)
            RenameAction -> host.onBlockRename(block)
            DeleteAction -> host.onBlockDelete(block)
            PreviousDayAction -> return moveBy(-1, 0)
            NextDayAction -> return moveBy(1, 0)
            EarlierAction -> return moveBy(0, -step)
            LaterAction -> return moveBy(0, step)
            ShortenAction -> return resizeBy(-step)
            LengthenAction -> return resizeBy(step)
            else -> return super.performAccessibilityAction(action, arguments)
        }
        return true
    }

    private fun moveBy(days: Int, minutes: Int): Boolean {
        val date = block.date.plusDays(days.toLong())
        val start = TimeSnapper.clampStart(block.startMinutes + minutes, block.durationMinutes)
        // Another day is one of the same week, which is on show.
        if (if (days == 0) start == block.startMinutes else date.weekStart() != block.date.weekStart()) return false
        return host.overlapPolicy(date, block.id).canPlace(start, block.durationMinutes) && host.onBlockMove(block, date, start)
    }

    private fun resizeBy(minutes: Int): Boolean {
        val duration = TimeSnapper.clampDuration(block.startMinutes, block.durationMinutes + minutes)
        if (duration == block.durationMinutes) return false
        return host.overlapPolicy(block.date, block.id).canPlace(block.startMinutes, duration) && host.onBlockResize(block, duration)
    }

    // Every snapped step ticks unless the spot is unusable; only a savable one may be dropped on.
    protected fun ticks(date: LocalDate, startMinutes: Int, durationMinutes: Int): Boolean {
        val placement = host.overlapPolicy(date, block.id).placement(startMinutes, durationMinutes)
        if (placement != MovePlacement.Invalid) host.haptic(HapticFeedbackConstants.TEXT_HANDLE_MOVE)
        return placement == MovePlacement.Savable
    }

    protected fun descriptionChanged() = sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)

    // Painted solid, in the colour its wash has over the paper: a tile may reach into the
    // week's next band, whose edge must not show through it, and one being carried must hide
    // what it passes over.
    protected fun fill(canvas: Canvas, w: Float, h: Float, radius: Float, active: Boolean) = canvas.box(
        0f, 0f, w, h, radius,
        compositedTileBackground(blockBackgroundArgb(block.startMinutes, columns.columnIndex), host.palette, active)
    )

    protected fun handle(canvas: Canvas, w: Float, top: Float, width: Float, height: Float, ink: Int) {
        val left = (w - width) / 2f
        canvas.box(
            left, top, left + width, top + height, height / 2f,
            withAlpha(ink, if (phase == Resizing) ResizeHandleHeldAlpha else ResizeHandleAlpha)
        )
    }

    protected fun border(canvas: Canvas, w: Float, h: Float, radius: Float, ink: Int, active: Boolean) =
        canvas.outline(0f, 0f, w, h, radius, (if (active) 1.5f else 1f) * density, withAlpha(ink, 0.30f))

    protected var contentStale = true

    fun bind(block: PlannerBlock, columns: BlockLayout) {
        val previous = this.block
        val moved = previous.startMinutes != block.startMinutes ||
            previous.durationMinutes != block.durationMinutes || this.columns != columns
        val renamed = previous.title != block.title
        if (!moved && !renamed) return
        if (renamed) contentStale = true
        this.block = block
        this.columns = columns
        if (moved) place()
        invalidate()
        if (previous != block) descriptionChanged()
    }

    protected abstract fun place()

    // Both timelines measure the drag from the original screen coordinates.
    // Scrolling and translating the tile never change that reference point.
    protected var phase = Idle
    private var rawX = 0f
    private var rawY = 0f
    protected var downY = 0f
    protected var totalDx = 0f
    protected var totalDy = 0f
    protected var touchSlop = 0f
    private var holdLimit = 0f
    var hasDragged = false
        private set
    protected var lastSnapped = 0
    protected var lastSavable = 0
    protected var initialScroll = 0
    protected var initialPointerViewportY = 0f
    protected var autoScroll: EdgeAutoScroll? = null

    // Where the finger is in the viewport, and to follow the timeline once it has scrolled.
    val pointerViewportY: Float get() = initialPointerViewportY + totalDy
    fun edgeScrolled() = if (phase == Moving) moveTo() else resizeTo()

    protected fun outsideHold() = totalDx * totalDx + totalDy * totalDy > holdLimit
    protected open fun begin(event: MotionEvent) {}
    protected open fun waited() {
        if (outsideHold()) cancelGesture()
    }

    protected abstract fun tap()
    protected abstract fun moveTo()
    protected abstract fun resizeTo()
    protected abstract fun dropped(was: Int, cancelled: Boolean)

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                phase = Pending
                downY = event.y
                rawX = event.rawX
                rawY = event.rawY
                totalDx = 0f
                totalDy = 0f
                hasDragged = false
                touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
                val still = max(touchSlop * 1.25f, HoldStillTolerance * density)
                holdLimit = still * still
                begin(event)
                postDelayed(this, BlockMoveHoldMillis)
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> cancelGesture()
            MotionEvent.ACTION_MOVE -> if (phase != Idle) {
                totalDx = event.rawX - rawX
                totalDy = event.rawY - rawY
                if (phase == Pending) waited() else {
                    if (!hasDragged && (abs(totalDy) > touchSlop || (this is WeekTile && abs(totalDx) > touchSlop))) hasDragged = true
                    edgeScrolled()
                }
                autoScroll?.update()
            }
            MotionEvent.ACTION_UP -> if (phase == Pending) {
                cancelGesture()
                tap()
            } else finish(cancelled = false)
        }
        return true
    }

    fun cancelGesture() = finish(cancelled = true)

    protected fun finish(cancelled: Boolean) {
        val was = phase
        if (was == Idle) return
        phase = Idle
        if (was == Pending) {
            removeCallbacks(this)
            if (this is TimeBlockView) parent?.requestDisallowInterceptTouchEvent(false)
            return
        }
        parent?.requestDisallowInterceptTouchEvent(false)
        autoScroll?.stop()
        autoScroll = null
        dropped(was, cancelled)
    }

    override fun onDetachedFromWindow() {
        cancelGesture()
        super.onDetachedFromWindow()
    }
}

internal const val Idle = 0
internal const val Pending = 1
internal const val Moving = 2
internal const val Resizing = 3

// One block: the touch target, at least 48dp tall, with the visual tile drawn inside it.
// A tap opens its actions, a hold moves it, and its lower handle or centre lane resizes it.
internal class TimeBlockView(
    context: Context,
    override val host: TimelineHost,
    private val day: DayView,
    block: PlannerBlock,
    columns: BlockLayout
) : BlockTile(context, block, columns) {
    private val hourPx = HourHeight * density

    // Where it is held, or has been carried with the other lifted blocks.
    private val displayedStartMinutes: Int
        get() = when {
            phase == Moving -> lastSnapped
            day.carried != 0 && day.isLifted(block.id) -> block.startMinutes + day.carried
            else -> block.startMinutes
        }

    // Held, and not yet taken anywhere: another block held now is lifted with it.
    val heldStill: Boolean get() = phase == Moving && !hasDragged

    // The visual tile within the touch target: its width and height in dp, which choose
    // the text, and its place in pixels.
    private var tileWidth = 0f
    private var visualHeight = 0f
    private var visualOffsetPx = 0
    private var visualHeightPx = 0

    private var title: TextBlock? = null
    private var meta: TextBlock? = null
    private var metaStart = NoPreviewMinutes
    private var duration: TextBlock? = null
    private var titleX = 0
    private var titleY = 0
    private var metaY = 0
    private var durationX = 0
    private var durationY = 0

    override fun place() = day.place(this)

    fun setVisual(tileWidth: Float, visualHeight: Float, visualOffsetPx: Int, visualHeightPx: Int) {
        val textChanged = this.tileWidth != tileWidth || this.visualHeight != visualHeight || this.visualHeightPx != visualHeightPx
        if (!textChanged && this.visualOffsetPx == visualOffsetPx) return
        this.tileWidth = tileWidth
        this.visualHeight = visualHeight
        this.visualOffsetPx = visualOffsetPx
        this.visualHeightPx = visualHeightPx
        if (textChanged) contentStale = true
        invalidate()
    }

    // A carried tile changes only its time label. Compact tiles have no time label,
    // so their recorded drawing can simply travel with the translation.
    fun carried() {
        if (meta != null) invalidate()
    }

    // Only a long tile's pinned title follows the scroll.
    private var followOffset = 0

    fun scrolled() {
        if (visualHeight < LongTitlePinMinHeight) return
        val offset = titleOffset()
        if (offset != followOffset) {
            followOffset = offset
            invalidate()
        }
    }

    private fun titleOffset(): Int {
        val time = meta ?: return 0
        if (visualHeight < LongTitlePinMinHeight) return 0
        return min(
            titleFollowOffsetPx(density, host.scrollPx, heightForMinutes(displayedStartMinutes), visualHeight, host.headerFadeBottomPx),
            max(visualHeightPx - metaY - time.height - px(8f), 0)
        )
    }

    private fun px(dp: Float): Int = Math.round(dp * density)

    private fun layOutContent() {
        contentStale = false
        val height = visualHeight
        val compact = height < 48f
        val reservePx = px(durationReserveDp(tileWidth, resources.configuration.fontScale))
        val endPadding = if (reservePx > 0) reservePx else px(8f)
        if (compact) {
            val start = px(if (height < 32f) 9f else 10f)
            val text = textBlock(
                block.title,
                context.tilePaint(if (height < 32f) 10f else 11f, 500),
                context.sp(if (height < 32f) 11f else 13f),
                width - start - endPadding,
                maxLines = 1,
                ellipsis = true,
                maxHeight = visualHeightPx,
                fill = true
            )
            title = text
            titleX = start
            titleY = Math.round((visualHeightPx - text.height) / 2f)
            meta = null
        } else {
            val small = height < 64f
            val start = px(12f)
            val top = px(if (small) 5f else 8f)
            val columnWidth = width - start - endPadding
            val columnHeight = visualHeightPx - top - px(8f)
            // Reserve the actual time line before giving the title the remaining height.
            meta = timeText(columnWidth, columnHeight)
            val titleHeight = max(columnHeight - meta!!.height, 0)
            val titleLine = context.sp(if (small) 14f else 18f)
            val text = textBlock(
                block.title,
                context.tilePaint(if (small) 12f else 14f, 600),
                titleLine,
                columnWidth,
                maxLines = max(titleHeight / ceil(titleLine).toInt(), 1),
                ellipsis = true,
                maxHeight = titleHeight
            )
            title = text
            titleX = start
            titleY = top
            metaY = top + text.height
        }
        duration = if (reservePx > 0) {
            val size = when {
                height < 32f -> 11f
                height < 64f -> 12f
                height < 128f -> 13f
                else -> 14f
            }
            val durationText = TimeFormatter.duration(displayedDurationMinutes)
            val paint = context.tilePaint(size, if (height >= 64f) 700 else 600)
            val textWidth = ceil(paint.measureText(durationText)).toInt()
            // A readout either fits completely or leaves its column empty. Reclaiming
            // that space would make the title jump again when the readout reappears.
            if (textWidth <= reservePx - px(12f)) textBlock(
                durationText,
                paint,
                context.sp(size + 2f),
                textWidth,
                maxLines = 1,
                maxHeight = visualHeightPx,
                fill = true
            ).also {
                durationX = width - px(8f) - it.width
                durationY = Math.round((visualHeightPx - it.height) / 2f)
            } else null
        } else {
            null
        }
    }

    private fun timeText(width: Int, height: Int): TextBlock {
        metaStart = displayedStartMinutes
        val small = visualHeight < 64f
        return textBlock(
            TimeFormatter.range(metaStart, displayedDurationMinutes),
            context.tilePaint(if (small) 10f else 12f, 400),
            context.sp(if (small) 12f else 16f),
            width,
            maxLines = 1,
            ellipsis = true,
            maxHeight = height,
            fill = true
        )
    }

    // In one pass and in this order: fill, text, resize handle, border. The border is a
    // whole-pixel stroke inset by half its width, with correspondingly smaller corners.
    override fun onDraw(canvas: Canvas) {
        if (contentStale) layOutContent()
        // Moving changes only the time label. Keep the title and duration layouts.
        if (metaStart != displayedStartMinutes) meta = meta?.let { timeText(it.width, it.height) }
        // Only a block lifted to be moved changes its look, for as long as it is lifted. One
        // whose edge is held stays as it is, and its handle darkens.
        val active = phase == Moving || day.isLifted(block.id)
        val ink = tileInkFor(host.palette)
        val w = width.toFloat()
        val h = visualHeightPx.toFloat()
        canvas.save()
        canvas.translate(0f, visualOffsetPx.toFloat())
        val radius = min((if (displayedDurationMinutes <= QuickResizeMaxDurationMinutes) 13f else 16f) * density, min(w, h) / 2f)
        fill(canvas, w, h, radius, active)

        val follow = titleOffset()
        followOffset = follow
        title?.draw(canvas, titleX.toFloat(), (titleY + follow).toFloat(), ink)
        meta?.draw(canvas, titleX.toFloat(), (metaY + follow).toFloat(), ink)
        duration?.draw(canvas, durationX.toFloat(), durationY.toFloat(), ink)

        val handleHeight = ResizeHandleHeight * density
        handle(canvas, w, h - ResizeHandleBottomPadding * density - handleHeight, ResizeHandleWidth * density, handleHeight, ink)
        border(canvas, w, h, radius, ink, active)
        canvas.restore()
    }

    // --- Gestures -------------------------------------------------------------------

    private var initialStart = 0
    private var initialDuration = 0
    private var startsInResizeZone = false
    private var startsLifted = false
    private var startsOnResizeHandle = false
    private var quickResizeDragThreshold = 0f

    override fun tap() {
        // With blocks lifted a tap lifts another or puts one down.
        if (!day.manyFingers) {
            if (day.hasLifted) day.toggle(block.id) else host.onBlockTap(block)
        }
    }

    override fun begin(event: MotionEvent) {
        initialStart = block.startMinutes
        initialDuration = block.durationMinutes
        downY -= visualOffsetPx
        val heightPx = initialDuration / 60f * hourPx
        // A stroke that follows a scroll at once goes on scrolling, wherever it lands, and
        // one on a lifted block carries it.
        startsLifted = day.isLifted(block.id)
        startsInResizeZone = !startsLifted && SystemClock.uptimeMillis() - host.lastScrollMillis >= ScrollOwnsTouchMillis &&
            isInResizeZone(event.x, downY, width.toFloat(), heightPx, initialDuration, density)
        startsOnResizeHandle = isInResizeHandle(event.x, downY, width.toFloat(), heightPx, density)
        quickResizeDragThreshold = max(touchSlop, QuickResizeDragThreshold * density)
        if (startsInResizeZone || startsLifted) parent.requestDisallowInterceptTouchEvent(true)
    }

    // Before the hold: a vertical drag in the resize lane resizes at once, and one on a
    // lifted block carries it and the others at once, since they have been lifted already;
    // any other movement past the tolerance leaves the gesture to scrolling or the day swipe.
    override fun waited() {
        if (startsLifted && abs(totalDy) > abs(totalDx) && abs(totalDy) >= touchSlop && day.activeBlockId == 0L) return startMove()
        val usefulResizeDrag = totalDy > 0f || initialDuration > TimeSnapper.MinimumDurationMinutes
        val potentialQuickResize = startsInResizeZone && abs(totalDy) > abs(totalDx) && usefulResizeDrag
        if (potentialQuickResize) {
            if (abs(totalDy) >= quickResizeDragThreshold) startResize()
        } else if (outsideHold()) {
            finish(cancelled = true)
        }
    }

    // The hold has lasted: the tile is its own timer for it.
    override fun run() {
        if (phase != Pending) return
        if (outsideHold()) return finish(cancelled = true)
        if (day.activeBlockId != 0L) {
            // Another block is held already: the two are lifted together, to stay so when
            // both are let go.
            finish(cancelled = true)
            if (day.liftWith(block.id)) host.haptic(HapticFeedbackConstants.LONG_PRESS)
            return
        }
        parent.requestDisallowInterceptTouchEvent(true)
        // The long buzz says a block has been lifted, and a held edge lifts nothing.
        if (startsOnResizeHandle) return startResize()
        host.haptic(HapticFeedbackConstants.LONG_PRESS)
        // Held while others are lifted, it is carried with them.
        if (day.hasLifted) day.lift(block.id)
        startMove()
    }

    private fun startGesture() {
        removeCallbacks(this)
        initialScroll = host.scrollPx
        initialPointerViewportY =
            TimelineTopClearance * density + initialStart / 60f * hourPx - initialScroll + downY
        day.activeBlockId = block.id
        translationZ = 2f
    }

    private fun startMove() {
        startGesture()
        phase = Moving
        lastSnapped = initialStart
        lastSavable = initialStart
        invalidate()
        moveTo()
        autoScroll = EdgeAutoScroll(host, density, this)
    }

    private fun startResize() {
        startGesture()
        phase = Resizing
        lastSnapped = initialDuration
        lastSavable = initialDuration
        invalidate()
        resizeTo()
        autoScroll = EdgeAutoScroll(host, density, this, ResizeScrollSpeed)
    }

    override fun moveTo() {
        val delta = TimeSnapper.deltaMinutesFromY(totalDy + (host.scrollPx - initialScroll), hourPx)
        val together = day.isLifted(block.id)
        val snapped = if (together) {
            initialStart + day.clampCarry(delta)
        } else {
            TimeSnapper.clampStart(initialStart + delta, initialDuration)
        }
        if (snapped == lastSnapped) return
        lastSnapped = snapped
        translationY = (snapped - initialStart) / 60f * hourPx
        carried()
        if (together) {
            // The others go where this one goes, and there is room for all of them or for none.
            day.carry(snapped - initialStart)
            if (host.canShift(day.lifted, snapped - initialStart)) {
                host.haptic(HapticFeedbackConstants.TEXT_HANDLE_MOVE)
                lastSavable = snapped
            }
        } else if (ticks(block.date, snapped, initialDuration)) {
            lastSavable = snapped
        }
    }

    override fun resizeTo() {
        val effectiveDy = totalDy + (host.scrollPx - initialScroll)
        val snapped = TimeSnapper.clampDuration(
            initialStart,
            initialDuration + TimeSnapper.deltaMinutesFromY(effectiveDy, hourPx)
        )
        if (snapped == lastSnapped) return
        lastSnapped = snapped
        day.place(this)
        descriptionChanged()
        if (ticks(block.date, initialStart, snapped)) lastSavable = snapped
    }

    override fun dropped(was: Int, cancelled: Boolean) {
        if (was == Moving && day.isLifted(block.id)) {
            // Put down together where they were carried to, and no longer lifted; let go
            // where they were, they stay lifted.
            day.carry(0)
            if (!cancelled && lastSavable != initialStart) {
                host.onBlocksShift(day.lifted, lastSavable - initialStart)
                day.putDownAll()
            }
        } else if (!cancelled) {
            if (was == Moving && lastSavable != initialStart) host.onBlockMove(block, block.date, lastSavable)
            if (was == Resizing && lastSavable != initialDuration) host.onBlockResize(block, lastSavable)
        }
        translationY = 0f
        translationZ = 0f
        day.activeBlockId = 0
        day.place(this)
        invalidate()
        if (was == Resizing) descriptionChanged()
    }
}
