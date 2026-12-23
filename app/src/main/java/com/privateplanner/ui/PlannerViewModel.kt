package com.privateplanner.ui

import android.util.LongSparseArray
import com.privateplanner.Reminders
import com.privateplanner.Worker
import com.privateplanner.data.PlannerRepository
import com.privateplanner.data.PlannerWriteResult
import com.privateplanner.domain.OverlapPolicy
import com.privateplanner.domain.PlannerBlock
import com.privateplanner.domain.PlannerBlockOrder
import com.privateplanner.domain.TimeSnapper
import com.privateplanner.domain.TodoDay
import com.privateplanner.domain.isBlankTitle
import com.privateplanner.onMain
import java.time.LocalDate
import java.util.Collections
import java.util.Arrays
import java.util.function.IntSupplier
import java.util.function.ObjIntConsumer
import kotlin.math.abs

// The sheet that is open: its kind, and the minute a new block starts at or the id of the
// block to rename or act on. One kind with a number, not a type each: a type is a class.
// `keepsText` is a new block's that follows a tap on a to-do, which leaves what is typed.
class PlannerSheet(val kind: Int, val value: Long, val keepsText: Boolean = false) {
    companion object {
        const val Create = 0
        const val Rename = 1
        const val Actions = 2
        const val Date = 3
    }
}

// The same each time, so asking for the date sheet while it is open changes nothing.
private val DateJump = PlannerSheet(PlannerSheet.Date, 0)

// A message above the navigation bar. One for a deleted block holds it, to put it back. One
// for a to-do holds that and, where it was put on the day, which day and the sheet it was
// put there from.
class PlannerSnackbar(
    val message: String,
    val deletedBlock: PlannerBlock? = null,
    val plannedOn: LocalDate? = null,
    val plannedFrom: PlannerSheet? = null
) {
    val ofTodo: Boolean get() = deletedBlock?.date == TodoDay

    // The worker's: whether a to-do's deletion took it off the list. One that had just been put
    // on the day is not to be put back as well.
    var tookOff = false
}

