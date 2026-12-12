package com.lightnotes.app.storage.repository

import android.content.Context
import androidx.room.withTransaction
import com.lightnotes.app.core.model.Folder
import com.lightnotes.app.core.model.OutboxStatus
import com.lightnotes.app.core.model.SyncEntityType
import com.lightnotes.app.core.model.SyncJson
import com.lightnotes.app.core.model.SyncOperation
import com.lightnotes.app.core.model.SyncOutboxEvent
import com.lightnotes.app.core.model.SyncState
import com.lightnotes.app.core.repository.FolderRepository
import com.lightnotes.app.data.AppDatabase
import com.lightnotes.app.data.FolderEntity
import com.lightnotes.app.data.SyncOutboxEntity
import com.lightnotes.app.platform.DeviceIdentityProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import java.util.UUID

class LocalFolderRepository(
    private val db: AppDatabase,
    private val deviceIdentityProvider: DeviceIdentityProvider
) : FolderRepository {

    private val folderDao = db.folderDao()
    private val noteDao = db.noteDao()
    private val syncOutboxDao = db.syncOutboxDao()

    override fun observeAllFolders(): Flow<List<Folder>> {
        return folderDao.getAllFolders().map { entities ->
            entities.map { it.toDomain() }
        }
    }

    override suspend fun getAllFoldersSync(): List<Folder> = withContext(Dispatchers.IO) {
        folderDao.getAllFoldersSync().map { it.toDomain() }
    }

    override suspend fun getFolderByGlobalId(globalId: String): Folder? = withContext(Dispatchers.IO) {
        folderDao.getFolderByGlobalId(globalId)?.toDomain()
    }

    override suspend fun createFolder(name: String, color: String): Folder = withContext(Dispatchers.IO) {
        val trimmedName = name.trim()
        require(trimmedName.isNotEmpty()) { "Folder name cannot be blank" }
        db.withTransaction {
            val existingByName = folderDao.getFolderByName(trimmedName)
            if (existingByName != null) {
                return@withTransaction existingByName.toDomain()
            }

            val now = System.currentTimeMillis()
            val globalId = UUID.randomUUID().toString()
            val deviceId = deviceIdentityProvider.getOrGenerateDeviceId()

            val folder = Folder(
                globalId = globalId,
                name = trimmedName,
                color = color,
                createdAtUtc = now,
                updatedAtUtc = now,
                revision = 1L,
                syncState = SyncState.PENDING_SYNC
            )

            val entity = FolderEntity.fromDomain(folder)
            val id = folderDao.insert(entity)
            val createdFolder = folder.copy(localId = id)

            val event = SyncOutboxEvent(
                eventId = UUID.randomUUID().toString(),
                entityId = globalId,
                entityType = SyncEntityType.FOLDER,
                operationType = SyncOperation.CREATE,
                deviceId = deviceId,
                localRevision = 1L,
                createdAtUtc = now,
                payloadJson = SyncJson.codec.encodeToString(createdFolder),
                syncStatus = OutboxStatus.PENDING
            )
            syncOutboxDao.insert(SyncOutboxEntity.fromDomain(event))

            createdFolder
        }
    }

    override suspend fun updateFolder(folder: Folder): Folder = withContext(Dispatchers.IO) {
        val trimmedName = folder.name.trim()
        require(trimmedName.isNotEmpty()) { "Folder name cannot be blank" }
        db.withTransaction {
            val existing = if (folder.localId > 0L) {
                folderDao.getFolderById(folder.localId)
            } else {
                folderDao.getFolderByGlobalId(folder.globalId)
            } ?: return@withTransaction createFolder(trimmedName, folder.color)

            val now = System.currentTimeMillis()
            val deviceId = deviceIdentityProvider.getOrGenerateDeviceId()
            val newRevision = existing.revision + 1L

            val updatedFolder = folder.copy(
                localId = existing.id,
                globalId = existing.globalId,
                name = trimmedName,
                createdAtUtc = existing.createdAt,
                updatedAtUtc = now,
                revision = newRevision,
                syncState = SyncState.PENDING_SYNC
            )

            val rows = folderDao.update(FolderEntity.fromDomain(updatedFolder))
            if (rows > 0) {
                val event = SyncOutboxEvent(
                    eventId = UUID.randomUUID().toString(),
                    entityId = updatedFolder.globalId,
                    entityType = SyncEntityType.FOLDER,
                    operationType = SyncOperation.UPDATE,
                    deviceId = deviceId,
                    localRevision = newRevision,
                    createdAtUtc = now,
                    payloadJson = SyncJson.codec.encodeToString(updatedFolder),
                    syncStatus = OutboxStatus.PENDING
                )
                syncOutboxDao.insert(SyncOutboxEntity.fromDomain(event))
            }

            updatedFolder
        }
    }

    override suspend fun deleteFolder(globalId: String) {
        withContext(Dispatchers.IO) {
            db.withTransaction {
                val existing = folderDao.getFolderByGlobalId(globalId) ?: return@withTransaction
                val now = System.currentTimeMillis()
                val deviceId = deviceIdentityProvider.getOrGenerateDeviceId()

                // Unlink notes attached to this folder before marking the folder deleted
                noteDao.unlinkFolderNotesSync(existing.id, existing.globalId, now)

                val newRevision = existing.revision + 1L
                val deletedDomain = existing.toDomain().copy(
                    updatedAtUtc = now,
                    deletedAtUtc = now,
                    revision = newRevision,
                    syncState = SyncState.PENDING_SYNC
                )
                folderDao.update(FolderEntity.fromDomain(deletedDomain))

                val event = SyncOutboxEvent(
                    eventId = UUID.randomUUID().toString(),
                    entityId = existing.globalId,
                    entityType = SyncEntityType.FOLDER,
                    operationType = SyncOperation.DELETE,
                    deviceId = deviceId,
                    localRevision = newRevision,
                    createdAtUtc = now,
                    payloadJson = SyncJson.codec.encodeToString(deletedDomain),
                    syncStatus = OutboxStatus.PENDING
                )
                syncOutboxDao.insert(SyncOutboxEntity.fromDomain(event))
            }
        }
    }

    companion object {
        @Volatile
        private var INSTANCE: LocalFolderRepository? = null

        fun getInstance(context: Context): LocalFolderRepository {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: LocalFolderRepository(
                    AppDatabase.getDatabase(context),
                    DeviceIdentityProvider.getInstance(context)
                ).also {
                    INSTANCE = it
                }
            }
        }
    }
}
