package com.privateplanner.ui

import android.graphics.Insets
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsAnimation
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.EditText
import android.widget.ScrollView
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.pressImeActionButton
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.hasFocus
import androidx.test.espresso.matcher.ViewMatchers.isAssignableFrom
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.privateplanner.domain.MaxTitleLength
import com.privateplanner.domain.TimeSnapper
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlannerScreenGestureTest : PlannerTestHost() {
    private fun input() = onView(isAssignableFrom(EditText::class.java))

    private fun openCreate() = main {
        assertTrue(screen.descendants().filterIsInstance<DayView>().first()
            .performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
    }

    @Test fun tapEmptyTimeCreatesBlockAndOpensActions() {
        launch()
        gesture(screen.width * 0.6f, screen.height * 0.5f, 0f, 0f)
        input().check(matches(hasFocus())).perform(replaceText("Focus"))
        clickLabel("Add")
        awaitTile("Focus")
        main { tile("Focus").performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null) }
        assertTrue(main { screen.descendants().filterIsInstance<Label>().any { it.text == "Delete" } })
    }

    @Test fun timelineAccessibilityActionOpensCreateSheet() {
        launch()
        openCreate()
        input().check(matches(hasFocus()))
    }

    @Test fun horizontalSwipeChangesDayAndBack() {
        launch()
        val today = main { model.selectedDate }
        repeat(7) { index ->
            gesture(screen.width * 0.8f, screen.height * 0.5f, -screen.width * 0.6f, 0f)
            await { main { model.selectedDate } == today.plusDays(index + 1L) }
        }
        repeat(7) { index ->
            gesture(screen.width * 0.2f, screen.height * 0.5f, screen.width * 0.6f, 0f)
            await { main { model.selectedDate } == today.plusDays(6L - index) }
        }
        assertEquals(List(14) { HapticFeedbackConstants.SEGMENT_TICK }, haptics)
    }

    @Test fun aSwipeLetGoShortSlidesBackAndLeavesTheDayAsItWas() {
        launch { add("Stays") }
        awaitTile("Stays")
        val today = main { model.selectedDate }
        gesture(screen.width * 0.8f, screen.height * 0.5f, -screen.context.dp(40f), 0f)
        await { main { (tile("Stays").parent as View).translationX == 0f && screen.descendants().filterIsInstance<TimeBlockView>().count() == 1 } }
        assertEquals(today, main { model.selectedDate })
        assertTrue(haptics.isEmpty())
    }

    @Test fun aDragCarriesTheNextDaysBlocksInBesideThisDays() {
        launch {
            add("This day's")
            insertBlock(com.privateplanner.domain.PlannerBlock(
                date = java.time.LocalDate.now().plusDays(1), title = "Next day's", startMinutes = 540, durationMinutes = 60
            ))
        }
        awaitTile("This day's")
        val today = main { model.selectedDate }
        val along = screen.context.dp(100f)
        val x = screen.width * 0.8f
        val down = SystemClock.uptimeMillis()
        fun send(action: Int, dx: Float) = main {
            MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x + dx, screen.height * 0.5f, 0).let {
                screen.dispatchTouchEvent(it)
                it.recycle()
            }
        }
        send(MotionEvent.ACTION_DOWN, 0f)
        send(MotionEvent.ACTION_MOVE, -screen.context.dp(30f))
        send(MotionEvent.ACTION_MOVE, -along)
        main {
            val travel = screen.width - screen.context.dp(TimelineGutter)
            assertEquals(-along, (tile("This day's").parent as View).translationX, 1f)
            assertEquals(travel - along, (tile("Next day's").parent as View).translationX, 1f)
            assertEquals(today, model.selectedDate)
        }
        // Past 72dp the finger has felt the tick; back under it and let go, the day stays.
        assertEquals(listOf(HapticFeedbackConstants.SEGMENT_TICK), haptics)
        SystemClock.sleep(120)
        send(MotionEvent.ACTION_MOVE, -screen.context.dp(30f))
        SystemClock.sleep(120)
        send(MotionEvent.ACTION_UP, -screen.context.dp(30f))
        await { main { screen.descendants().filterIsInstance<TimeBlockView>().count() == 1 && (tile("This day's").parent as View).translationX == 0f } }
        assertEquals(today, main { model.selectedDate })

        // Let go past it and the next day's blocks are kept as they are, not built again.
        send(MotionEvent.ACTION_DOWN, 0f)
        send(MotionEvent.ACTION_MOVE, -screen.context.dp(30f))
        send(MotionEvent.ACTION_MOVE, -along)
        val arriving = main { tile("Next day's") }
        SystemClock.sleep(120)
        send(MotionEvent.ACTION_UP, -along)
        assertEquals(today.plusDays(1), main { model.selectedDate })
        await { main { screen.descendants().filterIsInstance<TimeBlockView>().count() == 1 } }
        main {
            assertSame(arriving, tile("Next day's"))
            assertEquals(0f, (arriving.parent as View).translationX)
        }
    }

    @Test fun tilesFollowMeasuredWidthAndKeepMinimumTouchTargets() {
        launch(hostWidth = 260) { add("Narrow", duration = 10) }
        scrollTo(0)
        awaitTile("Narrow")
        main {
            val tile = tile("Narrow")
            val density = screen.resources.displayMetrics.density
            assertEquals(72f * density, tile.left.toFloat(), 1f)
            assertEquals((260f - 72 - 10 - 4) * density, tile.width.toFloat(), 1f)
            assertEquals(48f * density, tile.height.toFloat(), 1f)
        }
    }

    @Test fun blockDragResizeAndAccessibilityActionsRemainStable() {
        launch { add("Move me") }
        scrollTo(main { screen.context.px(TimelineTopClearance + heightForMinutes(480)) })
        awaitTile("Move me")
        fun bounds() = main { Rect().also { tile("Move me").getDrawingRect(it); screen.offsetDescendantRectToMyCoords(tile("Move me"), it) } }
        val before = stored("Move me")!!
        var area = bounds()
        gesture(area.exactCenterX(), area.exactCenterY(), 0f, screen.context.dp(40f), hold = 450)
        await { stored("Move me")!!.startMinutes != before.startMinutes }
        val moved = stored("Move me")!!
        // The move's own edge scrolling is a scroll like any other: a stroke straight after it resizes nothing.
        SystemClock.sleep(ScrollOwnsTouchMillis + 50)
        area = bounds()
        gesture(area.exactCenterX(), area.bottom - screen.context.dp(4f), 0f, screen.context.dp(40f))
        await { stored("Move me")!!.durationMinutes != moved.durationMinutes }
        val resized = stored("Move me")!!
        main { assertTrue(tile("Move me").performAccessibilityAction(LengthenAction, null)) }
        await { stored("Move me")!!.durationMinutes == resized.durationMinutes + 5 }
    }

    @Test fun anEdgeHeldStillLiftsNothingBuzzesNothingAndScrollsNothing() {
        launch { add("Edge", 660, 60) }
        // The block's lower edge in the bottom fifth of the screen, where a carried block scrolls.
        val density = screen.resources.displayMetrics.density
        scrollTo(Math.round((TimelineTopClearance + heightForMinutes(720)) * density - screen.height * 0.9f))
        awaitTile("Edge")
        val tile = main { tile("Edge") }
        val scroll = main { screen.scrollPx }
        main { haptics.clear() }
        val down = SystemClock.uptimeMillis()
        fun send(action: Int, y: Float) = main {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, tile.width / 2f, y, 0)
            tile.onTouchEvent(event)
            event.recycle()
        }
        val y = tile.height - 6f * density
        send(MotionEvent.ACTION_DOWN, y)
        await { main { screen.descendants().filterIsInstance<DayView>().first().activeBlockId != 0L } }
        SystemClock.sleep(500)
        // Held still it stays where it is, however near the screen's edge it is.
        assertEquals(scroll, main { screen.scrollPx })
        main {
            assertEquals(60, tile.displayedDurationMinutes)
            assertTrue(haptics.isEmpty())
        }
        // Drawn down, the day follows, a quarter as fast as under a carried block.
        send(MotionEvent.ACTION_MOVE, y + 30f * density)
        await { main { screen.scrollPx > scroll } }
        val started = SystemClock.uptimeMillis()
        val from = main { screen.scrollPx }
        SystemClock.sleep(400)
        val hoursASecond = (main { screen.scrollPx } - from) / (HourHeight * density) / ((SystemClock.uptimeMillis() - started) / 1000f)
        assertTrue("An edge scrolled $hoursASecond hours a second", hoursASecond < 21f * ResizeScrollSpeed * 1.2f)
        send(MotionEvent.ACTION_CANCEL, y)
        assertEquals(60, stored("Edge")!!.durationMinutes)
        main { assertFalse(haptics.contains(android.view.HapticFeedbackConstants.LONG_PRESS)) }
    }

    @Test fun aStrokeStraightAfterAScrollGoesOnScrollingAndResizesNothing() {
        launch { add("Short", 540, 30) }
        val density = screen.resources.displayMetrics.density
        scrollTo(main { screen.context.px(TimelineTopClearance + heightForMinutes(420)) })
        awaitTile("Short")
        fun area() = main { Rect().also { tile("Short").getDrawingRect(it); screen.offsetDescendantRectToMyCoords(tile("Short"), it) } }
        // A scroll, and at once a stroke down the short block's middle, where a stroke resizes.
        main { screen.descendants().filterIsInstance<ScrollView>().first().scrollBy(0, Math.round(8f * density)) }
        var at = area()
        gesture(at.exactCenterX(), at.exactCenterY(), 0f, 40f * density)
        SystemClock.sleep(200)
        assertEquals(30, stored("Short")!!.durationMinutes)
        // Once the day has been still a moment the same stroke is the block's.
        SystemClock.sleep(ScrollOwnsTouchMillis + 100)
        at = area()
        gesture(at.exactCenterX(), at.exactCenterY(), 0f, 40f * density)
        await { stored("Short")!!.durationMinutes > 30 }
    }

    @Test fun resizingIsAvailableInTheShortenedPostScrollInterval() {
        launch { add("Short", 540, 30) }
        scrollTo(main { screen.context.px(TimelineTopClearance + heightForMinutes(420)) })
        awaitTile("Short")
        main {
            val scroll = screen.descendants().filterIsInstance<ScrollView>().first()
            val lastScroll = PlannerScreen::class.java.getDeclaredField("lastScrollMillis").apply { isAccessible = true }
            for (elapsed in longArrayOf(250L, 285L)) {
                val tile = tile("Short")
                val area = Rect().also { tile.getDrawingRect(it); screen.offsetDescendantRectToMyCoords(tile, it) }
                val x = area.exactCenterX()
                val y = area.exactCenterY()
                val down = SystemClock.uptimeMillis()
                val before = scroll.scrollY
                fun send(action: Int, at: Float) {
                    MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, at, 0).let {
                        screen.dispatchTouchEvent(it)
                        it.recycle()
                    }
                }
                // Backdate the last scroll so this checks the actual touch routing
                // without relying on a sleeping test thread waking within a 25ms window.
                lastScroll.setLong(screen, down - elapsed)
                send(MotionEvent.ACTION_DOWN, y)
                assertTrue("Touch must start before the former 300ms guard expires",
                    SystemClock.uptimeMillis() - (down - elapsed) < 300L)
                try {
                    send(MotionEvent.ACTION_MOVE, y + activity.dp(20f))
                    send(MotionEvent.ACTION_MOVE, y + activity.dp(40f))
                    if (elapsed == 250L) {
                        assertEquals("A recent scroll retains the stroke", 30, tile.displayedDurationMinutes)
                        assertTrue("The stroke must continue scrolling", scroll.scrollY < before)
                    } else {
                        assertTrue("Resizing must start before the former guard expires", tile.displayedDurationMinutes > 30)
                        assertEquals("A resize must leave the scroll still", before, scroll.scrollY)
                    }
                } finally { send(MotionEvent.ACTION_CANCEL, y) }
                assertEquals("Cancellation restores the original duration", 30, tile.displayedDurationMinutes)
            }
        }
        assertEquals(30, stored("Short")!!.durationMinutes)
    }

    @Test fun theKeyboardsKeyAddsABlockAndStaysForTheNextWhichStartsWhereItEnded() {
        launch()
        main { model.openCreate(540) }
        input().check(matches(hasFocus())).perform(replaceText("First"), pressImeActionButton())
        await { stored("First")?.startMinutes == 540 }
        // The same sheet, emptied, for a block that starts where the first ended.
        await { main { model.sheet?.kind == PlannerSheet.Create && model.sheet?.value == 600L } }
        input().check(matches(hasFocus())).check(matches(withText("")))
        input().perform(replaceText("Second"), pressImeActionButton())
        await { stored("Second")?.startMinutes == 600 }
        await { main { model.sheet?.value == 660L } }
        // On nothing, the key is done.
        input().perform(pressImeActionButton())
        await { main { model.sheet == null } }
        assertEquals(2, storedToday().size)
        // The button adds and closes, as it did.
        main { model.openCreate(720) }
        input().perform(replaceText("Third"))
        clickLabel("Add")
        await { stored("Third")?.startMinutes == 720 }
        await { main { model.sheet == null } }
    }

    @Test fun aSecondFingerNeverChangesTheDay() {
        launch { add("Left", 540, 60); add("Right", 540, 60) }
        scrollTo(main { screen.context.px(TimelineTopClearance + heightForMinutes(480)) })
        awaitTile("Left")
        val day = main { model.selectedDate }
        val first = main { Rect().also { tile("Left").getDrawingRect(it); screen.offsetDescendantRectToMyCoords(tile("Left"), it) } }
        val second = main { Rect().also { tile("Right").getDrawingRect(it); screen.offsetDescendantRectToMyCoords(tile("Right"), it) } }
        val down = SystemClock.uptimeMillis()
        val pointer = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
        val xs = floatArrayOf(first.exactCenterX(), second.exactCenterX())
        val ys = floatArrayOf(first.exactCenterY(), second.exactCenterY())
        touch(down, MotionEvent.ACTION_DOWN, intArrayOf(0), floatArrayOf(xs[0]), floatArrayOf(ys[0]))
        touch(down, MotionEvent.ACTION_POINTER_DOWN or pointer, intArrayOf(0, 1), xs, ys)
        SystemClock.sleep(450)
        // The first finger lifts, and the one left, far from where the first came down, moves a little.
        touch(down, MotionEvent.ACTION_POINTER_UP, intArrayOf(0, 1), xs, ys)
        touch(down, MotionEvent.ACTION_MOVE, intArrayOf(1), floatArrayOf(xs[1] + 2f), floatArrayOf(ys[1]))
        touch(down, MotionEvent.ACTION_MOVE, intArrayOf(1), floatArrayOf(xs[1] + 4f), floatArrayOf(ys[1]))
        touch(down, MotionEvent.ACTION_UP, intArrayOf(1), floatArrayOf(xs[1] + 4f), floatArrayOf(ys[1]))
        SystemClock.sleep(400)
        assertEquals(day, main { model.selectedDate })
    }

    @Test fun twoBlocksHeldAtOnceAreLiftedAndAHoldOnEitherCarriesBoth() {
        launch { add("One", 540, 60); add("Two", 660, 60); add("Three", 780, 30) }
        scrollTo(main { screen.context.px(TimelineTopClearance + heightForMinutes(480)) })
        awaitTile("One")
        val day = main { screen.descendants().filterIsInstance<DayView>().first() }
        fun area(title: String) = main { Rect().also { tile(title).getDrawingRect(it); screen.offsetDescendantRectToMyCoords(tile(title), it) } }
        val ids = main { longArrayOf(tile("One").block.id, tile("Two").block.id, tile("Three").block.id) }
        fun holdBoth() {
            val one = area("One")
            val two = area("Two")
            val down = SystemClock.uptimeMillis()
            val pointer = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
            val xs = floatArrayOf(one.exactCenterX(), two.exactCenterX())
            val ys = floatArrayOf(one.exactCenterY(), two.exactCenterY())
            touch(down, MotionEvent.ACTION_DOWN, intArrayOf(0), floatArrayOf(xs[0]), floatArrayOf(ys[0]))
            touch(down, MotionEvent.ACTION_POINTER_DOWN or pointer, intArrayOf(0, 1), xs, ys)
            SystemClock.sleep(500)
            // Fingers that have lifted blocks are no pinch, however they drift as they leave.
            ys[1] += screen.context.dp(60f)
            touch(down, MotionEvent.ACTION_MOVE, intArrayOf(0, 1), xs, ys)
            touch(down, MotionEvent.ACTION_POINTER_UP or pointer, intArrayOf(0, 1), xs, ys)
            touch(down, MotionEvent.ACTION_UP, intArrayOf(0), floatArrayOf(xs[0]), floatArrayOf(ys[0]))
        }
        holdBoth()
        main {
            assertTrue(day.isLifted(ids[0]) && day.isLifted(ids[1]))
            assertFalse(day.isLifted(ids[2]))
            assertEquals(0L, day.activeBlockId)
            assertTrue(screen.backEnabled)
            assertNull(model.sheet)
            assertFalse(model.week)
        }
        assertEquals(540, stored("One")!!.startMinutes)
        // A tap lifts another and a tap puts it down again; neither opens its actions.
        var three = area("Three")
        gesture(three.exactCenterX(), three.exactCenterY(), 0f, 0f)
        main { assertTrue(day.isLifted(ids[2])) }
        gesture(three.exactCenterX(), three.exactCenterY(), 0f, 0f)
        main {
            assertFalse(day.isLifted(ids[2]))
            assertNull(model.sheet)
        }
        // A hold on one of them carries both, and they are put down together.
        val one = area("One")
        gesture(one.exactCenterX(), one.exactCenterY(), 0f, screen.context.dp(60f), hold = 450)
        await { stored("One")!!.startMinutes == 570 && stored("Two")!!.startMinutes == 690 }
        assertEquals(780, stored("Three")!!.startMinutes)
        main { assertFalse(day.hasLifted) }
        await { main { tile("Two").translationY == 0f && tile("Two").top == tile("One").top + screen.context.px(240f) } }
        // Lifted again, a drag up or down on either carries both at once, with no hold: they
        // are lifted already.
        holdBoth()
        main { assertTrue(day.hasLifted) }
        val scrolled = main { screen.scrollPx }
        val two = area("Two")
        gesture(two.exactCenterX(), two.exactCenterY(), 0f, -screen.context.dp(60f))
        await { stored("One")!!.startMinutes == 540 && stored("Two")!!.startMinutes == 660 }
        main {
            assertFalse(day.hasLifted)
            assertEquals(scrolled, screen.scrollPx)
        }
        // The same drag on a block that is not lifted, beside the lane that resizes it,
        // scrolls the day and moves nothing.
        val plain = area("Three")
        gesture(plain.left + screen.context.dp(16f), plain.exactCenterY(), 0f, -screen.context.dp(60f))
        assertEquals(780, stored("Three")!!.startMinutes)
        assertEquals(30, stored("Three")!!.durationMinutes)
        assertTrue(main { screen.scrollPx } > scrolled)
        // The day glides on after the drag, and a touch during the glide is the scroll's.
        SystemClock.sleep(1500)
        scrollTo(scrolled)
        SystemClock.sleep(ScrollOwnsTouchMillis + 50)
        holdBoth()
        main { assertTrue(day.hasLifted) }
        // A tap on empty time puts them down where they are, and adds nothing.
        gesture(screen.width * 0.6f, (area("One").bottom + area("Two").top) / 2f, 0f, 0f)
        main {
            assertFalse(day.hasLifted)
            assertNull(model.sheet)
        }
        // And so does Back, before it does anything else.
        holdBoth()
        main {
            assertTrue(day.hasLifted)
            screen.handleBack()
            assertFalse(day.hasLifted)
        }
        assertEquals(540, stored("One")!!.startMinutes)
    }

    @Test fun cancelledDragDoesNotSaveOrKeepScrolling() {
        launch { add("Keep me") }
        scrollTo(main { screen.context.px(TimelineTopClearance + heightForMinutes(480)) })
        awaitTile("Keep me")
        val before = stored("Keep me")!!
        val area = main { Rect().also { tile("Keep me").getDrawingRect(it); screen.offsetDescendantRectToMyCoords(tile("Keep me"), it) } }
        gesture(area.exactCenterX(), area.exactCenterY(), 0f, screen.context.dp(40f), hold = 450, cancel = true)
        assertEquals(before, stored("Keep me"))
        main {
            assertEquals(0f, tile("Keep me").translationY)
            assertEquals(0L, screen.descendants().filterIsInstance<DayView>().first().activeBlockId)
        }
    }

    @Test fun denseDayKeepsOnlyNearbyTilesAndScrollsToBothEnds() {
        launch {
            inTransaction {
                for (start in 0 until 1440 step 10) repeat(7) { column -> add("Dense $start/$column", start, 10) }
            }
        }
        fun count() = main { screen.descendants().filterIsInstance<TimeBlockView>().count() }
        scrollTo(0)
        awaitTile("Dense 0/0")
        val limit = main { ((screen.height / screen.context.dp(HourHeight) * 60 + 120) / 10 + 1).toInt() * 7 }
        assertTrue("Only nearby tiles should be kept: ${count()}", count() <= limit && count() < 700)
        scrollTo(100_000)
        awaitTile("Dense 1430/6")
        assertTrue(count() <= limit && count() < 700)
        main { tile("Dense 1430/6").performAccessibilityAction(DeleteAction, null) }
        await { stored("Dense 1430/6") == null && main { model.snackbar } != null }
        clickLabel("Undo")
        awaitTile("Dense 1430/6")
        assertEquals(1008, storedToday().size)
    }

    @Test fun denseDayKeepsLongAndHeldTilesAcrossWindowChanges() {
        launch {
            inTransaction {
                for (start in 0 until 1440 step 10) repeat(7) { column -> add("Window $start/$column", start, 10) }
                add("All day", start = 0, duration = 1440)
            }
        }
        scrollTo(0)
        awaitTile("Window 0/0")
        val held = main { tile("Window 0/0") }
        val long = main { tile("All day") }
        main {
            val now = SystemClock.uptimeMillis()
            MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, held.width * 0.1f, held.height * 0.4f, 0).let {
                held.onTouchEvent(it)
                it.recycle()
            }
        }
        await { main { (held.parent.parent as DayView).activeBlockId == held.block.id } }
        scrollTo(100_000)
        main {
            assertSame(held, tile("Window 0/0"))
            assertSame(long, tile("All day"))
            held.cancelGesture()
        }
        scrollTo(main { screen.descendants().filterIsInstance<android.widget.ScrollView>().first().scrollY - screen.context.px(HourHeight) })
        main {
            assertFalse(screen.descendants().filterIsInstance<TimeBlockView>().any { it === held })
            assertSame(long, tile("All day"))
        }
        scrollTo(0)
        awaitTile("Window 0/0")
        assertEquals(1009, storedToday().size)
    }

    @Test fun liftedBlocksSurviveCrowdedWindowsAndCarryBoundsFollowEdits() {
        launch {
            inTransaction {
                add("Lift 0/0", 0, 10)
                for (start in 20 until 1440 step 10) repeat(7) { column -> add("Lift $start/$column", start, 10) }
            }
        }
        scrollTo(0)
        awaitTile("Lift 0/0")
        val first = main { tile("Lift 0/0") }
        val day = main { first.parent.parent as DayView }
        main { day.lift(first.block.id) }
        scrollTo(100_000)
        awaitTile("Lift 1430/6")
        val last = main { tile("Lift 1430/6") }
        main {
            day.lift(last.block.id)
            assertSame(first, tile("Lift 0/0"))
            assertSame(last, tile("Lift 1430/6"))
            assertEquals(0, day.clampCarry(-60))
            assertEquals(0, day.clampCarry(60))
            day.toggle(last.block.id)
            assertEquals(60, day.clampCarry(60))
            // Optimistic edits update the cached bounds before their save completes.
            model.moveBlock(first.block, first.block.date, 5)
            assertEquals(-5, day.clampCarry(-60))
            day.putDownAll()
        }
        await { stored("Lift 0/0")!!.startMinutes == 5 }
    }

    @Test fun detachingDuringAHoldCancelsAutoScrollAndKeepsTheSavedBlock() {
        launch { add("Held", duration = 180) }
        awaitTile("Held")
        val saved = stored("Held")
        val held = main { tile("Held") }
        main {
            val now = SystemClock.uptimeMillis()
            val event = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, held.width / 2f, 20f, 0)
            held.onTouchEvent(event)
            event.recycle()
        }
        await { main { screen.descendants().filterIsInstance<DayView>().first().activeBlockId == saved!!.id } }
        main {
            val day = held.parent.parent as DayView
            (held.parent as ViewGroup).removeView(held)
            assertEquals(0L, day.activeBlockId)
            val autoScroll = BlockTile::class.java.getDeclaredField("autoScroll").apply { isAccessible = true }
            assertNull(autoScroll.get(held))
        }
        assertEquals(saved, stored("Held"))
    }

    @Test fun largeFontCreateAndActionFlowRemainReachable() {
        launch(fontScale = 2f)
        openCreate()
        input().perform(replaceText("Large font task"))
        clickLabel("Add")
        awaitTile("Large font task")
        main { tile("Large font task").performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null) }
        assertTrue(main { screen.descendants().filterIsInstance<Label>().any { it.text == "Delete" } })
    }

    @Test fun createTitleInputCapsLongTitleWithoutSplittingEmoji() {
        launch()
        openCreate()
        val title = "A".repeat(MaxTitleLength)
        input().perform(replaceText(title + "overflow")).check(matches(withText(title)))
        val beforeEmoji = title.dropLast(1)
        input().perform(replaceText(beforeEmoji + "\uD83D\uDE00overflow")).check(matches(withText(beforeEmoji)))
        input().perform(replaceText(title), pressImeActionButton())
        awaitTile(title)
    }

    @Test fun completePlanningWorkflowRemainsConsistent() {
        launch()
        main { model.openDateJump() }
        main { screen.descendants().first { it.contentDescription == "Dismiss Choose date" }.performClick() }
        assertNull(main { model.sheet })
        openCreate()
        input().perform(replaceText("Workflow task"))
        clickLabel("Add")
        awaitTile("Workflow task")
        main { tile("Workflow task").performAccessibilityAction(RenameAction, null) }
        input().check { view, _ ->
            view as EditText
            assertEquals("Workflow task", view.text.toString())
            assertEquals(0, view.selectionStart)
            assertEquals(view.length(), view.selectionEnd)
        }
        input().perform(replaceText("Renamed workflow"), pressImeActionButton())
        awaitTile("Renamed workflow")
        main { tile("Renamed workflow").performAccessibilityAction(DeleteAction, null) }
        await { stored("Renamed workflow") == null && main { model.snackbar } != null }
        clickLabel("Undo")
        awaitTile("Renamed workflow")
        main { tile("Renamed workflow").performAccessibilityAction(DeleteAction, null) }
        await { stored("Renamed workflow") == null }
    }

    // A write that changes nothing must leave the list on
    // screen as it is, so that nothing is laid out or drawn for it.
    @Test fun aWriteThatChangesNothingKeepsTheListOnScreen() {
        launch { add("Same") }
        awaitTile("Same")
        val shown = main { model.blocks }
        main {
            model.openRename(shown.single().id)
            model.renameBlock("Same")
        }
        await { main { model.sheet } == null }
        assertEquals("Same", stored("Same")!!.title)
        assertSame(shown, main { model.blocks })
    }

    @Test fun deletingAndUndoingShowBeforeTheyAreSaved() {
        launch { add("Shown"); add("Other", 700) }
        awaitTile("Shown")
        val before = main { model.blocks }
        val saved = java.util.concurrent.CountDownLatch(1)
        com.privateplanner.Worker.execute { saved.await() }
        main {
            model.openActions(before.first().id)
            model.deleteBlock(before.first().id)
            assertEquals(listOf("Other"), model.blocks.map { it.title })
            assertTrue(screen.descendants().filterIsInstance<TimeBlockView>().none { it.block.title == "Shown" })
            assertNull(model.sheet)
            assertEquals("Deleted", model.snackbar!!.message)
            val undo = model.snackbar!!
            model.undoDelete(undo)
            model.undoDelete(undo)
            assertEquals(before, model.blocks)
            assertEquals("Shown", tile("Shown").block.title)
            assertNull(model.snackbar)
        }
        saved.countDown()
        assertEquals(before, storedToday())
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        assertEquals(before, main { model.blocks })
        assertNull(main { model.snackbar })
    }

    // Before Android 11 the window's decor uses up the stable insets it hands down.
    @Test fun theMessageStandsAboveTheNavigationBar() {
        launch { add("Shown") }
        awaitTile("Shown")
        main { model.deleteBlock(tile("Shown").block.id) }
        await { main { screen.descendants().filterIsInstance<Label>().any { it.text == "Undo" && it.height > 0 } } }
        main {
            val insets = screen.rootWindowInsets
            @Suppress("DEPRECATION")
            val bar = if (android.os.Build.VERSION.SDK_INT >= 30) {
                insets.getInsets(android.view.WindowInsets.Type.navigationBars()).bottom
            } else {
                insets.stableInsetBottom
            }
            val undo = screen.descendants().filterIsInstance<Label>().first { it.text == "Undo" }
            val area = Rect().also { undo.getDrawingRect(it); screen.offsetDescendantRectToMyCoords(undo, it) }
            assertTrue("The device has a navigation bar", bar > 0)
            assertTrue("Undo ends at ${area.bottom} of ${screen.height}, beneath a bar of $bar", area.bottom <= screen.height - bar)
        }
    }

    @Test fun aDeletionOrUndoThatCannotBeSavedIsTakenBack() {
        launch { add("Shown") }
        var fails = true
        val dao = object : com.privateplanner.data.PlannerBlockDao by database {
            override fun deleteBlock(dateEpochDay: Long, id: Long) = if (fails) 0 else database.deleteBlock(dateEpochDay, id)
        }
        val refused = main {
            PlannerViewModel(com.privateplanner.data.PlannerRepository(dao), com.privateplanner.Reminders(activity, database))
        }
        fun settle() {
            worker { }
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        }
        settle()
        val before = main { refused.blocks }
        main { refused.deleteBlock(before.single().id) }
        settle()
        assertEquals(before, main { refused.blocks })
        assertEquals("Could not delete", main { refused.snackbar!!.message })
        fails = false
        main { refused.deleteBlock(before.single().id) }
        settle()
        worker { repeat(7) { database.add("Busy $it") } }
        main {
            refused.undoDelete(refused.snackbar!!)
            assertEquals(before, refused.blocks)
        }
        settle()
        assertEquals((0..6).map { "Busy $it" }, main { refused.blocks }.map { it.title })
        assertEquals("Could not restore; that time is no longer available", main { refused.snackbar!!.message })
    }

    @Test fun cachedDaysStayCurrentAfterRapidEditsRejectedMovesAndUndo() {
        launch {
            repeat(7) { add("Busy $it", 540, 60) }
            add("Moving", 660, 30)
        }
        awaitTile("Moving")
        val date = main { model.selectedDate }
        val id = stored("Moving")!!.id
        fun move(start: Int) = model.moveBlock(model.block(id)!!, date, start)
        fun settle() {
            worker { }
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        }
        settle()
        main {
            // Optimistic movement is rejected by the stored overlap limit while another
            // day is selected. Returning must show the saved position, not the preview.
            move(540)
            model.shiftDay(1)
        }
        settle()
        main {
            model.jumpTo(date)
            assertEquals(660, model.blocks.first { it.id == id }.startMinutes)
            move(720)
            move(725)
            model.resizeBlock(model.block(id)!!, 45)
            model.shiftDay(1)
        }
        settle()
        main {
            model.jumpTo(date)
            val moved = model.blocks.first { it.id == id }
            assertEquals(725, moved.startMinutes)
            assertEquals(45, moved.durationMinutes)
            model.deleteBlock(id)
            model.shiftDay(1)
        }
        settle()
        main {
            model.jumpTo(date)
            assertTrue(model.blocks.none { it.id == id })
            model.undoDelete(model.snackbar!!)
            // Evict the day while restoring it, then request it again before the write
            // completes. A late prefetch must not replace the restored block.
            model.shiftDay(20)
            model.jumpTo(date)
        }
        settle()
        await { main { model.blocks.any { it.id == id } } }
        assertEquals(storedToday(), main { model.blocks })
        assertEquals(725, stored("Moving")!!.startMinutes)
    }

    @Test fun rapidDaySwipesReadEachMissingDayOnce() {
        launch()
        val reads = java.util.concurrent.ConcurrentHashMap<Long, Int>()
        val dao = object : com.privateplanner.data.PlannerBlockDao by database {
            override fun getBlocksForDate(dateEpochDay: Long): List<com.privateplanner.domain.PlannerBlock> {
                reads[dateEpochDay] = (reads[dateEpochDay] ?: 0) + 1
                return database.getBlocksForDate(dateEpochDay)
            }
        }
        val cached = main {
            PlannerViewModel(com.privateplanner.data.PlannerRepository(dao), com.privateplanner.Reminders(activity, database))
        }
        worker { }
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        val today = main { cached.selectedDate.toEpochDay() }
        assertEquals(setOf(today - 1, today, today + 1, com.privateplanner.domain.TodoDay.toEpochDay()), reads.keys.toSet())
        reads.remove(com.privateplanner.domain.TodoDay.toEpochDay())
        main {
            repeat(100) {
                cached.shiftDay(1)
                cached.shiftDay(-1)
            }
        }
        worker { }
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        assertTrue(reads.keys.all { it in today - 1..today + 2 })
        assertEquals("The two visited days stay cached", 1, reads[today])
        assertEquals(1, reads[today + 1])
        // Yesterday is evicted on the first forward swipe, so returning requests it
        // again. The following 99 swipes must reuse that request while it is in flight.
        assertTrue("In-flight days need no duplicate reads: $reads", reads.values.all { it <= 2 })

        val gate = java.util.concurrent.CountDownLatch(1)
        com.privateplanner.Worker.execute { gate.await() }
        try {
            main { repeat(100) { cached.shiftDay(1) } }
        } finally {
            gate.countDown()
        }
        worker { }
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        assertEquals("Queued reads for abandoned days must be skipped",
            setOf(today + 99, today + 100, today + 101), reads.keys.filter { it > today + 2 }.toSet())
        assertTrue(reads.values.all { it <= 2 })
    }

    @Test fun aHeldTileStartsAndStopsEdgeScrollingAsThePointerMoves() {
        launch { add("Edge", 660, 120) }
        scrollTo(main { screen.context.px(TimelineTopClearance + heightForMinutes(600)) })
        awaitTile("Edge")
        val tile = main { tile("Edge") }
        val original = stored("Edge")
        val down = SystemClock.uptimeMillis()
        fun send(action: Int, y: Float) = main {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, tile.width / 2f, y, 0)
            tile.onTouchEvent(event)
            event.recycle()
        }
        val y = tile.height * 0.4f
        send(MotionEvent.ACTION_DOWN, y)
        await { main { screen.descendants().filterIsInstance<DayView>().first().activeBlockId != 0L } }
        val before = main { screen.scrollPx }
        SystemClock.sleep(100)
        assertEquals(before, main { screen.scrollPx })
        send(MotionEvent.ACTION_MOVE, y + screen.height)
        await { main { screen.scrollPx > before } }
        send(MotionEvent.ACTION_CANCEL, y + screen.height)
        val cancelled = main { screen.scrollPx }
        SystemClock.sleep(100)
        assertEquals(cancelled, main { screen.scrollPx })
        assertEquals(original, stored("Edge"))
    }

    // The screen is told it shows some other palette, then its clock ticks back to the real one.
    @Test fun titleSheetStaysThroughAColourStepAndIsRebuiltAroundItsTextWhenLightAndDarkFlip() {
        launch()
        openCreate()
        input().perform(replaceText("Half typed"))
        fun field() = main { screen.descendants().filterIsInstance<EditText>().first() }
        val typedInto = field()
        val shown = main { screen.palette }
        val others = (0 until TimeSnapper.MinutesPerDay step PaletteStepMinutes).map { paletteForMinute(it) }
        fun tickFrom(palette: PlannerPalette) = main {
            PlannerScreen::class.java.getDeclaredField("palette").apply { isAccessible = true }.set(screen, palette)
            (PlannerScreen::class.java.getDeclaredField("clock").apply { isAccessible = true }.get(screen) as Runnable).run()
            assertEquals(shown.Minute, screen.palette.Minute)
            assertEquals(shown.Paper, screen.palette.Paper)
        }
        tickFrom(others.first { it !== shown && it.LightBackground == shown.LightBackground })
        assertSame("A step within a ramp must leave the sheet alone", typedInto, field())
        tickFrom(others.first { it.LightBackground != shown.LightBackground })
        val rebuilt = field()
        assertNotSame("The flip between light and dark builds the sheet again", typedInto, rebuilt)
        assertEquals("Half typed", main { rebuilt.text.toString() })
    }

    @Test fun clockSchedulesOnlyWhileStartedAndRepeatedStartsDoNotDuplicateObservers() {
        launch()
        if (Build.VERSION.SDK_INT < 29) return
        main {
            val field = PlannerScreen::class.java.getDeclaredField("clock").apply { isAccessible = true }
            val clock = field.get(screen) as Runnable
            assertTrue(screen.handler.hasCallbacks(clock))
            screen.start()
            assertTrue(screen.handler.hasCallbacks(clock))
            screen.stop()
            assertFalse(screen.handler.hasCallbacks(clock))
            screen.start()
            assertTrue(screen.handler.hasCallbacks(clock))
        }
    }

    // The sheet goes with the keyboard as far as the navigation bar, and never past it and back.
    @Test fun theSheetFollowsTheKeyboardWithoutTurningBack() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        launch()
        openCreate()
        SystemClock.sleep(900)
        val moving = KeyboardMoving(screen)
        fun under(keyboard: Int): Int {
            main { moving.to(keyboard) }
            await { main { !screen.isLayoutRequested } }
            return main {
                val sheet = screen.descendants().filterIsInstance<InputSheet>().first()
                screen.height - IntArray(2).also(sheet::getLocationInWindow)[1] - sheet.height
            }
        }
        main { moving.begin() }
        val keyboard = listOf(900, 400, 120, 60, 30, 12, 3, 1, 0)
        val leaving = keyboard.map(::under)
        assertEquals(leaving.sortedDescending(), leaving)
        assertEquals(900 + screen.context.px(8f), leaving.first())
        val bar = main { screen.rootWindowInsets.getInsets(WindowInsets.Type.navigationBars()).bottom }
        assertEquals(maxOf(bar, screen.context.px(8f)), leaving.last())
        assertEquals(leaving, keyboard.asReversed().map(::under).asReversed())
        main { moving.end() }
    }
}

// Apart from the tests, whose class Android 8 could not load with these types in it.
private class KeyboardMoving(private val view: View) {
    private val animation = WindowInsetsAnimation(WindowInsets.Type.ime(), null, 300)

    fun begin() = view.dispatchWindowInsetsAnimationPrepare(animation)

    fun to(height: Int) {
        val insets = WindowInsets.Builder(view.rootWindowInsets).setInsets(WindowInsets.Type.ime(), Insets.of(0, 0, 0, height)).build()
        view.dispatchWindowInsetsAnimationProgress(insets, listOf(animation))
    }

    fun end() = view.dispatchWindowInsetsAnimationEnd(animation)
}
