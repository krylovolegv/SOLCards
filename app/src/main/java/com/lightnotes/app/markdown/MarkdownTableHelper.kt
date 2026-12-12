package com.lightnotes.app.markdown

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.text.Layout
import android.text.Spanned
import android.text.method.LinkMovementMethod
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TableLayout
import android.widget.TableRow
import android.widget.TextView
import com.lightnotes.app.core.markdown.MarkdownTextUtils
import io.noties.markwon.Markwon
import java.io.File
import java.io.FileInputStream

data class TableBlock(
    val headers: List<String>,
    val rows: List<List<String>>
)

sealed class MarkdownSegment {
    data class Prose(val text: String, val checkboxOffset: Int) : MarkdownSegment()
    data class Table(val table: TableBlock) : MarkdownSegment()
    data class Image(val altText: String, val uriString: String) : MarkdownSegment()
}

object MarkdownTableHelper {

    private const val MAX_BITMAP_DIM = 2048

    private val BR_REGEX = Regex("(?i)<br\\s*/?>")
    private val AUTOLINK_URL_REGEX = Regex("<(https?://[^>\\s]+)>")
    private val AUTOLINK_MAIL_REGEX = Regex("<(mailto:[^>\\s]+)>")
    private val CODE_FENCE_OPEN_REGEX = Regex("^\\s*(```+|~~~+)(.*)$")
    private val IMAGE_REGEX = Regex("^\\s*!\\[(.*?)\\]\\((.*?)\\)\\s*$")

    fun countCheckboxes(text: String): Int = MarkdownTextUtils.countCheckboxes(text).total

    fun isDelimiterRow(line: String): Boolean {
        val trimmed = line.trim()
        if (!trimmed.contains('|')) return false
        var inner = trimmed
        if (inner.startsWith('|')) inner = inner.substring(1)
        if (inner.endsWith('|')) inner = inner.substring(0, inner.length - 1)
        val cells = inner.split('|')
        if (cells.isEmpty()) return false
        return cells.all { cell ->
            cell.trim().matches(Regex("^:?-+:?$"))
        }
    }

    fun splitTableRow(line: String): List<String> {
        var trimmed = line.trim()
        if (trimmed.startsWith('|')) trimmed = trimmed.substring(1)
        if (trimmed.endsWith('|')) trimmed = trimmed.substring(0, trimmed.length - 1)

        val cells = mutableListOf<String>()
        val sb = StringBuilder()
        var escaped = false

        for (ch in trimmed) {
            if (escaped) {
                if (ch != '|') {
                    sb.append('\\')
                }
                sb.append(ch)
                escaped = false
            } else if (ch == '\\') {
                escaped = true
            } else if (ch == '|') {
                cells.add(sb.toString().trim())
                sb.clear()
            } else {
                sb.append(ch)
            }
        }
        if (escaped) {
            sb.append('\\')
        }
        cells.add(sb.toString().trim())
        return cells
    }

    fun normalizeCellText(raw: String): String {
        var text = raw.replace(BR_REGEX, "\n")
        text = text.replace(AUTOLINK_URL_REGEX, "[$1]($1)")
        text = text.replace(AUTOLINK_MAIL_REGEX, "[$1]($1)")
        return text.trim()
    }

    private fun openingFence(line: String): Pair<Char, Int>? {
        val m = CODE_FENCE_OPEN_REGEX.find(line) ?: return null
        val marker = m.groupValues[1]
        val rest = m.groupValues[2]
        // Single-line fenced snippet like ```code``` closes immediately
        return if (rest.contains(marker[0].toString().repeat(marker.length))) null else marker[0] to marker.length
    }

    private fun isClosingFence(line: String, fenceChar: Char, fenceLen: Int): Boolean {
        val trimmed = line.trim()
        if (trimmed.length < fenceLen) return false
        var count = 0
        while (count < trimmed.length && trimmed[count] == fenceChar) {
            count++
        }
        return count >= fenceLen && trimmed.substring(count).isBlank()
    }

