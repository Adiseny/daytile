package com.privateplanner.ui

import android.os.SystemClock
import android.view.Choreographer
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.ViewTreeObserver
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.EditText
import android.widget.ScrollView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.privateplanner.data.PlannerDatabase
import com.privateplanner.domain.PlannerBlock
import com.privateplanner.domain.TodoDay
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs
import kotlin.math.max

@RunWith(AndroidJUnit4::class)
class TodoListTest : PlannerTestHost() {
    private fun PlannerDatabase.todo(vararg titles: String) =
        titles.forEach { insertBlock(PlannerBlock(date = TodoDay, title = it, startMinutes = 0, durationMinutes = 0)) }

    private val list: TodoList? get() = screen.descendants().filterIsInstance<TodoList>().firstOrNull()
    private val field: EditText get() = screen.descendants().filterIsInstance<EditText>().first()
    private val dayScroll: ScrollView get() = screen.descendants().filterIsInstance<ScrollView>().first()

    private fun rows(): List<Label> = list?.descendants()?.filterIsInstance<Label>()?.toList().orEmpty()
    private fun titles(): List<String> = main { rows().map { it.text } }
    private fun storedTodos(): List<String> = worker { database.getBlocksForDate(TodoDay.toEpochDay()) }.map { it.title }
    // A button of the sheet's: the message behind it has an Undo of its own.
    private fun labelled(text: String) = button(text) != null
    private fun button(text: String): PlannerButton? = screen.descendants().filterIsInstance<InputSheet>().firstOrNull()?.descendants()
        ?.filterIsInstance<PlannerButton>()?.firstOrNull { button -> button.descendants().any { it is Label && it.text == text } }
    private fun press(text: String) = main { assertTrue(button(text)!!.performClick()) }
    private fun middle(row: Label): Float = IntArray(2).also(row::getLocationInWindow)[1] + row.height / 2f

    // With the keyboard up, or not coming, and everything at rest.
    private fun open(minute: Int) {
        main { model.openCreate(minute) }
        settle()
    }

    private fun settle() {
        var last = ""
        var since = SystemClock.uptimeMillis()
        await("Still moving") {
            val now = main { "${dayScroll.scrollY} ${list?.y} ${list?.scrollY} ${rows().map { "${it.y} ${it.translationX} ${it.alpha}" }}" }
            if (now != last) {
                last = now
                since = SystemClock.uptimeMillis()
            }
            SystemClock.uptimeMillis() - since > 450
        }
    }

    private fun startOnScreen(minute: Int): Float = main {
        screen.context.dp(TimelineTopClearance) + minute * screen.context.dp(HourHeight) / 60 - dayScroll.scrollY
    }

    private fun listTop(): Float = main { list!!.firstTop + list!!.translationY }

    @Test fun withNothingToDoTheSheetAndTheDayAreAsTheyWere() {
        launch()
        val before = main { dayScroll.scrollY }
        open(23 * 60)
        main {
            assertNull(list)
            assertEquals(before, dayScroll.scrollY)
            assertFalse(labelled("Later"))
            assertFalse(labelled("Undo"))
            field.setText("Typed")
            assertTrue(labelled("Later"))
            field.setText("  ")
            assertFalse(labelled("Later"))
        }
    }

    @Test fun laterKeepsWhatIsTypedOnTheListWithTheNewestFirst() {
        launch()
        open(540)
        for (title in listOf("First", "Second", "Third")) {
            main { field.setText(title) }
            press("Later")
            await { titles().firstOrNull() == title }
            main {
                assertEquals("", field.text.toString())
                assertEquals(540L, model.sheet!!.value)
            }
        }
        assertEquals(listOf("Third", "Second", "First"), titles())
        assertEquals(listOf("First", "Second", "Third"), storedTodos())
        assertTrue(storedToday().isEmpty())
        // It is there the next time, on any day.
        main { model.dismissSheet() }
        main { model.shiftDay(3); model.openCreate(600) }
        await { titles() == listOf("Third", "Second", "First") }
    }

