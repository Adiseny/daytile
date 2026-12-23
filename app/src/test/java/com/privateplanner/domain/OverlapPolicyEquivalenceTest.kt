package com.privateplanner.domain

import java.time.LocalDate
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

class OverlapPolicyEquivalenceTest {
    @Test
    fun randomDaysMatchMinuteByMinuteCoverage() {
        val random = Random(581)
        val date = LocalDate.of(2026, 9, 25)
        repeat(80) { day ->
            val snapped = day % 2 == 0
            val blocks = List(random.nextInt(0, 70)) { index ->
                val start = random.nextInt(0, 1430).let { if (snapped) it / 5 * 5 else it }
                val end = random.nextInt(start + 10, 1441).let { if (snapped) it / 5 * 5 else it }
                PlannerBlock(index.toLong(), date, "Task", start, end - start)
            }
            val excluded = random.nextLong(-1, blocks.size.toLong() + 1)
            val coverage = IntArray(1440) { minute ->
                blocks.count { it.id != excluded && minute >= it.startMinutes && minute < it.endMinutes }
            }
            val policy = OverlapPolicy.from(blocks, excluded)
            for (start in 0..1430 step 5) {
                val durations = intArrayOf(10, 15, 60, 480, 1440 - start)
                for (duration in durations) {
                    if (start + duration > 1440) continue
                    val maximum = (start until start + duration).maxOf { coverage[it] }
                    val expected = when {
                        maximum >= 8 -> MovePlacement.Invalid
                        maximum >= 7 -> MovePlacement.TransientOnly
                        else -> MovePlacement.Savable
                    }
                    assertEquals("day=$day start=$start duration=$duration", expected, policy.placement(start, duration))
                    val blocked = (start until start + duration).firstOrNull { coverage[it] >= 7 }
                    val available = if (blocked == null) duration else (blocked - start) / 5 * 5
                    assertEquals(available.takeIf { it >= 10 }, policy.largestValidDuration(start, duration))
                }
            }
        }
    }

    @Test
    fun extremeInputsCannotOverflowIntoValidPlacements() {
        val policy = OverlapPolicy.from(emptyList(), 0)
        for (start in intArrayOf(Int.MIN_VALUE, -5, 1435, 1440, Int.MAX_VALUE)) {
            assertEquals(MovePlacement.Invalid, policy.placement(start, 10))
            assertEquals(null, policy.largestValidDuration(start, 60))
        }
        assertEquals(MovePlacement.Invalid, policy.placement(10, Int.MAX_VALUE))
        assertEquals(1440, TimeSnapper.snapDurationToNearest(Int.MAX_VALUE))
        assertEquals(10, TimeSnapper.snapDurationToNearest(Int.MIN_VALUE))
    }

    // Saves read the whole day where they once asked only for what lay across the new place.
    @Test
    fun theWholeDayGivesTheSameAnswersAsOnlyTheBlocksAcrossThePlace() {
        val random = Random(20261222)
        repeat(4_000) {
            val snapped = random.nextBoolean()
            val day = List(random.nextInt(40)) { index ->
                val start = if (snapped) random.nextInt(284) * 5 else random.nextInt(1430)
                val length = if (snapped) 10 + random.nextInt(30) * 5 else 1 + random.nextInt(170)
                PlannerBlock(index + 1L, LocalDate.of(2026, 5, 29), "", start, minOf(length, 1440 - start))
            }
            val id = random.nextInt(41).toLong()
            val start = random.nextInt(287) * 5
            val duration = TimeSnapper.clampDuration(start, 10 + random.nextInt(40) * 5)
            val across = day.filter { it.id != id && it.startMinutes < start + duration && it.endMinutes > start }
            assertEquals(OverlapPolicy.from(across, id).canPlace(start, duration), OverlapPolicy.from(day, id).canPlace(start, duration))
            assertEquals(OverlapPolicy.from(across, id).largestValidDuration(start, duration), OverlapPolicy.from(day, id).largestValidDuration(start, duration))
        }
    }
}
