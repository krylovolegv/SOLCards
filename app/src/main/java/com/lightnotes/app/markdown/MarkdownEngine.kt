package com.lightnotes.app.markdown

import android.content.Context
import android.graphics.Color
import android.text.Spanned
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.lightnotes.app.R
import com.lightnotes.app.core.markdown.MarkdownTextUtils
import com.lightnotes.app.ui.UiFormatUtils
import io.noties.markwon.AbstractMarkwonPlugin
import io.noties.markwon.Markwon
import io.noties.markwon.core.MarkwonTheme
import io.noties.markwon.ext.strikethrough.StrikethroughPlugin
import io.noties.markwon.ext.tables.TablePlugin
import io.noties.markwon.ext.tasklist.TaskListPlugin
import io.noties.markwon.image.DefaultDownScalingMediaDecoder
import io.noties.markwon.image.ImagesPlugin
import io.noties.markwon.image.file.FileSchemeHandler
import io.noties.markwon.linkify.LinkifyPlugin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MarkdownEngine private constructor(private val context: Context) {

    private fun buildMarkwon(isNight: Boolean, includeImages: Boolean): Markwon {
        val density = context.resources.displayMetrics.density
        val borderColor = Color.parseColor(if (isNight) "#2C2C2E" else "#D1D1D6")
        val headerBg = Color.parseColor(if (isNight) "#1C1C1E" else "#F2F2F7")
        val oddBg = Color.parseColor(if (isNight) "#0D0D0F" else "#FAFAFC")
        val evenBg = Color.parseColor(if (isNight) "#000000" else "#FFFFFF")
        val inlineCodeBg = Color.parseColor(if (isNight) "#1C1C1E" else "#F0F1F5")
        val blockCodeBg = Color.parseColor(if (isNight) "#121214" else "#F6F7F9")
        val amber = ContextCompat.getColor(context, R.color.brand_amber)
        val checkboxOutline = if (isNight) Color.parseColor("#8E8E93") else Color.parseColor("#9EA3AE")
        val checkboxFillBg = if (isNight) Color.parseColor("#121214") else Color.parseColor("#FFFFFF")

        val builder = Markwon.builder(context)
            .usePlugin(TablePlugin.create { tableBuilder ->
                tableBuilder
                    .tableCellPadding((12 * density).toInt())
                    .tableBorderWidth((1 * density).toInt())
                    .tableBorderColor(borderColor)
                    .tableHeaderRowBackgroundColor(headerBg)
                    .tableOddRowBackgroundColor(oddBg)
                    .tableEvenRowBackgroundColor(evenBg)
            })
            .usePlugin(object : AbstractMarkwonPlugin() {
                override fun configureTheme(themeBuilder: MarkwonTheme.Builder) {
                    themeBuilder
                        .codeBackgroundColor(inlineCodeBg)
                        .codeBlockBackgroundColor(blockCodeBg)
                }
            })
            .usePlugin(StrikethroughPlugin.create())
            .usePlugin(TaskListPlugin.create(amber, checkboxOutline, checkboxFillBg))
            .usePlugin(LinkifyPlugin.create())

        if (includeImages) {
            val screenWidth = context.resources.displayMetrics.widthPixels.coerceAtLeast(512)
            builder.usePlugin(ImagesPlugin.create { plugin ->
                plugin
                    .addSchemeHandler(FileSchemeHandler.create())
                    .defaultMediaDecoder(
                        DefaultDownScalingMediaDecoder.create(context.resources, screenWidth, screenWidth)
                    )
            })
        }

        return builder.build()
    }

    private val dayMarkwon: Markwon by lazy { buildMarkwon(isNight = false, includeImages = true) }
    private val nightMarkwon: Markwon by lazy { buildMarkwon(isNight = true, includeImages = true) }

    val markwon: Markwon
        get() = markwonFor(UiFormatUtils.isNightMode(context))

    fun markwonFor(isNight: Boolean): Markwon = if (isNight) nightMarkwon else dayMarkwon

    val printMarkwon: Markwon by lazy { buildMarkwon(isNight = false, includeImages = false) }
    val printDarkMarkwon: Markwon by lazy { buildMarkwon(isNight = true, includeImages = false) }

    fun render(textView: TextView, markdown: String) {
        if (markdown.isBlank()) {
            textView.text = ""
            return
        }
        try {
            markwon.setMarkdown(textView, markdown)
        } catch (_: Throwable) {
            textView.text = markdown
        }
    }

    suspend fun parseMarkdownAsync(markdown: String, isNight: Boolean = UiFormatUtils.isNightMode(context)): Spanned =
        withContext(Dispatchers.Default) {
            if (markdown.isBlank()) {
                return@withContext android.text.SpannableString("")
            }
            try {
                markwonFor(isNight).toMarkdown(markdown)
            } catch (_: Throwable) {
                android.text.SpannableString(markdown)
            }
        }

    companion object {
        @Volatile
        private var INSTANCE: MarkdownEngine? = null

        fun getInstance(context: Context): MarkdownEngine {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: MarkdownEngine(context.applicationContext).also {
                    INSTANCE = it
                }
            }
        }

        fun toggleTaskItem(markdown: String, targetIndex: Int): String {
            return MarkdownTextUtils.toggleTaskItem(markdown, targetIndex)
        }
    }
}