    @Test fun aTapPutsATodoOnTheDayAndTheNextOneStartsWhereItEnds() {
        launch { todo("A", "B", "C"); add("b", start = 100, duration = 25) }
        val id = worker { database.getBlocksForDate(TodoDay.toEpochDay()) }.first { it.title == "B" }.id
        open(540)
        main { field.setText("Half typed") }
        main { assertTrue(rows().first { it.text == "B" }.performClick()) }
        await { titles() == listOf("C", "A") }
        // As long as the last one of its name, and the same row of the table as before.
        assertEquals(PlannerBlock(id, main { model.selectedDate }, "B", 540, 25), stored("B"))
        main {
            assertEquals(565L, model.sheet!!.value)
            assertEquals("Half typed", field.text.toString())
        }
        main { assertTrue(rows().first { it.text == "A" }.performClick()) }
        await { titles() == listOf("C") }
        assertEquals(565 to 60, stored("A")!!.run { startMinutes to durationMinutes })
        assertEquals(listOf("C"), storedTodos())
        // The last leaves no list, and the day the way it is.
        main { rows().first().performClick() }
        await { main { list == null } }
        assertTrue(storedTodos().isEmpty())
    }

    @Test fun undoTakesATodoOffTheDayAndPutsADeletedOneBackInItsPlace() {
        launch { todo("A", "B", "C") }
        open(540)
        main { rows().first { it.text == "B" }.performClick() }
        await { main { labelled("Undo") } }
        press("Undo")
        await { titles() == listOf("C", "B", "A") }
        assertNull(stored("B"))
        main {
            assertEquals(540L, model.sheet!!.value)
            assertFalse(labelled("Undo"))
            rows().first { it.text == "A" }.performAccessibilityAction(DeleteAction, null)
        }
        await { titles() == listOf("C", "B") && storedTodos() == listOf("B", "C") }
        press("Undo")
        await { titles() == listOf("C", "B", "A") }
        assertEquals(listOf("A", "B", "C"), storedTodos())
    }

    // Deleted while it is still being put on the day, and undone before that is known: there is
    // nothing to put back, and it is stored once.
    @Test fun aTodoDeletedAndUndoneWhileItIsBeingPlannedIsKeptOnce() {
        launch { todo("A", "B") }
        open(540)
        main {
            val todo = model.todos.first()
            model.planTodo(todo)
            model.deleteTodo(todo)
            model.undoDelete(model.snackbar!!)
        }
        worker {}
        await { titles() == listOf("A") }
        assertEquals(listOf("A"), storedTodos())
        assertEquals(listOf("B"), storedToday().map { it.title })
        // One deleted as usual still comes back.
        main {
            model.deleteTodo(model.todos.first())
            model.undoDelete(model.snackbar!!)
        }
        worker {}
        await { titles() == listOf("A") }
        assertEquals(listOf("A"), storedTodos())
    }

    @Test fun undoGivesWayToLaterWhileSomethingIsTypedAndLeavesWithTheMessage() {
        launch { todo("A", "B") }
        open(540)
        main { rows().first().performAccessibilityAction(DeleteAction, null) }
        await { main { labelled("Undo") } }
        main {
            field.setText("Typed")
            assertTrue(labelled("Later") && !labelled("Undo"))
            field.setText("")
            assertTrue(labelled("Undo") && !labelled("Later"))
            model.clearSnackbar(model.snackbar!!)
            assertFalse(labelled("Undo") || labelled("Later"))
        }
    }

    @Test fun aSwipeDeletesAndAShortOneOrAScrollDoesNot() {
        launch { todo(*Array(12) { "To-do $it" }) }
        open(540)
        val far = screen.width * 0.6f
        val y = main { middle(rows()[1]) }
        gesture(screen.width * 0.3f, y, screen.width * 0.12f, 0f, hold = 0)
        settle()
        assertEquals(12, titles().size)
        gesture(screen.width * 0.5f, y, 0f, -screen.context.dp(70f))
        settle()
        assertEquals(12, titles().size)
        assertTrue(storedToday().isEmpty())
        main { list!!.scrollTo(0, 0) }
        gesture(screen.width * 0.2f, y, far, screen.context.dp(6f))
        await { titles().size == 11 }
        // At once, with the next one still on its way there.
        gesture(screen.width * 0.8f, y, -far, 0f)
        await { titles().size == 10 }
        assertEquals(listOf(11, 8, 7, 6, 5, 4, 3, 2, 1, 0).map { "To-do $it" }, titles())
        assertEquals(10, storedTodos().size)
        assertTrue(storedToday().isEmpty())
    }

