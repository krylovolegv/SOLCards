package com.lightnotes.app.storage.repository

import android.content.Context
import androidx.room.withTransaction
import com.lightnotes.app.core.model.Folder
import com.lightnotes.app.core.model.Note
import com.lightnotes.app.core.model.NoteMetadata
import com.lightnotes.app.core.model.OutboxStatus
import com.lightnotes.app.core.model.SyncEntityType
import com.lightnotes.app.core.model.SyncJson
import com.lightnotes.app.core.model.SyncOperation
import com.lightnotes.app.core.model.SyncOutboxEvent
import com.lightnotes.app.core.model.SyncState
import com.lightnotes.app.core.repository.NoteRepository
import com.lightnotes.app.core.search.SearchRanker
import com.lightnotes.app.data.AppDatabase
import com.lightnotes.app.data.FolderEntity
import com.lightnotes.app.data.NoteEntity
import com.lightnotes.app.data.SyncOutboxEntity
import com.lightnotes.app.platform.DeviceIdentityProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import java.util.UUID

class LocalNoteRepository(
    private val db: AppDatabase,
    private val deviceIdentityProvider: DeviceIdentityProvider
) : NoteRepository {

    private val noteDao = db.noteDao()
    private val folderDao = db.folderDao()
    private val syncOutboxDao = db.syncOutboxDao()

    private fun buildFtsPrefixQuery(cleanQuery: String): String? {
        // If query includes wildcards/symbols like '_', '%', '#', '.', use escaped LIKE instead of FTS4
        if (FTS_UNSUPPORTED_CHARS.containsMatchIn(cleanQuery)) return null
        val tokens = ALNUM_TOKEN_REGEX.findAll(cleanQuery).map { it.value }.filter { it.isNotEmpty() }.toList()
        if (tokens.isEmpty()) return null
        return tokens.joinToString(" ") { "$it*" }
    }

    private fun escapeLike(raw: String): String {
        return raw
            .replace("\\", "\\\\")
            .replace("%", "\\%")
            .replace("_", "\\_")
    }

    override fun observeActiveNotes(): Flow<List<Note>> {
        return noteDao.getActiveNotes().map { entities ->
            entities.map { it.toDomain() }
        }
    }

    override fun observeDeletedNotes(): Flow<List<Note>> {
        return noteDao.getDeletedNotes().map { entities ->
            entities.map { it.toDomain() }
        }
    }

    override fun observeNotesByFolder(folderGlobalId: String): Flow<List<Note>> {
        val folderId = folderGlobalId.toLongOrNull()
        return noteDao.getNotesByFolder(folderGlobalId, folderId).map { entities ->
            entities.map { it.toDomain() }
        }
    }

    override fun searchNotes(query: String): Flow<List<Note>> {
        val cleanQuery = query.trim()
        val flow = if (cleanQuery.isBlank()) {
            noteDao.getActiveNotes()
        } else {
            val ftsQuery = buildFtsPrefixQuery(cleanQuery)
            if (ftsQuery != null) {
                noteDao.searchNotesFts(ftsQuery)
            } else {
                noteDao.searchNotesLike(escapeLike(cleanQuery))
            }
        }

        return flow.map { entities ->
            val domainNotes = entities.map { it.toDomain() }
            SearchRanker.rankNotes(cleanQuery, domainNotes)
        }.flowOn(Dispatchers.IO)
    }

    override fun observeActiveMetadata(): Flow<List<NoteMetadata>> =
        noteDao.observeActiveMetadata().map { list -> list.map { it.toDomain() } }.flowOn(Dispatchers.IO)

    override fun observeArchivedMetadata(): Flow<List<NoteMetadata>> =
        noteDao.observeArchivedMetadata().map { list -> list.map { it.toDomain() } }.flowOn(Dispatchers.IO)

    override fun observeDeletedMetadata(): Flow<List<NoteMetadata>> =
        noteDao.observeDeletedMetadata().map { list -> list.map { it.toDomain() } }.flowOn(Dispatchers.IO)

    override fun observeFavoriteMetadata(): Flow<List<NoteMetadata>> =
        noteDao.observeFavoriteMetadata().map { list -> list.map { it.toDomain() } }.flowOn(Dispatchers.IO)

    override fun observeMetadataByFolder(folderGlobalId: String): Flow<List<NoteMetadata>> {
        val folderId = folderGlobalId.toLongOrNull()
        return noteDao.observeMetadataByFolder(folderGlobalId, folderId)
            .map { list -> list.map { it.toDomain() } }
            .flowOn(Dispatchers.IO)
    }

    override fun searchMetadata(query: String): Flow<List<NoteMetadata>> {
        val cleanQuery = query.trim()
        val flow = if (cleanQuery.isBlank()) {
            noteDao.observeActiveMetadata()
        } else {
            val escaped = escapeLike(cleanQuery)
            val ftsQuery = buildFtsPrefixQuery(cleanQuery)
            if (ftsQuery != null) {
                noteDao.searchMetadataFts(ftsQuery, escaped)
            } else {
                noteDao.searchMetadataLike(escaped)
            }
        }
        return flow.map { list -> list.map { it.toDomain() } }.flowOn(Dispatchers.IO)
    }

    override suspend fun getNotesByIds(noteIds: List<Long>): List<Note> = withContext(Dispatchers.IO) {
        if (noteIds.isEmpty()) return@withContext emptyList()
        val result = ArrayList<Note>(noteIds.size)
        for (chunk in noteIds.chunked(400)) {
            for (entity in noteDao.getNotesByIds(chunk)) {
                result.add(entity.toDomain())
            }
        }
        result
    }

    override suspend fun getNoteByLocalId(localId: Long): Note? = withContext(Dispatchers.IO) {
        noteDao.getNoteById(localId)?.toDomain()
    }

    override suspend fun getNoteByGlobalId(globalId: String): Note? = withContext(Dispatchers.IO) {
        noteDao.getNoteByGlobalId(globalId)?.toDomain()
    }

    private suspend fun enqueueNoteOutboxEventLocked(
        domain: Note,
        operation: SyncOperation,
        deviceId: String,
        now: Long
    ) {
        val payloadJson = SyncJson.codec.encodeToString(domain)
        if (operation != SyncOperation.CREATE && operation != SyncOperation.DELETE) {
            // Preserve any un-synced CREATE event so downstream never sees an orphan UPDATE
            val pendingCreate = syncOutboxDao.getPendingCreateEvent(domain.globalId)
            if (pendingCreate != null) {
                syncOutboxDao.insert(
                    pendingCreate.copy(
                        localRevision = domain.revision,
                        createdAtUtc = now,
                        payloadJson = payloadJson
                    )
                )
                return
            }
        }

        val event = SyncOutboxEvent(
            eventId = UUID.randomUUID().toString(),
            entityId = domain.globalId,
            entityType = SyncEntityType.NOTE,
            operationType = operation,
            deviceId = deviceId,
            localRevision = domain.revision,
            createdAtUtc = now,
            payloadJson = payloadJson,
            syncStatus = OutboxStatus.PENDING
        )
        syncOutboxDao.insert(SyncOutboxEntity.fromDomain(event))
        syncOutboxDao.coalescePendingEvents(domain.globalId, event.eventId)

        val totalOutbox = syncOutboxDao.getOutboxCount()
        if (totalOutbox > MAX_OUTBOX_EVENTS) {
            syncOutboxDao.deleteOldestEvents(totalOutbox - MAX_OUTBOX_EVENTS)
        }
    }

    override suspend fun saveNote(note: Note): Note = withContext(Dispatchers.IO) {
        saveNoteWithOperation(note, null)
    }

    private suspend fun saveNoteWithOperation(note: Note, explicitOp: SyncOperation?): Note {
        return db.withTransaction {
            val now = System.currentTimeMillis()
            val deviceId = deviceIdentityProvider.getOrGenerateDeviceId()

            val existing = if (note.localId > 0) {
                noteDao.getNoteById(note.localId)
            } else {
                noteDao.getNoteByGlobalId(note.globalId)
            }

            val isNew = existing == null
            val newRevision = if (isNew) 1L else existing!!.revision + 1L
            val globalId = if (isNew) {
                note.globalId.ifBlank { UUID.randomUUID().toString() }
            } else {
                existing!!.globalId.ifBlank { note.globalId.ifBlank { UUID.randomUUID().toString() } }
            }

            val resolvedFolderId = note.folderId ?: existing?.folderId
                ?: note.folderGlobalId?.let { folderDao.getFolderByGlobalId(it)?.id }

            val updatedDomain = note.copy(
                localId = existing?.id ?: 0L,
                globalId = globalId,
                folderId = resolvedFolderId,
                createdAtUtc = existing?.createdAt ?: note.createdAtUtc,
                updatedAtUtc = now,
                revision = newRevision,
                syncState = SyncState.PENDING_SYNC
            )

            val entity = NoteEntity.fromDomain(updatedDomain)
            val localId = if (isNew) {
                noteDao.insert(entity)
            } else {
                noteDao.update(entity)
                existing!!.id
            }
            val finalDomain = updatedDomain.copy(localId = localId)
            val op = explicitOp ?: if (isNew) SyncOperation.CREATE else SyncOperation.UPDATE
            enqueueNoteOutboxEventLocked(finalDomain, op, deviceId, now)

            finalDomain
        }
    }

    private suspend fun mutateExistingNote(
        globalId: String,
        operation: SyncOperation,
        transform: suspend (Note, Long) -> Note
    ): Note? = withContext(Dispatchers.IO) {
        db.withTransaction {
            val existing = noteDao.getNoteByGlobalId(globalId) ?: return@withTransaction null
            val now = System.currentTimeMillis()
            val deviceId = deviceIdentityProvider.getOrGenerateDeviceId()
            val mutated = transform(existing.toDomain(), now).copy(
                localId = existing.id,
                globalId = existing.globalId,
                createdAtUtc = existing.createdAt,
                updatedAtUtc = now,
                revision = existing.revision + 1L,
                syncState = SyncState.PENDING_SYNC
            )
            noteDao.update(NoteEntity.fromDomain(mutated))
            enqueueNoteOutboxEventLocked(mutated, operation, deviceId, now)
            mutated
        }
    }

    override suspend fun togglePin(globalId: String): Note? =
        mutateExistingNote(globalId, SyncOperation.UPDATE) { note, _ ->
            note.copy(isPinned = !note.isPinned)
        }

    override suspend fun toggleFavorite(globalId: String): Note? =
        mutateExistingNote(globalId, SyncOperation.UPDATE) { note, _ ->
            note.copy(isFavorite = !note.isFavorite)
        }

    override suspend fun archiveNote(globalId: String): Note? =
        mutateExistingNote(globalId, SyncOperation.ARCHIVE) { note, _ ->
            note.copy(isArchived = true, isPinned = false)
        }

    override suspend fun unarchiveNote(globalId: String): Note? =
        mutateExistingNote(globalId, SyncOperation.RESTORE) { note, _ ->
            note.copy(isArchived = false)
        }

    override suspend fun moveToTrash(globalId: String): Note? =
        mutateExistingNote(globalId, SyncOperation.DELETE) { note, now ->
            note.copy(deletedAtUtc = now, isPinned = false)
        }

    override suspend fun restoreFromTrash(globalId: String): Note? =
        mutateExistingNote(globalId, SyncOperation.RESTORE) { note, _ ->
            note.copy(deletedAtUtc = null, isArchived = false)
        }

    override suspend fun setFolder(globalId: String, folderId: Long?, folderGlobalId: String?): Note? =
        mutateExistingNote(globalId, SyncOperation.MOVE) { note, _ ->
            val resolvedId = folderId ?: folderGlobalId?.let { folderDao.getFolderByGlobalId(it)?.id }
            note.copy(folderId = resolvedId, folderGlobalId = folderGlobalId)
        }

    override suspend fun permanentlyDelete(globalId: String) {
        withContext(Dispatchers.IO) {
            db.withTransaction {
                val entity = noteDao.getNoteByGlobalId(globalId)
                if (entity != null) {
                    val now = System.currentTimeMillis()
                    val deviceId = deviceIdentityProvider.getOrGenerateDeviceId()
                    val deletedDomain = entity.toDomain().copy(
                        updatedAtUtc = now,
                        deletedAtUtc = entity.deletedAtUtc ?: now,
                        revision = entity.revision + 1L,
                        syncState = SyncState.PENDING_SYNC
                    )
                    noteDao.delete(entity)
                    enqueueNoteOutboxEventLocked(deletedDomain, SyncOperation.DELETE, deviceId, now)
                }
            }
        }
    }

    override suspend fun emptyTrash() {
        withContext(Dispatchers.IO) {
            db.withTransaction {
                val trashed = noteDao.getDeletedNotesSync()
                if (trashed.isEmpty()) return@withTransaction
                val now = System.currentTimeMillis()
                val deviceId = deviceIdentityProvider.getOrGenerateDeviceId()
                for (entity in trashed) {
                    val deletedDomain = entity.toDomain().copy(
                        updatedAtUtc = now,
                        revision = entity.revision + 1L,
                        syncState = SyncState.PENDING_SYNC
                    )
                    enqueueNoteOutboxEventLocked(deletedDomain, SyncOperation.DELETE, deviceId, now)
                }
                noteDao.emptyTrash()
            }
        }
    }

    override suspend fun getAllNotesSync(): List<Note> = withContext(Dispatchers.IO) {
        noteDao.getAllNotesSync().map { it.toDomain() }
    }

    override suspend fun importNotes(notes: List<Note>, folders: List<Folder>): Int = withContext(Dispatchers.IO) {
        db.withTransaction {
            val now = System.currentTimeMillis()
            val deviceId = deviceIdentityProvider.getOrGenerateDeviceId()
            var count = 0

            // Map incoming folderGlobalId -> (resolvedLocalId, resolvedGlobalId) to prevent orphan notes
            val folderResolution = mutableMapOf<String, Pair<Long, String>>()
            for (folder in folders) {
                val existingFolder = folderDao.getFolderByGlobalId(folder.globalId)
                    ?: folderDao.getFolderByName(folder.name.trim())
                if (existingFolder != null) {
                    folderResolution[folder.globalId] = existingFolder.id to existingFolder.globalId
                } else {
                    val insertedFolderId = folderDao.insert(FolderEntity.fromDomain(folder))
                    val createdFolder = folder.copy(localId = insertedFolderId)
                    folderResolution[folder.globalId] = insertedFolderId to createdFolder.globalId
                    val folderEvent = SyncOutboxEvent(
                        eventId = UUID.randomUUID().toString(),
                        entityId = createdFolder.globalId,
                        entityType = SyncEntityType.FOLDER,
                        operationType = SyncOperation.CREATE,
                        deviceId = deviceId,
                        localRevision = createdFolder.revision,
                        createdAtUtc = now,
                        payloadJson = SyncJson.codec.encodeToString(createdFolder),
                        syncStatus = OutboxStatus.PENDING
                    )
                    syncOutboxDao.insert(SyncOutboxEntity.fromDomain(folderEvent))
                }
            }

            for (rawNote in notes) {
                val resolvedPair = rawNote.folderGlobalId?.let { fgId ->
                    folderResolution[fgId] ?: folderDao.getFolderByGlobalId(fgId)?.let { it.id to it.globalId }
                }
                val note = if (resolvedPair != null) {
                    rawNote.copy(folderId = resolvedPair.first, folderGlobalId = resolvedPair.second)
                } else {
                    rawNote.copy(folderId = null, folderGlobalId = null)
                }

                val existingNote = noteDao.getNoteByGlobalId(note.globalId)
                if (existingNote == null) {
                    val toInsert = note.copy(syncState = SyncState.PENDING_SYNC)
                    val id = noteDao.insert(NoteEntity.fromDomain(toInsert))
                    val insertedDomain = toInsert.copy(localId = id)
                    enqueueNoteOutboxEventLocked(insertedDomain, SyncOperation.CREATE, deviceId, now)
                    count++
                } else if (note.updatedAtUtc > existingNote.updatedAt) {
                    val mergedDomain = note.copy(
                        localId = existingNote.id,
                        globalId = existingNote.globalId,
                        revision = existingNote.revision + 1,
                        syncState = SyncState.PENDING_SYNC
                    )
                    noteDao.update(NoteEntity.fromDomain(mergedDomain))
                    enqueueNoteOutboxEventLocked(mergedDomain, SyncOperation.UPDATE, deviceId, now)
                    count++
                }
            }
            count
        }
    }

    companion object {
        private const val MAX_OUTBOX_EVENTS = 5000
        private val FTS_UNSUPPORTED_CHARS = Regex("[^\\p{L}\\p{Nd}\\s]")
        private val ALNUM_TOKEN_REGEX = Regex("[\\p{L}\\p{Nd}]+")

        @Volatile
        private var INSTANCE: LocalNoteRepository? = null

        fun getInstance(context: Context): LocalNoteRepository {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: LocalNoteRepository(
                    AppDatabase.getDatabase(context),
                    DeviceIdentityProvider.getInstance(context)
                ).also {
                    INSTANCE = it
                }
            }
        }
    }
}