// What the planner shows and everything that changes it. Main thread only: reads and
// writes run on the worker thread and their results come back here, in the order they ran.
// It outlives a change of configuration with its activity.
class PlannerViewModel(
    private val repository: PlannerRepository,
    private val reminders: Reminders
) {
    private val launchedAt = TimeSnapper.localNowMillis()

    @Volatile // The worker skips queued reads that are no longer near this day.
    var selectedDate: LocalDate = TimeSnapper.dateOf(launchedAt)
        private set

    // Whether the week holding the selected day is on show in the day's place. Read by the
    // worker as the day is.
    @Volatile
    var week = false
        private set

    // The day the week was come into from, which leaving the week returns to. Acting on
    // another of its days selects that day and leaves this one as it is.
    var weekHome: LocalDate = selectedDate
        private set

    // The selected day's blocks only: its neighbours are cached privately, so reading
    // them ahead changes nothing on screen.
    var blocks: List<PlannerBlock> = Collections.emptyList()
        private set

    // What is still to be done and has no time yet, the newest first.
    var todos: List<PlannerBlock> = Collections.emptyList()
        private set

    var sheet: PlannerSheet? = null
        private set

    var sheetError: String? = null
        private set

    var snackbar: PlannerSnackbar? = null
        private set

    val remindersOn: Boolean get() = reminders.enabled

    // The screen, while it is showing: called after every change to the state above.
    var onChange: Runnable? = null

    // Where the timeline opens, taken once by its first layout.
    private var scrollTarget: Int? = TimeSnapper.minuteOfDay(launchedAt)

    fun takeScrollTarget(): Int? = scrollTarget.also { scrollTarget = null }

    // The selected day and its neighbours, for an instant swipe; with the week on show, that
    // week and the one either side of it.
    private val dayCache = HashMap<LocalDate, List<PlannerBlock>>()
    private val loadingDays = HashSet<LocalDate>()

    // A neighbouring day as it is cached, for a day swipe to show before it is selected.
    fun cachedBlocks(date: LocalDate): List<PlannerBlock>? = dayCache[date]

    // What is on screen but not yet saved, by block, each as it will be: moved, resized or put
    // back. One being deleted is on its way to a day that never comes.
    private val pending = LongSparseArray<PlannerBlock>()
    private var sheetWriting = false

    init {
        load(selectedDate)
        // Behind the day, which the first frame waits for.
        Worker.execute {
            val read = readTodos()
            onMain {
                todos = read
                if (sheet != null) changed()
            }
        }
    }

    private fun readTodos(): List<PlannerBlock> = repository.getBlocksForDate(TodoDay).also(Collections::reverse)

    private fun changed() {
        onChange?.run()
    }

    // Prioritise the visible week. Each batch reads only missing days, and
    // shares in-flight reads with day mode, even during a pinch or rapid swipe.
    private fun load(date: LocalDate) {
        if (week) {
            val monday = date.weekStart()
            loadDays(monday, 7)
            loadDays(monday.plusDays(7), 7)
            loadDays(monday.minusDays(7), 7)
        } else {
            loadDays(date.minusDays(1), 3)
        }
    }

    private fun loadDays(first: LocalDate, count: Int) {
        val days = ArrayList<LocalDate>(count)
        for (offset in 0 until count) {
            val day = first.plusDays(offset.toLong())
            if (!dayCache.containsKey(day) && loadingDays.add(day)) days.add(day)
        }
        if (days.isEmpty()) return
        Worker.execute {
            val read = days.map { if (keeps(it)) repository.getBlocksForDate(it) else null }
            onMain {
                var retry = false
                var refresh = false
                for (index in days.indices) {
                    val day = days[index]
                    loadingDays.remove(day)
                    val rows = read[index]
                    if (rows == null) {
                        if (keeps(day)) retry = true
                    } else if (publish(day, rows, quiet = true)) refresh = true
                }
                if (refresh) changed()
                if (retry) load(selectedDate)
            }
        }
    }

    // What is cached and read: the selected day and its neighbours or, with the week on
    // show, that week and the one either side of it.
    private fun keeps(date: LocalDate): Boolean {
        val selected = selectedDate
        if (!week) return date.isNear(selected)
        val days = date.toEpochDay() - selected.weekStart().toEpochDay()
        return days >= -7 && days < 14
    }

    // A read usually confirms what is already shown (the move made ahead of its save, the
    // cached day), and then the list on screen is kept, so nothing is drawn again. Answers
    // whether the screen has something new to show, and says so itself unless told to be quiet.
    private fun publish(date: LocalDate, read: List<PlannerBlock>, quiet: Boolean = false): Boolean {
        if (!keeps(date)) return false
        val selected = date == selectedDate
        val merged = withPending(date, read)
        val before = if (selected) blocks else dayCache[date]
        val shown = if (before != null && merged == before) before else merged
        dayCache[date] = shown
        if (shown === before) return false
        if (selected) blocks = shown else if (!week || date.weekStart() != selectedDate.weekStart()) return false
        if (!quiet) changed()
        return true
    }

    // The cached day again, with whatever is now pending.
    private fun republish(date: LocalDate, quiet: Boolean = false): Boolean =
        dayCache[date]?.let { publish(date, it, quiet) } ?: false

    // A successful deletion, restoration or already-snapped time edit exactly matches its
    // preview. Rejections and legacy unsnapped values still reconcile with the stored day, or
    // with both days of a block that goes `to` another.
    private fun write(
        date: LocalDate,
        action: IntSupplier,
        previewed: Boolean = false,
        ofTodo: Boolean = false,
        to: LocalDate = date,
        done: ObjIntConsumer<List<PlannerBlock>>
    ) {
        Worker.execute {
            val result = action.asInt
            val read = if (previewed && result == PlannerWriteResult.Success) null else repository.getBlocksForDate(date)
            val there = if (to == date) null else repository.getBlocksForDate(to)
            val left = if (ofTodo) readTodos() else null
            onMain {
                if (left != null) todos = left
                done.accept(read ?: Collections.emptyList(), result)
                val here = read != null && publish(date, read, quiet = true)
                if (there != null && publish(to, there, quiet = true) || here) changed()
            }
        }
    }

    fun shiftDay(days: Long) {
        selectDay(selectedDate.plusDays(days))
    }

    fun returnToToday() {
        selectDay(TimeSnapper.dateOf(TimeSnapper.localNowMillis()))
    }

    // The same day of another week.
    fun shiftWeek(weeks: Long) {
        weekHome = weekHome.plusWeeks(weeks)
        selectDay(selectedDate.plusWeeks(weeks))
    }

    fun jumpTo(date: LocalDate) {
        weekHome = date
        selectDay(date)
        dismissSheet()
    }

    // The week holding the selected day in the day's place, or the day it was come into
    // from again.
    fun showWeek(on: Boolean) {
        if (week == on) return
        if (on) weekHome = selectedDate
        week = on
        if (!on) {
            selectedDate = weekHome
            blocks = dayCache[weekHome] ?: Collections.emptyList()
            dayCache.keys.retainAll { keeps(it) }
        }
        changed()
        load(selectedDate)
    }

    // Out of the week and into one of its days, by choice.
    fun openDay(date: LocalDate) {
        weekHome = date
        showWeek(false)
    }

    fun openCreate(startMinutes: Int) {
        showSheet(PlannerSheet(PlannerSheet.Create, TimeSnapper.floorToValidStart(startMinutes).toLong()))
    }

    fun openActions(blockId: Long) {
        showSheet(PlannerSheet(PlannerSheet.Actions, blockId))
    }

    fun openRename(blockId: Long) {
        showSheet(PlannerSheet(PlannerSheet.Rename, blockId))
    }

    fun openDateJump() {
        showSheet(DateJump)
    }

    fun dismissSheet() {
        showSheet(null)
    }

    // `again` is the keyboard's key, which adds the block and leaves the sheet for the
    // next one, starting where this one ends: a morning is written down in a row.
    fun createBlock(title: String, again: Boolean = false) {
        val current = sheet?.takeIf { it.kind == PlannerSheet.Create } ?: return
        val date = selectedDate
        val start = current.value.toInt()
        sheetWrite(current, title, if (again) start else -1) { repository.createBlock(date, start, title) }
    }

    // On the list instead of the day, the sheet staying as it is for the next.
    fun createTodo(title: String) {
        val current = sheet?.takeIf { it.kind == PlannerSheet.Create } ?: return
        sheetWrite(current, title, -1, next = PlannerSheet(PlannerSheet.Create, current.value)) { repository.createTodo(title) }
    }

    // A to-do on the day where the sheet is open for, as if it had been typed there and
    // added with the keyboard's key.
    fun planTodo(todo: PlannerBlock) {
        val current = sheet?.takeIf { it.kind == PlannerSheet.Create } ?: return
        val date = selectedDate
        val start = current.value.toInt()
        val added = PlannerSnackbar("Added", todo, date, PlannerSheet(PlannerSheet.Create, current.value, keepsText = true))
        sheetWrite(current, todo.title, start, added) { repository.createBlock(date, start, todo.title, todo) }
    }

    // Gone from the list at once and deleted behind, as a block is.
    fun deleteTodo(todo: PlannerBlock) {
        todos = todos.filter { it.id != todo.id }
        val deleted = PlannerSnackbar("Deleted", todo)
        snackbar = deleted
        changed()
        write(selectedDate, {
            repository.deleteBlock(TodoDay, todo.id).also { deleted.tookOff = it == PlannerWriteResult.Success }
        }, previewed = true, ofTodo = true) { _, result ->
            if (result != PlannerWriteResult.Success) showMessage("Could not delete")
        }
    }

    fun renameBlock(title: String) {
        val current = sheet?.takeIf { it.kind == PlannerSheet.Rename } ?: return
        // A rename sheet is open only over its block's day.
        val date = selectedDate
        sheetWrite(current, title, -1) { repository.updateTitle(date, current.value, title) }
    }

    // The sheet for the block after the one just added at `start`, or none where the day
    // has run out.
    private fun nextInRow(start: Int, written: List<PlannerBlock>, keepsText: Boolean): PlannerSheet? {
        if (start < 0) return null
        // Rows are ordered by start and then ID, with the newest tied start last.
        val end = written.lastOrNull { it.startMinutes == start }?.endMinutes ?: return null
        if (end > TimeSnapper.MinutesPerDay - TimeSnapper.MinimumDurationMinutes) return null
        return PlannerSheet(PlannerSheet.Create, end.toLong(), keepsText)
    }

    // A sheet's write keeps running if the sheet goes away meanwhile: the user asked for
    // it, so a late failure surfaces as a message instead of a silently lost write. One of a
    // to-do either has the sheet to go on with or says that it was put on the day.
    private fun sheetWrite(
        current: PlannerSheet,
        title: String,
        rowStart: Int,
        added: PlannerSnackbar? = null,
        next: PlannerSheet? = null,
        action: IntSupplier
    ) {
        if (title.isBlankTitle() || sheetWriting) return
        sheetWriting = true
        setSheetError(null)
        write(selectedDate, action, ofTodo = added != null || next != null) { written, result ->
            sheetWriting = false
            val error = when (result) {
                PlannerWriteResult.Success -> null
                PlannerWriteResult.NoSpace,
                PlannerWriteResult.RejectedOverlap -> "No space here"
                else -> "Could not save"
            }
            if (error == null && added != null) snackbar = added
            if (sheet === current) {
                if (error == null) showSheet(next ?: nextInRow(rowStart, written, added != null)) else setSheetError(error)
            } else if (error != null) {
                showMessage(error)
            }
        }
    }

    // Only ever asked for a block on screen, whose displayed copy is what undo restores.
    // Gone from the screen at once and deleted behind, as a move is saved.
    fun deleteBlock(blockId: Long) {
        val block = block(blockId) ?: return
        val gone = block.copy(date = LocalDate.MIN)
        pending.put(blockId, gone)
        sheet = null
        sheetError = null
        snackbar = PlannerSnackbar("Deleted", block)
        republish(block.date)
        write(block.date, { repository.deleteBlock(block.date, blockId) }, previewed = true) { _, result ->
            if (pending[blockId] === gone) pending.remove(blockId)
            if (result != PlannerWriteResult.Success) showMessage("Could not delete")
        }
    }

    fun undoDelete(from: PlannerSnackbar) {
        val block = from.deletedBlock
        if (snackbar !== from || block == null) return
        if (from.ofTodo) return undoTodo(from, block)
        pending.put(block.id, block)
        republish(block.date, quiet = true)
        clearSnackbar(from)
        write(block.date, { repository.restoreBlock(block) }, previewed = true) { _, result ->
            if (pending[block.id] === block) pending.remove(block.id)
            if (result == PlannerWriteResult.RejectedOverlap) {
                showMessage("Could not restore; that time is no longer available")
            } else if (result != PlannerWriteResult.Success) {
                showMessage("Could not restore")
            }
        }
    }

    // Back on the list, with the sheet open for where it had been put on the day.
    private fun undoTodo(from: PlannerSnackbar, todo: PlannerBlock) {
        clearSnackbar(from)
        val day = from.plannedOn ?: selectedDate
        write(day, {
            when {
                from.plannedOn != null -> repository.moveBlock(day, todo)
                from.tookOff -> repository.restoreBlock(todo)
                else -> PlannerWriteResult.Success
            }
        }, ofTodo = true) { _, result ->
            if (result != PlannerWriteResult.Success) {
                showMessage("Could not restore")
            } else if (from.plannedFrom != null && sheet?.kind == PlannerSheet.Create && day == selectedDate) {
                showSheet(from.plannedFrom)
            } else {
                changed()
            }
        }
    }

    fun clearSnackbar(from: PlannerSnackbar) {
        if (snackbar !== from) return
        snackbar = null
        changed()
    }

    // Blocks of the selected day that were lifted together, by the same number of minutes:
    // on screen at once and saved behind in one write, all of them or none. The ids are in order.
    fun shiftBlocks(ids: LongArray, deltaMinutes: Int) {
        val date = selectedDate
        val shifted = arrayOfNulls<PlannerBlock>(ids.size)
        for (block in blocks) {
            val index = Arrays.binarySearch(ids, block.id)
            if (index < 0) continue
            shifted[index] = block.copy(startMinutes = block.startMinutes + deltaMinutes).also { pending.put(block.id, it) }
        }
        republish(date)
        write(date, { repository.shiftBlocks(date, ids, deltaMinutes) }) { _, result ->
            // A later change to one of them has taken that one over.
            for (index in ids.indices) if (pending[ids[index]] === shifted[index]) pending.remove(ids[index])
            if (result != PlannerWriteResult.Success) showUnsaved(result)
        }
    }

    fun resizeBlock(block: PlannerBlock, durationMinutes: Int): Boolean =
        place(block, block.copy(durationMinutes = TimeSnapper.clampDuration(block.startMinutes, TimeSnapper.snapDurationToNearest(durationMinutes))))

    // To another time of its day or, from the week, to another day.
    fun moveBlock(block: PlannerBlock, toDate: LocalDate, startMinutes: Int): Boolean =
        place(block, block.copy(date = toDate, startMinutes = TimeSnapper.clampStart(TimeSnapper.floorToSnap(startMinutes), block.durationMinutes)))

    // On screen at once and saved behind. A save that fails leaves the block as stored.
    private fun place(block: PlannerBlock, to: PlannerBlock): Boolean {
        if (to == block) return false
        val away = to.date != block.date
        pending.put(block.id, to)
        val here = republish(block.date, quiet = true)
        if (away && republish(to.date, quiet = true) || here) changed()
        val previewed = !away && OverlapPolicy.isValidCandidate(to.startMinutes, to.durationMinutes)
        write(block.date, { repository.moveBlock(block.date, to) }, previewed, to = to.date) { _, result ->
            val failed = result != PlannerWriteResult.Success
            // A later change to the same block has taken over, and its result settles both. One
            // made on a day the block never reached cannot: it is dropped with this.
            if (pending[block.id] === to || failed && away) {
                pending.remove(block.id)
                if (failed) showUnsaved(result)
            }
        }
        return true
    }

    private fun showUnsaved(result: Int) =
        showMessage(if (result == PlannerWriteResult.RejectedOverlap) "No space there" else "Could not save")

    fun setRemindersOn(on: Boolean) {
        reminders.enabled = on
        changed()
        reminders.syncSoon()
    }

    // The date sheet that asked covers the bottom of the screen, where the message appears,
    // so it closes: the message would otherwise come and go unseen beneath it.
    fun notificationsBlocked() {
        dismissSheet()
        showMessage("Turn on notifications in system settings")
    }

    // With the week on show one of its days may be selected, the week staying as it is: a
    // sheet is about to open for it, or the week to open out into it.
    fun selectDay(date: LocalDate) {
        if (date == selectedDate) return
        val sameWeek = week && date.weekStart() == selectedDate.weekStart()
        selectedDate = date
        if (!sameWeek) dayCache.keys.retainAll { keeps(it) }
        blocks = dayCache[date] ?: Collections.emptyList()
        changed()
        if (!sameWeek) load(date)
    }

    internal fun block(blockId: Long): PlannerBlock? = blocks.firstOrNull { it.id == blockId }

    // A day as read, with what is on screen ahead of its save: a block bound for another day
    // gone from this one and standing on that one, and moves and resizes within the day.
    private fun withPending(date: LocalDate, read: List<PlannerBlock>): List<PlannerBlock> {
        var merged: ArrayList<PlannerBlock>? = null
        for (index in 0 until pending.size()) {
            val bound = pending.valueAt(index)
            val at = read.indexOfFirst { it.id == bound.id }
            if (at < 0 && bound.date != date) continue
            val blocks = merged ?: ArrayList(read).also { merged = it }
            if (at >= 0) blocks.remove(read[at])
            if (bound.date == date) blocks.add(if (at < 0) bound else bound.copy(title = read[at].title))
        }
        merged?.sortWith(PlannerBlockOrder)
        return merged ?: read
    }

    private fun showMessage(message: String) {
        snackbar = PlannerSnackbar(message)
        changed()
    }

    private fun showSheet(value: PlannerSheet?) {
        if (sheet === value && sheetError == null) return
        sheet = value
        sheetError = null
        changed()
    }

    private fun setSheetError(message: String?) {
        if (sheetError == message) return
        sheetError = message
        changed()
    }
}

private fun LocalDate.isNear(day: LocalDate): Boolean = abs(toEpochDay() - day.toEpochDay()) <= 1

// The Monday of a day's week.
internal fun LocalDate.weekStart(): LocalDate = minusDays((dayOfWeek.value - 1).toLong())