    @Test fun theListRestsOnWholeRowsBetweenAFixedTopAndTheSheet() {
        launch { todo(*Array(30) { "To-do $it" }) }
        open(540)
        val step = main { rows()[0].height }
        val end = main { list!!.run { getChildAt(0).height - (height - paddingTop - paddingBottom) } }
        assertEquals("The end is a whole row", 0, end % step)
        fun drag(dy: Float, hold: Boolean = false) {
            val down = SystemClock.uptimeMillis()
            val x = floatArrayOf(screen.width / 2f)
            val top = listTop()
            val y = main { middle(rows().first { middle(it) > top + step }) } + if (dy > 0) 0f else step.toFloat()
            touch(down, MotionEvent.ACTION_DOWN, intArrayOf(0), x, floatArrayOf(y))
            for (at in 1..8) {
                SystemClock.sleep(12)
                touch(down, MotionEvent.ACTION_MOVE, intArrayOf(0), x, floatArrayOf(y + dy * at / 8))
            }
            if (hold) SystemClock.sleep(150)
            touch(down, MotionEvent.ACTION_UP, intArrayOf(0), x, floatArrayOf(y + dy))
            settle()
        }
        for ((dy, hold) in listOf(-90f to true, -40f to false, -130f to false, 60f to true, 100f to false)) {
            drag(screen.context.dp(dy), hold)
            assertEquals("After $dy", 0, main { list!!.scrollY } % step)
        }
        repeat(6) { drag(-screen.context.dp(140f)) }
        assertEquals(end, main { list!!.scrollY })
        repeat(6) { drag(screen.context.dp(140f)) }
        val top = listTop()
        main {
            assertEquals(0, list!!.scrollY)
            // The limit is below the heading.
            assertTrue(top >= screen.headerHeightPx)
            assertFalse(list!!.canScrollVertically(-1))
        }
        assertEquals(30, titles().size)
        assertTrue(storedToday().isEmpty())
    }

    @Test fun theDayComesUpOnlyWhenTheTimeIsCoveredAndStaysThere() {
        launch { todo(*Array(9) { "To-do $it" }) }
        val clearance = screen.context.dp(RowClearance)
        scrollTo(main { screen.context.px(heightForMinutes(12 * 60)) })
        val before = main { dayScroll.scrollY }
        // Just under the heading: it shows already.
        open(12 * 60 + 5)
        assertEquals(before, main { dayScroll.scrollY })
        main { model.dismissSheet() }
        settle()
        open(16 * 60)
        assertEquals(listTop() - clearance, startOnScreen(16 * 60), 2f)
        // Closed with nothing done, or with a block put there, it does not move away again.
        val up = main { dayScroll.scrollY }
        main { model.dismissSheet() }
        settle()
        assertEquals(up, main { dayScroll.scrollY })
        open(16 * 60)
        main { model.createBlock("Placed") }
        await { stored("Placed") != null }
        settle()
        assertEquals(up, main { dayScroll.scrollY })
        open(17 * 60)
        val next = main { dayScroll.scrollY }
        assertTrue(next > up)
        main { rows().first().performClick() }
        await { titles().size == 8 }
        settle()
        assertEquals(listTop() - clearance, startOnScreen(18 * 60), 2f)
        val after = main { dayScroll.scrollY }
        main { model.dismissSheet() }
        settle()
        assertEquals(after, main { dayScroll.scrollY })
    }

    // Only opening the sheet and putting something on the day may move it.
    @Test fun aChangeToTheListAloneNeverMovesTheDay() {
        launch { todo("A") }
        scrollTo(main { screen.context.px(heightForMinutes(12 * 60)) })
        val before = main { dayScroll.scrollY }
        open(12 * 60)
        val room = listTop() - screen.context.dp(RowClearance) - startOnScreen(12 * 60)
        main { model.dismissSheet() }
        settle()
        // The latest that shows above a list of one: a second row covers it.
        open(12 * 60 + (room / screen.context.dp(HourHeight) * 60).toInt() - 5)
        fun still(what: String) {
            settle()
            assertEquals(what, before, main { dayScroll.scrollY })
        }
        for (title in listOf("B", "C", "D")) {
            main { field.setText(title) }
            press("Later")
            await { titles().first() == title }
            still("Keeping $title")
        }
        main { rows().first().performAccessibilityAction(DeleteAction, null) }
        await { titles().size == 3 }
        still("Deleting")
        press("Undo")
        await { titles().size == 4 }
        still("Undoing")
        main { model.dismissSheet() }
        still("Closing")
    }

    @Test fun theFirstTodoOfAllMovesNothing() {
        launch()
        scrollTo(main { screen.context.px(heightForMinutes(12 * 60)) })
        val before = main { dayScroll.scrollY }
        open(16 * 60)
        main { field.setText("First") }
        press("Later")
        await { titles() == listOf("First") }
        settle()
        assertEquals(before, main { dayScroll.scrollY })
    }

