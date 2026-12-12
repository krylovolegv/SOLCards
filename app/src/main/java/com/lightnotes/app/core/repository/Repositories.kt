package com.lightnotes.app.core.repository

import com.lightnotes.app.core.model.Folder
import com.lightnotes.app.core.model.Note
import com.lightnotes.app.core.model.NoteMetadata
import kotlinx.coroutines.flow.Flow

interface NoteRepository {
    fun observeActiveNotes(): Flow<List<Note>>
    fun observeDeletedNotes(): Flow<List<Note>>
    fun observeNotesByFolder(folderGlobalId: String): Flow<List<Note>>
    fun searchNotes(query: String): Flow<List<Note>>
    fun observeActiveMetadata(): Flow<List<NoteMetadata>>
    fun observeArchivedMetadata(): Flow<List<NoteMetadata>>
    fun observeDeletedMetadata(): Flow<List<NoteMetadata>>
    fun observeFavoriteMetadata(): Flow<List<NoteMetadata>>
    fun observeMetadataByFolder(folderGlobalId: String): Flow<List<NoteMetadata>>
    fun searchMetadata(query: String): Flow<List<NoteMetadata>>
    suspend fun getNoteByLocalId(localId: Long): Note?
    suspend fun getNotesByIds(noteIds: List<Long>): List<Note>
    suspend fun getNoteByGlobalId(globalId: String): Note?
    suspend fun saveNote(note: Note): Note
    suspend fun togglePin(globalId: String): Note?
    suspend fun toggleFavorite(globalId: String): Note?
    suspend fun archiveNote(globalId: String): Note?
    suspend fun unarchiveNote(globalId: String): Note?
    suspend fun moveToTrash(globalId: String): Note?
    suspend fun restoreFromTrash(globalId: String): Note?
    suspend fun setFolder(globalId: String, folderId: Long?, folderGlobalId: String?): Note?
    suspend fun permanentlyDelete(globalId: String)
    suspend fun emptyTrash()
    suspend fun getAllNotesSync(): List<Note>
    suspend fun importNotes(notes: List<Note>, folders: List<Folder>): Int
}

interface FolderRepository {
    fun observeAllFolders(): Flow<List<Folder>>
    suspend fun getAllFoldersSync(): List<Folder>
    suspend fun getFolderByGlobalId(globalId: String): Folder?
    suspend fun createFolder(name: String, color: String = "#FFB200"): Folder
    suspend fun updateFolder(folder: Folder): Folder
    suspend fun deleteFolder(globalId: String)
}
