package com.lightnotes.app.ui

import android.app.TimePickerDialog
import android.text.InputType
import android.text.method.DigitsKeyListener
import android.view.View
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.doAfterTextChanged
import com.lightnotes.app.R
import com.lightnotes.app.core.model.*
import java.time.*

internal fun JournalActivity.chooseItem() {
    val items = model.days.catalog(kind)
    if (items.isEmpty()) return editItem()
    panel(kind.add) { sheet ->
        val search = put(entryField("Название"))
        search.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_search, 0, 0, 0)
        search.compoundDrawablePadding = px(10)
        gap(14)
        put(label(if (model.days.isEmpty()) "Упражнения" else "Недавние", 15, true, R.color.text_secondary))
        gap(4)
        val results = put(stack())
        val create = put(actionButton("＋  " + kind.create).tap {
            sheet.dismiss()
            editItem(initialName = search.text.toString().trim())
        })
        fun list(text: String) {
            results.removeAllViews()
            val matches = items.filter { it.name.contains(text.trim(), ignoreCase = true) }
            if (matches.isEmpty()) results.put(label("Такого названия ещё нет", color = R.color.text_secondary), FILL, 48)
            for (item in matches.take(6)) {
                val row = results.put(stack(true).apply { pad(5, 6); minimumHeight = px(48) }.tap {
                    sheet.dismiss()
                    editItem(item)
                })
                row.put(label(item.name, 17), 0, WRAP, 1f)
                row.put(label(item.unit, 15, color = R.color.text_secondary).apply { maxWidth = px(96) }, WRAP)
                results.rule()
            }
            if (matches.size > 6) results.put(label("Введите часть названия для поиска", 14, color = R.color.text_secondary))
            results.gap(14)
            create.text = "＋  " + kind.create
        }
        search.doAfterTextChanged { list(it.toString()) }
        list("")
    }
}

