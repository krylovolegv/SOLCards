package com.lightnotes.app.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.*
import androidx.appcompat.app.AlertDialog
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.lightnotes.app.R
import com.lightnotes.app.core.model.JournalKind
import kotlin.math.roundToInt

internal const val FILL = ViewGroup.LayoutParams.MATCH_PARENT
internal const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
internal fun Context.px(n: Int) = (n * resources.displayMetrics.density).roundToInt()
internal fun View.pad(x: Int, y: Int = x) = setPadding(context.px(x), context.px(y), context.px(x), context.px(y))
internal fun Context.rounded(color: Int, radius: Int = 12, border: Boolean = false) =
    GradientDrawable().apply {
        setColor(getColor(color))
        cornerRadius = px(radius).toFloat()
        if (border) setStroke(px(1), getColor(R.color.card_border))
    }

internal fun <T : View> T.tap(action: () -> Unit): T = apply {
    isFocusable = true
    foreground = RippleDrawable(ColorStateList.valueOf(0x22000000), null,
        GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = context.px(12).toFloat() })
    setOnClickListener { action() }
}

internal fun Context.stack(horizontal: Boolean = false) = LinearLayout(this).apply {
    orientation = if (horizontal) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
    gravity = if (horizontal) Gravity.CENTER_VERTICAL else Gravity.START
}

internal fun <T : View> LinearLayout.put(child: T, w: Int = FILL, h: Int = WRAP, weight: Float = 0f): T {
    addView(child, LinearLayout.LayoutParams(
        if (w > 0) context.px(w) else w, if (h > 0) context.px(h) else h, weight
    ))
    return child
}

internal fun LinearLayout.gap(dp: Int) = put(Space(context), dp, dp)
internal fun LinearLayout.rule() = put(View(context).apply { setBackgroundColor(context.getColor(R.color.divider)) }, FILL, 1)

internal fun Context.label(value: String, size: Int = 16, bold: Boolean = false,
                           color: Int = R.color.text_primary, center: Boolean = false) =
    TextView(this).apply {
        text = value
        textSize = size.toFloat()
        setTextColor(context.getColor(color))
        if (bold) setTypeface(typeface, Typeface.BOLD)
        gravity = if (center) Gravity.CENTER else Gravity.START or Gravity.CENTER_VERTICAL
    }

internal fun Context.symbol(res: Int, description: String? = null, inset: Int = 10,
                            color: Int = R.color.text_primary) = ImageView(this).apply {
    setImageResource(res)
    setColorFilter(context.getColor(color))
    contentDescription = description
    pad(inset)
}

internal fun Context.actionButton(title: String) = label(title, 17, true, R.color.fab_icon, true).apply {
    background = rounded(R.color.brand_amber, 14)
    minimumHeight = px(52)
    pad(8, 10)
}

internal fun Context.entryField(hintText: String, value: String = "", limit: Int = 80) =
    EditText(this).apply {
        background = rounded(R.color.search_fill)
        setSingleLine()
        setTextColor(context.getColor(R.color.text_primary))
        setHintTextColor(context.getColor(R.color.text_hint))
        textSize = 17f
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        hint = hintText
        contentDescription = hintText
        filters = arrayOf(InputFilter.LengthFilter(limit))
        setText(value)
        minimumHeight = px(48)
        pad(12, 8)
    }

internal fun Context.panel(title: String, content: LinearLayout.(BottomSheetDialog) -> Unit): BottomSheetDialog {
    val sheet = BottomSheetDialog(this)
    val body = stack().apply {
        pad(18, 8)
        background = rounded(R.color.bg_surface, 24)
        put(View(context).apply { background = rounded(R.color.card_border, 4) }, 54, 5)
            .let { (it.layoutParams as LinearLayout.LayoutParams).gravity = Gravity.CENTER_HORIZONTAL }
        gap(8)
        val header = put(stack(true))
        header.put(label(title, 22, true), 0, WRAP, 1f)
        header.put(symbol(R.drawable.ic_close, "Закрыть").tap { sheet.dismiss() }, 44, 44)
        gap(6)
        content(sheet)
        gap(14)
    }
    sheet.setContentView(androidx.core.widget.NestedScrollView(this).apply { addView(body) })
    sheet.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    sheet.setOnShowListener {
        sheet.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            ?.setBackgroundColor(Color.TRANSPARENT)
        sheet.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        sheet.behavior.skipCollapsed = true
    }
    sheet.show()
    return sheet
}

internal fun Context.askTitle(current: String, hint: String, accept: (String) -> Unit) {
    val field = entryField(hint, current)
    val dialog = AlertDialog.Builder(this).setTitle("Название ежедневника")
        .setView(stack().apply { pad(20, 12); put(field) })
        .setPositiveButton(if (current.isBlank()) "Создать" else "Сохранить", null)
        .setNegativeButton("Отмена", null).show()
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        val name = field.text.toString().trim()
        if (name.isBlank()) field.error = "Введите название" else {
            dialog.dismiss()
            accept(name)
        }
    }
}

internal enum class Creation(val caption: String, val icon: Int, val tint: Int, val kind: JournalKind? = null) {
    NOTE("Заметка", R.drawable.journal_book, R.color.peach),
    TASKS("Список дел", R.drawable.journal_tasks, R.color.sky),
    TABLE("Таблица", R.drawable.journal_table, R.color.lilac),
    SPORT("Тренировки", R.drawable.journal_sport, R.color.mint, JournalKind.SPORT),
    MEDS("Приём лекарств", R.drawable.journal_pill, R.color.lilac, JournalKind.MEDS),
    CUSTOM("Свой шаблон", R.drawable.ic_add, R.color.search_fill, JournalKind.CUSTOM)
}

internal fun Context.creationPanel(open: (Creation, String) -> Unit) = panel("Создать") { sheet ->
    Creation.values().forEach { option ->
        if (option == Creation.SPORT) {
            gap(10)
            rule()
            gap(12)
            put(label("Ежедневники", 15, true, R.color.text_secondary))
            gap(6)
        }
        val row = put(stack(true).apply { minimumHeight = px(60); pad(0, 5) })
        row.put(symbol(option.icon).apply { background = rounded(option.tint, 26) }, 48, 48)
        row.gap(14)
        row.put(label(option.caption, 18, true), 0, WRAP, 1f)
        row.put(symbol(R.drawable.journal_right, inset = 4, color = R.color.text_secondary), 30, 30)
        row.tap {
            sheet.dismiss()
            if (option == Creation.CUSTOM) askTitle("", "Например, полив растений") { open(option, it) }
            else open(option, option.caption)
        }
    }
}
