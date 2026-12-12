package com.lightnotes.app.backup

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import com.lightnotes.app.data.AppDatabase
import com.lightnotes.app.storage.repository.LocalNoteRepository
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.IOException
import java.util.zip.ZipFile
import java.util.zip.ZipException

internal object KeepImport {
    private val lock = Mutex()

    suspend fun run(context: Context, uris: List<Uri>, progress: (String) -> Unit): String = lock.withLock {
        val temp = mutableListOf<File>()
        val zips = mutableListOf<ZipFile>()
        var added = 0
        var duplicates = 0
        var invalid = 0
        var files = 0
        var missing = 0
        try {
            for ((i, uri) in uris.distinct().withIndex()) {
                progress("Чтение ZIP " + (i + 1) + " из " + uris.size)
                val file = File.createTempFile("takeout_", ".zip", context.cacheDir)
                temp.add(file)
                val limit = file.usableSpace - 64_000_000L
                val stream = context.contentResolver.openInputStream(uri) ?: throw IOException()
                stream.use { input ->
                    file.outputStream().use { out ->
                        val buffer = ByteArray(65536)
                        var bytes = 0L
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = input.read(buffer)
                            if (n < 0) break
                            bytes += n
                            if (bytes > limit) throw IOException("Недостаточно места")
                            out.write(buffer, 0, n)
                        }
                    }
                }
                zips.add(ZipFile(file))
            }
            val archive = KeepArchive(zips, File(context.filesDir, "images"))
            val db = AppDatabase.getDatabase(context)
            val dao = db.noteDao()
            val repo = LocalNoteRepository.getInstance(context)
            val colors = context.getSharedPreferences("card_colors", Context.MODE_PRIVATE)
            val count = archive.documents().count()
            if (count == 0) return@withLock "В ZIP нет JSON-файлов Keep. Выберите экспорт Google Takeout."
            for ((i, source) in archive.documents().withIndex()) {
                currentCoroutineContext().ensureActive()
                if (i % 10 == 0) progress("Заметка " + (i + 1) + " из " + count)
                val card = try { archive.read(source) } catch (_: IllegalArgumentException) { null } catch (_: ZipException) { null }
                if (card == null) { invalid++; continue }
                if (dao.getNoteByGlobalId(card.note.globalId) != null) { duplicates++; continue }
                val attached = archive.attach(source, card)
                val localId = db.withTransaction {
                    if (dao.getNoteByGlobalId(card.note.globalId) != null) return@withTransaction null
                    repo.importNotes(listOf(attached.note), emptyList())
                    dao.getNoteByGlobalId(card.note.globalId)?.id
                }
                if (localId == null) { duplicates++; continue }
                if (card.color != 0) colors.edit().putInt(localId.toString(), card.color).apply()
                added++
                files += attached.copied
                missing += attached.missing
            }
            "Добавлено заметок — $added\nУже были в приложении — $duplicates\nПрочих или повреждённых JSON — $invalid\nВложений сохранено — $files\nВложений пропущено — $missing"
        } catch (_: ZipException) {
            "Не удалось открыть ZIP. Выберите все части экспорта Google Keep без распаковки. Добавлено заметок — $added."
        } catch (_: IOException) {
            "Проверьте доступ к ZIP и свободное место. Добавлено заметок — $added. Импорт можно повторить."
        } finally {
            zips.forEach { runCatching { it.close() } }
            temp.forEach { it.delete() }
        }
    }
}

