package com.lightnotes.app.export

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TableLayout
import android.widget.TextView
import com.lightnotes.app.markdown.MarkdownEngine
import com.lightnotes.app.markdown.MarkdownTableHelper
import com.lightnotes.app.ui.UiFormatUtils
import java.io.File
import java.io.FileOutputStream

object PdfExportHelper {

    const val LAYOUT_WIDTH_PX = 1080
    const val A4_PAGE_WIDTH_PT = 595
    const val A4_PAGE_HEIGHT_PT = 842
    const val A4_MARGIN_PT = 40
    private const val PRINT_DENSITY = 2.0f

    fun buildRenderedLayout(
        context: Context,
        title: String,
        content: String,
        dateStr: String,
        wordCount: Int,
        folderName: String? = null,
        isNight: Boolean = false
    ): LinearLayout {
        val padding = (32 * PRINT_DENSITY).toInt()

        val bgColor = if (isNight) Color.BLACK else Color.WHITE
        val textColor = Color.parseColor(if (isNight) "#F5F5F7" else "#111111")
        val metaColor = Color.parseColor(if (isNight) "#8E8E93" else "#555555")
        val dividerColor = Color.parseColor(if (isNight) "#242426" else "#D1D1D6")

        val layout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bgColor)
            setPadding(padding, padding, padding, padding)
            layoutParams = ViewGroup.LayoutParams(
                LAYOUT_WIDTH_PX,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        if (title.isNotBlank()) {
            val titleTv = TextView(context).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (10 * PRINT_DENSITY).toInt()
                }
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, 24f)
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(textColor)
                text = title
            }
            layout.addView(titleTv)

            val divider = View(context).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    maxOf(1, PRINT_DENSITY.toInt())
                ).apply {
                    bottomMargin = (12 * PRINT_DENSITY).toInt()
                }
                setBackgroundColor(dividerColor)
            }
            layout.addView(divider)
        }

        val metaText = UiFormatUtils.formatMetadataBanner(dateStr, wordCount, folderName)
        val metaTv = TextView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (18 * PRINT_DENSITY).toInt()
            }
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12f)
            setTextColor(metaColor)
            text = metaText
        }
        layout.addView(metaTv)

        val markdownEngine = MarkdownEngine.getInstance(context)
        val markwon = if (isNight) markdownEngine.printDarkMarkwon else markdownEngine.printMarkwon
        val segments = MarkdownTableHelper.parseSegments(content)

        MarkdownTableHelper.renderSegmentsIntoContainer(
            context = context,
            container = layout,
            segments = segments,
            preParsedProse = null,
            preDecodedImages = null,
            markwon = markwon,
            isNight = isNight,
            isPrint = true,
            textColor = textColor,
            imageDecodeWidth = LAYOUT_WIDTH_PX
        )

        val widthSpec = View.MeasureSpec.makeMeasureSpec(LAYOUT_WIDTH_PX, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        layout.measure(widthSpec, heightSpec)
        val measuredHeight = maxOf(layout.measuredHeight, 200)
        layout.layout(0, 0, LAYOUT_WIDTH_PX, measuredHeight)

        return layout
    }

    fun collectSplitPoints(layout: LinearLayout): List<Int> {
        val candidates = sortedSetOf<Int>()
        for (i in 0 until layout.childCount) {
            val child = layout.getChildAt(i)
            val childTop = child.top
            val childBottom = child.bottom
            candidates.add(childBottom)

            if (child is TextView && child.layout != null) {
                val textLayout = child.layout
                for (line in 0 until textLayout.lineCount) {
                    val lineBottom = childTop + child.totalPaddingTop + textLayout.getLineBottom(line)
                    candidates.add(lineBottom)
                }
            } else if (child is TableLayout) {
                for (r in 0 until child.childCount) {
                    val row = child.getChildAt(r)
                    val rowBottom = childTop + row.bottom
                    candidates.add(rowBottom)
                }
            }
        }
        candidates.add(layout.measuredHeight)
        return candidates.toList()
    }

    fun exportNoteToPdf(
        context: Context,
        title: String,
        content: String,
        outputFile: File,
        dateStr: String = "",
        wordCount: Int = 0,
        folderName: String? = null,
        isOledDark: Boolean = false
    ): File {
        val layout = buildRenderedLayout(
            context = context,
            title = title,
            content = content,
            dateStr = dateStr,
            wordCount = wordCount,
            folderName = folderName,
            isNight = isOledDark
        )

        val printableWidth = A4_PAGE_WIDTH_PT - (A4_MARGIN_PT * 2)
        val printableHeight = A4_PAGE_HEIGHT_PT - (A4_MARGIN_PT * 2)
        val scale = printableWidth.toFloat() / LAYOUT_WIDTH_PX.toFloat()
        val maxSliceHeight = (printableHeight / scale).toInt().coerceAtLeast(1)

        val pdfDocument = PdfDocument()
        try {
            val splitPoints = collectSplitPoints(layout)
            val totalHeight = maxOf(layout.measuredHeight, 1)

            var currentY = 0
            var pageNumber = 1
            val pageBgColor = if (isOledDark) Color.BLACK else Color.WHITE

            while (currentY < totalHeight) {
                val remainingHeight = totalHeight - currentY
                val sliceHeight = if (remainingHeight <= maxSliceHeight) {
                    remainingHeight
                } else {
                    val maxTargetY = currentY + maxSliceHeight
                    val candidate = splitPoints.lastOrNull { it in (currentY + 1)..maxTargetY }
                    if (candidate != null && candidate > currentY) {
                        candidate - currentY
                    } else {
                        maxSliceHeight
                    }
                }

                val pageInfo = PdfDocument.PageInfo.Builder(A4_PAGE_WIDTH_PT, A4_PAGE_HEIGHT_PT, pageNumber).create()
                val page = pdfDocument.startPage(pageInfo)
                val canvas = page.canvas

                canvas.drawColor(pageBgColor)
                canvas.save()
                canvas.translate(A4_MARGIN_PT.toFloat(), A4_MARGIN_PT.toFloat())
                canvas.scale(scale, scale)
                canvas.clipRect(0f, 0f, LAYOUT_WIDTH_PX.toFloat(), sliceHeight.toFloat())
                canvas.translate(0f, -currentY.toFloat())
                layout.draw(canvas)
                canvas.restore()

                pdfDocument.finishPage(page)
                pageNumber++
                currentY += sliceHeight
            }

            outputFile.parentFile?.mkdirs()
            FileOutputStream(outputFile).use { out ->
                pdfDocument.writeTo(out)
            }
        } finally {
            pdfDocument.close()
        }

        return outputFile
    }

    fun exportNoteToImage(
        context: Context,
        title: String,
        content: String,
        outputFile: File,
        dateStr: String = "",
        wordCount: Int = 0,
        folderName: String? = null,
        isNight: Boolean = false
    ): File {
        val layout = buildRenderedLayout(
            context = context,
            title = title,
            content = content,
            dateStr = dateStr,
            wordCount = wordCount,
            folderName = folderName,
            isNight = isNight
        )

        val height = maxOf(400, layout.measuredHeight)
        val bitmap = Bitmap.createBitmap(LAYOUT_WIDTH_PX, height, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            val bgColor = if (isNight) Color.BLACK else Color.WHITE
            canvas.drawColor(bgColor)
            layout.draw(canvas)

            outputFile.parentFile?.mkdirs()
            FileOutputStream(outputFile).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
        } finally {
            bitmap.recycle()
        }

        return outputFile
    }
}
