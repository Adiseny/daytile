package com.privateplanner.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.ActionMode
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import com.privateplanner.R
import com.privateplanner.domain.MaxTitleLength
import com.privateplanner.domain.PlannerBlock
import com.privateplanner.domain.TimeFormatter
import com.privateplanner.domain.isBlankTitle
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.TextStyle
import java.util.Locale
import java.util.function.Consumer
import kotlin.math.ceil
import kotlin.math.min

// Called on the launch warm-up thread: loads the month and weekday text the date sheet
// shows, which the platform then holds for the locale.
internal fun prepareDateSheet(locale: Locale, date: LocalDate) {
    date.format(dateFormatter(MonthTitle, locale))
    DayOfWeek.MONDAY.getDisplayName(TextStyle.NARROW, locale)
}

// Material's placeholder colour (onSurfaceVariant) for each polarity.
private const val PlaceholderOnLight = 0xFF49454F.toInt()
private const val PlaceholderOnDark = 0xFFCAC4D0.toInt()

// The platform's text field, kept to plain text: no spell-check underlines, and a selection
// toolbar that does not offer to share the title with another app.
private const val Placeholder = "What's happening?"

private class TitleInput(context: Context) : EditText(context), ActionMode.Callback {
    init {
        // The platform offers the device's text actions (Read aloud, where there is one) only
        // to a field it can find again by its id.
        id = android.R.id.edit
        customSelectionActionModeCallback = this
    }

    // Read out with the field.
    var problem: String? = null
        set(value) {
            if (field == value) return
            field = value
            sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
        }

    override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
        menu.removeItem(android.R.id.shareText)
        return true
    }

    override fun onPrepareActionMode(mode: ActionMode, menu: Menu) = false

    override fun onActionItemClicked(mode: ActionMode, item: MenuItem) = false

    override fun onDestroyActionMode(mode: ActionMode) = Unit

    override fun isSuggestionsEnabled() = false

    override fun onTextContextMenuItem(id: Int) =
        super.onTextContextMenuItem(if (id == android.R.id.paste) android.R.id.pasteAsPlainText else id)

    // Where it has too little room the placeholder ends in an ellipsis, not part way through
    // a letter, and is still read out whole.
    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        val fitted = TextUtils.ellipsize(Placeholder, paint, (width - paddingLeft - paddingRight).toFloat(), TextUtils.TruncateAt.END)
        // Setting it, even to what it is, asks for another layout.
        if (fitted != hint) hint = fitted
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.hintText = Placeholder
        if (length() == 0) info.text = Placeholder
        info.error = problem
        info.isContentInvalid = problem != null
    }
}

