package com.lightnotes.app.ui

import android.content.Context
import android.widget.*
import androidx.appcompat.app.AlertDialog
import java.math.BigDecimal

internal class QuantityTable(private val context: Context, private val editor: EditText) {
    private val header = "| Позиция | Количество | Ед. |\n| --- | --- | --- |"
    private val original = editor.text.toString()
    private val start = original.indexOf(header)
    private var end = start + header.length
    private data class Row(val name: String, val qty: BigDecimal, val unit: String, var selected: Boolean = false)
    private val rows = mutableListOf<Row>()
    private fun number(s: String) = s.trim().replace(',', '.')
        .takeIf { it.matches(Regex("[0-9]{1,15}(\\.[0-9]{1,8})?")) }?.toBigDecimalOrNull()
    private fun format(q: BigDecimal) = q.stripTrailingZeros().toPlainString().replace('.', ',')
    private fun warn(s: String) = Toast.makeText(context, s, Toast.LENGTH_LONG).show()

    fun open() {
        if (start >= 0) {
            if ((start > 0 && original[start-1] != '\n') || original.lastIndexOf(header) != start ||
                (end < original.length && original[end] != '\n')) {
                warn("Оставьте одну таблицу позиций с заголовком на отдельной строке")
                return
            }
            while (original.startsWith("\n|", end)) {
                val next = original.indexOf('\n', end+1).let { if (it < 0) original.length else it }
                val cells = original.substring(end+1, next).split('|').map { it.trim() }
                val q = cells.getOrNull(2)?.let { number(it) }
                if (cells.size != 5 || cells.first().isNotEmpty() || cells.last().isNotEmpty() ||
                    q == null || cells[1].isBlank() || cells[3].isBlank()) {
                    warn("Проверьте строку таблицы №" + (rows.size+1))
                    return
                }
                rows.add(Row(cells[1], q, cells[3]))
                end = next
            }
        }
        val panel = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val list = ListView(context).apply { choiceMode = ListView.CHOICE_MODE_MULTIPLE }
        val totals = TextView(context).apply { setPadding(32,16,32,16) }
        val actions = LinearLayout(context)
        panel.addView(list, LinearLayout.LayoutParams(-1, (context.resources.displayMetrics.heightPixels * 0.35).toInt(), 1f))
        panel.addView(ScrollView(context).apply { addView(totals) }, LinearLayout.LayoutParams(-1,(72 * context.resources.displayMetrics.density).toInt()))
        panel.addView(actions)
        fun update() {
            val picked = rows.filter { it.selected }
            val sums = picked.ifEmpty { rows }.groupBy { it.unit }.map { (u, group) ->
                format(group.fold(BigDecimal.ZERO) { a, r -> a + r.qty }) + " " + u
            }
            totals.text = if (rows.isEmpty()) "Добавьте первую позицию" else
                (if (picked.isEmpty()) "Всего" else "Выбрано " + picked.size) + " · " + sums.joinToString("  •  ")
        }
        fun refresh() {
            val pos = list.firstVisiblePosition
            list.clearChoices()
            list.adapter = ArrayAdapter(context, android.R.layout.simple_list_item_multiple_choice,
                rows.map { it.name + "   " + format(it.qty) + " " + it.unit })
            rows.forEachIndexed { i,r -> list.setItemChecked(i,r.selected) }
            list.setSelection(pos.coerceAtLeast(0))
            update()
        }
        list.setOnItemClickListener { _,_,i,_ -> rows[i].selected = list.isItemChecked(i); update() }
        list.setOnItemLongClickListener { _,_,i,_ -> edit(i, ::refresh); true }
        fun action(label: String, run: () -> Unit) {
            actions.addView(Button(context).apply {
                text = label
                setAllCaps(false)
                textSize = 12f
                setPadding(0,0,0,0)
                setOnClickListener { run() }
            }, LinearLayout.LayoutParams(0,-2,1f))
        }
        action("+ Строка") { edit(-1, ::refresh) }
        action("Изменить") {
            val i = rows.indexOfFirst { it.selected }
            if (rows.count { it.selected } == 1) edit(i, ::refresh) else warn("Выберите одну позицию")
        }
        action("Прибавить") {
            val picked = rows.filter { it.selected }
            if (picked.isEmpty()) warn("Отметьте позиции")
            else if (picked.map { it.unit }.distinct().size > 1) warn("Выберите одинаковые единицы измерения")
            else {
                val input = EditText(context).apply { hint = "0,1" }
                val dialog = AlertDialog.Builder(context).setTitle("К каждой строке, " + picked.first().unit)
                    .setView(input).setPositiveButton("Прибавить", null).setNegativeButton("Отмена", null).show()
                dialog.getButton(-1).setOnClickListener {
                    val q = number(input.text.toString())
                    if (q == null || q.signum() == 0 || picked.any { number(format(it.qty + q)) == null }) {
                        input.error = "Введите положительное число до 15 цифр и 8 знаков после запятой"
                    } else {
                        rows.indices.forEach { i -> if (rows[i].selected) rows[i] = rows[i].copy(qty = rows[i].qty + q) }
                        refresh()
                        dialog.dismiss()
                    }
                }
            }
        }
        refresh()
        val main = AlertDialog.Builder(context).setTitle("Таблица позиций")
            .setView(panel)
            .setPositiveButton("Сохранить", null).setNegativeButton("Отмена",null).show()
        main.getButton(-1).setOnClickListener {
            if (editor.text.toString() != original) {
                warn("Заметка изменилась. Откройте таблицу заново")
                return@setOnClickListener
            }
            val table = if (rows.isEmpty()) "" else header + rows.joinToString("") {
                "\n| " + it.name + " | " + format(it.qty) + " | " + it.unit + " |"
            }
            if (start >= 0) editor.text.replace(start,end,table)
            else if (table.isNotEmpty()) editor.append((if (original.isEmpty()) "" else "\n\n") + table + "\n\n")
            main.dismiss()
        }
    }

