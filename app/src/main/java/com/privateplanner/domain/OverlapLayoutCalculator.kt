package com.privateplanner.domain

// Which of how many columns a block has where it overlaps others: a number, not an object.
@JvmInline
value class BlockLayout(val packed: Int) {
    constructor(columnIndex: Int, columnCount: Int) : this(columnIndex shl 16 or columnCount)

    val columnIndex: Int get() = packed ushr 16
    val columnCount: Int get() = packed and 0xFFFF
}

object OverlapLayoutCalculator {
    // Each block's BlockLayout, in the order the blocks are given.
    fun calculate(blocks: List<PlannerBlock>): IntArray {
        // By start, then end, then id. Blocks come by start, so only ones that share one move.
        val order = IntArray(blocks.size)
        for (index in order.indices) {
            var at = index
            while (at > 0 && startsBefore(blocks[index], blocks[order[at - 1]])) {
                order[at] = order[at - 1]
                at--
            }
            order[at] = index
        }
        val layouts = IntArray(order.size)
        var columnEnds = IntArray(OverlapPolicy.MaxSavedOverlap)
        var next = 0
        // A cluster at a time: blocks that overlap, each with the next, in as few columns as fit.
        while (next < order.size) {
            val first = next
            var clusterEnd = 0
            var columnCount = 0
            do {
                val block = blocks[order[next]]
                var column = 0
                while (column < columnCount && columnEnds[column] > block.startMinutes) column++
                if (column == columnCount) {
                    if (column == columnEnds.size) columnEnds = columnEnds.copyOf(column * 2)
                    columnCount++
                }
                columnEnds[column] = block.endMinutes
                layouts[order[next++]] = column
                clusterEnd = maxOf(clusterEnd, block.endMinutes)
            } while (next < order.size && blocks[order[next]].startMinutes < clusterEnd)
            for (index in first until next) layouts[order[index]] = BlockLayout(layouts[order[index]], columnCount).packed
        }
        return layouts
    }

    private fun startsBefore(a: PlannerBlock, b: PlannerBlock): Boolean = when {
        a.startMinutes != b.startMinutes -> a.startMinutes < b.startMinutes
        a.endMinutes != b.endMinutes -> a.endMinutes < b.endMinutes
        else -> a.id < b.id
    }
}
