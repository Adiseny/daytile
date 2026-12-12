package com.privateplanner.ui

import java.util.Random
import org.junit.Assert.*
import org.junit.Test

class PaperCompositeTest {
    @Test fun everyChannelAndAlphaCombinationMatchesThePreviousFloatCalculation() {
        for (alpha in 0..255) {
            val a = alpha / 255f
            val inverse = 1f - a
            val outAlpha = a + inverse
            for (foreground in 0..255) {
                val fg = foreground / 255f
                for (paper in 0..255) {
                    val bg = paper / 255f
                    val channel = (((fg * a + bg * inverse) / outAlpha).coerceIn(0f, 1f) * 255f + 0.5f).toInt()
                    val expected = 0xFF000000.toInt() or (channel * 0x010101)
                    val actual = compositeOnPaper(alpha shl 24 or (foreground * 0x010101), 0xFF000000.toInt() or (paper * 0x010101))
                    if (expected != actual) fail("Changed colour: alpha=$alpha, foreground=$foreground, paper=$paper")
                }
            }
        }
    }

    @Test fun mixedChannelsAndEveryPaletteKeepTheSameColoursAndOpaquePaper() {
        val random = Random(48171)
        repeat(10_000) {
            val foreground = random.nextInt()
            val paper = random.nextInt() or 0xFF000000.toInt()
            val alpha = (foreground ushr 24) / 255f
            fun previous(shift: Int): Int {
                val fg = (foreground ushr shift and 255) / 255f
                val bg = (paper ushr shift and 255) / 255f
                return ((fg * alpha + bg * (1f - alpha)).coerceIn(0f, 1f) * 255f + 0.5f).toInt()
            }
            val expected = 0xFF000000.toInt() or (previous(16) shl 16) or (previous(8) shl 8) or previous(0)
            assertEquals(expected, compositeOnPaper(foreground, paper))
        }
        for (minute in 0 until 1440) assertEquals(255, paletteForMinute(minute).Paper ushr 24)
    }
}
