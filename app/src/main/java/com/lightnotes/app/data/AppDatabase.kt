package com.lightnotes.app.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.lightnotes.app.core.markdown.MarkdownTextUtils

@Database(
    entities = [
        NoteEntity::class,
        NoteMetadataEntity::class,
        NoteFtsEntity::class,
        FolderEntity::class,
        SyncOutboxEntity::class
    ],
    version = 5,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun noteDao(): NoteDao
    abstract fun folderDao(): FolderDao
    abstract fun syncOutboxDao(): SyncOutboxDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        private fun existingColumns(db: SupportSQLiteDatabase, tableName: String): Set<String> {
            val cols = mutableSetOf<String>()
            db.query("PRAGMA table_info('$tableName')").use { cursor ->
                val nameIdx = cursor.getColumnIndex("name")
                if (nameIdx >= 0) {
                    while (cursor.moveToNext()) {
                        cols.add(cursor.getString(nameIdx))
                    }
                }
            }
            return cols
        }

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val cols = existingColumns(db, "notes")
                if ("isFavorite" !in cols) {
                    db.execSQL("ALTER TABLE notes ADD COLUMN isFavorite INTEGER NOT NULL DEFAULT 0")
                }
                if ("isLocked" !in cols) {
                    db.execSQL("ALTER TABLE notes ADD COLUMN isLocked INTEGER NOT NULL DEFAULT 0")
                }
                if ("tagsCsv" !in cols) {
                    db.execSQL("ALTER TABLE notes ADD COLUMN tagsCsv TEXT NOT NULL DEFAULT ''")
                }

                db.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS notes_fts USING fts4(content=`notes`, title, content, tagsCsv)")
                db.execSQL("INSERT INTO notes_fts(notes_fts) VALUES('rebuild')")

                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS note_tags (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        noteId INTEGER NOT NULL,
                        tag TEXT NOT NULL
                    )
                """)
                db.execSQL("CREATE INDEX IF NOT EXISTS index_note_tags_tag ON note_tags(tag)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_note_tags_noteId ON note_tags(noteId)")

                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS note_links (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        sourceNoteId INTEGER NOT NULL,
                        targetTitle TEXT NOT NULL,
                        targetNoteId INTEGER
                    )
                """)
                db.execSQL("CREATE INDEX IF NOT EXISTS index_note_links_sourceNoteId ON note_links(sourceNoteId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_note_links_targetTitle ON note_links(targetTitle)")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Step 1: Clean recreation of `folders` table to match canonical Room v3 schema
                val existingFolderCols = mutableSetOf<String>()
                db.query("PRAGMA table_info('folders')").use { cursor ->
                    val nameIdx = cursor.getColumnIndex("name")
                    while (cursor.moveToNext()) {
                        existingFolderCols.add(cursor.getString(nameIdx))
                    }
                }

                db.execSQL("DROP TABLE IF EXISTS `folders_temp`")
                db.execSQL("""
                    CREATE TABLE `folders_temp` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `global_id` TEXT NOT NULL DEFAULT '',
                        `name` TEXT NOT NULL,
                        `color` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `deleted_at_utc` INTEGER,
                        `revision` INTEGER NOT NULL DEFAULT 1,
                        `sync_state` TEXT NOT NULL DEFAULT 'LOCAL_ONLY'
                    )
                """.trimIndent())

                val globalIdFolderExpr = if ("global_id" in existingFolderCols) {
                    "CASE WHEN global_id IS NOT NULL AND length(global_id) > 0 THEN global_id ELSE (lower(hex(randomblob(4))) || '-' || lower(hex(randomblob(2))) || '-4' || substr(lower(hex(randomblob(2))), 2) || '-a' || substr(lower(hex(randomblob(2))), 2) || '-' || lower(hex(randomblob(6)))) END"
                } else {
                    "(lower(hex(randomblob(4))) || '-' || lower(hex(randomblob(2))) || '-4' || substr(lower(hex(randomblob(2))), 2) || '-a' || substr(lower(hex(randomblob(2))), 2) || '-' || lower(hex(randomblob(6))))"
                }
                val deletedAtFolderExpr = if ("deleted_at_utc" in existingFolderCols) "deleted_at_utc" else "NULL"
                val revisionFolderExpr = if ("revision" in existingFolderCols) "revision" else "1"
                val syncStateFolderExpr = if ("sync_state" in existingFolderCols) "sync_state" else "'LOCAL_ONLY'"

                db.execSQL("""
                    INSERT INTO `folders_temp` (`id`, `global_id`, `name`, `color`, `createdAt`, `deleted_at_utc`, `revision`, `sync_state`)
                    SELECT `id`, $globalIdFolderExpr, `name`, `color`, `createdAt`, $deletedAtFolderExpr, $revisionFolderExpr, $syncStateFolderExpr
                    FROM `folders`
                """.trimIndent())

                db.execSQL("DROP TABLE `folders`")
                db.execSQL("ALTER TABLE `folders_temp` RENAME TO `folders`")

                // Step 2: Clean recreation of `notes` table to match canonical Room v3 schema
                // (Eliminates legacy v1/v2 columns like `syncState`, normalizes default values, and preserves all user notes)
                val existingNoteCols = mutableSetOf<String>()
                db.query("PRAGMA table_info('notes')").use { cursor ->
                    val nameIdx = cursor.getColumnIndex("name")
                    while (cursor.moveToNext()) {
                        existingNoteCols.add(cursor.getString(nameIdx))
                    }
                }

                // Drop legacy FTS triggers if present to avoid mutation conflicts during table recreation
                db.execSQL("DROP TRIGGER IF EXISTS room_fts_content_sync_notes_fts_BEFORE_UPDATE")
                db.execSQL("DROP TRIGGER IF EXISTS room_fts_content_sync_notes_fts_BEFORE_DELETE")
                db.execSQL("DROP TRIGGER IF EXISTS room_fts_content_sync_notes_fts_AFTER_UPDATE")
                db.execSQL("DROP TRIGGER IF EXISTS room_fts_content_sync_notes_fts_AFTER_INSERT")

                db.execSQL("DROP TABLE IF EXISTS `notes_temp`")
                db.execSQL("""
                    CREATE TABLE `notes_temp` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `uuid` TEXT NOT NULL,
                        `global_id` TEXT NOT NULL DEFAULT '',
                        `title` TEXT NOT NULL,
                        `content` TEXT NOT NULL,
                        `previewText` TEXT NOT NULL,
                        `folderId` INTEGER,
                        `folder_global_id` TEXT,
                        `isPinned` INTEGER NOT NULL,
                        `isFavorite` INTEGER NOT NULL,
                        `isArchived` INTEGER NOT NULL,
                        `isDeleted` INTEGER NOT NULL,
                        `isLocked` INTEGER NOT NULL,
                        `isEncrypted` INTEGER NOT NULL,
                        `tagsCsv` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        `reminderTime` INTEGER,
                        `tags` TEXT NOT NULL,
                        `schema_version` INTEGER NOT NULL DEFAULT 1,
                        `revision` INTEGER NOT NULL DEFAULT 1,
                        `deleted_at_utc` INTEGER,
                        `sync_state` TEXT NOT NULL DEFAULT 'LOCAL_ONLY'
                    )
                """.trimIndent())

                val globalIdNoteExpr = if ("global_id" in existingNoteCols) {
                    "CASE WHEN global_id IS NOT NULL AND length(global_id) > 0 THEN global_id WHEN uuid IS NOT NULL AND length(uuid) > 0 THEN uuid ELSE (lower(hex(randomblob(4))) || '-' || lower(hex(randomblob(2))) || '-4' || substr(lower(hex(randomblob(2))), 2) || '-a' || substr(lower(hex(randomblob(2))), 2) || '-' || lower(hex(randomblob(6)))) END"
                } else {
                    "CASE WHEN uuid IS NOT NULL AND length(uuid) > 0 THEN uuid ELSE (lower(hex(randomblob(4))) || '-' || lower(hex(randomblob(2))) || '-4' || substr(lower(hex(randomblob(2))), 2) || '-a' || substr(lower(hex(randomblob(2))), 2) || '-' || lower(hex(randomblob(6)))) END"
                }
                val folderGlobalIdExpr = if ("folder_global_id" in existingNoteCols) "folder_global_id" else "NULL"
                val isFavoriteExpr = if ("isFavorite" in existingNoteCols) "isFavorite" else "0"
                val isLockedExpr = if ("isLocked" in existingNoteCols) "isLocked" else "0"
                val tagsCsvExpr = if ("tagsCsv" in existingNoteCols) "tagsCsv" else "''"
                val schemaVerExpr = if ("schema_version" in existingNoteCols) "schema_version" else "1"
                val revisionExpr = if ("revision" in existingNoteCols) "revision" else "1"
                val syncStateExpr = if ("sync_state" in existingNoteCols) "sync_state" else "'LOCAL_ONLY'"
                val deletedAtExpr = if ("deleted_at_utc" in existingNoteCols) {
                    "CASE WHEN deleted_at_utc IS NOT NULL THEN deleted_at_utc WHEN isDeleted = 1 THEN updatedAt ELSE NULL END"
                } else {
                    "CASE WHEN isDeleted = 1 THEN updatedAt ELSE NULL END"
                }

                db.execSQL("""
                    INSERT INTO `notes_temp` (
                        `id`, `uuid`, `global_id`, `title`, `content`, `previewText`,
                        `folderId`, `folder_global_id`, `isPinned`, `isFavorite`, `isArchived`,
                        `isDeleted`, `isLocked`, `isEncrypted`, `tagsCsv`, `createdAt`,
                        `updatedAt`, `reminderTime`, `tags`, `schema_version`, `revision`,
                        `deleted_at_utc`, `sync_state`
                    )
                    SELECT
                        `id`, `uuid`, $globalIdNoteExpr, `title`, `content`, `previewText`,
                        `folderId`, $folderGlobalIdExpr, `isPinned`, $isFavoriteExpr, `isArchived`,
                        `isDeleted`, $isLockedExpr, `isEncrypted`, $tagsCsvExpr, `createdAt`,
                        `updatedAt`, `reminderTime`, `tags`, $schemaVerExpr, $revisionExpr,
                        $deletedAtExpr, $syncStateExpr
                    FROM `notes`
                """.trimIndent())

                db.execSQL("DROP TABLE `notes`")
                db.execSQL("ALTER TABLE `notes_temp` RENAME TO `notes`")

                // Step 3: Backfill folder_global_id in notes from newly structured folders
                db.execSQL("""
                    UPDATE notes SET folder_global_id = (
                        SELECT f.global_id FROM folders f WHERE f.id = notes.folderId
                    ) WHERE folderId IS NOT NULL AND (folder_global_id IS NULL OR folder_global_id = '')
                """.trimIndent())

                // Step 4: Create sync_outbox table & indices
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `sync_outbox` (
                        `eventId` TEXT NOT NULL,
                        `entityId` TEXT NOT NULL,
                        `entityType` TEXT NOT NULL,
                        `operationType` TEXT NOT NULL,
                        `deviceId` TEXT NOT NULL,
                        `localRevision` INTEGER NOT NULL,
                        `createdAtUtc` INTEGER NOT NULL,
                        `payloadJson` TEXT NOT NULL,
                        `syncStatus` TEXT NOT NULL,
                        PRIMARY KEY(`eventId`)
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_sync_outbox_syncStatus_createdAtUtc` ON `sync_outbox` (`syncStatus`, `createdAtUtc`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_sync_outbox_entityId_localRevision` ON `sync_outbox` (`entityId`, `localRevision`)")

                // Step 5: Ensure legacy tables indices are consistent if tables exist
                if (existingColumns(db, "note_tags").isNotEmpty()) {
                    db.execSQL("CREATE INDEX IF NOT EXISTS `index_note_tags_tag` ON `note_tags` (`tag`)")
                    db.execSQL("CREATE INDEX IF NOT EXISTS `index_note_tags_noteId` ON `note_tags` (`noteId`)")
                }
                if (existingColumns(db, "note_links").isNotEmpty()) {
                    db.execSQL("CREATE INDEX IF NOT EXISTS `index_note_links_sourceNoteId` ON `note_links` (`sourceNoteId`)")
                    db.execSQL("CREATE INDEX IF NOT EXISTS `index_note_links_targetTitle` ON `note_links` (`targetTitle`)")
                }

                // Step 6: Refresh FTS virtual table
                db.execSQL("DROP TABLE IF EXISTS `notes_fts`")
                db.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS `notes_fts` USING FTS4(`title` TEXT NOT NULL, `content` TEXT NOT NULL, `tagsCsv` TEXT NOT NULL, content=`notes`)")
                db.execSQL("INSERT INTO `notes_fts`(`docid`, `title`, `content`, `tagsCsv`) SELECT `id`, `title`, `content`, `tagsCsv` FROM `notes` WHERE `deleted_at_utc` IS NULL")
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `note_metadata` (
                        `noteId` INTEGER NOT NULL,
                        `globalId` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `preview` TEXT NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        `isPinned` INTEGER NOT NULL,
                        `isFavorite` INTEGER NOT NULL,
                        `isArchived` INTEGER NOT NULL,
                        `deletedAtUtc` INTEGER,
                        `folderId` INTEGER,
                        `folderGlobalId` TEXT,
                        `checklistChecked` INTEGER NOT NULL,
                        `checklistTotal` INTEGER NOT NULL,
                        PRIMARY KEY(`noteId`),
                        FOREIGN KEY(`noteId`) REFERENCES `notes`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """.trimIndent())
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_note_metadata_noteId` ON `note_metadata` (`noteId`)")
                db.execSQL("""
                    INSERT OR REPLACE INTO `note_metadata` (
                        `noteId`, `globalId`, `title`, `preview`, `updatedAt`, `isPinned`, `isFavorite`,
                        `isArchived`, `deletedAtUtc`, `folderId`, `folderGlobalId`, `checklistChecked`, `checklistTotal`
                    )
                    SELECT
                        `id`,
                        CASE WHEN `global_id` != '' THEN `global_id` ELSE `uuid` END,
                        `title`,
                        CASE
                            WHEN instr(`content`, char(10)) > 0 AND instr(`content`, char(10)) <= 101
                                THEN substr(`content`, 1, instr(`content`, char(10)) - 1)
                            ELSE substr(`content`, 1, 100)
                        END,
                        `updatedAt`,
                        `isPinned`,
                        `isFavorite`,
                        `isArchived`,
                        CASE WHEN `deleted_at_utc` IS NOT NULL THEN `deleted_at_utc` WHEN `isDeleted` = 1 THEN `updatedAt` ELSE NULL END,
                        `folderId`,
                        `folder_global_id`,
                        0,
                        0
                    FROM `notes`
                """.trimIndent())
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Drop old FTS triggers & virtual table plus metadata before rebuilding folders/notes
                db.execSQL("DROP TRIGGER IF EXISTS `room_fts_content_sync_notes_fts_BEFORE_UPDATE`")
                db.execSQL("DROP TRIGGER IF EXISTS `room_fts_content_sync_notes_fts_BEFORE_DELETE`")
                db.execSQL("DROP TRIGGER IF EXISTS `room_fts_content_sync_notes_fts_AFTER_UPDATE`")
                db.execSQL("DROP TRIGGER IF EXISTS `room_fts_content_sync_notes_fts_AFTER_INSERT`")
                db.execSQL("DROP TABLE IF EXISTS `notes_fts`")
                db.execSQL("DROP TABLE IF EXISTS `note_metadata`")

                // Step 1: Rebuild folders with updatedAt and indices
                val folderCols = existingColumns(db, "folders")
                val folderUpdatedExpr = if ("updatedAt" in folderCols) "COALESCE(NULLIF(updatedAt, 0), createdAt)" else "createdAt"
                db.execSQL("DROP TABLE IF EXISTS `folders_v5`")
                db.execSQL("""
                    CREATE TABLE `folders_v5` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `global_id` TEXT NOT NULL DEFAULT '',
                        `name` TEXT NOT NULL,
                        `color` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        `deleted_at_utc` INTEGER,
                        `revision` INTEGER NOT NULL DEFAULT 1,
                        `sync_state` TEXT NOT NULL DEFAULT 'LOCAL_ONLY'
                    )
                """.trimIndent())
                db.execSQL("""
                    INSERT INTO `folders_v5` (`id`, `global_id`, `name`, `color`, `createdAt`, `updatedAt`, `deleted_at_utc`, `revision`, `sync_state`)
                    SELECT `id`, `global_id`, `name`, `color`, `createdAt`, $folderUpdatedExpr, `deleted_at_utc`, `revision`, `sync_state` FROM `folders`
                """.trimIndent())
                db.execSQL("DROP TABLE `folders`")
                db.execSQL("ALTER TABLE `folders_v5` RENAME TO `folders`")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_folders_global_id` ON `folders` (`global_id`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_folders_name` ON `folders` (`name`)")

                // Step 2: Rebuild notes without deprecated duplicate columns, preserving all user notes
                val noteCols = existingColumns(db, "notes")
                val noteGlobalIdExpr = if ("uuid" in noteCols) {
                    "CASE WHEN global_id IS NOT NULL AND length(global_id) > 0 THEN global_id ELSE uuid END"
                } else {
                    "global_id"
                }
                val noteDeletedAtExpr = if ("isDeleted" in noteCols) {
                    "CASE WHEN deleted_at_utc IS NOT NULL THEN deleted_at_utc WHEN isDeleted = 1 THEN updatedAt ELSE NULL END"
                } else {
                    "deleted_at_utc"
                }
                db.execSQL("DROP TABLE IF EXISTS `notes_v5`")
                db.execSQL("""
                    CREATE TABLE `notes_v5` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `global_id` TEXT NOT NULL DEFAULT '',
                        `title` TEXT NOT NULL,
                        `content` TEXT NOT NULL,
                        `folderId` INTEGER,
                        `folder_global_id` TEXT,
                        `isPinned` INTEGER NOT NULL,
                        `isFavorite` INTEGER NOT NULL,
                        `isArchived` INTEGER NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        `schema_version` INTEGER NOT NULL DEFAULT 1,
                        `revision` INTEGER NOT NULL DEFAULT 1,
                        `deleted_at_utc` INTEGER,
                        `sync_state` TEXT NOT NULL DEFAULT 'LOCAL_ONLY'
                    )
                """.trimIndent())
                db.execSQL("""
                    INSERT INTO `notes_v5` (
                        `id`, `global_id`, `title`, `content`, `folderId`, `folder_global_id`,
                        `isPinned`, `isFavorite`, `isArchived`, `createdAt`, `updatedAt`,
                        `schema_version`, `revision`, `deleted_at_utc`, `sync_state`
                    )
                    SELECT
                        `id`, $noteGlobalIdExpr, `title`, `content`, `folderId`, `folder_global_id`,
                        `isPinned`, `isFavorite`, `isArchived`, `createdAt`, `updatedAt`,
                        `schema_version`, `revision`, $noteDeletedAtExpr, `sync_state`
                    FROM `notes`
                """.trimIndent())
                db.execSQL("DROP TABLE `notes`")
                db.execSQL("ALTER TABLE `notes_v5` RENAME TO `notes`")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_notes_global_id` ON `notes` (`global_id`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_notes_folder_global_id` ON `notes` (`folder_global_id`)")

                // Step 3: Recreate clean note_metadata (without duplicate noteId index) & backfill accurately
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `note_metadata` (
                        `noteId` INTEGER NOT NULL,
                        `globalId` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `preview` TEXT NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        `isPinned` INTEGER NOT NULL,
                        `isFavorite` INTEGER NOT NULL,
                        `isArchived` INTEGER NOT NULL,
                        `deletedAtUtc` INTEGER,
                        `folderId` INTEGER,
                        `folderGlobalId` TEXT,
                        `checklistChecked` INTEGER NOT NULL,
                        `checklistTotal` INTEGER NOT NULL,
                        PRIMARY KEY(`noteId`),
                        FOREIGN KEY(`noteId`) REFERENCES `notes`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """.trimIndent())

                db.query(
                    "SELECT id, global_id, title, content, updatedAt, isPinned, isFavorite, isArchived, deleted_at_utc, folderId, folder_global_id FROM notes"
                ).use { cursor ->
                    val stmt = db.compileStatement(
                        """
                        INSERT OR REPLACE INTO `note_metadata` (
                            `noteId`, `globalId`, `title`, `preview`, `updatedAt`, `isPinned`, `isFavorite`,
                            `isArchived`, `deletedAtUtc`, `folderId`, `folderGlobalId`, `checklistChecked`, `checklistTotal`
                        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """.trimIndent()
                    )
                    try {
                        while (cursor.moveToNext()) {
                            val noteId = cursor.getLong(0)
                            val globalId = cursor.getString(1) ?: ""
                            val title = cursor.getString(2) ?: ""
                            val content = cursor.getString(3) ?: ""
                            val updatedAt = cursor.getLong(4)
                            val isPinned = cursor.getLong(5)
                            val isFavorite = cursor.getLong(6)
                            val isArchived = cursor.getLong(7)
                            val preview = MarkdownTextUtils.computePreview(content)
                            val counts = MarkdownTextUtils.countCheckboxes(content)

                            stmt.clearBindings()
                            stmt.bindLong(1, noteId)
                            stmt.bindString(2, globalId)
                            stmt.bindString(3, title)
                            stmt.bindString(4, preview)
                            stmt.bindLong(5, updatedAt)
                            stmt.bindLong(6, isPinned)
                            stmt.bindLong(7, isFavorite)
                            stmt.bindLong(8, isArchived)
                            if (cursor.isNull(8)) stmt.bindNull(9) else stmt.bindLong(9, cursor.getLong(8))
                            if (cursor.isNull(9)) stmt.bindNull(10) else stmt.bindLong(10, cursor.getLong(9))
                            if (cursor.isNull(10)) stmt.bindNull(11) else stmt.bindString(11, cursor.getString(10))
                            stmt.bindLong(12, counts.checked.toLong())
                            stmt.bindLong(13, counts.total.toLong())
                            stmt.executeInsert()
                        }
                    } finally {
                        stmt.close()
                    }
                }

                // Step 4: Recreate Room-managed FTS4 virtual table + sync triggers and rebuild index
                db.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS `notes_fts` USING FTS4(`title` TEXT NOT NULL, `content` TEXT NOT NULL, content=`notes`)")
                db.execSQL("CREATE TRIGGER IF NOT EXISTS `room_fts_content_sync_notes_fts_BEFORE_UPDATE` BEFORE UPDATE ON `notes` BEGIN DELETE FROM `notes_fts` WHERE `docid`=OLD.`rowid`; END")
                db.execSQL("CREATE TRIGGER IF NOT EXISTS `room_fts_content_sync_notes_fts_BEFORE_DELETE` BEFORE DELETE ON `notes` BEGIN DELETE FROM `notes_fts` WHERE `docid`=OLD.`rowid`; END")
                db.execSQL("CREATE TRIGGER IF NOT EXISTS `room_fts_content_sync_notes_fts_AFTER_UPDATE` AFTER UPDATE ON `notes` BEGIN INSERT INTO `notes_fts`(`docid`, `title`, `content`) VALUES (NEW.`rowid`, NEW.`title`, NEW.`content`); END")
                db.execSQL("CREATE TRIGGER IF NOT EXISTS `room_fts_content_sync_notes_fts_AFTER_INSERT` AFTER INSERT ON `notes` BEGIN INSERT INTO `notes_fts`(`docid`, `title`, `content`) VALUES (NEW.`rowid`, NEW.`title`, NEW.`content`); END")
                db.execSQL("INSERT INTO `notes_fts`(`notes_fts`) VALUES('rebuild')")
            }
        }

        fun getDatabase(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "light_notes_database"
                )
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
                .addCallback(object : Callback() {
                    override fun onOpen(db: SupportSQLiteDatabase) {
                        super.onOpen(db)
                        db.query("PRAGMA cache_size = -1024;").use { cursor ->
                            cursor.moveToFirst()
                        }
                    }
                })
                .fallbackToDestructiveMigrationOnDowngrade()
                .build()
                .also { INSTANCE = it }
            }
        }
    }
}
