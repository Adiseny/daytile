package com.privateplanner.data

import com.privateplanner.BuildConfig
import com.privateplanner.domain.MaxTitleLength
import com.privateplanner.domain.PlannerBlock
import com.privateplanner.domain.OverlapPolicy
import com.privateplanner.domain.TimeSnapper
import com.privateplanner.domain.TodoDay
import com.privateplanner.domain.canShift
import java.time.LocalDate
import java.util.Arrays
import java.util.function.IntSupplier

// How a write ended. Numbers rather than an enum, whose every constant would be an object
// the app carries by name and makes as it starts.
object PlannerWriteResult {
    const val Success = 0
    const val NoSpace = 1
    const val MissingBlock = 2
    const val RejectedOverlap = 3
    const val InvalidInput = 4
    const val Failed = 5
}

// The planner's rules over its queries. Like them, called from one thread at a time.
class PlannerRepository(
    private val dao: PlannerBlockDao,
    // Called after every successful write so the pending reminder alarm is re-armed
    // from one place; no call site can forget to keep reminders in step.
    private val onWrite: Runnable = Runnable {}
) {
    fun getBlocksForDate(date: LocalDate): List<PlannerBlock> = dao.getBlocksForDate(date.toEpochDay())

    // Snapping and clamping always yield a valid time. A to-do put on the day is that same
    // block moved there, as long as one typed in would have been.
    fun createBlock(date: LocalDate, startMinutes: Int, title: String, todo: PlannerBlock? = null): Int = write {
        val normalizedTitle = normalizeTitle(title)
        val start = TimeSnapper.floorToValidStart(startMinutes)
        val day = date.toEpochDay()
        val blocks = dao.getBlocksForDate(day)
        val duration = OverlapPolicy.from(blocks, 0).largestValidDuration(
            start,
            TimeSnapper.defaultDurationForStart(
                start,
                blocks.firstOrNull { it.startMinutes > start }?.startMinutes,
                dao.getLatestPreviousDurationForTitle(normalizedTitle, day, start)
            )
        )
        when {
            duration == null -> PlannerWriteResult.NoSpace
            todo != null -> rowResult(dao.moveBlock(todo, day, start, duration))
            else -> insert(PlannerBlock(date = date, title = normalizedTitle, startMinutes = start, durationMinutes = duration))
        }
    }

    fun createTodo(title: String): Int = write {
        insert(PlannerBlock(date = TodoDay, title = normalizeTitle(title), startMinutes = 0, durationMinutes = 0))
    }

    // A block is named by its day and id, as it is stored.
    fun updateTitle(date: LocalDate, id: Long, title: String): Int = write {
        rowResult(dao.updateTitle(date.toEpochDay(), id, normalizeTitle(title)))
    }

    // A block of the day `from` to the day, start and length `to` has, or a to-do back to the list.
    fun moveBlock(from: LocalDate, to: PlannerBlock): Int = write {
        val blocks = getBlocksForDate(from)
        val block = blocks.firstOrNull { it.id == to.id }
        val start = TimeSnapper.floorToValidStart(to.startMinutes)
        val duration = if (to.date == TodoDay) 0 else {
            TimeSnapper.clampDuration(start, TimeSnapper.snapDurationToNearest(to.durationMinutes))
        }
        when {
            block == null -> PlannerWriteResult.MissingBlock
            !fits(to, if (to.date == from) blocks else getBlocksForDate(to.date), start, duration) -> PlannerWriteResult.RejectedOverlap
            else -> rowResult(dao.moveBlock(block, to.date.toEpochDay(), start, duration))
        }
    }

    // Several blocks of one day by the same number of minutes, all or none: each is checked
    // where it lands with the others already moved, before any is written. The ids are in order.
    fun shiftBlocks(date: LocalDate, ids: LongArray, deltaMinutes: Int): Int = write {
        val blocks = getBlocksForDate(date)
        if (!canShift(blocks, ids, deltaMinutes)) PlannerWriteResult.RejectedOverlap else {
            var rows = 0
            for (block in blocks) if (Arrays.binarySearch(ids, block.id) >= 0) {
                rows += dao.moveBlock(block, date.toEpochDay(), block.startMinutes + deltaMinutes, block.durationMinutes)
            }
            // One that has gone since takes none of the others with it.
            if (rows > 0) PlannerWriteResult.Success else PlannerWriteResult.MissingBlock
        }
    }

    fun deleteBlock(date: LocalDate, id: Long): Int = write { rowResult(dao.deleteBlock(date.toEpochDay(), id)) }

    // A deleted block or to-do back as it was.
    fun restoreBlock(block: PlannerBlock): Int = write {
        val blocks = getBlocksForDate(block.date)
        when {
            blocks.any { it.id == block.id } -> PlannerWriteResult.MissingBlock
            !fits(block, blocks, block.startMinutes, block.durationMinutes) -> PlannerWriteResult.RejectedOverlap
            else -> insert(block)
        }
    }

    // The list has room for any to-do.
    private fun fits(block: PlannerBlock, among: List<PlannerBlock>, startMinutes: Int, durationMinutes: Int): Boolean =
        block.date == TodoDay || OverlapPolicy.from(among, block.id).canPlace(startMinutes, durationMinutes)

    private fun insert(block: PlannerBlock): Int {
        dao.insertBlock(block)
        return PlannerWriteResult.Success
    }

    // Every write is one transaction.
    private fun write(action: IntSupplier): Int {
        val result = try {
            dao.withTransaction(action)
        } catch (_: IllegalArgumentException) {
            PlannerWriteResult.InvalidInput
        } catch (exception: Exception) {
            // The app keeps no logs, so debug builds crash on unexpected write
            // failures — otherwise the cause is unrecoverable.
            if (BuildConfig.DEBUG) throw exception
            PlannerWriteResult.Failed
        }
        if (result == PlannerWriteResult.Success) onWrite.run()
        return result
    }
}

private fun rowResult(rows: Int): Int =
    if (rows == 1) PlannerWriteResult.Success else PlannerWriteResult.MissingBlock

private fun normalizeTitle(title: String): String {
    val normalized = title.trim()
    require(normalized.isNotEmpty() && normalized.length <= MaxTitleLength)
    return normalized
}