    // The day is hidden by the tiles and by nothing else, at rest, scrolled and swiped. At rest
    // no tile is part way out.
    @Test fun nothingButTheTilesIsDrawnOverTheDay() {
        launch { todo(*Array(12) { "To-do $it" }) }
        open(540)
        main {
            assertFalse(list!!.isVerticalScrollBarEnabled)
        }
        fun check(what: String) = main {
            val list = list!!
            val image = android.graphics.Bitmap.createBitmap(list.width, list.height, android.graphics.Bitmap.Config.ARGB_8888)
            android.graphics.Canvas(image).run {
                translate(0f, -list.scrollY.toFloat())
                list.draw(this)
            }
            val inset = screen.context.px(3f)
            for (row in rows()) for (y in listOf(row.top + inset - 1, row.bottom - inset)) {
                val at = y - list.scrollY
                if (at in 0 until list.height) for (x in 0 until list.width step 7) assertEquals("$what at $x, $at", 0, image.getPixel(x, at))
            }
            for (y in 0 until list.height step 5) for (x in intArrayOf(0, screen.context.px(13f), list.width - 1)) {
                if (rows().none { it.translationX != 0f }) assertEquals("$what beside at $x, $y", 0, image.getPixel(x, y))
            }
            image.recycle()
        }
        check("At rest")
        main {
            val inset = screen.context.px(3f)
            val foot = list!!.scrollY + list!!.height
            assertTrue(rows().none { it.top + inset < foot && it.bottom - inset > foot })
            val last = rows().last { it.top + inset < foot }
            assertEquals("As far from the box as from each other", 2 * inset, foot - (last.bottom - inset))
        }
        main { list!!.scrollBy(0, rows()[0].height * 2 + 17) }
        check("Scrolled")
        main { list!!.scrollTo(0, 0); rows()[0].translationX = 200f; rows()[0].alpha = 0.7f }
        check("Swiped")
    }

    // A drag of the list by this much (dp) in `millis`, still for `hold` before it is let go.
    // Gives the furthest the view then went in a frame, and how far in all.
    private fun letGo(view: ScrollView, dy: Float, millis: Long, hold: Long = 0): Pair<Float, Int> {
        val x = floatArrayOf(screen.width / 2f)
        val y = main { IntArray(2).also(view::getLocationInWindow)[1] + view.height * if (dy < 0) 0.7f else 0.3f }
        val by = screen.context.dp(dy)
        val down = SystemClock.uptimeMillis()
        touch(down, MotionEvent.ACTION_DOWN, intArrayOf(0), x, floatArrayOf(y))
        for (at in 1..12) {
            SystemClock.sleep(millis / 12)
            touch(down, MotionEvent.ACTION_MOVE, intArrayOf(0), x, floatArrayOf(y + by * at / 12))
        }
        val finger = abs(by) / (SystemClock.uptimeMillis() - down)
        SystemClock.sleep(hold)
        var fastest = 0f
        val from = main { view.scrollY }
        main {
            var last = from
            var since = 0L
            val until = SystemClock.uptimeMillis() + 900
            Choreographer.getInstance().postFrameCallback(object : Choreographer.FrameCallback {
                override fun doFrame(nanos: Long) {
                    if (since > 0 && nanos > since) fastest = max(fastest, abs(view.scrollY - last) * 1e6f / (nanos - since))
                    last = view.scrollY
                    since = nanos
                    if (SystemClock.uptimeMillis() < until) Choreographer.getInstance().postFrameCallback(this)
                }
            })
        }
        touch(down, MotionEvent.ACTION_UP, intArrayOf(0), x, floatArrayOf(y + by))
        settle()
        SystemClock.sleep(500)
        return fastest / finger to main { view.scrollY } - from
    }

    // It goes on no faster than the finger did, and stops at the nearest row to where it would.
    @Test fun lettingGoNeverPushesTheListOn() {
        launch { todo(*Array(30) { "To-do $it" }) }
        open(540)
        val step = main { rows()[0].height }
        for ((dy, millis) in listOf(-20f to 200L, -60f to 500L, -60f to 300L, -62f to 150L, 60f to 300L, -160f to 150L)) {
            main { list!!.scrollTo(0, step * 6) }
            val (speed, _) = letGo(list!!, dy, millis)
            assertTrue("$dy dp in $millis ms went on at $speed of the finger's speed", speed < 1.8f)
            assertEquals(0, main { list!!.scrollY } % step)
        }
        // Stopped first, there is nothing to go on with: only the rest of a row, either way.
        for (dy in listOf(-62f, -90f, 75f)) {
            main { list!!.scrollTo(0, step * 6) }
            val (_, by) = letGo(list!!, dy, 150, hold = 80)
            assertTrue("$dy dp, stopped, went on by $by of $step", abs(by) <= step / 2 + 1)
            assertEquals(0, main { list!!.scrollY } % step)
        }
    }

