package com.lightnotes.app.ui.dialogs

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.lightnotes.app.core.markdown.MarkdownTextUtils
import com.lightnotes.app.databinding.BottomSheetShareBinding
import com.lightnotes.app.export.PdfExportHelper
import com.lightnotes.app.ui.UiFormatUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class ShareBottomSheet : BottomSheetDialogFragment() {

    private var _binding: BottomSheetShareBinding? = null
    private val binding get() = _binding!!

    private val noteTitle: String
        get() = arguments?.getString(ARG_TITLE).orEmpty()

    private val noteContent: String
        get() = arguments?.getString(ARG_CONTENT).orEmpty()

    private val noteUpdatedAt: Long
        get() = arguments?.getLong(ARG_UPDATED_AT, 0L)?.takeIf { it > 0L } ?: System.currentTimeMillis()

    private val folderName: String?
        get() = arguments?.getString(ARG_FOLDER_NAME)?.takeIf { it.isNotBlank() }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = BottomSheetShareBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.btnShareText.setOnClickListener {
            shareAsPlainText()
            dismissAllowingStateLoss()
        }

        binding.btnShareMarkdown.setOnClickListener {
            shareAsMarkdown()
        }

        binding.btnShareImage.setOnClickListener {
            shareAsImage()
        }

        binding.btnSharePdf.setOnClickListener {
            shareAsPdf(isOledDark = false)
        }

        binding.btnSharePdfDark.setOnClickListener {
            shareAsPdf(isOledDark = true)
        }

        binding.btnCancel.setOnClickListener {
            dismissAllowingStateLoss()
        }
    }

    private fun shareAsPlainText() {
        try {
            val plainBody = MarkdownTextUtils.stripMarkdown(noteContent)
            val shareText = if (noteTitle.isNotBlank()) {
                "$noteTitle\n\n$plainBody"
            } else {
                plainBody
            }

            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                if (noteTitle.isNotBlank()) {
                    putExtra(Intent.EXTRA_SUBJECT, noteTitle)
                }
                putExtra(Intent.EXTRA_TEXT, shareText)
            }
            startActivity(Intent.createChooser(sendIntent, "Share Note"))
        } catch (e: Exception) {
            Toast.makeText(requireContext(), "Failed to share: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun shareAsMarkdown() {
        val ctx = requireContext().applicationContext
        val title = noteTitle
        val content = noteContent
        lifecycleScope.launch {
            try {
                val (file, fullContent) = withContext(Dispatchers.IO) {
                    val body = if (title.isNotBlank()) "# $title\n\n$content" else content
                    val safeTitle = MarkdownTextUtils.sanitizeFilename(title.ifBlank { "note" }, 30)
                    val sharedDir = File(ctx.cacheDir, "shared_notes").apply { mkdirs() }
                    val out = File(sharedDir, "$safeTitle.md")
                    out.writeText(body)
                    out to body
                }
                if (!isAdded) return@launch
                UiFormatUtils.shareFileWithChooser(
                    context = requireContext(),
                    file = file,
                    mimeType = "text/markdown",
                    subject = title,
                    chooserTitle = "Share Markdown Document",
                    extraText = fullContent
                )
                dismissAllowingStateLoss()
            } catch (e: Exception) {
                if (isAdded) {
                    Toast.makeText(requireContext(), "Failed to export markdown: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun setActionButtonsEnabled(enabled: Boolean) {
        _binding?.apply {
            btnShareText.isEnabled = enabled
            btnShareMarkdown.isEnabled = enabled
            btnShareImage.isEnabled = enabled
            btnSharePdf.isEnabled = enabled
            btnSharePdfDark.isEnabled = enabled
        }
    }

    private fun shareAsImage() {
        val ctx = requireContext()
        val appCtx = ctx.applicationContext
        val isNight = UiFormatUtils.isNightMode(ctx)
        val dateStr = UiFormatUtils.formatEditorMetadataDate(noteUpdatedAt)
        val words = MarkdownTextUtils.countWords(noteContent)
        val title = noteTitle
        val content = noteContent
        val folder = folderName

        setActionButtonsEnabled(false)
        lifecycleScope.launch {
            try {
                val imageFile = withContext(Dispatchers.Default) {
                    val safeTitle = MarkdownTextUtils.sanitizeFilename(title.ifBlank { "note" }, 30)
                    val sharedDir = File(appCtx.cacheDir, "shared_notes").apply { mkdirs() }
                    val target = File(sharedDir, "$safeTitle.png")
                    PdfExportHelper.exportNoteToImage(
                        context = appCtx,
                        title = title,
                        content = content,
                        outputFile = target,
                        dateStr = dateStr,
                        wordCount = words,
                        folderName = folder,
                        isNight = isNight
                    )
                }
                if (!isAdded) return@launch
                UiFormatUtils.shareFileWithChooser(
                    context = requireContext(),
                    file = imageFile,
                    mimeType = "image/png",
                    subject = title,
                    chooserTitle = "Share Note Image"
                )
                dismissAllowingStateLoss()
            } catch (e: Exception) {
                if (isAdded) {
                    setActionButtonsEnabled(true)
                    Toast.makeText(requireContext(), "Failed to generate image: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun shareAsPdf(isOledDark: Boolean = false) {
        val appCtx = requireContext().applicationContext
        val dateStr = UiFormatUtils.formatEditorMetadataDate(noteUpdatedAt)
        val words = MarkdownTextUtils.countWords(noteContent)
        val title = noteTitle
        val content = noteContent
        val folder = folderName

        setActionButtonsEnabled(false)
        lifecycleScope.launch {
            try {
                val pdfFile = withContext(Dispatchers.Default) {
                    val safeTitle = MarkdownTextUtils.sanitizeFilename(title.ifBlank { "note" }, 30)
                    val sharedDir = File(appCtx.cacheDir, "shared_notes").apply { mkdirs() }
                    val fileName = if (isOledDark) "${safeTitle}_dark.pdf" else "$safeTitle.pdf"
                    val target = File(sharedDir, fileName)
                    PdfExportHelper.exportNoteToPdf(
                        context = appCtx,
                        title = title,
                        content = content,
                        outputFile = target,
                        dateStr = dateStr,
                        wordCount = words,
                        folderName = folder,
                        isOledDark = isOledDark
                    )
                }
                if (!isAdded) return@launch
                val subject = title.takeIf { it.isNotBlank() }?.let {
                    if (isOledDark) "$it (OLED Dark)" else it
                }
                UiFormatUtils.shareFileWithChooser(
                    context = requireContext(),
                    file = pdfFile,
                    mimeType = "application/pdf",
                    subject = subject,
                    chooserTitle = if (isOledDark) "Share OLED Dark PDF" else "Share Note PDF"
                )
                dismissAllowingStateLoss()
            } catch (e: Exception) {
                if (isAdded) {
                    setActionButtonsEnabled(true)
                    Toast.makeText(requireContext(), "Failed to generate PDF: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        private const val ARG_TITLE = "arg_title"
        private const val ARG_CONTENT = "arg_content"
        private const val ARG_UPDATED_AT = "arg_updated_at"
        private const val ARG_FOLDER_NAME = "arg_folder_name"

        fun newInstance(
            title: String,
            content: String,
            updatedAtUtc: Long = System.currentTimeMillis(),
            folderName: String? = null
        ): ShareBottomSheet {
            return ShareBottomSheet().apply {
                arguments = Bundle().apply {
                    putString(ARG_TITLE, title)
                    putString(ARG_CONTENT, content)
                    putLong(ARG_UPDATED_AT, updatedAtUtc)
                    putString(ARG_FOLDER_NAME, folderName)
                }
            }
        }
    }
}
