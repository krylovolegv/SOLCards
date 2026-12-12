package com.lightnotes.app.data

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
abstract class NoteDao {

    // --- Home-list lightweight queries exclusively against note_metadata ---

    @Query("SELECT * FROM note_metadata WHERE deletedAtUtc IS NULL AND isArchived = 0 ORDER BY isPinned DESC, updatedAt DESC")
    abstract fun observeActiveMetadata(): Flow<List<NoteMetadataEntity>>

    @Query("SELECT * FROM note_metadata WHERE deletedAtUtc IS NULL AND isArchived = 0 AND isFavorite = 1 ORDER BY isPinned DESC, updatedAt DESC")
    abstract fun observeFavoriteMetadata(): Flow<List<NoteMetadataEntity>>

    @Query("SELECT * FROM note_metadata WHERE deletedAtUtc IS NULL AND isArchived = 1 ORDER BY updatedAt DESC")
    abstract fun observeArchivedMetadata(): Flow<List<NoteMetadataEntity>>

    @Query("SELECT * FROM note_metadata WHERE deletedAtUtc IS NOT NULL ORDER BY deletedAtUtc DESC")
    abstract fun observeDeletedMetadata(): Flow<List<NoteMetadataEntity>>

    @Query("SELECT * FROM note_metadata WHERE deletedAtUtc IS NULL AND isArchived = 0 AND (folderGlobalId = :folderGlobalId OR folderId = :folderId) ORDER BY isPinned DESC, updatedAt DESC")
    abstract fun observeMetadataByFolder(folderGlobalId: String, folderId: Long?): Flow<List<NoteMetadataEntity>>

    @Query("""
        SELECT note_metadata.* FROM note_metadata
        JOIN notes_fts ON note_metadata.noteId = notes_fts.docid
        WHERE notes_fts MATCH :query AND note_metadata.deletedAtUtc IS NULL AND note_metadata.isArchived = 0
        ORDER BY (CASE WHEN LOWER(note_metadata.title) LIKE '%' || LOWER(:escapedRawQuery) || '%' ESCAPE '\' THEN 0 ELSE 1 END), note_metadata.isPinned DESC, note_metadata.updatedAt DESC
    """)
    abstract fun searchMetadataFts(query: String, escapedRawQuery: String): Flow<List<NoteMetadataEntity>>

    @Query("""
        SELECT note_metadata.* FROM note_metadata
        JOIN notes ON note_metadata.noteId = notes.id
        WHERE note_metadata.deletedAtUtc IS NULL AND note_metadata.isArchived = 0 AND (notes.title LIKE '%' || :escapedQuery || '%' ESCAPE '\' OR notes.content LIKE '%' || :escapedQuery || '%' ESCAPE '\')
        ORDER BY (CASE WHEN LOWER(note_metadata.title) LIKE '%' || LOWER(:escapedQuery) || '%' ESCAPE '\' THEN 0 ELSE 1 END), note_metadata.isPinned DESC, note_metadata.updatedAt DESC
    """)
    abstract fun searchMetadataLike(escapedQuery: String): Flow<List<NoteMetadataEntity>>

    @Query("SELECT * FROM note_metadata WHERE noteId = :noteId LIMIT 1")
    abstract suspend fun getMetadataByNoteId(noteId: Long): NoteMetadataEntity?

    // --- Full Note queries (Editor, Search fallback, Backup/Export) ---

    @Query("SELECT * FROM notes WHERE deleted_at_utc IS NULL AND isArchived = 0 ORDER BY isPinned DESC, updatedAt DESC")
    abstract fun getActiveNotes(): Flow<List<NoteEntity>>

    @Query("SELECT * FROM notes WHERE deleted_at_utc IS NOT NULL ORDER BY deleted_at_utc DESC")
    abstract fun getDeletedNotes(): Flow<List<NoteEntity>>

    @Query("SELECT * FROM notes WHERE deleted_at_utc IS NOT NULL")
    abstract suspend fun getDeletedNotesSync(): List<NoteEntity>

    @Query("SELECT * FROM notes WHERE deleted_at_utc IS NULL AND isArchived = 0 AND (folder_global_id = :folderGlobalId OR folderId = :folderId) ORDER BY isPinned DESC, updatedAt DESC")
    abstract fun getNotesByFolder(folderGlobalId: String, folderId: Long?): Flow<List<NoteEntity>>

    @Query("""
        SELECT notes.* FROM notes
        JOIN notes_fts ON notes.id = notes_fts.docid
        WHERE notes_fts MATCH :query AND notes.deleted_at_utc IS NULL AND notes.isArchived = 0
        ORDER BY notes.isPinned DESC, notes.updatedAt DESC
    """)
    abstract fun searchNotesFts(query: String): Flow<List<NoteEntity>>

    @Query("SELECT * FROM notes WHERE deleted_at_utc IS NULL AND isArchived = 0 AND (title LIKE '%' || :escapedQuery || '%' ESCAPE '\' OR content LIKE '%' || :escapedQuery || '%' ESCAPE '\') ORDER BY isPinned DESC, updatedAt DESC")
    abstract fun searchNotesLike(escapedQuery: String): Flow<List<NoteEntity>>

    @Query("SELECT * FROM notes WHERE id = :id LIMIT 1")
    abstract suspend fun getNoteById(id: Long): NoteEntity?

