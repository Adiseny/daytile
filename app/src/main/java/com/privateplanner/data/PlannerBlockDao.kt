package com.privateplanner.data

import com.privateplanner.domain.PlannerBlock
import java.util.function.IntSupplier

// The planner's queries, implemented by PlannerDatabase on SQLite and by a fake in the
// unit tests. Every call is made from one thread at a time: the app's worker thread.
// Titles compare case-insensitively (the column is COLLATE NOCASE).
interface PlannerBlockDao {
    fun withTransaction(block: IntSupplier): Int

    // A day's blocks by start then id.
    fun getBlocksForDate(dateEpochDay: Long): List<PlannerBlock>

    // The duration of the title's latest block before the given day and minute, if any. A
    // to-do, which has no length, is not one.
    fun getLatestPreviousDurationForTitle(title: String, dateEpochDay: Long, startMinutes: Int): Int?

    // A block with an id of 0 is given the next one, which no block has had before. One
    // with an id keeps it: the caller knows that no block has it now.
    fun insertBlock(block: PlannerBlock)

    // The epoch minute of the next block starting at or after the given day and minute.
    fun getNextStart(dateEpochDay: Long, startMinutes: Int): Long?

    // A block is named by its day and id, as blocks are stored by day. The update and delete
    // calls return the number of rows changed.
    fun updateTitle(dateEpochDay: Long, id: Long, title: String): Int

    // Its day, start and length, found by the whole of its stored key.
    fun moveBlock(block: PlannerBlock, toEpochDay: Long, startMinutes: Int, durationMinutes: Int): Int

    fun deleteBlock(dateEpochDay: Long, id: Long): Int
}

fun PlannerBlockDao.getBlock(dateEpochDay: Long, id: Long): PlannerBlock? =
    getBlocksForDate(dateEpochDay).firstOrNull { it.id == id }
