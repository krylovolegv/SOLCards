package com.lightnotes.app.core.markdown

/**
 * Pure Kotlin Markdown text utilities shared across metadata indexing,
 * preview rendering, clipboard/file share stripping, and batch/PDF exports.
 */
object MarkdownTextUtils {

    private const val PREVIEW_MAX_CHARS = 100

    private val WHITESPACE_REGEX = Regex("\\s+")
    private val FENCE_REGEX = Regex("^\\s*(```+|~~~+)(.*)$")
    private val CHECKBOX_LINE_REGEX = Regex("^(\\s*(?:>\\s*)?[-*+]\\s+\\[)([ xX])(\\]\\s*.*)$")
    private val TASK_MARKER_ONLY_REGEX = Regex("^\\s*(?:>\\s*)?[-*+]\\s+\\[[ xX]\\]\\s*")

    private val IMAGE_MD_REGEX = Regex("!\\[([^\\]]*)\\]\\([^)]*\\)")
    private val LINK_MD_REGEX = Regex("\\[([^\\]]+)]\\([^)]*\\)")
    private val HEADING_MD_REGEX = Regex("(?m)^#{1,6}\\s+")
    private val BOLD_ASTERISK_REGEX = Regex("\\*\\*(.+?)\\*\\*")
    private val BOLD_UNDERSCORE_REGEX = Regex("__(.+?)__")
    private val ITALIC_ASTERISK_REGEX = Regex("(?<!\\*)\\*(?!\\*)(.+?)(?<!\\*)\\*(?!\\*)")
    private val STRIKE_REGEX = Regex("~~(.+?)~~")
    private val INLINE_CODE_REGEX = Regex("`([^`]+)`")
    private val FENCE_TAG_REGEX = Regex("(?m)^\\s*(```|~~~).*$")
    private val HR_REGEX = Regex("(?m)^\\s*(?:-{3,}|\\*{3,}|_{3,})\\s*$")
    private val BULLET_REGEX = Regex("(?m)^\\s*[-*+]\\s+")
    private val ORDERED_REGEX = Regex("(?m)^\\s*\\d+\\.\\s+")
    private val BLOCKQUOTE_REGEX = Regex("(?m)^>\\s?")
    private val TASK_PREFIX_UNCHECKED = Regex("(?m)^\\s*(?:>\\s*)?[-*+]\\s+\\[ \\]\\s*")
    private val TASK_PREFIX_CHECKED = Regex("(?m)^\\s*(?:>\\s*)?[-*+]\\s+\\[[xX]\\]\\s*")
    private val ORDERED_ITEM_PREFIX_REGEX = Regex("^\\s*(\\d+)\\.\\s*")
    private val TASK_ITEM_PREFIX_REGEX = Regex("^- \\[[ xX]\\]\\s+")
    private val MULTI_NEWLINE_REGEX = Regex("\n{3,}")
    private val ILLEGAL_FILENAME_CHARS = Regex("[\\\\/:*?\"<>|\\r\\n]")

    data class CodeBlockInsertion(
        val replacement: String,
        val cursorStartOffset: Int,
        val cursorEndOffset: Int
    )

    data class CheckboxCounts(
        val checked: Int,
        val total: Int
    )

