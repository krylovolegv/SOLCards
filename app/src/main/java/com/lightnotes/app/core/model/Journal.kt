package com.lightnotes.app.core.model

import java.math.BigDecimal
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import java.util.UUID

enum class JournalKind(val key: String, val title: String, val add: String, val create: String) {
    SPORT("sport", "Тренировки", "Добавить упражнение", "Новое упражнение"),
    MEDS("meds", "Приём лекарств", "Добавить препарат", "Новый препарат"),
    CUSTOM("custom", "Свой шаблон", "Добавить запись", "Новая запись");

    fun newId() = "soljournal-v1-$key-" + UUID.randomUUID()
    companion object {
        fun fromId(id: String?) = values().firstOrNull { id?.startsWith("soljournal-v1-" + it.key + "-") == true }
    }
}

private val russian = Locale.forLanguageTag("ru-RU")
fun LocalDate.caption(pattern: String = "EEEE, d MMMM"): String =
    format(DateTimeFormatter.ofPattern(pattern, russian)).replaceFirstChar { it.titlecase(russian) }

fun LocalDate.monday(): LocalDate = with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
fun BigDecimal.display(): String = stripTrailingZeros().toPlainString().replace('.', ',')
fun quantity(raw: String): BigDecimal? = raw.trim().takeIf {
    it.matches(Regex("""[0-9]{1,9}([,.][0-9]{1,6})?"""))
}?.replace(',', '.')?.toBigDecimal()?.takeIf { it.signum() > 0 }
fun validLabel(s: String) = s.isNotBlank() && s.none { it == '|' || it.isISOControl() }

data class JournalItem(
    val name: String,
    val amount: BigDecimal,
    val unit: String,
    val step: BigDecimal = BigDecimal.ONE,
    val time: LocalTime? = null,
    val doneAt: LocalDateTime? = null
) {
    init {
        require(validLabel(name) && validLabel(unit))
        require(quantity(amount.display()) != null && quantity(step.display()) != null)
    }
    fun adjusted(direction: Int): JournalItem? {
        val next = amount + step * direction.toBigDecimal()
        return quantity(next.display())?.let { copy(amount = it) }
    }
    fun cleared() = copy(doneAt = null)
    fun summary() = amount.display() + " " + unit
}

typealias JournalDays = Map<LocalDate, List<JournalItem>>

// One Markdown note per journal. The stable global ID distinguishes journals from ordinary
// checklists. Reject unknown or incomplete lines instead of dropping them on the next save.
object JournalFormat {
    fun encode(days: JournalDays): String = buildString {
        days.toSortedMap(reverseOrder()).forEach { (date, items) ->
            if (items.isEmpty()) return@forEach
            appendLine("## $date")
            items.forEach { item ->
                append(if (item.doneAt == null) "- [ ] " else "- [x] ")
                appendLine(listOf(item.name, item.amount.display(), item.unit, item.step.display(),
                    item.time?.toString() ?: "—", item.doneAt?.toString() ?: "—").joinToString(" | "))
            }
        }
    }.trimEnd()

    fun decode(content: String, kind: JournalKind): JournalDays {
        val days = linkedMapOf<LocalDate, MutableList<JournalItem>>()
        var rows: MutableList<JournalItem>? = null
        for (line in content.lineSequence().filter { it.isNotBlank() }) {
            if (line.startsWith("## ")) {
                val date = LocalDate.parse(line.substring(3))
                require(date !in days)
                rows = mutableListOf()
                days[date] = rows
            } else {
                require(line.startsWith("- [ ] ") || line.startsWith("- [x] "))
                val fields = line.drop(6).split(" | ")
                require(fields.size == 6)
                val time = fields[4].takeUnless { it == "—" }?.let { LocalTime.parse(it) }
                val doneAt = fields[5].takeUnless { it == "—" }?.let { LocalDateTime.parse(it) }
                require((time != null) == (kind == JournalKind.MEDS))
                require((doneAt != null) == line.startsWith("- [x] "))
                requireNotNull(rows).add(JournalItem(fields[0], requireNotNull(quantity(fields[1])),
                    fields[2], requireNotNull(quantity(fields[3])), time, doneAt))
            }
        }
        require(days.values.none { it.isEmpty() })
        return days
    }

    fun preview(days: JournalDays): String {
        val day = days.keys.filter { it <= LocalDate.now() }.maxOrNull() ?: days.keys.minOrNull()
            ?: return "Открыть календарь"
        return day.caption("EEEE, d MMMM") + "\n" + days.getValue(day).take(4).joinToString("\n") {
            (if (it.doneAt == null) "○ " else "✓ ") + (it.time?.let { t -> "$t  " } ?: "") + it.name + " · " + it.summary()
        }
    }
}

fun JournalDays.catalog(kind: JournalKind): List<JournalItem> {
    val recent = keys.sortedDescending().flatMap { day -> getValue(day).asReversed() }
    val defaults = if (kind == JournalKind.SPORT) listOf(
        JournalItem("Бег", BigDecimal.ONE, "км", BigDecimal("0.1")),
        JournalItem("Подтягивания", BigDecimal.TEN, "раз"),
        JournalItem("Отжимания", BigDecimal.TEN, "раз"),
        JournalItem("Планка", BigDecimal.ONE, "мин", BigDecimal("0.5"))
    ) else emptyList()
    return (recent + defaults).distinctBy { it.name.lowercase(russian) to it.unit.lowercase(russian) }
        .map { it.cleared() }
}

fun JournalDays.weekTotals(date: LocalDate): List<String> {
    val start = date.monday()
    return (0L..6L).flatMap { get(start.plusDays(it)).orEmpty() }.filter { it.doneAt != null }
        .groupBy { it.name to it.unit }.map { (key, entries) ->
            key.first + "   " + entries.sumOf { it.amount }.display() + " " + key.second
        }
}

fun JournalDays.repeatOn(start: LocalDate, until: LocalDate, weekdays: Set<DayOfWeek>, item: JournalItem): JournalDays {
    require(until in start..start.plusYears(1) && weekdays.isNotEmpty())
    val result = toMutableMap()
    var day = start
    while (day <= until) {
        if (day.dayOfWeek in weekdays) {
            val existing = result[day].orEmpty()
            if (existing.none { it.name.equals(item.name, true) && it.time == item.time && it.unit == item.unit }) {
                result[day] = existing + item.cleared()
            }
        }
        day = day.plusDays(1)
    }
    return result
}
