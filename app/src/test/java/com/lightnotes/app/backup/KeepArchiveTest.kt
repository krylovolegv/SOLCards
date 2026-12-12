package com.lightnotes.app.backup

import java.io.File
import java.util.zip.ZipOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class KeepArchiveTest {
    @get:Rule val folder = TemporaryFolder()

    private fun zip(name: String, vararg entries: Pair<String, String>): ZipFile {
        val file = folder.newFile(name)
        ZipOutputStream(file.outputStream()).use { stream ->
            for ((path, data) in entries) {
                stream.putNextEntry(ZipEntry(path))
                stream.write(data.toByteArray())
                stream.closeEntry()
            }
        }
        return ZipFile(file)
    }

    @Test fun splitArchiveWithChecklistAndMedia() {
        val images = folder.newFolder("images")
        zip("first.zip",
            "Takeout/Keep/Купить.json" to """{"title":"Купить","listContent":[{"text":"Молоко","isChecked":true},{"text":"Чай","isChecked":false}],"labels":[{"name":"Дом"}],"color":"YELLOW","isPinned":true,"isArchived":true,"createdTimestampUsec":1700000000123456,"userEditedTimestampUsec":1700001111123456,"attachments":[{"filePath":"фото.jpg"},{"filePath":"voice.3gp"},{"filePath":"../bad.png"},{"filePath":"none.png"}]}""",
            "Takeout/Keep/фото.jpg" to "test-picture",
            "Takeout/Keep/Купить.html" to "duplicate",
            "Takeout/Mail/a.json" to "{}",
            "Takeout/Keep/../bad.png" to "forbidden"
        ).use { first ->
            zip("second.zip","Takeout/Keep/voice.3gp" to "audio-data").use { second ->
                val keep = KeepArchive(listOf(first, second), images)
                val src = keep.documents().single()
                val card = requireNotNull(keep.read(src))
                check(card.color == 2 && card.note.isArchived && card.note.isPinned)
                check(card.note.title == "Купить" && !card.note.isDeleted)
                check(card.note.createdAtUtc == 1700000000123L && card.note.updatedAtUtc == 1700001111123L)
                check(card.note.content.contains("- [x] Молоко\n- [ ] Чай"))
                check(card.note.content.contains("Дом"))
                val loaded = keep.attach(src, card)
                check(loaded.copied == 2 && loaded.missing == 2)
                check(loaded.note.content.contains("![Keep](file://") && loaded.note.content.contains("Аудио Keep"))
                check(keep.read(src)?.note?.globalId == loaded.note.globalId)
                check(keep.attach(src, card) == loaded)
                check(images.listFiles()!!.map { it.readText() }.toSet() == setOf("test-picture","audio-data"))
            }
        }
    }

    @Test fun textAndTrashedNotes() {
        val images = folder.newFolder("images")
        zip("text.zip",
            "Keep/note.json" to """{"textContent":"Первая\nВторая","isTrashed":true,"createdTimestampUsec":1670000000000000}""",
            "meta.json" to """{"labels":[]}""",
            "same.json" to """{"textContent":"Первая\nВторая","createdTimestampUsec":1670000000000000}"""
        ).use { file ->
            val archive = KeepArchive(listOf(file), images)
            val notes = archive.documents().mapNotNull { archive.read(it)?.note }.toList()
            check(notes.size == 2 && notes.first().isDeleted && !notes.last().isDeleted)
            check(notes.first().content == "Первая\nВторая")
            check(notes.first().globalId != notes.last().globalId)
        }
    }
}