private fun JournalActivity.number(hint: String, value: String) =
    entryField(hint, value, 16).apply {
        keyListener = DigitsKeyListener.getInstance("0123456789.,")
        setRawInputType(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
        setSelectAllOnFocus(true)
    }

internal fun JournalActivity.editItem(item: JournalItem? = null, index: Int = -1, initialName: String = "") {
    val editing = index >= 0
    val date = model.date
    panel(if (editing) "Изменить запись" else kind.add) { sheet ->
        put(label(date.caption(), 15, true, R.color.text_secondary))
        gap(12)
        val name = put(entryField("Название", item?.name ?: initialName))
        gap(12)
        val titles = put(stack(true))
        val values = put(stack(true))
        val units = when (kind) {
            JournalKind.SPORT -> listOf("раз", "км", "м", "мин", "с", "кг")
            JournalKind.MEDS -> listOf("табл.", "капс.", "мл", "мг", "кап.")
            JournalKind.CUSTOM -> listOf("шт.", "кг", "г", "л", "мл", "мин")
        }
        titles.put(label("Количество", 14, true, R.color.text_secondary), 0, WRAP, 1f)
        titles.gap(10)
        titles.put(label("Единица", 14, true, R.color.text_secondary), 0, WRAP, 1f)
        titles.pad(2, 4)
        val amount = values.put(number("Количество", item?.amount?.display() ?: if (medicine) "" else "1"), 0, WRAP, 1f)
        values.gap(10)
        val unit = values.put(entryField("Свой вариант", item?.unit ?: if (medicine) "" else units.first(), 18), 0, WRAP, 1f)
        fun choices(options: List<String>, field: EditText) {
            gap(5)
            val group = put(stack(true))
            options.forEachIndexed { i, option ->
                if (i > 0) group.gap(4)
                group.put(label(option, 14, true, center = true).apply {
                    background = rounded(R.color.search_fill, 10)
                    minimumHeight = px(40)
                }.tap {
                    field.setText(option)
                    field.setSelection(option.length)
                }, 0, WRAP, 1f)
            }
        }
        choices(units, unit)
        gap(14)
        val step = number("Шаг", item?.step?.display() ?: "1")
        var time = item?.time ?: LocalTime.of(8, 0)
        var actual = item?.doneAt
        if (medicine) {
            val line = put(stack(true))
            line.put(label("Время приёма", 16, true), 0, WRAP, 1f)
            val scheduled = line.put(label(time.toString(), 17, true, center = true).apply {
                background = rounded(R.color.lilac)
            }, 110, 46)
            scheduled.tap {
                TimePickerDialog(this@editItem, { _, h, m ->
                    time = LocalTime.of(h, m)
                    scheduled.text = time.toString()
                }, time.hour, time.minute, true).show()
            }
            if (item?.doneAt != null) {
                gap(6)
                val row = put(stack(true))
                row.put(label("Фактически", 16), 0, WRAP, 1f)
                val taken = row.put(label(item.doneAt.toLocalTime().toString(), 17, center = true).apply {
                    background = rounded(R.color.search_fill)
                }, 110, 46)
                taken.tap {
                    val current = requireNotNull(actual)
                    TimePickerDialog(this@editItem, { _, h, m ->
                        actual = date.atTime(h, m)
                        taken.text = date.atTime(h, m).toLocalTime().toString()
                    }, current.hour, current.minute, true).show()
                }
            }
        } else {
            val line = put(stack(true))
            line.put(label("Шаг для − и +", 16, true), 0, WRAP, 1f)
            line.put(step, 110)
            choices(listOf("0,1", "0,5", "1", "5", "10"), step)
        }
        gap(12)
        val repeat = CheckBox(this@editItem).apply {
            text = "Повторять по дням недели"
            textSize = 16f
            setTextColor(context.getColor(R.color.text_primary))
            minimumHeight = px(46)
        }
        val weekdays = mutableSetOf(date.dayOfWeek)
        var until = date.plusWeeks(1)
        if (!editing) {
            put(repeat)
            val options = put(stack().apply { visibility = View.GONE })
            repeat.setOnCheckedChangeListener { _, checked -> options.visibility = if (checked) View.VISIBLE else View.GONE }
            val group = options.put(stack(true))
            for (i in 0L..6L) {
                val d = date.monday().plusDays(i)
                val cell = group.put(label(d.caption("EE").trimEnd('.'), 15, true, center = true), 0, 42, 1f)
                fun refresh() {
                    val active = d.dayOfWeek in weekdays
                    cell.background = rounded(if (active) R.color.brand_amber else R.color.search_fill)
                    cell.setTextColor(context.getColor(if (active) R.color.fab_icon else R.color.text_primary))
                    cell.isSelected = active
                }
                cell.tap {
                    if (!weekdays.add(d.dayOfWeek)) weekdays.remove(d.dayOfWeek)
                    refresh()
                }
                refresh()
                if (i < 6) group.gap(3)
            }
            options.gap(6)
            val end = options.put(label("До " + until.caption("d MMMM yyyy") + " включительно", 16, true, center = true)
                .apply { background = rounded(R.color.search_fill) }, FILL, 46)
            end.tap {
                pickDate(until) { selected ->
                    if (selected !in date..date.plusYears(1)) message("Выберите дату в течение года от начала")
                    else {
                        until = selected
                        end.text = "До " + until.caption("d MMMM yyyy") + " включительно"
                    }
                }
            }
        }
        gap(10)
        val buttons = put(stack(true))
        if (editing) {
            buttons.put(symbol(R.drawable.ic_delete, "Удалить запись", 12).apply {
                background = rounded(R.color.rose)
            }.tap {
                AlertDialog.Builder(this@editItem).setTitle("Удалить запись за " + date.caption("d MMMM") + "?")
                    .setMessage(item!!.name).setNegativeButton("Отмена", null)
                    .setPositiveButton("Удалить") { _, _ ->
                        sheet.dismiss()
                        replace(index, null)
                    }.show()
            }, 52, 52)
            buttons.gap(10)
        }
        buttons.put(actionButton(if (editing) "Сохранить" else "Добавить").tap save@{
            val label = name.text.toString().trim()
            val measure = unit.text.toString().trim()
            val count = quantity(amount.text.toString())
            val delta = quantity(step.text.toString())
            fun invalid(field: EditText, warning: String) {
                field.requestFocus()
                field.error = warning
            }
            if (!validLabel(label)) return@save invalid(name, "Введите название без символа |")
            if (count == null) return@save invalid(amount, "Укажите число больше нуля, до 6 знаков после запятой")
            if (!validLabel(measure)) return@save invalid(unit, "Укажите единицу без символа |")
            if (delta == null) return@save invalid(step, "Укажите положительный шаг")
            val entry = JournalItem(label, count, measure, delta, if (medicine) time else null, actual)
            if (repeat.isChecked) {
                if (weekdays.isEmpty()) return@save message("Выберите дни недели")
                val next = model.days.repeatOn(date, until, weekdays, entry)
                val added = next.keys.filter { next[it] != model.days[it] }
                if (added.isEmpty()) return@save message("Нет новых дат. Проверьте дни недели и существующие записи")
                model.update(next)
                select(added.minOrNull()!!)
                message("Добавлено записей — " + added.size)
            } else {
                replace(index, entry)
            }
            sheet.dismiss()
        }, 0, WRAP, 1f)
    }
}
