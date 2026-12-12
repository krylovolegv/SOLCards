package com.lightnotes.app.backup

import com.lightnotes.app.core.model.Note
import com.lightnotes.app.core.model.SyncState
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

object HeyTapImporter {

    private fun optStringOrNull(obj: JSONObject, key: String): String {
        if (obj.isNull(key)) return ""
        val value = obj.optString(key, "")
        return if (value.equals("null", ignoreCase = true)) "" else value
    }

    fun parseHeyTapBackupDomain(jsonString: String): List<Note> {
        val notes = mutableListOf<Note>()
        val root = JSONObject(jsonString)
        val array = root.optJSONArray("notes") ?: return notes

        for (i in 0 until array.length()) {
            val obj = array.getJSONObject(i)
            val listTitle = optStringOrNull(obj, "listTitle").trim()
            val listTime = optStringOrNull(obj, "listTime")
            val fullHeaderTime = optStringOrNull(obj, "fullHeaderTime")
            val sourceId = optStringOrNull(obj, "id").ifBlank { optStringOrNull(obj, "uuid") }
            val isPinned = obj.optBoolean("isPinned", false)
            val rawText = optStringOrNull(obj, "rawText")
            val htmlContent = optStringOrNull(obj, "htmlContent")

            val noteContent = if (htmlContent.isNotBlank()) {
                htmlToMarkdown(htmlContent)
            } else {
                rawText
            }

            val title = if (listTitle.isNotBlank()) {
                listTitle
            } else {
                extractTitleFromContent(noteContent)
            }

            val timestamp = parseDateTime(fullHeaderTime.ifBlank { listTime })
            val stableSeed = if (sourceId.isNotBlank()) {
                "heytap:id:$sourceId"
            } else {
                "heytap:content:$title|$timestamp|$noteContent"
            }
            val deterministicId = UUID.nameUUIDFromBytes(
                stableSeed.toByteArray(StandardCharsets.UTF_8)
            ).toString()

            notes.add(
                Note(
                    globalId = deterministicId,
                    title = title,
                    content = noteContent,
                    isPinned = isPinned,
                    createdAtUtc = timestamp,
                    updatedAtUtc = timestamp,
                    syncState = SyncState.LOCAL_ONLY
                )
            )
        }
        return notes
    }

    private fun extractTitleFromContent(content: String): String {
        val firstLine = content.lines().firstOrNull { it.isNotBlank() } ?: "Untitled Note"
        return firstLine.trimStart('#', ' ', '\t').trim().take(40).ifBlank { "Untitled Note" }
    }

    fun parseDateTime(dateStr: String): Long {
        if (dateStr.isBlank()) return System.currentTimeMillis()

        var cleaned = dateStr.replace(Regex("(\\d+)(st|nd|rd|th)", RegexOption.IGNORE_CASE), "$1")
        cleaned = cleaned.replace(Regex("\\bSept\\b", RegexOption.IGNORE_CASE), "Sep").trim()

        val formats = arrayOf(
            "yyyy-MM-dd'T'HH:mm:ss'Z'" to true,
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'" to true,
            "yyyy-MM-dd'T'HH:mm:ss" to false,
            "yyyy-MM-dd HH:mm:ss" to false,
            "MMM d,yyyy h:mm a" to false,
            "MMM d, yyyy h:mm a" to false,
            "MMM d,yyyy HH:mm" to false,
            "MMM d, yyyy HH:mm" to false,
            "MMM d,yyyy" to false,
            "MMM d, yyyy" to false
        )

        for ((pattern, isUtc) in formats) {
            try {
                val sdf = SimpleDateFormat(pattern, Locale.ENGLISH).apply {
                    isLenient = false
                    if (isUtc) {
                        timeZone = TimeZone.getTimeZone("UTC")
                    }
                }
                val date = sdf.parse(cleaned)
                if (date != null) {
                    return date.time
                }
            } catch (_: Exception) {}
        }

        return System.currentTimeMillis()
    }

    fun htmlToMarkdown(html: String): String {
        var text = html
            .replace(Regex("(?is)<style[^>]*>.*?</style>"), "")
            .replace(Regex("(?is)<script[^>]*>.*?</script>"), "")

        text = text.replace(Regex("(?is)<pre[^>]*>\\s*<code[^>]*>(.*?)</code>\\s*</pre>")) { m ->
            "\n```\n${m.groupValues[1].trim()}\n```\n"
        }
        text = text.replace(Regex("(?is)<pre[^>]*>(.*?)</pre>")) { m ->
            "\n```\n${m.groupValues[1].trim()}\n```\n"
        }

        text = text.replace(Regex("(?is)<a[^>]*href=[\"']([^\"']+)[\"'][^>]*>(.*?)</a>"), "[$2]($1)")
        text = text.replace(Regex("(?is)<h1[^>]*>(.*?)</h1>"), "# $1\n\n")
        text = text.replace(Regex("(?is)<h2[^>]*>(.*?)</h2>"), "## $1\n\n")
        text = text.replace(Regex("(?is)<h3[^>]*>(.*?)</h3>"), "### $1\n\n")
        text = text.replace(Regex("(?is)<h[4-6][^>]*>(.*?)</h[4-6]>"), "#### $1\n\n")

        text = text.replace(Regex("(?is)<(b|strong)[^>]*>(.*?)</\\1>"), "**$2**")
        text = text.replace(Regex("(?is)<(i|em)[^>]*>(.*?)</\\1>"), "*$2*")
        text = text.replace(Regex("(?is)<(s|del|strike)[^>]*>(.*?)</\\1>"), "~~$2~~")
        text = text.replace(Regex("(?is)<code[^>]*>(.*?)</code>"), "`$1`")
        text = text.replace(Regex("(?is)<blockquote[^>]*>(.*?)</blockquote>"), "> $1\n\n")

        // Ordered lists preserve numbering
        text = text.replace(Regex("(?is)<ol[^>]*>(.*?)</ol>")) { olMatch ->
            var idx = 1
            val items = Regex("(?is)<li[^>]*>(.*?)</li>").replace(olMatch.groupValues[1]) { li ->
                "${idx++}. ${li.groupValues[1].trim()}\n"
            }
            "\n$items\n"
        }
        text = text.replace(Regex("(?is)<li[^>]*>(.*?)</li>"), "- $1\n")
        text = text.replace(Regex("(?i)<ul[^>]*>"), "")
        text = text.replace(Regex("(?i)</ul>"), "\n")

        text = text.replace(Regex("(?i)<br\\s*/?>"), "\n")
        text = text.replace(Regex("(?is)<p[^>]*>(.*?)</p>"), "$1\n\n")
        text = text.replace(Regex("(?is)<div[^>]*>(.*?)</div>"), "$1\n")

        text = text.replace(Regex("<[^>]+>"), "")

        // Decode &lt;/&gt;/&quot;/&#39;/&nbsp;/numeric entities BEFORE &amp;
        text = text
            .replace("&nbsp;", " ")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&amp;", "&")

        text = text.replace(Regex("\n{3,}"), "\n\n")

        return text.trim()
    }
}
