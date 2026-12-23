package com.privateplanner.ui

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

// Shared by the first layout's tile window and the measured launch position.
internal fun initialTimelineScroll(
    targetMinutes: Int,
    viewportHeightPx: Int,
    hourHeightPx: Float,
    topClearancePx: Float,
    isToday: Boolean
): Int {
    val targetPx = Math.round(topClearancePx + targetMinutes / 60f * hourHeightPx)
    val leadPx = if (isToday) Math.round(viewportHeightPx * CurrentTimeViewportFraction) else 0
    val maxScrollPx = Math.round(topClearancePx + 24f * hourHeightPx - viewportHeightPx).coerceAtLeast(0)
    return (targetPx - leadPx).coerceAtLeast(0).coerceAtMost(maxScrollPx)
}

// Where a stroke resizes a block at once: the middle lane of a short one, and of a longer one
// where that meets its lower edge.
internal fun isInResizeZone(x: Float, y: Float, width: Float, height: Float, minutes: Int, density: Float): Boolean {
    val target = MinimumTouchTarget * density
    return abs(x - width / 2f) <= min(max(width * ResizeLaneFraction, target), width) / 2f &&
        (minutes <= QuickResizeMaxDurationMinutes || y >= height - target)
}

// The handle, where a hold resizes instead of lifting: a little larger than it looks.
internal fun isInResizeHandle(x: Float, y: Float, width: Float, height: Float, density: Float): Boolean {
    val bottom = height - ResizeHandleBottomPadding * density
    return abs(x - width / 2f) <= min(ResizeHandleLongPressHitWidth * density, width) / 2f &&
        y <= bottom && y >= max(bottom - ResizeHandleLongPressHitHeight * density, 0f)
}

internal fun edgeAutoScrollDelta(
    pointerViewportY: Float,
    visibleTopPx: Float,
    visibleBottomPx: Float,
    topReachPx: Float,
    bottomReachPx: Float,
    topMaxStepPx: Float,
    bottomMaxStepPx: Float
): Float {
    if (visibleBottomPx <= visibleTopPx) return 0f
    val topStart = visibleTopPx + topReachPx
    val bottomStart = visibleBottomPx - bottomReachPx
    return when {
        pointerViewportY < topStart -> {
            val strength = ((topStart - pointerViewportY) / topReachPx).coerceAtLeast(0f).coerceAtMost(1f)
            -topMaxStepPx * strength * strength
        }
        pointerViewportY > bottomStart -> {
            val strength = ((pointerViewportY - bottomStart) / bottomReachPx).coerceAtLeast(0f).coerceAtMost(1f)
            val easedStrength = strength * strength * (3f - 2f * strength)
            bottomMaxStepPx * easedStrength
        }
        else -> 0f
    }
}