    fun parseSegments(markdown: String): List<MarkdownSegment> {
        if (markdown.isBlank()) {
            return listOf(MarkdownSegment.Prose(markdown, 0))
        }

        val lines = markdown.replace("\r\n", "\n").replace("\r", "\n").split("\n")
        val segments = mutableListOf<MarkdownSegment>()
        val currentProseLines = mutableListOf<String>()
        var runningCheckboxCount = 0
        var fenceChar: Char? = null
        var fenceLen = 0

        var i = 0
        while (i < lines.size) {
            val line = lines[i]

            val activeFence = fenceChar
            if (activeFence != null) {
                if (isClosingFence(line, activeFence, fenceLen)) {
                    fenceChar = null
                    fenceLen = 0
                }
                currentProseLines.add(line)
                i++
                continue
            }

            val openFence = openingFence(line)
            if (openFence != null) {
                fenceChar = openFence.first
                fenceLen = openFence.second
                currentProseLines.add(line)
                i++
                continue
            } else if (CODE_FENCE_OPEN_REGEX.containsMatchIn(line)) {
                // Single-line fenced snippet: treat as prose directly without mutating fence state
                currentProseLines.add(line)
                i++
                continue
            }

            if (IMAGE_REGEX.matches(line)) {
                val match = IMAGE_REGEX.find(line)!!
                val altText = match.groupValues[1]
                val uriString = match.groupValues[2]

                if (currentProseLines.isNotEmpty()) {
                    val proseText = currentProseLines.joinToString("\n")
                    segments.add(MarkdownSegment.Prose(proseText, runningCheckboxCount))
                    runningCheckboxCount += countCheckboxes(proseText)
                    currentProseLines.clear()
                }

                segments.add(MarkdownSegment.Image(altText, uriString))
                i++
                continue
            }

            if (line.contains('|') && i + 1 < lines.size && isDelimiterRow(lines[i + 1])) {
                val headerCells = splitTableRow(line).map { normalizeCellText(it) }

                if (headerCells.isNotEmpty()) {
                    if (currentProseLines.isNotEmpty()) {
                        val proseText = currentProseLines.joinToString("\n")
                        segments.add(MarkdownSegment.Prose(proseText, runningCheckboxCount))
                        runningCheckboxCount += countCheckboxes(proseText)
                        currentProseLines.clear()
                    }

                    val targetColCount = headerCells.size
                    val rows = mutableListOf<List<String>>()
                    i += 2

                    while (i < lines.size) {
                        val rowLine = lines[i]
                        if (CODE_FENCE_OPEN_REGEX.containsMatchIn(rowLine)) break
                        if (rowLine.isBlank() || !rowLine.contains('|')) break

                        val rawCells = splitTableRow(rowLine).map { normalizeCellText(it) }
                        val normalizedRow = if (rawCells.size < targetColCount) {
                            rawCells + List(targetColCount - rawCells.size) { "" }
                        } else if (rawCells.size > targetColCount) {
                            rawCells.take(targetColCount)
                        } else {
                            rawCells
                        }
                        rows.add(normalizedRow)
                        i++
                    }

                    segments.add(MarkdownSegment.Table(TableBlock(headerCells, rows)))
                    continue
                }
            }

            currentProseLines.add(line)
            i++
        }

        if (currentProseLines.isNotEmpty()) {
            val proseText = currentProseLines.joinToString("\n")
            segments.add(MarkdownSegment.Prose(proseText, runningCheckboxCount))
        }

        return if (segments.isEmpty()) listOf(MarkdownSegment.Prose("", 0)) else segments
    }