    @Test fun theDayStaysWhereAFingerThatStoppedLeavesIt() {
        launch()
        scrollTo(1200)
        assertEquals(0, letGo(dayScroll, -90f, 150, hold = 80).second)
        assertTrue(letGo(dayScroll, -90f, 150).second > 0)
    }

    @Test fun aSlantedOrShortDragIsAScrollAndNeverATap() {
        launch { todo(*Array(12) { "To-do $it" }) }
        open(540)
        val step = main { rows()[0].height }
        val d = screen.context.dp(1f)
        fun drag(dx: Float, dy: Float) {
            val lowest = showing() - 1
            gesture(screen.width * 0.4f, main { middle(rows()[lowest]) }, dx * d, dy * d, hold = 0)
            settle()
        }
        drag(190f, -110f)
        assertTrue(main { list!!.scrollY } >= step)
        main { list!!.scrollTo(0, 0) }
        drag(9f, -8f)
        assertEquals(12, titles().size)
        // On a list that all fits, too, there is nowhere to go but it is no tap.
        while (titles().size > 2) {
            val left = titles().size
            main { rows().first().performAccessibilityAction(DeleteAction, null) }
            await { titles().size < left }
        }
        settle()
        for (dy in floatArrayOf(-20f, 20f)) {
            gesture(screen.width * 0.4f, main { middle(rows()[1]) }, 0f, dy * d)
            settle()
        }
        assertEquals(2, titles().size)
        assertTrue(storedToday().isEmpty())
    }

    // Moving, a tap only stops it. All but there it looks at rest, and a tap is one.
    @Test fun aTapAsTheListComesToRestIsATap() {
        launch { todo(*Array(30) { "To-do $it" }) }
        open(540)
        val step = main { rows()[0].height }
        val x = screen.width / 2f
        val y = main { middle(rows()[1]) }
        // On the first frame with this much of a row still to go.
        fun tapWithin(least: Int, most: Int) {
            var tapped = false
            main { list!!.scrollTo(0, 0) }
            wheel(x, y, -1f)
            main {
                Choreographer.getInstance().postFrameCallback(object : Choreographer.FrameCallback {
                    override fun doFrame(nanos: Long) {
                        if (step - list!!.scrollY !in least..most) return Choreographer.getInstance().postFrameCallback(this)
                        val now = SystemClock.uptimeMillis()
                        for (action in intArrayOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                            MotionEvent.obtain(now, now, action, x, y, 0).also(screen::dispatchTouchEvent).recycle()
                        }
                        tapped = true
                    }
                })
            }
            await { main { tapped } }
            settle()
        }
        tapWithin(step / 5, step - 1)
        assertTrue(storedToday().isEmpty())
        assertEquals(0, main { list!!.scrollY } % step)
        tapWithin(0, screen.context.px(3f))
        await { storedToday().size == 1 }
        assertEquals(29, storedTodos().size)
    }

    private fun wheel(x: Float, y: Float, by: Float) = main {
        val pointer = arrayOf(MotionEvent.PointerProperties().apply { toolType = MotionEvent.TOOL_TYPE_MOUSE })
        val at = arrayOf(MotionEvent.PointerCoords().apply { this.x = x; this.y = y; setAxisValue(MotionEvent.AXIS_VSCROLL, by) })
        val now = SystemClock.uptimeMillis()
        MotionEvent.obtain(now, now, MotionEvent.ACTION_SCROLL, 1, pointer, at, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0)
            .also(screen::dispatchGenericMotionEvent).recycle()
    }