    private fun edit(index: Int, refresh: () -> Unit) {
        val old = rows.getOrNull(index)
        val form = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(36,8,36,8) }
        fun field(label: String, value: String) = EditText(context).apply {
            hint = label
            setSingleLine()
            setText(value)
            form.addView(this)
        }
        val name = field("Позиция",old?.name.orEmpty())
        val qty = field("Количество, например 1,5",old?.let { format(it.qty) }.orEmpty())
        val unit = AutoCompleteTextView(context).apply {
            hint = "Единица измерения"
            setSingleLine()
            setText(old?.unit ?: "шт")
            setAdapter(ArrayAdapter(context,android.R.layout.simple_dropdown_item_1line,
                listOf("шт","кг","г","л","мл","м","см","м²","м³","уп","ч")))
            setOnClickListener { selectAll(); showDropDown() }
            form.addView(this)
        }
        val builder = AlertDialog.Builder(context).setTitle(if (old == null) "Новая позиция" else "Изменить позицию")
            .setView(ScrollView(context).apply { addView(form) })
            .setPositiveButton("Готово",null).setNegativeButton("Отмена",null)
        if (old != null) builder.setNeutralButton("Удалить") { _,_ -> rows.removeAt(index); refresh() }
        val dialog = builder.show()
        dialog.getButton(-1).setOnClickListener {
            val n = name.text.toString().trim()
            val u = unit.text.toString().trim()
            val q = number(qty.text.toString())
            when {
                n.isBlank() || '|' in n -> name.error = "Введите название без символа |"
                q == null -> qty.error = "Пример 1,25. До 8 знаков после запятой"
                u.isBlank() || '|' in u -> unit.error = "Введите единицу без символа |"
                else -> {
                    val row = Row(n,q,u,old?.selected ?: false)
                    if (old == null) rows.add(row) else rows[index] = row
                    refresh()
                    dialog.dismiss()
                }
            }
        }
    }
}

