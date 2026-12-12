package com.lightnotes.app

import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.lightnotes.app.data.AppDatabase
import com.lightnotes.app.data.NoteEntity
import com.lightnotes.app.data.NoteMetadataEntity
import com.lightnotes.app.ui.NoteEditorActivity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import android.os.Looper
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MetadataSplitAndLazyPreviewTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun teardown() {
        db.close()
    }

    @Test
    fun testComputePreviewTruncation() {
        assertEquals("", NoteMetadataEntity.computePreview(""))
        assertEquals("First line", NoteMetadataEntity.computePreview("First line\nSecond line"))

        val exact100 = "a".repeat(100)
        assertEquals(100, NoteMetadataEntity.computePreview(exact100).length)
        assertEquals(exact100, NoteMetadataEntity.computePreview(exact100))

        val over100NoNewline = "b".repeat(150)
        val truncated = NoteMetadataEntity.computePreview(over100NoNewline)
        assertEquals(100, truncated.length)
        assertEquals("b".repeat(100), truncated)

        val newlineAfter100 = "c".repeat(120) + "\nSecond line"
        assertEquals("c".repeat(100), NoteMetadataEntity.computePreview(newlineAfter100))
    }

    @Test
    fun testMigrationV3ToV4CreatesAndBackfillsNoteMetadata() {
        val dbFile = context.getDatabasePath("migration_v3_v4_test.db")
        dbFile.delete()

        val sqlite = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        sqlite.execSQL("""
            CREATE TABLE notes (
                id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                uuid TEXT NOT NULL,
                title TEXT NOT NULL,
                content TEXT NOT NULL,
                previewText TEXT NOT NULL,
                folderId INTEGER,
                isPinned INTEGER NOT NULL,
                isFavorite INTEGER NOT NULL,
                isArchived INTEGER NOT NULL,
                isDeleted INTEGER NOT NULL,
                isLocked INTEGER NOT NULL,
                isEncrypted INTEGER NOT NULL,
                tagsCsv TEXT NOT NULL,
                createdAt INTEGER NOT NULL,
                updatedAt INTEGER NOT NULL,
                reminderTime INTEGER,
                tags TEXT NOT NULL,
                syncState INTEGER NOT NULL
            )
        """.trimIndent())
        sqlite.execSQL("""
            CREATE TABLE folders (
                id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                name TEXT NOT NULL,
                color TEXT NOT NULL,
                createdAt INTEGER NOT NULL
            )
        """.trimIndent())
        sqlite.execSQL("""
            CREATE TABLE attachments (
                id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                noteId INTEGER NOT NULL,
                filePath TEXT NOT NULL,
                mimeType TEXT NOT NULL,
                fileName TEXT NOT NULL,
                fileSize INTEGER NOT NULL,
                createdAt INTEGER NOT NULL
            )
        """.trimIndent())
        sqlite.execSQL("""
            CREATE TABLE todos (
                id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                noteId INTEGER NOT NULL,
                taskText TEXT NOT NULL,
                isDone INTEGER NOT NULL,
                orderIndex INTEGER NOT NULL
            )
        """.trimIndent())
        sqlite.execSQL("""
            CREATE TABLE note_tags (
                id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                noteId INTEGER NOT NULL,
                tag TEXT NOT NULL
            )
        """.trimIndent())
        sqlite.execSQL("CREATE INDEX index_note_tags_noteId ON note_tags(noteId)")
        sqlite.execSQL("CREATE INDEX index_note_tags_tag ON note_tags(tag)")
        sqlite.execSQL("""
            CREATE TABLE note_links (
                id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                sourceNoteId INTEGER NOT NULL,
                targetTitle TEXT NOT NULL,
                targetNoteId INTEGER
            )
        """.trimIndent())

        val longContent = "x".repeat(140)
        sqlite.execSQL(
            """
            INSERT INTO notes (
                id, uuid, title, content, previewText, folderId, isPinned, isFavorite,
                isArchived, isDeleted, isLocked, isEncrypted, tagsCsv, createdAt, updatedAt,
                reminderTime, tags, syncState
            ) VALUES (
                1, 'u1', 'First Note', 'Hello world' || char(10) || 'Body line 2', '', NULL, 1, 0,
                0, 0, 0, 0, '', 1000, 2000, NULL, '', 0
            )
            """.trimIndent()
        )
        sqlite.execSQL(
            """
            INSERT INTO notes (
                id, uuid, title, content, previewText, folderId, isPinned, isFavorite,
                isArchived, isDeleted, isLocked, isEncrypted, tagsCsv, createdAt, updatedAt,
                reminderTime, tags, syncState
            ) VALUES (
                2, 'u2', 'Long Note', '$longContent', '', 7, 0, 1,
                0, 0, 0, 0, '', 1000, 3000, NULL, '', 0
            )
            """.trimIndent()
        )
        sqlite.execSQL("PRAGMA user_version = 2")
        sqlite.close()

        val migratedDb = Room.databaseBuilder(context, AppDatabase::class.java, "migration_v3_v4_test.db")
            .addMigrations(
                AppDatabase.MIGRATION_1_2,
                AppDatabase.MIGRATION_2_3,
                AppDatabase.MIGRATION_3_4,
                AppDatabase.MIGRATION_4_5
            )
            .allowMainThreadQueries()
            .build()

        runBlocking {
            val meta1 = migratedDb.noteDao().getMetadataByNoteId(1L)
            assertNotNull(meta1)
            assertEquals("First Note", meta1!!.title)
            assertEquals("Hello world", meta1.preview)
            assertTrue(meta1.isPinned)
            assertFalse(meta1.isFavorite)

            val meta2 = migratedDb.noteDao().getMetadataByNoteId(2L)
            assertNotNull(meta2)
            assertEquals("Long Note", meta2!!.title)
            assertEquals("x".repeat(100), meta2.preview)
            assertTrue(meta2.isFavorite)
            assertEquals(7L, meta2.folderId)
        }

        val openHelperDb = migratedDb.openHelper.readableDatabase
        openHelperDb.query("PRAGMA index_list('note_metadata')").use { cursor ->
            var hasDuplicateNoteIdIndex = false
            while (cursor.moveToNext()) {
                if (cursor.getString(1) == "index_note_metadata_noteId") {
                    hasDuplicateNoteIdIndex = true
                    break
                }
            }
            assertFalse("Redundant duplicate index_note_metadata_noteId should be removed in v5", hasDuplicateNoteIdIndex)
        }
        openHelperDb.query("PRAGMA index_list('notes')").use { cursor ->
            var hasGlobalIdIndex = false
            while (cursor.moveToNext()) {
                if (cursor.getString(1) == "index_notes_global_id") {
                    hasGlobalIdIndex = true
                    break
                }
            }
            assertTrue("Expected index_notes_global_id on notes table in v5", hasGlobalIdIndex)
        }

        migratedDb.close()
        dbFile.delete()
    }

    @Test
    fun testDaoTransactionSyncKeepsNotesAndMetadataInSync(): Unit = runBlocking {
        val dao = db.noteDao()
        val note = NoteEntity(
            globalId = "global-sync-1",
            title = "Sync Test",
            content = "Line 1\nLine 2",
            createdAt = 1000L,
            updatedAt = 2000L
        )
        val id = dao.insert(note)

        var meta = dao.getMetadataByNoteId(id)
        assertNotNull(meta)
        assertEquals("Sync Test", meta!!.title)
        assertEquals("Line 1", meta.preview)
        assertFalse(meta.isPinned)

        val inserted = dao.getNoteById(id)!!
        dao.update(
            inserted.copy(
                title = "Updated Title",
                content = "y".repeat(120),
                updatedAt = 5000L
            )
        )
        meta = dao.getMetadataByNoteId(id)
        assertEquals("Updated Title", meta!!.title)
        assertEquals("y".repeat(100), meta.preview)
        assertEquals(5000L, meta.updatedAt)

        dao.togglePinSync(id, true, 6000L)
        assertTrue(dao.getNoteById(id)!!.isPinned)
        assertTrue(dao.getMetadataByNoteId(id)!!.isPinned)

        dao.toggleFavoriteSync(id, true, 7000L)
        assertTrue(dao.getNoteById(id)!!.isFavorite)
        assertTrue(dao.getMetadataByNoteId(id)!!.isFavorite)

        dao.updateFolderSync(id, 42L, "folder-42", 8000L)
        assertEquals(42L, dao.getNoteById(id)!!.folderId)
        assertEquals(42L, dao.getMetadataByNoteId(id)!!.folderId)
        assertEquals("folder-42", dao.getMetadataByNoteId(id)!!.folderGlobalId)

        dao.delete(dao.getNoteById(id)!!)
        assertNull(dao.getNoteById(id))
        assertNull(dao.getMetadataByNoteId(id))
    }

    @Test
    fun testNoteEditorPlainTextLoadAndLazyMarkwonPreview(): Unit = runBlocking {
        val appDb = AppDatabase.getDatabase(context)
        val noteId = appDb.noteDao().insert(
            NoteEntity(
                globalId = "editor-lazy-1",
                title = "Markdown Note",
                content = "# Heading\n**Bold text**",
                createdAt = 1000L,
                updatedAt = 2000L
            )
        )

        val intent = Intent(context, NoteEditorActivity::class.java).apply {
            putExtra(NoteEditorActivity.EXTRA_NOTE_ID, noteId)
        }

        val controller = Robolectric.buildActivity(NoteEditorActivity::class.java, intent).setup()
        val activity = controller.get()

        // Allow Dispatchers.IO note load to post back to main looper
        Thread.sleep(250)
        shadowOf(Looper.getMainLooper()).idle()

        val etContent = activity.findViewById<EditText>(R.id.etNoteContent)
        assertEquals("# Heading\n**Bold text**", etContent.text.toString())
        assertFalse(
            "Markwon must stay uninitialized during plain-text editor load",
            activity.isMarkdownEngineInitialized()
        )

        val btnToggleMode = activity.findViewById<View>(R.id.btnToggleMode)
        btnToggleMode.performClick()
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(
            "Markwon must initialize when switching to preview mode",
            activity.isMarkdownEngineInitialized()
        )
        val tvRendered = activity.findViewById<TextView>(R.id.tvNoteRendered)
        assertEquals(View.VISIBLE, tvRendered.visibility)

        controller.pause().stop().destroy()
    }
}