    private fun buildTableRow(
        context: Context,
        cells: List<String>,
        markwon: Markwon,
        backgroundColor: Int,
        borderColor: Int,
        borderWidth: Int,
        padding: Int,
        minCellWidth: Int,
        maxCellWidth: Int,
        textColor: Int,
        isHeader: Boolean,
        isPrint: Boolean
    ): TableRow {
        val row = TableRow(context).apply {
            layoutParams = TableLayout.LayoutParams(
                if (isPrint) ViewGroup.LayoutParams.MATCH_PARENT else ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setBackgroundColor(backgroundColor)
            dividerDrawable = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(borderColor)
                setSize(borderWidth, borderWidth)
            }
            showDividers = LinearLayout.SHOW_DIVIDER_BEGINNING or
                LinearLayout.SHOW_DIVIDER_MIDDLE or
                LinearLayout.SHOW_DIVIDER_END
        }

        val unit = if (isPrint) TypedValue.COMPLEX_UNIT_DIP else TypedValue.COMPLEX_UNIT_SP
        val size = if (isPrint) 11f else 14f

        cells.forEach { cellText ->
            val tv = TextView(context).apply {
                layoutParams = if (isPrint) {
                    TableRow.LayoutParams(0, TableRow.LayoutParams.WRAP_CONTENT, 1.0f)
                } else {
                    TableRow.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                }
                if (!isPrint) {
                    minWidth = minCellWidth
                    maxWidth = maxCellWidth
                }
                setPadding(padding, padding, padding, padding)
                setTextSize(unit, size)
                if (isHeader) {
                    typeface = Typeface.DEFAULT_BOLD
                }
                setTextColor(textColor)
                setLineSpacing(0f, 1.25f)
                if (isPrint && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    breakStrategy = Layout.BREAK_STRATEGY_SIMPLE
                    hyphenationFrequency = Layout.HYPHENATION_FREQUENCY_NORMAL
                }
                linksClickable = !isPrint
                if (!isPrint) {
                    movementMethod = LinkMovementMethod.getInstance()
                }
            }
            markwon.setMarkdown(tv, cellText)
            row.addView(tv)
        }
        return row
    }

    fun createTableLayout(
        context: Context,
        table: TableBlock,
        markwon: Markwon,
        isNight: Boolean,
        isPrint: Boolean = false
    ): TableLayout {
        val density = context.resources.displayMetrics.density
        val borderWidth = maxOf(1, (1 * density).toInt())
        val padding = if (isPrint) (8 * density).toInt() else (12 * density).toInt()
        val minCellWidth = (88 * density).toInt()
        val maxCellWidth = (240 * density).toInt()

        val borderColor = Color.parseColor(if (isNight) "#2C2C2E" else "#D1D1D6")
        val headerBg = Color.parseColor(if (isNight) "#1C1C1E" else "#F2F2F7")
        val oddRowBg = Color.parseColor(if (isNight) "#121214" else "#FAFAFC")
        val evenRowBg = Color.parseColor(if (isNight) "#000000" else "#FFFFFF")
        val textColor = Color.parseColor(if (isNight) "#F5F5F7" else "#111111")

        val tableLayout = TableLayout(context).apply {
            layoutParams = TableLayout.LayoutParams(
                if (isPrint) ViewGroup.LayoutParams.MATCH_PARENT else ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            isShrinkAllColumns = isPrint
            isStretchAllColumns = true
            dividerDrawable = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(borderColor)
                setSize(borderWidth, borderWidth)
            }
            showDividers = LinearLayout.SHOW_DIVIDER_BEGINNING or
                LinearLayout.SHOW_DIVIDER_MIDDLE or
                LinearLayout.SHOW_DIVIDER_END
        }

        tableLayout.addView(
            buildTableRow(
                context, table.headers, markwon, headerBg, borderColor,
                borderWidth, padding, minCellWidth, maxCellWidth, textColor,
                isHeader = true, isPrint = isPrint
            )
        )

        table.rows.forEachIndexed { rowIndex, rowCells ->
            val bg = if (rowIndex % 2 == 1) oddRowBg else evenRowBg
            tableLayout.addView(
                buildTableRow(
                    context, rowCells, markwon, bg, borderColor,
                    borderWidth, padding, minCellWidth, maxCellWidth, textColor,
                    isHeader = false, isPrint = isPrint
                )
            )
        }

        return tableLayout
    }