    @Test fun aLongListMakesOnlyTheRowsNearTheScreenAndReachesThemAll() {
        launch { todo(*Array(300) { "$it" }) }
        open(12 * 60)
        val step = main { rows()[0].height }
        fun near() = main { (list!!.scrollY + screen.resources.displayMetrics.heightPixels) / step + 1 }
        assertEquals((299 downTo 300 - near()).map { "$it" }, titles())
        assertTrue(near() < 60)
        assertEquals("The whole list can be scrolled", 300 * step + screen.context.px(3f), main { list!!.getChildAt(0).height })
        assertTrue(main { list!!.canScrollVertically(1) })
        // A screen at a time to the end, always with rows below what shows.
        val page = main { list!!.height / step * step }
        while (main { list!!.canScrollVertically(1) }) {
            main { list!!.scrollBy(0, page) }
            await { main { !list!!.isLayoutRequested } }
            main {
                val foot = list!!.scrollY + list!!.height
                assertTrue("The page at ${list!!.scrollY} is not all there", rows().last().bottom >= foot - screen.context.px(3f))
                assertEquals(rows().indices.map { "${299 - it}" }, rows().map { it.text })
            }
        }
        assertEquals(300, main { rows().size })
        val last = main { rows().last() }
        main { assertTrue(last.performAccessibilityAction(DeleteAction, null)) }
        settle()
        assertEquals((299 downTo 1).map { "$it" }, titles())
        assertEquals(299 * step + screen.context.px(3f), main { list!!.getChildAt(0).height })
        press("Undo")
        await { titles().last() == "0" }
        main { field.setText("Newest") }
        press("Later")
        await { titles().first() == "Newest" && titles().size == 301 }
        settle()
        main { assertEquals("The new one is in sight", 0, list!!.scrollY) }
    }

    @Test fun aLongListIsFlungToItsVeryEnd() {
        launch { todo(*Array(80) { "$it" }) }
        open(12 * 60)
        val step = main { rows()[0].height }
        // Every frame drawn on the way has all its rows.
        var frames = 0
        var missing = 0
        val drawing = ViewTreeObserver.OnPreDrawListener {
            frames++
            if (rows().last().bottom < list!!.scrollY + list!!.height - screen.context.px(3f)) missing++
            true
        }
        main { list!!.viewTreeObserver.addOnPreDrawListener(drawing) }
        while (main { list!!.canScrollVertically(1) }) {
            // As fast as the platform lets a finger let go.
            main { list!!.fling(ViewConfiguration.get(screen.context).scaledMaximumFlingVelocity) }
            settle()
        }
        main { list!!.viewTreeObserver.removeOnPreDrawListener(drawing) }
        assertTrue(frames > 10)
        assertEquals("A row was not there in time", 0, missing)
        assertFalse(main { list!!.canScrollVertically(1) })
        assertEquals("0", titles().last())
        assertEquals(0, main { list!!.scrollY % step })
    }

    @Test fun aNotchOfAWheelIsARowAndNeverTurnsTheDay() {
        launch { todo(*Array(12) { "To-do $it" }) }
        open(540)
        val step = main { rows()[0].height }
        val day = main { dayScroll.scrollY }
        val x = screen.width / 2f
        val y = main { middle(rows()[1]) }
        repeat(2) { wheel(x, y, -1f) }
        settle()
        assertEquals(2 * step, main { list!!.scrollY })
        repeat(4) { wheel(x, y, 0.25f) }
        settle()
        assertEquals(step, main { list!!.scrollY })
        repeat(20) { wheel(x, y, -1f) }
        settle()
        assertFalse(main { list!!.canScrollVertically(1) })
        assertEquals(0, main { list!!.scrollY } % step)
        assertEquals(day, main { dayScroll.scrollY })
    }

    private fun showing(): Int = main { list!!.height / rows()[0].height }
    private val sheet: InputSheet get() = screen.descendants().filterIsInstance<InputSheet>().first()

    // Whether the box shows its arrow, as asked and as drawn.
    private fun arrow(): Boolean = main {
        val image = android.graphics.Bitmap.createBitmap(sheet.width, sheet.height, android.graphics.Bitmap.Config.ARGB_8888)
        sheet.draw(android.graphics.Canvas(image))
        val drawn = image.getPixel(sheet.width / 2, screen.context.px(12f)) == screen.palette.MutedText
        image.recycle()
        assertEquals(sheet.more, drawn)
        drawn
    }

    @Test fun theBoxShowsAnArrowWhileThereAreMoreBehindIt() {
        launch { todo("A") }
        open(540)
        // One more than there is room for.
        val showing = showing()
        for (count in 2..showing + 1) {
            assertFalse("With ${count - 1}", arrow())
            main { model.createTodo("To-do $count") }
            await { titles().size == count }
            settle()
        }
        assertTrue(arrow())
        // Typing, and taking the last change back, leave it be. A tap on it is nothing.
        main { field.setText("Typed") }
        assertTrue(arrow())
        main { field.setText("") }
        main {
            val now = SystemClock.uptimeMillis()
            for (action in intArrayOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                MotionEvent.obtain(now, now, action, sheet.width / 2f, screen.context.dp(9f), 0).also(sheet::dispatchTouchEvent).recycle()
            }
        }
        settle()
        assertEquals(0, main { list!!.scrollY })
        // It goes at the end of the list, comes back short of it, and goes when all fit.
        main { list!!.scrollBy(0, rows()[0].height) }
        assertFalse(arrow())
        main { list!!.scrollTo(0, 0) }
        assertTrue(arrow())
        main { rows().first().performAccessibilityAction(DeleteAction, null) }
        await { titles().size == showing }
        settle()
        assertFalse(arrow())
    }