// Title entry for a new block or a rename: the field beside its button, any problem beneath.
// The field is at least 56dp tall, one line of 16sp in bold, 16dp from either side, over a
// placeholder in regular. Its cursor, selection and handles take the ink as the accent of the
// palette's polarity (styles.xml), whose theme also gives the selection toolbar that polarity.
internal class InputSheet(
    context: Context,
    private val colours: PlannerPalette,
    title: String,
    buttonLabel: String,
    private val onSubmit: Consumer<String>,
    // What the keyboard's own key does with the title, blank or not, where that is not what
    // the button does: then the key is the keyboard's Next.
    private val onKey: Consumer<String>? = null,
    // What the button beside does with a title typed: put it on the list for later. With
    // nothing typed it takes back the last change to the list, while there is one to take back.
    private val onLater: Consumer<String>? = null,
    private val onUndo: Runnable? = null
) : LinearLayout(context) {
    private val theme = if (colours.LightBackground) R.style.Theme_Daytile_Day else R.style.Theme_Daytile_Night
    private val input = TitleInput(ContextThemeWrapper(context, theme))
    private val button = PlannerButton(context, colours.Sheet, 24f, pillHeight = 48f)
    private val line = Flow(context)
    private val aside = PlannerButton(context, colours.PrimaryText, 12f, pillHeight = 48f)
    private val error = Label(context, BodyMedium, colours.Delete)
    private val arrow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = colours.MutedText
        strokeWidth = context.dp(2f)
        strokeCap = Paint.Cap.ROUND
    }
    private val keyboard = context.getSystemService(InputMethodManager::class.java)

    val text: String get() = input.text.toString()

    init {
        orientation = VERTICAL
        setPadding(context.px(14f), context.px(10f), context.px(14f), context.px(16f))
        input.apply {
            background = null
            gravity = Gravity.TOP
            includeFontPadding = false
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            typeface = Typeface.DEFAULT_BOLD
            setTextSize(TypedValue.COMPLEX_UNIT_PX, context.sp(16f))
            // The line sits centred in a slot at least 24dp tall between the paddings, an odd
            // pixel going above it.
            val line = paint.fontMetricsInt.run { descent - ascent }
            val slack = (context.px(24f) - line).coerceAtLeast(0)
            val above = (slack + 1) / 2
            val padding = context.px(16f)
            setPadding(padding, padding + above, padding, padding + slack - above)
            minimumHeight = context.px(56f)
            setTextColor(colours.PrimaryText)
            setHintTextColor(if (colours.LightBackground) PlaceholderOnLight else PlaceholderOnDark)
            hint = Placeholder
            // Sentences, corrections, Done.
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
                InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
            imeOptions = (if (onKey != null) EditorInfo.IME_ACTION_NEXT else EditorInfo.IME_ACTION_DONE) or
                EditorInfo.IME_FLAG_NO_FULLSCREEN
            // Never splits a surrogate pair at the limit.
            filters = arrayOf(InputFilter.LengthFilter(MaxTitleLength))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(text: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(text: Editable?) {
                    typeface = if (text.isNullOrEmpty()) Typeface.DEFAULT else Typeface.DEFAULT_BOLD
                    submittable(!text.isBlankTitle())
                    showAside()
                }
            })
            // Done on the keyboard arrives once, with no event; Enter on a physical
            // keyboard arrives as the key goes down and again as it comes up.
            setOnEditorActionListener { _, _, event ->
                if (event == null || event.action == KeyEvent.ACTION_DOWN) {
                    if (onKey != null) onKey.accept(this@InputSheet.text) else submit()
                }
                true
            }
        }
        button.label.text = buttonLabel
        button.setOnClickListener { submit() }
        line.addView(input, Flow.Cell(0))
        line.addView(button, Flow.Cell(height = context.px(48f), before = context.px(10f)))
        addView(line)
        aside.accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        aside.setOnClickListener {
            val typed = text
            if (typed.isBlankTitle()) onUndo?.run() else onLater?.accept(typed)
        }
        error.setPadding(context.px(16f), context.px(2f), context.px(8f), 0)
        error.visibility = GONE
        addView(error)
        input.setText(title)
        submittable(!title.isBlankTitle())
    }

    private fun submit() {
        val title = text
        if (!title.isBlankTitle()) onSubmit.accept(title)
    }

    private fun submittable(yes: Boolean) {
        button.isEnabled = yes
        button.container = if (yes) colours.PrimaryText else colours.AddButtonDisabled
        button.label.colour = if (yes) colours.Sheet else colours.MutedText
    }

    // The last change to the list, for as long as it can be taken back.
    var undoable: String? = null
        set(value) {
            field = value
            showAside()
        }

    private fun showAside() {
        val typed = !input.text.isBlankTitle()
        if (onLater == null || !typed && undoable == null) return line.removeView(aside)
        aside.label.text = if (typed) "Later" else "Undo"
        aside.label.colour = if (typed) colours.PrimaryText else colours.Delete
        aside.contentDescription = if (typed) "Later, keep on the list" else "$undoable, undo"
        if (aside.parent == null) line.addView(aside, 1, Flow.Cell(height = context.px(48f)))
    }

    // Whether more of the list is behind the box: an arrow in the middle of its edge, where
    // the tiles go behind it. It is a sign and no button.
    var more = false
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (!more) return
        val middle = width / 2f
        val reach = context.dp(7f)
        val top = context.dp(7.5f)
        val tip = context.dp(12.5f)
        canvas.drawLine(middle - reach, top, middle, tip, arrow)
        canvas.drawLine(middle, tip, middle + reach, top, arrow)
    }

    // Emptied for the next block of a row, the keyboard staying up.
    fun clear() = input.setText("")

    // A title to rename opens selected, so typing replaces it; one carried over a change
    // of palette keeps its caret at the end.
    fun open(typed: String?) {
        if (typed == null) input.setSelectAllOnFocus(true) else {
            input.setText(typed)
            input.setSelection(input.length())
        }
        input.requestFocus()
        // Posted: the keyboard only answers the field once its focus has been reported.
        input.post { keyboard.showSoftInput(input, 0) }
    }

    fun setError(message: String?) {
        error.text = message.orEmpty()
        error.visibility = if (message == null) GONE else VISIBLE
        input.problem = message
        // Material's error cursor; before Android 10 it keeps the ink.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            input.textCursorDrawable?.mutate()?.setTint(if (message != null) colours.Delete else colours.PrimaryText)
        }
    }

    // Nothing else hides the keyboard when its field goes with the sheet.
    override fun onDetachedFromWindow() {
        keyboard.hideSoftInputFromWindow(windowToken, 0)
        super.onDetachedFromWindow()
    }
}

