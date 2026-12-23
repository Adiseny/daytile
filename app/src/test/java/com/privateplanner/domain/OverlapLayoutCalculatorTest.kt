package com.privateplanner.domain

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class OverlapLayoutCalculatorTest {
    private fun layouts(blocks: List<PlannerBlock>): Map<Long, BlockLayout> {
        val packed = OverlapLayoutCalculator.calculate(blocks)
        return blocks.indices.associate { blocks[it].id to BlockLayout(packed[it]) }
    }

    @Test
    fun clustersReuseBuffersWithoutCarryingColumnState() {
        val sizes = listOf(2, 7, 3, 12, 1, 4)
        var id = 1000L
        val blocks = sizes.flatMapIndexed { cluster, size ->
            List(size) { block(id++, cluster * 60, 30) }
        }
        val columns = layouts(blocks)
        id = 1000L
        for (size in sizes) {
            repeat(size) { column ->
                assertEquals(BlockLayout(column, size), columns[id++])
            }
        }
    }

    @Test
    fun nonOverlappingBlocksUseFullWidth() {
        val columns = layouts(
            listOf(
                block(1, 8 * 60, 60),
                block(2, 9 * 60, 60)
            )
        )

        assertEquals(1, columns[1]!!.columnCount)
        assertEquals(1, columns[2]!!.columnCount)
    }

    @Test
    fun simultaneousOverlapsShareColumns() {
        val columns = layouts(
            listOf(
                block(1, 8 * 60, 60),
                block(2, 8 * 60 + 15, 60),
                block(3, 8 * 60 + 30, 60)
            )
        )

        assertEquals(3, columns[1]!!.columnCount)
        assertEquals(3, columns[2]!!.columnCount)
        assertEquals(3, columns[3]!!.columnCount)
    }

    @Test
    fun aFinishedColumnIsReusedWithinTheSameOverlapCluster() {
        val columns = layouts(
            listOf(
                block(1, 8 * 60, 30),
                block(2, 8 * 60, 60),
                block(3, 8 * 60 + 30, 30)
            )
        )

        assertEquals(0, columns[1]!!.columnIndex)
        assertEquals(1, columns[2]!!.columnIndex)
        assertEquals(0, columns[3]!!.columnIndex)
        assertEquals(2, columns[3]!!.columnCount)
    }

    private fun block(id: Long, start: Int, duration: Int): PlannerBlock {
        return PlannerBlock(
            id = id,
            date = LocalDate.of(2026, 5, 26),
            title = id.toString(),
            startMinutes = start,
            durationMinutes = duration
        )
    }

    @Test
    fun arbitraryIdsKeepEveryLayout() {
        val ids = listOf(0L, Long.MIN_VALUE, Long.MAX_VALUE, -1L) +
            (1L..1008L).map { (it shl 32) or it }
        val blocks = ids.mapIndexed { index, id -> block(id, index / 7 * 5, 5) }
        val result = layouts(blocks.reversed())
        val order = compareBy<PlannerBlock> { it.startMinutes }.thenBy { it.id }
        for (cluster in blocks.chunked(7)) {
            cluster.sortedWith(order).forEachIndexed { column, block ->
                assertEquals(BlockLayout(column, cluster.size), result[block.id])
            }
        }
        assertEquals(0, OverlapLayoutCalculator.calculate(emptyList()).size)
    }

    @Test
    fun unsortedAndLegacyOvercrowdedDaysKeepTheirColumns() {
        val blocks = (1L..12L).map { id -> block(id, 0, 60) } + block(13, 60, 60)
        val columns = layouts(blocks.reversed())
        val expected = layouts(blocks)
        for (block in blocks) assertEquals(expected[block.id], columns[block.id])
        for (id in 1L..12L) {
            assertEquals((id - 1).toInt(), columns[id]!!.columnIndex)
            assertEquals(12, columns[id]!!.columnCount)
        }
        assertEquals(1, columns[13]!!.columnCount)
    }
}