    // A to-do that arrives at the top while the list is elsewhere: kept for later, or undone.
    @Test fun aTodoArrivingWhileTheListIsScrolledIsShown() {
        launch { todo(*Array(14) { "To-do $it" }) }
        open(540)
        fun scrollDown() = main {
            list!!.scrollBy(0, rows()[0].height * 3)
            assertTrue(list!!.scrollY > 0)
        }
        scrollDown()
        main { field.setText("New") }
        press("Later")
        await { titles().firstOrNull() == "New" }
        settle()
        assertEquals(0, main { list!!.scrollY })
        assertTrue(arrow())
        main { rows().first().performAccessibilityAction(DeleteAction, null) }
        await { titles().size == 14 }
        scrollDown()
        press("Undo")
        await { titles().firstOrNull() == "New" }
        settle()
        assertEquals(0, main { list!!.scrollY })
        assertTrue(arrow())
    }

    // A finger that lands after a to-do has arrived and before it has been laid out.
    @Test fun aTouchBeforeANewTodoIsLaidOutIsSafe() {
        launch { todo(*Array(14) { "To-do $it" }) }
        open(540)
        main {
            val list = list!!
            val now = SystemClock.uptimeMillis()
            fun touch(action: Int, x: Float) = MotionEvent.obtain(now, now, action, x, 100f, 0).also(list::dispatchTouchEvent).recycle()
            touch(MotionEvent.ACTION_DOWN, 300f)
            list.show(listOf(PlannerBlock(999, TodoDay, "New", 0, 0)) + model.todos)
            touch(MotionEvent.ACTION_MOVE, 600f)
            touch(MotionEvent.ACTION_CANCEL, 600f)
        }
        settle()
        assertEquals("New", titles().first())
    }

    // Short of room the placeholder ends in an ellipsis, and is read out whole.
    @Test fun thePlaceholderIsNeverCutThroughALetter() {
        launch(fontScale = 1.3f, hostWidth = 360) { todo(*Array(14) { "To-do $it" }) }
        open(540)
        assertEquals("What's happening?", main { field.hint.toString() })
        main { rows().first().performAccessibilityAction(DeleteAction, null) }
        await { main { labelled("Undo") } }
        settle()
        main {
            val room = field.width - field.paddingLeft - field.paddingRight
            assertTrue("${field.hint}", field.hint.endsWith("\u2026"))
            assertTrue(field.paint.measureText(field.hint.toString()) <= room)
            assertEquals("What's happening?", field.createAccessibilityNodeInfo().text.toString())
            field.setText("x")
            field.setText("")
        }
        settle()
        main {
            assertFalse(field.isLayoutRequested)
            model.clearSnackbar(model.snackbar!!)
        }
        settle()
        assertEquals("What's happening?", main { field.hint.toString() })
    }

    // More than a few rows stop short of where they would push what was just added under the heading.
    @Test fun anHourJustPutOnTheDayStandsClearOfTheHeading() {
        launch { todo(*Array(12) { "To-do $it" }) }
        scrollTo(main { screen.context.px(heightForMinutes(12 * 60)) })
        open(16 * 60)
        main { rows().first().performClick() }
        await { titles().size == 11 }
        settle()
        val showing = main { list!!.run { height / rows()[0].height } }
        val top = startOnScreen(16 * 60)
        assertTrue("$showing rows, the hour at $top", showing in 1..3 || top >= main { screen.headerHeightPx } + screen.context.dp(14f))
    }