// A block's title and time, which rename it when tapped, beside Delete.
internal class ActionsSheet(
    context: Context,
    colours: PlannerPalette,
    onRename: OnClickListener,
    onDelete: OnClickListener
) : Flow(context) {
    private val title = Label(context, TitleMedium, colours.PrimaryText, maxLines = 1, ellipsis = true)
    private val time = Label(context, BodyMedium, colours.MutedText, maxLines = 1, ellipsis = true)
    private val rename = LinearLayout(context)
    private val delete = PlannerButton(context, colours.PrimaryText, 12f, pillHeight = 48f)

    init {
        setPadding(context.px(14f), context.px(12f), context.px(10f), context.px(12f))
        rename.apply {
            orientation = LinearLayout.VERTICAL
            minimumHeight = context.px(56f)
            setPadding(context.px(8f), context.px(6f), context.px(8f), context.px(6f))
            rippleOver(colours.PrimaryText, context.dp(8f))
            setOnClickListener(onRename)
            addView(title)
            time.setPadding(0, context.px(2f), 0, 0)
            addView(time)
        }
        addView(rename, Cell(0))
        delete.label.text = "Delete"
        delete.label.colour = colours.Delete
        delete.setOnClickListener(onDelete)
        addView(delete, Cell(height = context.px(48f)))
    }

    fun bind(block: PlannerBlock) {
        title.text = block.title
        time.text = "${TimeFormatter.range(block.startMinutes, block.durationMinutes)} \u00B7 ${TimeFormatter.duration(block.durationMinutes)}"
        rename.contentDescription = "Rename ${block.title}"
        delete.contentDescription = "Delete ${block.title}"
    }
}

// The notification's own bell, with a slash through it while reminders are off.
private class Bell(context: Context) : View(context) {
    private val icon = context.getDrawable(R.drawable.ic_bell)!!
    private val slash = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    var colour = 0
    var slashed = false

    override fun onDraw(canvas: Canvas) {
        icon.setTint(colour)
        icon.setBounds(0, 0, width, height)
        icon.draw(canvas)
        if (!slashed) return
        val unit = width / 24f
        slash.color = colour
        slash.strokeWidth = 1.6f * unit
        canvas.drawLine(4.6f * unit, 4.6f * unit, 19.4f * unit, 19.4f * unit, slash)
    }
}

// The calendar and week use the same whole-pixel centring for day numbers.
// Only the paint differs. Numeric labels have a single baseline and no wrapping.
internal class DayNumbers(private val paint: Paint) {
    private val metrics = paint.fontMetricsInt

    fun draw(canvas: Canvas, number: String, width: Int, top: Int, height: Int, ink: Int) {
        paint.color = ink
        val x = Math.round((width - ceil(paint.measureText(number))) / 2f)
        val y = top + Math.round((height - metrics.descent + metrics.ascent) / 2f) - metrics.ascent
        canvas.drawText(number, x.toFloat(), y.toFloat(), paint)
    }
}

// One day of the month, in a filled pill when selected and a ringed one today.
private class DayCell(context: Context, private val colours: PlannerPalette, private val numbers: DayNumbers) : View(context) {
    private var number = ""
    private var today = false

    init {
        foreground = ripple(colours.PrimaryText, ColorDrawable(-1))
    }

    fun bind(day: Int, selected: Boolean, today: Boolean, spoken: String) {
        number = day.toString()
        isSelected = selected
        this.today = today
        contentDescription = if (today) "Today, $spoken" else spoken
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val inset = context.px(3f).toFloat()
        val radius = min(width - 2 * inset, height - 2 * inset) / 2f
        if (isSelected) {
            canvas.box(inset, inset, width - inset, height - inset, radius, colours.PrimaryText)
        } else if (today) {
            canvas.outline(inset, inset, width - inset, height - inset, radius, context.dp(1f), colours.HourLine)
        }
        numbers.draw(canvas, number, width, 0, height, if (isSelected) colours.Sheet else colours.PrimaryText)
    }
}

