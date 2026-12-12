package com.privateplanner.ui

import android.view.View
import android.widget.FrameLayout
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.privateplanner.domain.PlannerBlock
import java.io.File
import java.time.LocalDate
import java.util.IdentityHashMap
import java.util.Random
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlannerDrawingPerformanceTest : PlannerTestHost() {
    private fun previousComposite(foreground: Int, background: Int): Int {
        val fgA = (foreground ushr 24) / 255f
        val bgA = (background ushr 24) / 255f
        val a = fgA + bgA * (1f - fgA)
        fun mix(shift: Int): Int {
            if (a == 0f) return 0
            val fg = (foreground ushr shift and 0xFF) / 255f
            val bg = (background ushr shift and 0xFF) / 255f
            return (((fg * fgA + bg * bgA * (1f - fgA)) / a).coerceIn(0f, 1f) * 255f + 0.5f).toInt()
        }
        return ((a.coerceIn(0f, 1f) * 255f + 0.5f).toInt() shl 24) or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
    }

    @Test fun measureCompositeWorkAgainstThePreviousCalculation() {
        launch()
        val random = Random(731)
        val foregrounds = IntArray(2048) { random.nextInt() }
        val papers = IntArray(2048) { random.nextInt() or 0xFF000000.toInt() }
        var expected = 0
        repeat(64) { for (i in foregrounds.indices) expected = 31 * expected + previousComposite(foregrounds[i], papers[i]) }
        fun sample(previous: Boolean): Long {
            var result = 0
            val began = System.nanoTime()
            repeat(64) {
                for (i in foregrounds.indices) result = 31 * result + if (previous) {
                    previousComposite(foregrounds[i], papers[i])
                } else {
                    compositeOnPaper(foregrounds[i], papers[i])
                }
            }
            val elapsed = System.nanoTime() - began
            assertEquals("The benchmark must preserve every output", expected, result)
            return elapsed / (64 * foregrounds.size)
        }
        repeat(8) { sample(true); sample(false) }
        val before = ArrayList<Long>()
        val after = ArrayList<Long>()
        repeat(11) {
            if (it % 2 == 0) { before += sample(true); after += sample(false) }
            else { after += sample(false); before += sample(true) }
        }
        File(activity.cacheDir, "composite-performance.txt").writeText(
            "ns per composite; 2,048 mixed ARGB/opaque-paper pairs, 64 repetitions per batch\n" +
                "previous=$before\ncurrent=$after\nmedian previous=${before.sorted()[5]} current=${after.sorted()[5]}\n"
        )
    }

    @Test fun measureCrowdedWeekWindowUpdatesAndLayoutPasses() {
        launch()
        main {
            val width = activity.px(400f)
            val height = activity.px(900f)
            var scroll = 0
            val host = object : WeekHost by screen {
                override val weekScrollPx get() = scroll
                override val visibleBottomPx get() = height
            }
            var layouts = 0
            val root = object : FrameLayout(activity) {
                override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
                    layouts++
                    super.onLayout(changed, l, t, r, b)
                }
            }
            val week = WeekView(activity, host)
            week.setFrame(activity.px(80f), 0, height)
            root.addView(week, FrameLayout.LayoutParams(-1, -1))
            for (day in 0..6) {
                val blocks = (0 until 1440 step 10).flatMap { start -> List(7) { column ->
                    PlannerBlock(day * 1008L + start / 10 * 7 + column + 1, LocalDate.now().plusDays(day.toLong()), "Task", start, 10)
                } }
                week.setDay(day, blocks)
            }
            fun frame() {
                if (!root.isLayoutRequested) return
                root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                root.layout(0, 0, width, height)
            }
            frame()
            scroll = Math.round(6 * week.hourPx)
            week.scrolled()
            frame()
            val offsets = (13..24).toList() + (23 downTo 12).toList()
            fun sample(): Long {
                val began = System.nanoTime()
                for (halfHours in offsets) {
                    scroll = Math.round(halfHours * week.hourPx / 2)
                    week.scrolled()
                    frame()
                }
                return (System.nanoTime() - began) / offsets.size
            }
            repeat(4) { sample() }
            val before = layouts
            val samples = List(7) { sample() }
            assertTrue("The crowded week must retain its visible tiles", week.descendants().filterIsInstance<WeekTile>().count() > 3000)
            val params = IdentityHashMap<Any, Boolean>()
            val count = week.descendants().filterIsInstance<WeekTile>().onEach { params[it.layoutParams] = true }.count()
            File(activity.cacheDir, "week-window-performance.txt").writeText(
                "7,056 tasks; ns per half-hour window update including a requested layout\n" +
                    "samples=$samples\nmedian=${samples.sorted()[3]}\nlayout passes=${layouts-before} for ${7*offsets.size} updates\n" +
                    "tiles=$count distinct layout parameters=${params.size}\n"
            )
        }
    }
}