    // At its end there is no more day to bring up: whatever is done there, it stays put.
    @Test fun theDayNeverGoesPastItsEnd() {
        launch { todo(*Array(9) { "To-do $it" }) }
        scrollTo(1 shl 20)
        val end = main { dayScroll.scrollY }
        val seen = HashSet<Int>()
        val watch = object : Choreographer.FrameCallback {
            override fun doFrame(nanos: Long) {
                seen += dayScroll.scrollY
                Choreographer.getInstance().postFrameCallback(this)
            }
        }
        main { Choreographer.getInstance().postFrameCallback(watch) }
        open(22 * 60)
        main { rows().first().performClick() }
        await { titles().size == 8 }
        settle()
        // The day has run out: the sheet closes, and the message with its Undo shows.
        main { rows().first().performClick() }
        await { main { model.sheet == null && model.snackbar?.ofTodo == true } }
        settle()
        clickLabel("Undo")
        await { stored("To-do 7") == null && storedTodos().size == 8 }
        settle()
        main { Choreographer.getInstance().removeFrameCallback(watch) }
        assertEquals(setOf(end), seen)
        // From just short of it, as far as it and no further.
        scrollTo(end - screen.context.px(100f))
        open(22 * 60)
        assertEquals(end, main { dayScroll.scrollY })
    }

    // In one movement, however the keyboard's height turns out: no frame has it leap.
    @Test fun theDayComesUpInOneMovement() {
        launch { todo(*Array(9) { "To-do $it" }) }
        val from = main { screen.context.px(heightForMinutes(12 * 60)) }
        scrollTo(from)
        val at = ArrayList<Int>()
        repeat(2) {
            at.clear()
            var last = 0L
            var slowest = 0L
            val watch = object : Choreographer.FrameCallback {
                override fun doFrame(nanos: Long) {
                    if (last > 0) slowest = max(slowest, nanos - last)
                    last = nanos
                    at += dayScroll.scrollY
                    Choreographer.getInstance().postFrameCallback(this)
                }
            }
            main { Choreographer.getInstance().postFrameCallback(watch) }
            open(17 * 60)
            main { Choreographer.getInstance().removeFrameCallback(watch) }
            val steps = at.zipWithNext { a, b -> b - a }
            val whole = at.last() - from
            assertTrue(whole > screen.context.px(200f))
            assertTrue("$steps", steps.all { it >= 0 })
            // At twice an even speed over 300 ms, and more only for frames that were late.
            assertTrue("$steps, $slowest", steps.max() <= whole * 2.2f * max(slowest / 1e6f, 17f) / 300f)
            main { model.dismissSheet() }
            settle()
            scrollTo(from)
        }
    }

    @Test fun aTodoWithNoRoomStaysOnTheListAndSaysWhy() {
        launch {
            todo("A")
            repeat(7) { add("Full $it", start = 540, duration = 60) }
        }
        open(540)
        main { rows().first().performClick() }
        await { main { model.sheetError == "No space here" } }
        assertEquals(listOf("A"), titles())
        assertEquals(listOf("A"), storedTodos())
        assertFalse(main { labelled("Undo") })
    }

    @Test fun aTapAboveTheTilesClosesTheSheetAndOneBetweenThemDoesNot() {
        launch { todo("A", "B") }
        open(540)
        val x = screen.width / 2f
        val gap = main { middle(rows()[0]) + rows()[0].height / 2f }
        gesture(x, gap, 0f, 0f)
        await { titles().size == 1 }
        settle()
        val above = listTop() - screen.context.dp(18f)
        gesture(x, above, 0f, 0f)
        await { main { model.sheet == null } }
        assertEquals(1, storedToday().size)
    }

    @Test fun aTodoGoesOnTheDayTappedInTheWeek() {
        launch { todo(*Array(9) { "To-do $it" }) }
        main { model.showWeek(true) }
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        val day = main { model.selectedDate.weekStart().plusDays(2) }
        main { model.selectDay(day); model.openCreate(20 * 60) }
        await { titles().size == 9 }
        settle()
        main { rows().first().performClick() }
        await { titles().size == 8 }
        assertEquals(listOf(20 * 60), worker { database.getBlocksForDate(day.toEpochDay()) }.map { it.startMinutes })
        main { model.dismissSheet() }
        settle()
    }

    @Test fun everyRowSaysWhatItDoes() {
        launch(fontScale = 1.3f) { todo("Spoken") }
        open(540)
        val info = main { AccessibilityNodeInfo.obtain().also { rows().first().onInitializeAccessibilityNodeInfo(it) } }
        assertEquals("Spoken", info.text)
        assertTrue(info.isClickable)
        assertTrue(info.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK && it.label == "Add to the day" })
        assertTrue(info.actionList.any { it.id == DeleteAction && it.label == "Delete" })
        main {
            assertTrue(rows().first().height >= screen.context.px(MinimumTouchTarget))
            field.setText("x")
            val later = screen.descendants().filterIsInstance<PlannerButton>().first { it.contentDescription != null }
            assertEquals("Later, keep on the list", later.contentDescription)
        }
    }
}
