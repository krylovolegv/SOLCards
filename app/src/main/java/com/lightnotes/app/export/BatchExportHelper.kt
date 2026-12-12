package com.lightnotes.app.export

import android.content.Context
import com.lightnotes.app.core.markdown.MarkdownTextUtils
import com.lightnotes.app.core.model.Note
import com.lightnotes.app.ui.UiFormatUtils
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

object BatchExportHelper {

    enum class Format(val title: String, val extension: String) {
        MARKDOWN("Markdown (.md)", "md"),
        PLAIN_TEXT("Plain Text (.txt)", "txt"),
        PDF_LIGHT("PDF (Light / Print)", "pdf"),
        PDF_OLED_DARK("PDF (OLED Dark)", "pdf"),
        IMAGE("High-Res Image (.png)", "png")
    }

    fun sanitizeFilename(title: String, defaultName: String = "Untitled"): String {
        val cleaned = title.replace(Regex("[\\\\/:*?\"<>|\\r\\n]"), "_").trim()
        return if (cleaned.isBlank()) defaultName else cleaned.take(64)
    }

    fun exportNotesToZip(
        context: Context,
        notes: List<Note>,
        format: Format,
        outputZipFile: File
    ): File {
        val tempDir = File(context.cacheDir, "batch_export_${System.currentTimeMillis()}").apply { mkdirs() }
        try {
            val usedEntryNames = mutableSetOf<String>()
            val exportedFiles = mutableListOf<File>()

            for (note in notes) {
                val baseName = sanitizeFilename(note.title)
                val suffix = if (format == Format.PDF_OLED_DARK) "_dark" else ""
                var counter = 1
                var fileName = "$baseName$suffix.${format.extension}"
                while (!usedEntryNames.add(fileName)) {
                    counter++
                    fileName = "${baseName}_${counter}$suffix.${format.extension}"
                }
                val targetFile = File(tempDir, fileName)

                val dateStr = UiFormatUtils.formatEditorMetadataDate(note.updatedAtUtc)
                val words = MarkdownTextUtils.countWords(note.content)

                when (format) {
                    Format.MARKDOWN -> {
                        val content = if (note.title.isNotBlank()) "# ${note.title}\n\n${note.content}" else note.content
                        targetFile.writeText(content)
                    }
                    Format.PLAIN_TEXT -> {
                        val plainBody = MarkdownTextUtils.stripMarkdown(note.content)
                        val text = if (note.title.isNotBlank()) "${note.title}\n\n$plainBody" else plainBody
                        targetFile.writeText(text)
                    }
                    Format.PDF_LIGHT -> {
                        PdfExportHelper.exportNoteToPdf(
                            context = context,
                            title = note.title,
                            content = note.content,
                            outputFile = targetFile,
                            dateStr = dateStr,
                            wordCount = words,
                            isOledDark = false
                        )
                    }
                    Format.PDF_OLED_DARK -> {
                        PdfExportHelper.exportNoteToPdf(
                            context = context,
                            title = note.title,
                            content = note.content,
                            outputFile = targetFile,
                            dateStr = dateStr,
                            wordCount = words,
                            isOledDark = true
                        )
                    }
                    Format.IMAGE -> {
                        PdfExportHelper.exportNoteToImage(
                            context = context,
                            title = note.title,
                            content = note.content,
                            outputFile = targetFile,
                            dateStr = dateStr,
                            wordCount = words,
                            isNight = false
                        )
                    }
                }
                exportedFiles.add(targetFile)
            }

            outputZipFile.parentFile?.mkdirs()
            ZipOutputStream(BufferedOutputStream(FileOutputStream(outputZipFile))).use { zos ->
                val buffer = ByteArray(8192)
                for (file in exportedFiles) {
                    val entry = ZipEntry(file.name)
                    zos.putNextEntry(entry)
                    file.inputStream().use { fis ->
                        var read: Int
                        while (fis.read(buffer).also { read = it } != -1) {
                            zos.write(buffer, 0, read)
                        }
                    }
                    zos.closeEntry()
                }
            }

            return outputZipFile
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