    private fun openingFence(line: String): Pair<Char, Int>? {
        val m = FENCE_REGEX.find(line) ?: return null
        val marker = m.groupValues[1]
        return marker[0] to marker.length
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

    fun countCheckboxes(markdown: String): CheckboxCounts {
        if (markdown.isEmpty()) return CheckboxCounts(0, 0)
        var checked = 0
        var total = 0
        var fenceChar: Char? = null
        var fenceLen = 0

        for (line in markdown.replace("\r\n", "\n").replace("\r", "\n").split("\n")) {
            val activeChar = fenceChar
            if (activeChar != null) {
                if (isClosingFence(line, activeChar, fenceLen)) {
                    fenceChar = null
                    fenceLen = 0
                }
                continue
            }
            val open = openingFence(line)
            if (open != null) {
                val rest = line.trim().drop(open.second)
                // Only enter multiline fence mode unless closed inline on same line
                if (!rest.contains(open.first.toString().repeat(open.second))) {
                    fenceChar = open.first
                    fenceLen = open.second
                }
                continue
            }
            val match = CHECKBOX_LINE_REGEX.matchEntire(line) ?: continue
            total++
            val state = match.groupValues[2]
            if (state == "x" || state == "X") {
                checked++
            }
        }
        return CheckboxCounts(checked = checked, total = total)
    }

    fun toggleTaskItem(markdown: String, targetIndex: Int): String {
        if (markdown.isEmpty() || targetIndex < 0) return markdown
        val normalized = markdown.replace("\r\n", "\n").replace("\r", "\n")
        val lines = normalized.split("\n").toMutableList()
        var currentIndex = 0
        var fenceChar: Char? = null
        var fenceLen = 0

        for (idx in lines.indices) {
            val line = lines[idx]
            val activeChar = fenceChar
            if (activeChar != null) {
                if (isClosingFence(line, activeChar, fenceLen)) {
                    fenceChar = null
                    fenceLen = 0
                }
                continue
            }
            val open = openingFence(line)
            if (open != null) {
                val rest = line.trim().drop(open.second)
                if (!rest.contains(open.first.toString().repeat(open.second))) {
                    fenceChar = open.first
                    fenceLen = open.second
                }
                continue
            }
            val match = CHECKBOX_LINE_REGEX.matchEntire(line) ?: continue
            if (currentIndex == targetIndex) {
                val nextMark = if (match.groupValues[2] == " ") "x" else " "
                lines[idx] = "${match.groupValues[1]}$nextMark${match.groupValues[3]}"
                return lines.joinToString("\n")
            }
            currentIndex++
        }
        return markdown
    }

    fun computePreview(content: String, maxChars: Int = PREVIEW_MAX_CHARS): String {
        if (content.isBlank()) return ""
        val firstNonBlank = content.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() }
            ?: return ""
        return if (firstNonBlank.length > maxChars) {
            firstNonBlank.substring(0, maxChars)
        } else {
            firstNonBlank
        }
    }

    fun countWords(content: String): Int {
        if (content.isBlank()) return 0
        return content.trim().split(WHITESPACE_REGEX).count { it.isNotEmpty() }
    }

    fun stripMarkdown(raw: String): String {
        if (raw.isBlank()) return ""
        return raw
            .replace("\r\n", "\n")
            .replace(FENCE_TAG_REGEX, "")
            // Images MUST run before links so leading '!' is consumed
            .replace(IMAGE_MD_REGEX) { m ->
                val alt = m.groupValues[1].trim()
                if (alt.isNotEmpty()) "[Image: $alt]" else ""
            }
            .replace(LINK_MD_REGEX, "$1")
            .replace(HEADING_MD_REGEX, "")
            .replace(BOLD_ASTERISK_REGEX, "$1")
            .replace(BOLD_UNDERSCORE_REGEX, "$1")
            .replace(ITALIC_ASTERISK_REGEX, "$1")
            .replace(STRIKE_REGEX, "$1")
            .replace(INLINE_CODE_REGEX, "$1")
            .replace(TASK_PREFIX_CHECKED, "[Done] ")
            .replace(TASK_PREFIX_UNCHECKED, "[ ] ")
            .replace(BULLET_REGEX, "• ")
            .replace(ORDERED_REGEX) { it.value.trimStart() }
            .replace(BLOCKQUOTE_REGEX, "")
            .replace(HR_REGEX, "")
            .replace(MULTI_NEWLINE_REGEX, "\n\n")
            .trim()
    }

    fun sanitizeFilename(title: String, maxLen: Int = 60): String {
        val cleaned = title
            .replace(ILLEGAL_FILENAME_CHARS, "_")
            .trim()
            .take(maxLen)
            .trimEnd('.', ' ')
        return if (cleaned.isBlank()) "Untitled_Note" else cleaned
    }

