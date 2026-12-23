package com.privateplanner.ui

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.privateplanner.domain.PlannerBlock
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlannerWindowingTest : PlannerTestHost() {
    private fun blocks(day: Int): List<PlannerBlock> =
        (0 until 1440 step 10).flatMap { start -> List(7) { column ->
            PlannerBlock(day * 1008L + start / 10 * 7 + column + 1, LocalDate.now().plusDays(day.toLong()), "Task $start", start, 10)
        } }

    private fun settle(view: View, width: Int) {
        if (!view.isLayoutRequested && view.width == width) return
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), 0)
        view.layout(0, 0, width, view.measuredHeight)
    }

    private fun image(view: View, top: Int, height: Int): Bitmap =
        Bitmap.createBitmap(view.width, height, Bitmap.Config.ARGB_8888).also {
            Canvas(it).apply {
                drawColor(screen.palette.Paper)
                translate(0f, -top.toFloat())
                view.draw(this)
            }
        }

    @Test fun scrollingAndResizingCrowdedDaysMatchFreshWindowPixels() {
        launch()
        main {
            checkDay(activity)
            // At 420 dpi a ten-minute tile is 52.5 pixels tall. The shared
            // edge must look identical after scrolling back to earlier times.
            if (activity.resources.displayMetrics.densityDpi != 420) {
                checkDay(activity.createConfigurationContext(Configuration(activity.resources.configuration).apply {
                    densityDpi = 420
                }))
            }
        }
    }

    private fun checkDay(context: Context) {
        var scroll = 0
        val height = context.px(300f)
        val host = object : TimelineHost by screen {
            override val scrollPx get() = scroll
            override val viewportHeightPx get() = height
            override val visibleBottomPx get() = height
        }
        var rows = blocks(0)
        val day = DayView(context, host).apply { setBlocks(rows) }
        for (widthDp in intArrayOf(400, 320)) {
            val width = context.px(widthDp.toFloat())
            settle(day, width)
            for (minute in intArrayOf(0, 360, 1200, 180)) {
                scroll = context.px(heightForMinutes(minute))
                day.scrolled()
                settle(day, width)
                val fresh = DayView(context, host).apply { setBlocks(rows) }
                settle(fresh, width)
                val actual = image(day, scroll, height)
                val expected = image(fresh, scroll, height)
                try { assertTrue("Crowded day changed at $minute minutes, width $widthDp", expected.sameAs(actual)) }
                finally { actual.recycle(); expected.recycle() }
            }
            rows = rows.map { if (it.startMinutes == 180) it.copy(title = "Renamed 保持") else it }
            day.setBlocks(rows)
        }
    }

    @Test fun scrollingAndResizingCrowdedWeeksMatchFreshWindowPixels() {
        launch()
        main {
            var scroll = 0
            val height = activity.px(300f)
            val host = object : WeekHost by screen {
                override val weekScrollPx get() = scroll
                override val visibleBottomPx get() = height
            }
            val rows = Array(7) { blocks(it) }
            fun week(): WeekView = WeekView(activity, host).apply {
                setFrame(activity.px(80f), 0, height)
                for (day in 0..6) setDay(day, rows[day])
            }
            val shown = week()
            for (widthDp in intArrayOf(400, 320)) {
                val width = activity.px(widthDp.toFloat())
                settle(shown, width)
                for (minute in intArrayOf(0, 360, 1200, 180)) {
                    scroll = Math.round(minute / 60f * shown.hourPx)
                    shown.scrolled()
                    settle(shown, width)
                    // The week clips itself beneath the heading. Check the exposed area
                    // independently, including both edges of the window.
                    val visible = shown.descendants().filterIsInstance<WeekTile>().map { it.block.id }.toSet()
                    for (day in rows) for (block in day) {
                        val top = shown.topPx + Math.round(block.startMinutes / 60f * shown.hourPx)
                        val bottom = top + Math.round(block.durationMinutes / 60f * shown.hourPx)
                        if (bottom > scroll + shown.topPx && top < scroll + height) assertTrue(block.id in visible)
                    }
                    val fresh = week()
                    settle(fresh, width)
                    val actual = image(shown, scroll, height)
                    val expected = image(fresh, scroll, height)
                    try { assertTrue("Crowded week changed at $minute minutes, width $widthDp", expected.sameAs(actual)) }
                    finally { actual.recycle(); expected.recycle() }
                }
                rows[0] = rows[0].map { if (it.startMinutes == 180) it.copy(title = "Renamed 保持") else it }
                shown.setDay(0, rows[0])
            }
        }
    }
}