    fun decodeSampledBitmap(context: Context, uriString: String, reqWidth: Int): Bitmap? {
        return try {
            val safeReqWidth = reqWidth.coerceIn(256, MAX_BITMAP_DIM)
            val safeReqHeight = MAX_BITMAP_DIM
            val uri = Uri.parse(uriString)
            val openStream: () -> java.io.InputStream? = {
                when (uri.scheme) {
                    "content" -> context.contentResolver.openInputStream(uri)
                    "file" -> {
                        val path = uri.path ?: uriString.removePrefix("file://")
                        val file = File(path)
                        if (file.exists()) FileInputStream(file) else null
                    }
                    else -> {
                        val file = File(uriString.removePrefix("file://"))
                        if (file.exists()) FileInputStream(file) else null
                    }
                }
            }

            val options = BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
            openStream()?.use { BitmapFactory.decodeStream(it, null, options) }

            if (options.outWidth <= 0 || options.outHeight <= 0) return null

            var inSampleSize = 1
            val halfW = options.outWidth / 2
            val halfH = options.outHeight / 2
            while ((halfW / inSampleSize) >= safeReqWidth || (halfH / inSampleSize) >= safeReqHeight) {
                inSampleSize *= 2
            }

            val orientation = try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    openStream()?.use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }
                } else null
            } catch (_: Exception) {
                null
            } ?: ExifInterface.ORIENTATION_NORMAL

            val decodeOptions = BitmapFactory.Options().apply {
                this.inSampleSize = inSampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = openStream()?.use { BitmapFactory.decodeStream(it, null, decodeOptions) }
                ?: return null

            applyExifOrientation(decoded, orientation)
        } catch (_: Throwable) {
            null
        }
    }

    private fun applyExifOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.preScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.preScale(1f, -1f)
            else -> return bitmap
        }
        val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (rotated !== bitmap) {
            bitmap.recycle()
        }
        return rotated
    }

    fun renderSegmentsIntoContainer(
        context: Context,
        container: LinearLayout,
        segments: List<MarkdownSegment>,
        preParsedProse: Map<Int, Spanned>?,
        preDecodedImages: Map<Int, Bitmap>?,
        markwon: Markwon,
        isNight: Boolean,
        isPrint: Boolean,
        textColor: Int,
        imageDecodeWidth: Int,
        onProseBound: ((TextView, Int) -> Unit)? = null
    ) {
        val density = if (isPrint) 2.0f else context.resources.displayMetrics.density
        val textUnit = if (isPrint) TypedValue.COMPLEX_UNIT_DIP else TypedValue.COMPLEX_UNIT_SP

        segments.forEachIndexed { idx, segment ->
            when (segment) {
                is MarkdownSegment.Prose -> {
                    if (segment.text.isNotBlank() || segments.size == 1) {
                        val tv = TextView(context).apply {
                            layoutParams = LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT
                            ).apply {
                                bottomMargin = (12 * density).toInt()
                            }
                            setTextSize(textUnit, if (isPrint) 15f else 16f)
                            setLineSpacing(0f, if (isPrint) 1.35f else 1.4f)
                            setTextColor(textColor)
                        }
                        val preParsed = preParsedProse?.get(idx)
                        if (preParsed != null) {
                            markwon.setParsedMarkdown(tv, preParsed)
                        } else {
                            markwon.setMarkdown(tv, segment.text)
                        }
                        onProseBound?.invoke(tv, segment.checkboxOffset)
                        container.addView(tv)
                    }
                }
                is MarkdownSegment.Table -> {
                    val tableView: View = if (isPrint) {
                        createTableLayout(context, segment.table, markwon, isNight, isPrint = true).apply {
                            layoutParams = LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT
                            ).apply {
                                topMargin = (8 * density).toInt()
                                bottomMargin = (16 * density).toInt()
                            }
                        }
                    } else {
                        createTableScrollView(context, segment.table, markwon, isNight)
                    }
                    container.addView(tableView)
                }
                is MarkdownSegment.Image -> {
                    val bitmap = preDecodedImages?.get(idx)
                        ?: decodeSampledBitmap(context, segment.uriString, imageDecodeWidth)
                    if (bitmap != null) {
                        val iv = ImageView(context).apply {
                            layoutParams = LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT
                            ).apply {
                                topMargin = (10 * density).toInt()
                                bottomMargin = (14 * density).toInt()
                            }
                            adjustViewBounds = true
                            scaleType = ImageView.ScaleType.FIT_CENTER
                            contentDescription = segment.altText
                            setImageBitmap(bitmap)
                        }
                        container.addView(iv)
                    }
                }
            }
        }
    }

    fun createTableScrollView(
        context: Context,
        table: TableBlock,
        markwon: Markwon,
        isNight: Boolean
    ): HorizontalScrollView {
        val density = context.resources.displayMetrics.density
        val tableLayout = createTableLayout(context, table, markwon, isNight, isPrint = false)
        val hScroll = HorizontalScrollView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (8 * density).toInt()
                bottomMargin = (12 * density).toInt()
            }
            isFillViewport = false
            overScrollMode = View.OVER_SCROLL_NEVER
            scrollBarStyle = View.SCROLLBARS_INSIDE_INSET
        }
        hScroll.addView(tableLayout)
        return hScroll
    }
}
