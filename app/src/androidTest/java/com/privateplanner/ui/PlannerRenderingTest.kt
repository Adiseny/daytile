package com.privateplanner.ui

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.widget.ScrollView
import com.privateplanner.domain.PlannerBlock
import java.time.LocalDate
import java.io.FileInputStream
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlin.concurrent.thread
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlannerRenderingTest : PlannerTestHost() {
    // Capture the actual compositor output. Older UiAutomation screenshot readback
    // can return an all-black image on emulator graphics backends.
    private fun screenshot(): Bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation
        .executeShellCommand("screencap -p").use { descriptor ->
            FileInputStream(descriptor.fileDescriptor).use { checkNotNull(BitmapFactory.decodeStream(it)) }
        }

    @Test fun cancelledResizeRestoresEveryPixelAndItsSpokenTime() {
        launch { add("Resize 保持", start = 540, duration = 60) }
        scrollTo(main { screen.context.px(TimelineTopClearance + heightForMinutes(480)) })
        awaitTile("Resize 保持")
        // A stroke straight after a scroll would be the scroll's.
        SystemClock.sleep(ScrollOwnsTouchMillis + 50)
        main {
            val tile = tile("Resize 保持")
            fun capture(): Bitmap = Bitmap.createBitmap(tile.width, activity.px(240f), Bitmap.Config.ARGB_8888).also {
                Canvas(it).apply { drawColor(screen.palette.Paper); tile.draw(this) }
            }
            val before = capture()
            fun description(): String {
                val event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED)
                tile.onInitializeAccessibilityEvent(event)
                val spoken = tile.createAccessibilityNodeInfo().contentDescription.toString()
                assertEquals(spoken, event.contentDescription)
                event.recycle()
                return spoken
            }
            val spoken = description()
            assertTrue(spoken.contains("Resize 保持, 9:00 to 10:00"))
            val down = SystemClock.uptimeMillis()
            val y = tile.height - activity.dp(4f)
            fun send(action: Int, at: Float) {
                MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, tile.width / 2f, at, 0).let {
                    tile.onTouchEvent(it)
                    it.recycle()
                }
            }
            try {
                send(MotionEvent.ACTION_DOWN, y)
                send(MotionEvent.ACTION_MOVE, y + activity.dp(80f))
                val preview = capture()
                try {
                    assertFalse("The preview must have resized", before.sameAs(preview))
                    assertNotEquals(spoken, description())
                } finally { preview.recycle() }
                send(MotionEvent.ACTION_CANCEL, y + activity.dp(80f))
                val cancelled = capture()
                try {
                    assertTrue("Cancel must restore text, geometry and ink", before.sameAs(cancelled))
                    assertEquals(spoken, description())
                } finally { cancelled.recycle() }
            } finally {
                tile.cancelGesture()
                before.recycle()
            }
        }
        assertEquals(60, stored("Resize 保持")!!.durationMinutes)
    }

    @Test fun editedTilesMatchFreshLayoutsInEveryPixel() {
        launch()
        main {
            val day = DayView(activity, screen)
            val width = activity.px(320f)
            fun capture(view: DayView): Bitmap {
                if (view.isLayoutRequested) {
                    view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), 0)
                    view.layout(0, 0, width, view.measuredHeight)
                }
                return Bitmap.createBitmap(width, activity.px(600f), Bitmap.Config.ARGB_8888).also {
                    val canvas = Canvas(it)
                    canvas.drawColor(screen.palette.Paper)
                    view.draw(canvas)
                }
            }
            var blocks = listOf(
                PlannerBlock(1, LocalDate.now(), "A long title that wraps to another line", 0, 60),
                PlannerBlock(2, LocalDate.now(), "Second", 120, 60)
            )
            for (step in 0..5) {
                blocks = when (step) {
                    1 -> listOf(blocks[0].copy(title = "Renamed 保持"), blocks[1])
                    2 -> listOf(blocks[0].copy(startMinutes = 15), blocks[1])
                    3 -> listOf(blocks[0].copy(durationMinutes = 15), blocks[1])
                    4 -> listOf(blocks[0].copy(durationMinutes = 180), blocks[1])
                    5 -> listOf(blocks[0].copy(durationMinutes = 60), blocks[1].copy(startMinutes = 30))
                    else -> blocks
                }
                day.setBlocks(blocks)
                val fresh = DayView(activity, screen).apply { setBlocks(blocks) }
                val editedImage = capture(day)
                val freshImage = capture(fresh)
                try { assertTrue("Edited geometry and text, step $step", editedImage.sameAs(freshImage)) }
                finally { editedImage.recycle(); freshImage.recycle() }
            }
        }
    }

    // A key press takes the window out of touch mode, and the day's scroll view is what
    // holds the focus once a sheet has closed. The platform would shade all of it.
    @Test fun theDayIsNotShadedWhileItHoldsTheFocusInKeyboardMode() {
        launch()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.setInTouchMode(false)
        try {
            val scroll = main { screen.descendants().filterIsInstance<ScrollView>().first().also { it.requestFocus() } }
            instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_DPAD_DOWN)
            main { scroll.requestFocus() }
            await("The day should hold the focus out of touch mode") { main { scroll.isFocused && !scroll.isInTouchMode } }
            // The platform's highlight fades in over its first frames.
            SystemClock.sleep(400)
            main {
                val image = Bitmap.createBitmap(scroll.width, scroll.height, Bitmap.Config.ARGB_8888)
                try {
                    Canvas(image).also {
                        it.drawColor(screen.palette.Paper)
                        scroll.draw(it)
                    }
                    // Down the right-hand edge, clear of the labels: paper, but for the grid's lines.
                    val column = IntArray(image.height) { y -> image.getPixel(image.width - 2, y) }
                    val paper = column.count { it == screen.palette.Paper }
                    assertTrue("Paper on $paper of ${column.size} rows", paper > column.size * 3 / 4)
                } finally {
                    image.recycle()
                }
            }
        } finally {
            instrumentation.setInTouchMode(true)
        }
    }

    @Test fun currentTimeBadgeStaysWithinTheGutter() {
        launch()
        main {
            val day = screen.descendants().filterIsInstance<DayView>().first()
            day.minute = 60
            val badge = day.descendants().first { it.contentDescription == "Current time, 1:00" }
            val density = screen.resources.displayMetrics.density
            assertEquals("Time badge width", 58f * density, badge.width.toFloat(), 1f)
            assertEquals("Time badge left inset", 6f * density, badge.left.toFloat(), 1f)
        }
    }

    @Test fun backgroundMeasuredGridMatchesTheNormalMeasurementFallback() {
        launch()
        val context = activity.applicationContext
        val differentDensity = Configuration(context.resources.configuration).apply { densityDpi += 80 }
        thread { context.createConfigurationContext(differentDensity).prepareGridLabels() }.join()
        fun capture(): Bitmap = main {
            val width = context.px(300f)
            val height = context.px(360f)
            val day = DayView(context, screen)
            day.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), 0)
            day.layout(0, 0, width, day.measuredHeight)
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
                val canvas = Canvas(it)
                canvas.drawColor(screen.palette.Paper)
                day.draw(canvas)
            }
        }
        val fallback = capture()
        thread { context.prepareGridLabels() }.join()
        val warmed = capture()
        try { assertTrue("Warm-up must not change any grid pixel", fallback.sameAs(warmed)) }
        finally { fallback.recycle(); warmed.recycle() }
    }

    @Test fun scrollingTileShowsThroughStatusBarAndHeaderAfterSheetDismissal() {
        launch()
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        await { main { activity.hasWindowFocus() && screen.isShown } }
        automation.waitForIdle(100, 5_000)
        val statusHeight = main {
            @Suppress("DEPRECATION")
            activity.window.decorView.rootWindowInsets.systemWindowInsetTop
        }
        assertTrue(statusHeight > 0)
        val x = main { (activity.resources.displayMetrics.widthPixels * 0.7f).toInt() }
        val paper = main { screen.palette.Paper }
        var statusY = statusHeight / 2
        // Grid lines show through this translucent bar too. Pick bare paper near its
        // centre, then check that same pixel after a tile scrolls underneath it.
        await("The empty planner must reach the compositor") {
            val empty = screenshot()
            try {
                for (y in statusHeight / 3..statusHeight * 2 / 3) {
                    if (empty.getPixel(x, y) == paper) {
                        statusY = y
                        return@await true
                    }
                }
                false
            }
            finally { empty.recycle() }
        }
        // Added through the planner, which reads a day again after its own writes.
        main {
            model.openCreate(0)
            model.createBlock("Glass regression")
        }
        awaitTile("Glass regression")
        main { model.resizeBlock(tile("Glass regression").block.id, 1440) }
        scrollTo(main { screen.context.px(500f) })
        fun assertGlass() {
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            automation.waitForIdle(100, 5_000)
            // Main-thread idleness does not wait for SurfaceFlinger or window transitions.
            // Keep the same pixel expectations, allowing the actual frame to be presented.
            await("The tile must tint the system bar and heading continuously") {
                val image = screenshot()
                try {
                    val status = image.getPixel(x, statusY)
                    val heading = image.getPixel(x, statusHeight + 6)
                    val channels = listOf<(Int) -> Int>(Color::red, Color::green, Color::blue)
                    channels.sumOf { kotlin.math.abs(it(status) - it(paper)) } > 20 &&
                        channels.all { kotlin.math.abs(it(status) - it(heading)) <= 5 }
                } finally { image.recycle() }
            }
        }
        assertGlass()
        main { model.openDateJump() }
        main { model.dismissSheet() }
        assertGlass()
    }
}