    /**
     * Wraps a single-line selection in inline backticks, or inserts/wraps a fenced
     * code block with blank-line spacing from surrounding paragraphs.
     */
    fun buildCodeFormattingReplacement(fullText: CharSequence, min: Int, max: Int): CodeBlockInsertion {
        val safeMin = min.coerceIn(0, fullText.length)
        val safeMax = max.coerceIn(safeMin, fullText.length)
        val selected = if (safeMin != safeMax) fullText.subSequence(safeMin, safeMax).toString() else ""
        if (safeMin != safeMax && !selected.contains('\n')) {
            val replacement = "`$selected`"
            return CodeBlockInsertion(replacement, 1, 1 + selected.length)
        }
        val leading = when {
            safeMin <= 0 -> "```\n"
            fullText[safeMin - 1] != '\n' -> "\n\n```\n"
            safeMin >= 2 && fullText[safeMin - 2] != '\n' -> "\n```\n"
            else -> "```\n"
        }
        val trailing = when {
            safeMax >= fullText.length -> "\n```"
            fullText[safeMax] != '\n' -> "\n```\n\n"
            safeMax + 1 < fullText.length && fullText[safeMax + 1] != '\n' -> "\n```\n"
            else -> "\n```"
        }
        val replacement = "$leading$selected$trailing"
        return CodeBlockInsertion(
            replacement = replacement,
            cursorStartOffset = leading.length,
            cursorEndOffset = leading.length + selected.length
        )
    }

    /**
     * Toggles or cycles a Markdown line prefix across [blockStart, blockEnd) inside [fullText],
     * continuing ordered list numbering from the immediately preceding line when applicable.
     */
    fun transformBlockLinePrefix(
        fullText: CharSequence,
        blockStart: Int,
        blockEnd: Int,
        linePrefix: String
    ): String {
        val safeStart = blockStart.coerceIn(0, fullText.length)
        val safeEnd = blockEnd.coerceIn(safeStart, fullText.length)
        val blockText = fullText.subSequence(safeStart, safeEnd).toString()
        val lines = blockText.split('\n')

        val newLines: List<String> = when (linePrefix) {
            "# " -> lines.map { line ->
                when {
                    line.startsWith("### ") -> line.removePrefix("### ")
                    line.startsWith("## ") -> "### ${line.removePrefix("## ")}"
                    line.startsWith("# ") -> "## ${line.removePrefix("# ")}"
                    else -> "# $line"
                }
            }
            "1. " -> {
                val orderedLineRegex = Regex("^\\d+\\.\\s+")
                val allOrdered = lines.isNotEmpty() && lines.all { orderedLineRegex.containsMatchIn(it) }
                if (allOrdered) {
                    lines.map { it.replaceFirst(orderedLineRegex, "") }
                } else {
                    val prevNumber = precedingOrderedListNumber(fullText, safeStart)
                    val startNumber = (prevNumber ?: 0) + 1
                    lines.mapIndexed { idx, line ->
                        "${startNumber + idx}. ${line.replaceFirst(orderedLineRegex, "")}"
                    }
                }
            }
            "- [ ] " -> {
                val allTasks = lines.isNotEmpty() && lines.all { TASK_ITEM_PREFIX_REGEX.containsMatchIn(it) }
                if (allTasks) {
                    lines.map { it.replaceFirst(TASK_ITEM_PREFIX_REGEX, "") }
                } else {
                    lines.map { "- [ ] ${it.replaceFirst(TASK_ITEM_PREFIX_REGEX, "")}" }
                }
            }
            else -> {
                val allPrefixed = lines.isNotEmpty() && lines.all { it.startsWith(linePrefix) }
                if (allPrefixed) {
                    lines.map { it.removePrefix(linePrefix) }
                } else {
                    lines.map { "$linePrefix$it" }
                }
            }
        }
        return newLines.joinToString("\n")
    }

    private fun precedingOrderedListNumber(fullText: CharSequence, blockStart: Int): Int? {
        if (blockStart <= 0) return null
        val prevLineEnd = blockStart - 1
        val prevLineStart = if (prevLineEnd <= 0) {
            0
        } else {
            fullText.lastIndexOf('\n', prevLineEnd - 1).let { if (it == -1) 0 else it + 1 }
        }
        val prevLine = fullText.subSequence(prevLineStart, prevLineEnd).toString()
        return ORDERED_ITEM_PREFIX_REGEX.find(prevLine)?.groupValues?.getOrNull(1)?.toIntOrNull()
    }
}