// A month to pick a day from, always six rows tall so the sheet keeps one height as the
// months are paged, with the reminders switch and a way back to today beneath.
internal class DateSheet(
    context: Context,
    private val colours: PlannerPalette,
    private val selectedDate: LocalDate,
    private val today: LocalDate,
    visibleMonth: YearMonth?,
    onToggleReminders: OnClickListener,
    private val onSelect: Consumer<LocalDate>
) : LinearLayout(context) {
    private val locale = resources.configuration.locales[0]
    private val monthTitle = Label(
        context, TitleMedium, colours.PrimaryText, centred = true
    )
    private val numbers = DayNumbers(context.textPaint(BodyMedium))
    private val cells = Array(42) { DayCell(context, colours, numbers) }
    private val bell = Bell(context)
    private val reminders = PlannerButton(context, colours.PrimaryText, 15f)

    var visibleMonth: YearMonth = visibleMonth ?: YearMonth.from(selectedDate)
        private set

    init {
        orientation = VERTICAL
        setPadding(context.px(18f), context.px(16f), context.px(18f), context.px(16f))
        addView(
            Flow(context).apply {
                addView(chevron("\u2039", "Previous month", -1), Flow.Cell(context.px(48f), context.px(48f)))
                addView(monthTitle, Flow.Cell(0))
                addView(chevron("\u203A", "Next month", 1), Flow.Cell(context.px(48f), context.px(48f)))
            }
        )
        addView(
            Flow(context).apply {
                setPadding(0, context.px(10f), 0, 0)
                for (day in DayOfWeek.values()) {
                    val label = Label(
                        context, BodyMedium, colours.MutedText, centred = true
                    )
                    label.text = day.getDisplayName(TextStyle.NARROW, locale)
                    addView(label, Flow.Cell(0))
                }
            }
        )
        for (row in 0 until 6) {
            addView(
                Flow(context).apply {
                    for (column in 0 until 7) addView(cells[row * 7 + column], Flow.Cell(0, context.px(48f)))
                }
            )
        }
        reminders.pill.addView(bell, 0, Flow.Cell(context.px(18f), context.px(18f)))
        reminders.label.text = "Reminders"
        reminders.label.setPadding(context.px(7f), 0, 0, 0)
        reminders.contentDescription = "Reminders"
        reminders.setOnClickListener(onToggleReminders)
        val todayButton = PlannerButton(context, colours.PrimaryText, 12f)
        todayButton.label.text = "Today"
        todayButton.setOnClickListener { onSelect.accept(today) }
        addView(
            Flow(context).apply {
                setPadding(0, context.px(8f), 0, 0)
                addView(reminders)
                addView(View(context), Flow.Cell(0, 0))
                addView(todayButton)
            }
        )
        showMonth()
    }

    private fun chevron(glyph: String, description: String, months: Long): View =
        Label(context, ChevronText, colours.PrimaryText, centred = true, lineBox = true).apply {
            text = glyph
            contentDescription = description
            rippleOver(colours.PrimaryText, context.dp(8f))
            setOnClickListener {
                visibleMonth = visibleMonth.plusMonths(months)
                showMonth()
            }
        }

    private fun showMonth() {
        monthTitle.text = visibleMonth.format(dateFormatter(MonthTitle, locale))
        val spoken = dateFormatter(FullDate, locale)
        val leadingBlanks = visibleMonth.atDay(1).dayOfWeek.value - 1
        val daysInMonth = visibleMonth.lengthOfMonth()
        for (index in cells.indices) {
            val cell = cells[index]
            val day = index - leadingBlanks + 1
            if (day in 1..daysInMonth) {
                val date = visibleMonth.atDay(day)
                cell.visibility = VISIBLE
                cell.bind(day, date == selectedDate, date == today, date.format(spoken))
                cell.setOnClickListener { onSelect.accept(date) }
            } else {
                cell.visibility = INVISIBLE
            }
        }
    }

    fun setReminders(on: Boolean) {
        val colour = if (on) colours.PrimaryText else colours.MutedText
        if (bell.colour == colour && bell.slashed == !on) return
        bell.colour = colour
        bell.slashed = !on
        bell.invalidate()
        reminders.label.colour = colour
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) reminders.stateDescription = if (on) "On" else "Off"
    }
}
