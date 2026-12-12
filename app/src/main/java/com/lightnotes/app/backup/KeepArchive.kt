package com.lightnotes.app.backup

import com.lightnotes.app.core.model.Note
import kotlinx.serialization.json.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/** Read Keep JSON directly. Never use an archive member name as a local path. */
internal class KeepArchive(private val archives: List<ZipFile>, private val images: File) {
    data class Source(val zip: ZipFile, val entry: ZipEntry)
    data class Card(val note: Note, val color: Int, val attachments: List<String>)
    data class WithFiles(val note: Note, val copied: Int, val missing: Int)

    fun documents(): Sequence<Source> = archives.asSequence().flatMap { zip ->
        zip.entries().asSequence().filter {
            !it.isDirectory && it.name.endsWith(".json", true) &&
                ('/' !in it.name || it.name.substringBeforeLast('/').substringAfterLast('/').let { dir ->
                    dir.equals("Keep", true) || dir.equals("Google Keep", true)
                })
        }.map { Source(zip, it) }
    }

    private fun Source.copyChecked(out: OutputStream, limit: Long) {
        require(entry.size in 1..limit)
        val crc = CRC32()
        var bytes = 0L
        zip.getInputStream(entry).buffered().use { input ->
            val buffer = ByteArray(16384)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                bytes += n
                require(bytes <= entry.size)
                crc.update(buffer, 0, n)
                out.write(buffer, 0, n)
            }
        }
        require(bytes == entry.size && crc.value == entry.crc)
    }

    private fun JsonObject.str(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun JsonObject.items(key: String) = (get(key) as? JsonArray).orEmpty().map { it.jsonObject }
    private fun JsonObject.time(key: String) = str(key).toLongOrNull()?.takeIf { it > 0 }?.div(1000)
    private fun id(value: String) = UUID.nameUUIDFromBytes(value.toByteArray()).toString()

    fun read(source: Source): Card? {
        val out = ByteArrayOutputStream()
        source.copyChecked(out, 1_048_576)
        val obj = Json.parseToJsonElement(out.toString("UTF-8").removePrefix("\uFEFF")) as? JsonObject ?: return null
        if (obj.keys.none { it in setOf("textContent","listContent","attachments","title") } ||
            obj.keys.none { it in setOf("createdTimestampUsec","userEditedTimestampUsec","isPinned","isArchived") }) return null
        val title = obj.str("title")
        val created = obj.time("createdTimestampUsec") ?: obj.time("userEditedTimestampUsec") ?: System.currentTimeMillis()
        val updated = obj.time("userEditedTimestampUsec") ?: created
        val labels = obj.items("labels").map { it.str("name").trim() }.filter { it.isNotBlank() }
        val list = obj.items("listContent").joinToString("\n") { item ->
            val indent = if (item.str("isIndented").toBoolean() || item.str("indentLevel").toIntOrNull()?.let { it > 0 } == true) "    " else ""
            val check = if (item.str("isChecked").toBoolean()) "x" else " "
            indent + "- [" + check + "] " + item.str("text").replace("\n", "\n  ")
        }
        val body = listOf(obj.str("textContent"), list,
            if (labels.isEmpty()) "" else "Ярлыки Google Keep · " + labels.joinToString(" · ")
        ).filter { it.isNotEmpty() }.joinToString("\n\n")
        val origin = obj.str("id").ifBlank {
            obj.str("createdTimestampUsec") + ":" + source.entry.name.substringAfterLast('/') +
                if (obj.str("createdTimestampUsec").isBlank()) ":" + source.entry.crc else ""
        }
        val kind = obj.str("color").uppercase()
        val color = when (kind) {
            "ORANGE", "BROWN", "SAND", "PEACH" -> 1
            "YELLOW" -> 2
            "GREEN", "TEAL", "MINT", "GREEN_LIGHT" -> 3
            "BLUE", "DARK_BLUE", "CERULEAN", "BLUE_LIGHT", "BLUE_DARK", "CYAN" -> 4
            "PURPLE", "LAVENDER" -> 5
            "PINK", "RED", "CORAL" -> 6
            else -> 0
        }
        return Card(Note(globalId = id("google-keep:" + origin), title = title, content = body,
            createdAtUtc = created, updatedAtUtc = updated,
            isPinned = obj.str("isPinned").toBoolean(), isArchived = obj.str("isArchived").toBoolean(),
            deletedAtUtc = if (obj.str("isTrashed").toBoolean()) updated else null),
            color, obj.items("attachments").map { it.str("filePath") })
    }

    private fun media(source: Source, path: String, noteId: String): String? {
        val name = path.removePrefix("./")
        if (name.isBlank() || '\\' in name || name.split('/').any { it == ".." || it.isBlank() }) return null
        val ext = name.substringAfterLast('.', "").lowercase()
        val image = ext in setOf("jpg","jpeg","png","gif","webp","bmp","heif","heic","avif")
        if (!image && ext !in setOf("3gp","3gpp","ogg","m4a","mp3","aac","wav","amr","opus","flac","mp4")) return null
        val dir = source.entry.name.removeSuffix(source.entry.name.substringAfterLast('/'))
        val relative = if (dir.isNotEmpty() && name.startsWith(dir)) name else dir + name
        val file = (listOf(source.zip) + archives).firstNotNullOfOrNull { z ->
            z.getEntry(relative)?.let { Source(z, it) }
        } ?: return null
        if (file.entry.size !in 1..134217728L) return null
        images.mkdirs()
        if (images.usableSpace < file.entry.size + 32_000_000L) throw IOException("Недостаточно места")
        val local = File(images, "keep_" + id(noteId + ":" + name + ":" + file.entry.crc) + "." + ext)
        if (!local.exists() || local.length() != file.entry.size) {
            val tmp = File.createTempFile("keep_", ".part", images)
            try {
                tmp.outputStream().buffered().use { file.copyChecked(it, 134217728L) }
                if (!tmp.renameTo(local)) throw IOException("Не удалось сохранить вложение")
            } finally { tmp.delete() }
        }
        return if (image) "![Keep](file://" + local.absolutePath + ")" else "Аудио Keep · " + local.name
    }

    fun attach(source: Source, card: Card): WithFiles {
        var missing = 0
        val body = buildString {
            append(card.note.content)
            for (path in card.attachments) {
                val media = try { media(source, path, card.note.globalId) } catch (_: IllegalArgumentException) { null }
                if (isNotEmpty()) append("\n\n")
                if (media == null) {
                    missing++
                    append("Вложение не перенесено · " + path.substringAfterLast('/').take(180))
                } else append(media)
            }
        }
        return WithFiles(card.note.copy(content = body), card.attachments.size - missing, missing)
    }
}