    @Query("SELECT * FROM notes WHERE id IN (:noteIds)")
    abstract suspend fun getNotesByIds(noteIds: List<Long>): List<NoteEntity>

    @Query("SELECT * FROM notes WHERE global_id = :globalId LIMIT 1")
    abstract suspend fun getNoteByGlobalId(globalId: String): NoteEntity?

    @Query("SELECT * FROM notes")
    abstract suspend fun getAllNotesSync(): List<NoteEntity>

    // --- Raw write primitives ---

    @Insert(onConflict = OnConflictStrategy.ABORT)
    abstract suspend fun insertNoteRaw(note: NoteEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertMetadataRaw(metadata: NoteMetadataEntity)

    @Update
    abstract suspend fun updateNoteRaw(note: NoteEntity)

    @Delete
    abstract suspend fun deleteNoteRaw(note: NoteEntity)

    @Query("UPDATE notes SET isPinned = :isPinned, updatedAt = :updatedAt WHERE id = :noteId")
    abstract suspend fun updateNotePinRaw(noteId: Long, isPinned: Boolean, updatedAt: Long)

    @Query("UPDATE note_metadata SET isPinned = :isPinned, updatedAt = :updatedAt WHERE noteId = :noteId")
    abstract suspend fun updateMetadataPinRaw(noteId: Long, isPinned: Boolean, updatedAt: Long)

    @Query("UPDATE notes SET isFavorite = :isFavorite, updatedAt = :updatedAt WHERE id = :noteId")
    abstract suspend fun updateNoteFavoriteRaw(noteId: Long, isFavorite: Boolean, updatedAt: Long)

    @Query("UPDATE note_metadata SET isFavorite = :isFavorite, updatedAt = :updatedAt WHERE noteId = :noteId")
    abstract suspend fun updateMetadataFavoriteRaw(noteId: Long, isFavorite: Boolean, updatedAt: Long)

    @Query("UPDATE notes SET folderId = :folderId, folder_global_id = :folderGlobalId, updatedAt = :updatedAt WHERE id = :noteId")
    abstract suspend fun updateNoteFolderRaw(noteId: Long, folderId: Long?, folderGlobalId: String?, updatedAt: Long)

    @Query("UPDATE note_metadata SET folderId = :folderId, folderGlobalId = :folderGlobalId, updatedAt = :updatedAt WHERE noteId = :noteId")
    abstract suspend fun updateMetadataFolderRaw(noteId: Long, folderId: Long?, folderGlobalId: String?, updatedAt: Long)

    @Query("UPDATE notes SET folderId = NULL, folder_global_id = NULL, updatedAt = :updatedAt WHERE folder_global_id = :folderGlobalId OR folderId = :folderId")
    abstract suspend fun unlinkFolderNotesRaw(folderId: Long, folderGlobalId: String, updatedAt: Long)

    @Query("UPDATE note_metadata SET folderId = NULL, folderGlobalId = NULL, updatedAt = :updatedAt WHERE folderGlobalId = :folderGlobalId OR folderId = :folderId")
    abstract suspend fun unlinkFolderMetadataRaw(folderId: Long, folderGlobalId: String, updatedAt: Long)

    @Query("DELETE FROM notes WHERE deleted_at_utc IS NOT NULL")
    abstract suspend fun emptyTrashNotesRaw()

    // --- Atomic @Transaction sync operations keeping notes and note_metadata consistent ---

    @Transaction
    open suspend fun insert(note: NoteEntity): Long {
        val id = insertNoteRaw(note)
        insertMetadataRaw(NoteMetadataEntity.fromNoteEntity(note, id))
        return id
    }

    @Transaction
    open suspend fun update(note: NoteEntity) {
        updateNoteRaw(note)
        insertMetadataRaw(NoteMetadataEntity.fromNoteEntity(note, note.id))
    }

    @Transaction
    open suspend fun delete(note: NoteEntity) {
        // ForeignKey.CASCADE cleans up note_metadata and Room @Fts4 triggers clean up notes_fts
        deleteNoteRaw(note)
    }

    @Transaction
    open suspend fun togglePinSync(noteId: Long, isPinned: Boolean, updatedAt: Long) {
        updateNotePinRaw(noteId, isPinned, updatedAt)
        updateMetadataPinRaw(noteId, isPinned, updatedAt)
    }

    @Transaction
    open suspend fun toggleFavoriteSync(noteId: Long, isFavorite: Boolean, updatedAt: Long) {
        updateNoteFavoriteRaw(noteId, isFavorite, updatedAt)
        updateMetadataFavoriteRaw(noteId, isFavorite, updatedAt)
    }

    @Transaction
    open suspend fun updateFolderSync(noteId: Long, folderId: Long?, folderGlobalId: String?, updatedAt: Long) {
        updateNoteFolderRaw(noteId, folderId, folderGlobalId, updatedAt)
        updateMetadataFolderRaw(noteId, folderId, folderGlobalId, updatedAt)
    }

    @Transaction
    open suspend fun unlinkFolderNotesSync(folderId: Long, folderGlobalId: String, updatedAt: Long) {
        unlinkFolderNotesRaw(folderId, folderGlobalId, updatedAt)
        unlinkFolderMetadataRaw(folderId, folderGlobalId, updatedAt)
    }

    @Transaction
    open suspend fun emptyTrash() {
        emptyTrashNotesRaw()
    }
}
