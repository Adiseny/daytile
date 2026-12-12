package com.privateplanner.ui

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import java.io.File
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LargeTimeLabelsTest : PlannerTestHost() {
    @Test fun twoDigitTimesFitAtReportedDensityAndLargeFontScale() {
        launch()
        main {
            for (themeMinute in intArrayOf(600, 1200)) for (fontScale in floatArrayOf(2f, 1f, 3f)) {
                val colours = paletteForMinute(themeMinute)
                val host = object : TimelineHost by screen { override val palette = colours }
                val context = activity.createConfigurationContext(Configuration(activity.resources.configuration).apply {
                    densityDpi = 240
                    this.fontScale = fontScale
                })
                val day = DayView(context, host).apply { showsNow = true; minute = 1200 }
                day.measure(View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY), 0)
                day.layout(0, 0, 720, day.measuredHeight)
                for (hour in intArrayOf(10, 11, 20, 23)) {
                    val top = context.px(TimelineTopClearance + heightForMinutes(hour * 60) - 30f)
                    val image = Bitmap.createBitmap(720, context.px(60f), Bitmap.Config.ARGB_8888)
                    try {
                        Canvas(image).apply { drawColor(colours.Paper); translate(0f, -top.toFloat()); day.draw(this) }
                        for (y in 0 until image.height) for (x in 0 until context.px(3f)) {
                            assertEquals("Hour $hour clips at font scale $fontScale", colours.Paper, image.getPixel(x, y))
                        }
                        assertTrue("The time must remain visible", (0 until image.height).any { y ->
                            (context.px(6f) until context.px(64f)).any { x -> image.getPixel(x, y) != colours.Paper }
                        })
                        if (fontScale == 2f && hour in intArrayOf(10, 20)) {
                            File(activity.cacheDir, "time-$themeMinute-$hour.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
                        }
                        if (hour == 20) {
                            val badge = day.descendants().first { it.contentDescription == "Current time, 20:00" }
                            val field = badge.javaClass.getDeclaredField("block").apply { isAccessible = true }
                            val text = field.get(badge) as TextBlock
                            assertTrue("The complete time must not wrap", text.width >= kotlin.math.ceil(context.textPaint(13f, 600).measureText("20:00")).toInt())
                            assertTrue(text.width > 0 && text.height > 0)
                        }
                    } finally { image.recycle() }
                }
            }
        }
    }
}
