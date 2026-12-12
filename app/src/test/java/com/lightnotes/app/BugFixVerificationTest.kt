package com.lightnotes.app

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.widget.EditText
import androidx.biometric.BiometricPrompt
import com.google.android.material.card.MaterialCardView
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.lightnotes.app.backup.BackupService
import com.lightnotes.app.backup.HeyTapImporter
import com.lightnotes.app.core.markdown.MarkdownTextUtils
import com.lightnotes.app.core.model.Folder
import com.lightnotes.app.core.model.Note
import com.lightnotes.app.core.model.SyncEntityType
import com.lightnotes.app.core.model.SyncOperation
import com.lightnotes.app.core.search.SearchRanker
import com.lightnotes.app.data.AppDatabase
import com.lightnotes.app.data.NoteMetadataEntity
import com.lightnotes.app.databinding.DialogAiResultBinding
import com.lightnotes.app.editor.EditHistoryManager
import com.lightnotes.app.export.BatchExportHelper
import com.lightnotes.app.platform.DeviceIdentityProvider
import com.lightnotes.app.security.BiometricHelper
import com.lightnotes.app.storage.repository.LocalFolderRepository
import com.lightnotes.app.storage.repository.LocalNoteRepository
import com.lightnotes.app.ui.MainActivity
import com.lightnotes.app.ui.home.RecyclerFastScrollView
import com.lightnotes.app.ui.viewmodel.EditorViewModel
import com.lightnotes.app.ui.viewmodel.NotesFilter
import com.lightnotes.app.ui.viewmodel.NotesFilterType
import kotlinx.coroutines.flow.first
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
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import android.os.Looper
import java.io.File
import java.util.UUID
import java.util.zip.ZipFile

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BugFixVerificationTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var noteRepo: LocalNoteRepository
    private lateinit var folderRepo: LocalFolderRepository

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val deviceIdProvider = DeviceIdentityProvider.getInstance(context)
        noteRepo = LocalNoteRepository(db, deviceIdProvider)
        folderRepo = LocalFolderRepository(db, deviceIdProvider)
    }

    @After
    fun teardown() {
        db.close()
    }

    @Test
    @Config(sdk = [28])
    fun testBiometricAuthenticatorsValidOnApi28() {
        val flags = BiometricHelper.allowedAuthenticators()
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("Test Lock")
            .setAllowedAuthenticators(flags)
            .build()
        assertNotNull(info)
        // Simply ensure no IllegalArgumentException on API 28
        BiometricHelper.canAuthenticate(context)
    }

    @Test
    @Config(sdk = [29])
    fun testBiometricAuthenticatorsValidOnApi29() {
        val flags = BiometricHelper.allowedAuthenticators()
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("Test Lock")
            .setAllowedAuthenticators(flags)
            .build()
        assertNotNull(info)
        BiometricHelper.canAuthenticate(context)
    }

    @Test
    fun testSearchRankerRecencyDoesNotWrapAroundModulo1000Seconds() {
        val older = Note(
            globalId = "old",
            title = "Note",
            content = "shared keyword alpha",
            updatedAtUtc = 999_000_000L
        )
        val twelveDaysNewer = Note(
            globalId = "new",
            title = "Note",
            content = "shared keyword alpha",
            updatedAtUtc = 2_000_000_000L
        )
        val ranked = SearchRanker.rankNotes("alpha", listOf(older, twelveDaysNewer))
        assertEquals(listOf("new", "old"), ranked.map { it.globalId })
    }

    @Test
    fun testSearchSpecialCharactersAndArchivedExclusion() = runBlocking {
        noteRepo.saveNote(Note(globalId = "n1", title = "100% Budget_Plan", content = "Details"))
        val archived = noteRepo.saveNote(Note(globalId = "n2", title = "100% Secret", content = "Old", isArchived = true))
        assertTrue(archived.isArchived)

        val underResults = noteRepo.searchMetadata("_").first()
        assertEquals(listOf("n1"), underResults.map { it.globalId })

        val percentResults = noteRepo.searchMetadata("100%").first()
        assertEquals(listOf("n1"), percentResults.map { it.globalId })

        val wildcardResults = noteRepo.searchMetadata("%").first()
        assertTrue(wildcardResults.none { it.globalId == "n2" })
    }

    @Test
    fun testCodeFenceAwareCheckboxesLeadingNewlinePreviewAndStripMarkdown() {
        val md = """
            ```markdown
            - [ ] Fake inside code block
            ```
            - [ ] Real task 1
            * [x] Real task 2
        """.trimIndent()

        val counts = MarkdownTextUtils.countCheckboxes(md)
        assertEquals(1, counts.checked)
        assertEquals(2, counts.total)

        val toggled = MarkdownTextUtils.toggleTaskItem(md, 0)
        assertTrue(toggled.contains("- [ ] Fake inside code block"))
        assertTrue(toggled.contains("- [x] Real task 1"))

        assertEquals("Actual first line", NoteMetadataEntity.computePreview("\n\n  Actual first line  \nSecond"))

        val stripped = MarkdownTextUtils.stripMarkdown("See ![diagram](file:///a.png) and [docs](https://example.com)")
        assertEquals("See [Image: diagram] and docs", stripped)
    }

    @Test
    fun testBackupRoundTripPreservesArchiveTrashAndRemapsFolderNameCollisions() = runBlocking {
        val localFolder = folderRepo.createFolder("Work")
        val exported = BackupService.exportToJson(
            notes = listOf(
                Note(globalId = "arch-1", title = "Archived", content = "Body", isArchived = true),
                Note(globalId = "tr-1", title = "Trashed", content = "Body", deletedAtUtc = 123456L)
            ),
            folders = listOf(Folder(globalId = "foreign-work-id", name = "Work", updatedAtUtc = 999L))
        )
        val (parsedNotes, parsedFolders) = BackupService.parseFromJson(exported)
        assertTrue(parsedNotes.first { it.globalId == "arch-1" }.isArchived)
        assertEquals(123456L, parsedNotes.first { it.globalId == "tr-1" }.deletedAtUtc)
        assertEquals(999L, parsedFolders[0].updatedAtUtc)

        // Import note linked to foreign folder with identical name "Work"
        val incomingNote = Note(
            globalId = "imp-note-1",
            title = "Imported Work Note",
            content = "Body",
            folderGlobalId = "foreign-work-id"
        )
        noteRepo.importNotes(
            listOf(incomingNote),
            listOf(Folder(globalId = "foreign-work-id", name = "Work"))
        )
        val saved = noteRepo.getNoteByGlobalId("imp-note-1")!!
        assertEquals(localFolder.globalId, saved.folderGlobalId)
    }

    @Test
    fun testHeyTapImporterSeptemberEntitiesAndDeterministicIds() {
        val json = """
            {
              "notes": [
                {
                  "id": "ht-100",
                  "listTitle": null,
                  "fullHeaderTime": "September 15, 2026 14:30",
                  "htmlContent": "<h3>Heading</h3><p>Salt &amp; Pepper &amp;lt;tag&gt;</p><ol><li>One</li><li>Two</li></ol><a href=\"https://a.com\">Link</a>"
                }
              ]
            }
        """.trimIndent()
        val firstRun = HeyTapImporter.parseHeyTapBackupDomain(json)
        val secondRun = HeyTapImporter.parseHeyTapBackupDomain(json)
        assertEquals(1, firstRun.size)
        assertEquals(firstRun[0].globalId, secondRun[0].globalId)
        assertEquals("Heading", firstRun[0].title)
        assertTrue(firstRun[0].content.contains("1. One"))
        assertTrue(firstRun[0].content.contains("2. Two"))
        assertTrue(firstRun[0].content.contains("[Link](https://a.com)"))
        assertTrue(firstRun[0].content.contains("Salt & Pepper &lt;tag>"))
        assertFalse(firstRun[0].content.contains("null"))

        val mdFallback = """
            {"notes":[{"listTitle":"","rawText":"### Subheading\nBody"}]}
        """.trimIndent()
        assertEquals("Subheading", HeyTapImporter.parseHeyTapBackupDomain(mdFallback)[0].title)
    }

    @Test
    fun testOutboxPreservesCreateAndFolderDeleteUnlinksNotes() = runBlocking {
        val folder = folderRepo.createFolder("Projects")
        val note = noteRepo.saveNote(
            Note(globalId = UUID.randomUUID().toString(), title = "V1", content = "Init", folderGlobalId = folder.globalId)
        )
        val updated = noteRepo.saveNote(note.copy(content = "V2"))
        assertEquals(note.localId, updated.localId)

        val outbox = db.syncOutboxDao().getEventsForEntity(note.globalId)
        assertEquals(1, outbox.size)
        assertEquals(SyncOperation.CREATE.name, outbox[0].operationType)
        assertEquals(2L, outbox[0].localRevision)

        // Delete folder -> note stays intact without folder link, DELETE outbox event written
        folderRepo.deleteFolder(folder.globalId)
        assertNull(folderRepo.getFolderByGlobalId(folder.globalId))
        val unlinkedNote = noteRepo.getNoteByGlobalId(note.globalId)!!
        assertNull(unlinkedNote.folderGlobalId)
        assertTrue(db.syncOutboxDao().getEventsForEntity(folder.globalId).any {
            it.operationType == SyncOperation.DELETE.name && it.entityType == SyncEntityType.FOLDER.name
        })
    }

    @Test
    fun testEditHistoryFirstEditUndoAndEditorViewModelTrashDoesNotResurrect() = runBlocking {
        val editText = EditText(context)
        val manager = EditHistoryManager(editText) { _, _ -> }
        editText.setText("Base")
        manager.initHistory("Base")
        assertFalse(manager.canUndo())

        // Single character typing / first edit must be undoable
        editText.setText("Base\nLine2")
        assertTrue("First newline edit must enable undo", manager.canUndo())
        manager.undo()
        assertEquals("Base", editText.text.toString())
        assertTrue(manager.canRedo())

        // EditorViewModel trash must not resurrect on flushSync
        val saved = noteRepo.saveNote(Note(globalId = "vm-trash-1", title = "T", content = "C"))
        val app = context.applicationContext as android.app.Application
        val vm = EditorViewModel(app, noteRepo, folderRepo)
        vm.initNote(saved.globalId, saved.localId)
        val initDeadline = System.currentTimeMillis() + 2000
        while (vm.currentNote.value == null && System.currentTimeMillis() < initDeadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        var done = false
        vm.moveToTrash { done = true }
        val start = System.currentTimeMillis()
        while (!done && System.currentTimeMillis() - start < 2000) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertTrue(done)
        vm.flushSync("T", "Edited after trash")
        val inDb = noteRepo.getNoteByGlobalId(saved.globalId)!!
        assertTrue("Trashed note must stay deleted after flushSync", inDb.isDeleted)
    }

    @Test
    fun testBatchZipHandlesPreExistingSuffixWithoutDuplicateZipException() {
        val outputZip = File(context.cacheDir, "collision_test.zip").apply { delete() }
        val notes = listOf(
            Note(title = "Report", content = "A"),
            Note(title = "Report_2", content = "B"),
            Note(title = "Report", content = "C")
        )
        BatchExportHelper.exportNotesToZip(context, notes, BatchExportHelper.Format.MARKDOWN, outputZip)
        ZipFile(outputZip).use { zf ->
            val names = zf.entries().asSequence().map { it.name }.toList()
            assertEquals(3, names.size)
            assertTrue(names.contains("Report.md"))
            assertTrue(names.contains("Report_2.md"))
            assertTrue(names.contains("Report_3.md") || names.contains("Report_2_2.md"))
        }
    }

    @Test
    fun testOrderedListContinuesNumberingAndCodeBlockAddsBlankSpacing() {
        val existingList = "1. First item\nSecond item"
        val lineStart = existingList.indexOf("Second")
        val updatedLine = MarkdownTextUtils.transformBlockLinePrefix(
            fullText = existingList,
            blockStart = lineStart,
            blockEnd = existingList.length,
            linePrefix = "1. "
        )
        assertEquals("2. Second item", updatedLine)

        val inlineCode = MarkdownTextUtils.buildCodeFormattingReplacement("Run code here", 4, 8)
        assertEquals("`code`", inlineCode.replacement)

        val fencedInsertion = MarkdownTextUtils.buildCodeFormattingReplacement("Paragraph", 9, 9)
        assertEquals("\n\n```\n\n```", fencedInsertion.replacement)
        assertEquals(6, fencedInsertion.cursorStartOffset)
    }

    @Test
    fun testFixedFolderTabsAreFourDefaultsAndFastScrollClampsBottom() {
        val tabs = MainActivity.buildFixedFolderTabs()
        assertEquals(4, tabs.size)
        assertEquals(
            listOf(
                NotesFilterType.ALL,
                NotesFilterType.FAVORITES,
                NotesFilterType.ARCHIVE,
                NotesFilterType.TRASH
            ),
            tabs.map { it.filterType }
        )
        assertEquals(listOf("All Notes", "Favorites", "Archive", "Trash"), tabs.map { it.name })

        // At fraction 1.0, linear list of 120 items (200px each) in a 1000px viewport stops at item 115 (115..119 visible), never past 119.
        val linearTop = RecyclerFastScrollView.computeScrubTarget(
            fraction = 0f,
            itemCount = 120,
            spanCount = 1,
            viewportHeightPx = 1000,
            avgRowHeightPx = 200f
        )
        assertEquals(RecyclerFastScrollView.ScrubTarget(0, 0), linearTop)

        val linearBottom = RecyclerFastScrollView.computeScrubTarget(
            fraction = 1f,
            itemCount = 120,
            spanCount = 1,
            viewportHeightPx = 1000,
            avgRowHeightPx = 200f
        )
        assertEquals(RecyclerFastScrollView.ScrubTarget(115, 0), linearBottom)

        // At fraction 1.0, 2-column staggered grid of 120 items (60 rows * 200px) in 1000px viewport stops at row 55 (item 110).
        val gridBottom = RecyclerFastScrollView.computeScrubTarget(
            fraction = 1f,
            itemCount = 120,
            spanCount = 2,
            viewportHeightPx = 1000,
            avgRowHeightPx = 200f
        )
        assertEquals(RecyclerFastScrollView.ScrubTarget(110, 0), gridBottom)
    }

    @Test
    fun testAiResultDialogInflatesMaterial3CardAndResponsiveFlowActions() {
        val themedContext = ContextThemeWrapper(context, R.style.Theme_LightNotes)
        val binding = DialogAiResultBinding.inflate(LayoutInflater.from(themedContext))

        assertTrue(binding.root.radius > 0f)
        assertNotNull(binding.tvAiDialogTitle)
        assertNotNull(binding.tvAiDialogSubtitle)
        assertNotNull(binding.cardAiOutputContainer)
        assertNotNull(binding.svAiResult)
        assertNotNull(binding.tvAiResultBody)
        assertNotNull(binding.flowAiActions)
        assertNotNull(binding.btnAiCopy)
        assertNotNull(binding.btnAiAppend)
        assertNotNull(binding.btnAiReplace)
        assertEquals("Copy", binding.btnAiCopy.text.toString())
        assertEquals("Append", binding.btnAiAppend.text.toString())
        assertEquals("Replace", binding.btnAiReplace.text.toString())
    }
}
