package com.lightnotes.app.ui

import android.Manifest
import android.app.DatePickerDialog
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.activity.addCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationManagerCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.lightnotes.app.R
import com.lightnotes.app.core.model.*
import com.lightnotes.app.ui.JournalViewModel.State
import java.time.*
import java.time.format.DateTimeFormatter

class JournalActivity : AppCompatActivity() {
    internal val model by viewModels<JournalViewModel>()
    internal lateinit var kind: JournalKind
    private lateinit var journalId: String
    private lateinit var root: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var body: LinearLayout
    private lateinit var heading: TextView
    private var bell: ImageView? = null
    private var leaving = false
    internal val rows get() = model.days[model.date].orEmpty()
    internal val medicine get() = kind == JournalKind.MEDS
    private val requestNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (allowed) changeReminders(true) else message("Разрешите уведомления для SOLCards в настройках Android")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        journalId = intent.getStringExtra(NoteEditorActivity.EXTRA_GLOBAL_ID).orEmpty()
        kind = JournalKind.fromId(journalId) ?: return finish()
        root = stack().apply { setBackgroundColor(getColor(R.color.bg_main)) }
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(bars.left + px(12), bars.top + px(4), bars.right + px(12), bars.bottom + px(12))
            insets
        }
        root.put(ProgressBar(this), FILL, 64)
        onBackPressedDispatcher.addCallback(this) { closeJournal() }
        model.state.observe(this) { state ->
            when (state) {
                State.MISSING -> { message("Ежедневник удалён или недоступен"); finish() }
                State.UNREADABLE -> AlertDialog.Builder(this).setTitle("Не удалось открыть ежедневник")
                    .setMessage("Содержимое сохранено без изменений. Можно открыть его как текст.")
                    .setPositiveButton("Открыть текст") { _, _ ->
                        startActivity(Intent(this, NoteEditorActivity::class.java)
                            .putExtra(NoteEditorActivity.EXTRA_GLOBAL_ID, journalId))
                        finish()
                    }.setNegativeButton("Назад") { _, _ -> finish() }.setOnCancelListener { finish() }.show()
                State.FAILED -> {
                    leaving = false
                    AlertDialog.Builder(this).setTitle("Не удалось сохранить изменения")
                        .setMessage("Проверьте свободное место на устройстве.")
                        .setPositiveButton("Повторить") { _, _ -> model.save() }
                        .setNegativeButton("Выйти без сохранения") { _, _ -> finish() }
                        .setNeutralButton("Остаться", null).show()
                }
                else -> {
                    if (!::body.isInitialized) buildPage()
                    if (state == State.READY && leaving) finish()
                }
            }
        }
        val date = savedInstanceState?.getLong("selectedDay")?.let { LocalDate.ofEpochDay(it) } ?: LocalDate.now()
        model.open(journalId, kind, intent.getStringExtra("newTitle"),
            intent.getStringExtra(NoteEditorActivity.EXTRA_FOLDER_ID), date)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putLong("selectedDay", model.date.toEpochDay())
        super.onSaveInstanceState(outState)
    }

    private fun closeJournal() {
        when (model.state.value) {
            State.SAVING -> leaving = true
            State.FAILED -> { leaving = true; model.save() }
            else -> finish()
        }
    }

    internal fun message(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    private fun buildPage() {
        root.removeAllViews()
        val toolbar = root.put(stack(true))
        toolbar.put(symbol(R.drawable.ic_arrow_back, "Назад").tap { closeJournal() }, 44, 48)
        heading = toolbar.put(label(model.title, 21, true).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }.tap { rename() }, 0, WRAP, 1f)
        if (medicine) {
            bell = toolbar.put(symbol(R.drawable.journal_bell, "Напоминания").tap { reminders() }, 44, 48)
            refreshBell()
        }
        toolbar.put(symbol(R.drawable.ic_more_vert, "Меню ежедневника").tap { menu() }, 40, 48)
        scroll = root.put(ScrollView(this).apply { isVerticalScrollBarEnabled = false }, FILL, 0, 1f)
        body = stack()
        scroll.addView(body)
        root.gap(8)
        root.put(actionButton("＋  " + kind.add).tap { chooseItem() })
        render()
    }

    internal fun select(day: LocalDate) {
        model.date = day
        render()
        scroll.scrollTo(0, 0)
    }

    internal fun pickDate(day: LocalDate, action: (LocalDate) -> Unit): DatePickerDialog {
        return DatePickerDialog(this, { _, y, m, d -> action(LocalDate.of(y, m + 1, d)) },
            day.year, day.monthValue - 1, day.dayOfMonth).apply {
            datePicker.firstDayOfWeek = java.util.Calendar.MONDAY
            show()
        }
    }

    private fun calendar() {
        val date = model.date
        val nav = body.put(stack(true))
        nav.put(symbol(R.drawable.journal_calendar, "Выбрать дату").tap { pickDate(date, ::select) }, 42, 48)
        nav.put(symbol(R.drawable.journal_left, "Предыдущая неделя").tap { select(date.minusWeeks(1)) }, 40, 48)
        nav.put(label(date.caption("LLLL yyyy"), 18, true, center = true)
            .tap { pickDate(date, ::select) }, 0, WRAP, 1f)
        nav.put(symbol(R.drawable.journal_right, "Следующая неделя").tap { select(date.plusWeeks(1)) }, 40, 48)
        nav.put(label("Сегодня", 12, true, R.color.text_secondary, true).tap { select(LocalDate.now()) }, 58, 48)
        val week = body.put(stack(true).apply { background = rounded(R.color.search_fill); pad(2, 6) })
        for (i in 0L..6L) {
            val day = date.monday().plusDays(i)
            val chosen = day == date
            val cell = week.put(stack().apply {
                gravity = Gravity.CENTER
                contentDescription = day.caption("EEEE, d MMMM yyyy")
                isSelected = chosen
            }.tap { select(day) }, 0, WRAP, 1f)
            cell.put(label(day.caption("EE").trimEnd('.'), 13, false, R.color.text_secondary, true))
            cell.gap(2)
            cell.put(label(day.dayOfMonth.toString(), 17, chosen,
                if (chosen) R.color.fab_icon else R.color.text_primary, true).apply {
                if (chosen) background = rounded(R.color.brand_amber, 22)
            }, 34, 34)
            cell.gap(2)
            cell.put(View(this).apply {
                if (model.days[day].orEmpty().isNotEmpty()) background = rounded(R.color.text_secondary, 3)
            }, 4, 4)
        }
        body.gap(16)
        body.put(label(date.caption(), 21, true).apply { pad(4, 2) })
        body.gap(8)
    }

    internal fun render() {
        heading.text = model.title
        body.removeAllViews()
        calendar()
        if (rows.isEmpty()) {
            body.gap(28)
            val logo = when (kind) {
                JournalKind.SPORT -> R.drawable.journal_sport
                JournalKind.MEDS -> R.drawable.journal_pill
                JournalKind.CUSTOM -> R.drawable.journal_book
            }
            val icon = body.put(symbol(logo, inset = 16).apply {
                background = rounded(if (medicine) R.color.lilac else R.color.mint, 40)
            }, 72, 72)
            (icon.layoutParams as LinearLayout.LayoutParams).gravity = Gravity.CENTER_HORIZONTAL
            body.gap(14)
            body.put(label("На этот день записей нет", 18, true, center = true))
            body.gap(6)
            body.put(label(when (kind) {
                JournalKind.SPORT -> "Выберите упражнение из списка или добавьте своё."
                JournalKind.MEDS -> "Укажите название, количество и время приёма."
                JournalKind.CUSTOM -> "Добавьте название, количество и единицу измерения."
            }, 15, false, R.color.text_secondary, true).apply { pad(16, 0) })
            if (previousDate() != null) {
                body.gap(20)
                body.put(label("Повторить прошлый день", 16, true, center = true).apply {
                    background = rounded(R.color.search_fill)
                }.tap { copyPrevious() }, FILL, 48)
            }
        } else if (medicine) {
            medications()
        } else {
            rows.forEachIndexed { index, item -> workout(index, item) }
        }
        body.gap(12)
    }

    private fun check(index: Int, item: JournalItem): View {
        val done = item.doneAt != null
        val icon = symbol(if (done) R.drawable.ic_check_circle else R.drawable.ic_check_circle_outline,
            (if (done) "Снять отметку " else "Отметить ") + item.name, 7, R.color.text_hint)
        if (done) icon.setColorFilter(0xFF229B42.toInt())
        return icon.tap {
            if (medicine && !done && model.date > LocalDate.now()) {
                message("Нельзя отметить приём за будущий день")
                return@tap
            }
            val now = LocalDateTime.now().withSecond(0).withNano(0)
            if (medicine && !done && model.date != now.toLocalDate()) {
                android.app.TimePickerDialog(this, { _, h, m ->
                    replace(index, item.copy(doneAt = model.date.atTime(h, m)))
                }, item.time!!.hour, item.time.minute, true).apply {
                    setTitle("Фактическое время приёма")
                    show()
                }
            } else replace(index, item.copy(doneAt = if (done) null else now))
        }
    }

    internal fun replace(index: Int, item: JournalItem?) {
        val next = rows.toMutableList()
        if (item == null) next.removeAt(index)
        else if (index < 0) next.add(item)
        else next[index] = item
        model.replace(next)
        render()
    }

    private fun workout(index: Int, item: JournalItem) {
        val group = body.put(stack(true).apply { gravity = Gravity.TOP; pad(2, 10) })
        val icon = when {
            kind == JournalKind.CUSTOM -> R.drawable.journal_book
            item.name.startsWith("Бег", true) -> R.drawable.journal_run
            item.name.startsWith("Подтяг", true) -> R.drawable.journal_bar
            else -> R.drawable.journal_sport
        }
        group.put(symbol(icon).apply { background = rounded(if (kind == JournalKind.CUSTOM) R.color.sky else R.color.mint) }
            .tap { editItem(item, index) }, 48, 48)
        group.gap(12)
        val details = group.put(stack(), 0, WRAP, 1f)
        details.put(label(item.name, 18, true).apply { minimumHeight = px(32) }.tap { editItem(item, index) })
        details.gap(5)
        val control = details.put(stack(true).apply { background = rounded(R.color.bg_surface, 11, true) }, WRAP)
        fun step(sign: String, delta: Int) = label(sign, 23, center = true).apply {
            contentDescription = (if (delta < 0) "Уменьшить " else "Увеличить ") + item.name
        }.tap {
            val value = item.adjusted(delta)
            if (value != null) replace(index, value)
            else message("Измените количество или шаг в карточке записи")
        }
        control.put(step("−", -1), 44, 44)
        control.put(View(this).apply { setBackgroundColor(getColor(R.color.card_border)) }, 1, 42)
        control.put(label(item.summary(), 16, true, center = true).apply {
            minWidth = px(84)
            minimumHeight = px(44)
            pad(6, 3)
        }.tap { editItem(item, index) }, WRAP, WRAP, 1f)
        control.put(View(this).apply { setBackgroundColor(getColor(R.color.card_border)) }, 1, 42)
        control.put(step("+", 1), 44, 44)
        group.put(check(index, item), 44, 44)
        body.rule()
    }

    private fun medications() {
        val total = rows.size
        val done = rows.count { it.doneAt != null }
        body.put(label("Принято $done из $total", 15).apply { gravity = Gravity.END; pad(4, 4) })
        val progress = body.put(stack(true).apply { background = rounded(R.color.search_fill, 8) }, FILL, 14)
        if (done > 0) progress.put(View(this).apply { background = rounded(R.color.brand_amber, 8) }, 0, FILL, done.toFloat())
        if (done < total) progress.put(Space(this), 0, FILL, (total - done).toFloat())
        val grouped = rows.indices.groupBy { rows[it].time!! }.toSortedMap()
        for ((time, indices) in grouped) {
            val part = when (time.hour) {
                in 5..11 -> "Утро"
                in 12..16 -> "День"
                in 17..22 -> "Вечер"
                else -> "Ночь"
            }
            body.gap(16)
            val block = body.put(stack().apply { background = rounded(R.color.bg_surface, 12, true) })
            val section = block.put(stack(true).apply { background = rounded(R.color.lilac, 10); pad(6, 0) })
            section.put(symbol(R.drawable.journal_pill, inset = 8), 38, 38)
            section.gap(4)
            section.put(label("$part · $time", 17, true))
            indices.forEachIndexed { n, index ->
                val item = rows[index]
                if (n > 0) block.rule()
                val row = block.put(stack(true).apply { pad(4, 2) })
                row.put(check(index, item), 44, 46)
                val details = row.put(stack(true).apply { minimumHeight = px(46); pad(4, 3) }
                    .tap { editItem(item, index) }, 0, WRAP, 1f)
                val names = details.put(stack(), 0, WRAP, 1f)
                names.put(label(item.name, 16))
                item.doneAt?.let {
                    names.put(label("Принято в " + it.format(DateTimeFormatter.ofPattern("HH:mm")), 12,
                        color = R.color.text_secondary))
                }
                details.gap(8)
                details.put(label(item.summary(), 15).apply { maxWidth = px(112) }, WRAP)
            }
        }
    }

    private fun previousDate() = model.days.keys.filter { it < model.date }.maxOrNull()

    private fun copyPrevious() {
        val date = previousDate() ?: return message("До выбранной даты записей нет")
        val past = model.days.getValue(date)
        val fresh = past.filter { old -> rows.none { it.name == old.name && it.unit == old.unit && it.time == old.time } }
        if (fresh.isEmpty()) return message("Эти записи уже добавлены")
        AlertDialog.Builder(this).setTitle("Повторить записи за " + date.caption("d MMMM") + "?")
            .setMessage("На " + model.date.caption("d MMMM") + " будут добавлены записи без отметок.\n\n" +
                fresh.joinToString("\n") { (it.time?.let { time -> "$time  " } ?: "") + it.name + " · " + it.summary() })
            .setPositiveButton("Повторить") { _, _ ->
                model.replace(rows + fresh.map { it.cleared() })
                render()
            }.setNegativeButton("Отмена", null).show()
    }

    private fun rename() = askTitle(model.title, "Название") {
        model.update(name = it)
        render()
    }

    private fun menu() {
        val actions = listOf("Повторить прошлый день", "Итоги недели", "Дни с записями", "Переименовать")
        AlertDialog.Builder(this).setItems(actions.toTypedArray()) { _, i ->
            when (i) {
                0 -> copyPrevious()
                1 -> {
                    val start = model.date.monday()
                    val week = (0L..6L).flatMap { model.days[start.plusDays(it)].orEmpty() }
                    val totals = if (medicine) emptyList() else model.days.weekTotals(start)
                    val progress = (if (medicine) "Принято " else "Выполнено ") +
                        week.count { it.doneAt != null } + " из " + week.size
                    AlertDialog.Builder(this).setTitle(start.caption("d MMM") + " — " + start.plusDays(6).caption("d MMM"))
                        .setMessage((listOf(progress, "") + totals).joinToString("\n").trim())
                        .setPositiveButton("Готово", null).show()
                }
                2 -> {
                    val dates = model.days.keys.sortedDescending()
                    if (dates.isEmpty()) message("Пока нет записей")
                    else AlertDialog.Builder(this).setTitle("Дни с записями")
                        .setItems(dates.map { it.caption("EEEE, d MMM yyyy") }.toTypedArray()) { _, pos -> select(dates[pos]) }.show()
                }
                3 -> rename()
            }
        }.show()
    }

    private fun refreshBell() {
        val active = JournalReminder.enabled(this, journalId) && NotificationManagerCompat.from(this).areNotificationsEnabled()
        bell?.setColorFilter(getColor(if (active) R.color.brand_amber else R.color.text_primary))
    }

    private fun changeReminders(on: Boolean) {
        model.enableReminders(on)
        refreshBell()
        message(if (on) "Напоминания включены" else "Напоминания выключены")
    }

    private fun reminders() {
        val on = JournalReminder.enabled(this, journalId)
        AlertDialog.Builder(this).setTitle("Напоминания")
            .setMessage("Уведомления для запланированных записей этого ежедневника. Android может доставить их с задержкой. Названия препаратов в уведомлениях скрыты.")
            .setPositiveButton(if (on) "Выключить" else "Включить") { _, _ ->
                when {
                    on -> changeReminders(false)
                    NotificationManagerCompat.from(this).areNotificationsEnabled() -> changeReminders(true)
                    Build.VERSION.SDK_INT >= 33 -> requestNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                    else -> message("Разрешите уведомления для SOLCards в настройках Android")
                }
            }.setNegativeButton("Отмена", null).show()
    }
}
