package com.privateplanner.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TimelineGeometryTest {
    @Test
    fun launchPositionKeepsNowVisibleAndClampsAtBothDayBoundaries() {
        assertEquals(0, initialTimelineScroll(0, 800, 120f, 100f, true))
        assertEquals(1284, initialTimelineScroll(720, 800, 120f, 100f, true))
        assertEquals(1540, initialTimelineScroll(720, 800, 120f, 100f, false))
        assertEquals(2180, initialTimelineScroll(1439, 800, 120f, 100f, true))
        assertEquals(0, initialTimelineScroll(720, 4000, 120f, 100f, true))
    }

    @Test
    fun currentTimeReplacesOnlyACollidingGridLabel() {
        assertEquals(12 * 60, hiddenGridLabelMinutes(11 * 60 + 53))
        assertEquals(11 * 60 + 30, hiddenGridLabelMinutes(11 * 60 + 39))
        assertNull(hiddenGridLabelMinutes(11 * 60 + 45))
        assertNull(hiddenGridLabelMinutes(null))
    }

    @Test
    fun resizeZoneUsesCentredLaneAndBottomAreaForLongBlocks() {
        assertTrue(isInResizeZone(50f, 105f, 100f, 120f, 60, 1f))
        assertFalse(isInResizeZone(10f, 105f, 100f, 120f, 60, 1f))
        assertFalse(isInResizeZone(50f, 20f, 100f, 120f, 60, 1f))
    }

    @Test
    fun resizeHandleHitAreaIsSmallCentredAndNearVisibleBar() {
        assertTrue(isInResizeHandle(50f, 115f, 100f, 120f, 1f))
        assertFalse(isInResizeHandle(20f, 115f, 100f, 120f, 1f))
        assertFalse(isInResizeHandle(50f, 95f, 100f, 120f, 1f))
    }

    @Test
    fun edgeAutoScrollIsZeroInMiddleAndDirectionalNearEdges() {
        fun delta(y: Float) = edgeAutoScrollDelta(
            pointerViewportY = y,
            visibleTopPx = 100f,
            visibleBottomPx = 800f,
            topReachPx = 88f,
            bottomReachPx = 140f,
            topMaxStepPx = 16f,
            bottomMaxStepPx = 42f
        )
        assertEquals(0f, delta(400f), 0.001f)
        assertEquals(0f, delta(188f), 0.001f)
        assertEquals(0f, delta(660f), 0.001f)
        assertTrue(delta(150f) < 0f)
        assertTrue(delta(700f) > 0f)
    }

    @Test
    fun edgeAutoScrollReachesFullSpeedAtTheVisibleEdges() {
        fun delta(y: Float) = edgeAutoScrollDelta(
            pointerViewportY = y,
            visibleTopPx = 100f,
            visibleBottomPx = 800f,
            topReachPx = 88f,
            bottomReachPx = 140f,
            topMaxStepPx = 16f,
            bottomMaxStepPx = 42f
        )
        assertEquals(-16f, delta(100f), 0.001f)
        assertEquals(-16f, delta(20f), 0.001f)
        assertEquals(42f, delta(800f), 0.001f)
        assertEquals(42f, delta(900f), 0.001f)
    }

}
