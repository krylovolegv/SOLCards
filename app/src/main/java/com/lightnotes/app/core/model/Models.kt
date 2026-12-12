package com.lightnotes.app.core.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.UUID

internal object SyncJson {
    val codec: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
}

enum class SyncState {
    LOCAL_ONLY,
    PENDING_SYNC
}

@Serializable
data class Note(
    val localId: Long = 0,
    val globalId: String = UUID.randomUUID().toString(),
    val title: String = "",
    val content: String = "",
    val folderId: Long? = null,
    val folderGlobalId: String? = null,
    val createdAtUtc: Long = System.currentTimeMillis(),
    val updatedAtUtc: Long = System.currentTimeMillis(),
    val isPinned: Boolean = false,
    val isFavorite: Boolean = false,
    val isArchived: Boolean = false,
    val deletedAtUtc: Long? = null,
    val schemaVersion: Int = 1,
    val revision: Long = 1L,
    val syncState: SyncState = SyncState.LOCAL_ONLY
) {
    val isDeleted: Boolean
        get() = deletedAtUtc != null
}

@Serializable
data class Folder(
    val localId: Long = 0,
    val globalId: String = UUID.randomUUID().toString(),
    val name: String = "",
    val color: String = "#FFB200",
    val createdAtUtc: Long = System.currentTimeMillis(),
    val updatedAtUtc: Long = createdAtUtc,
    val deletedAtUtc: Long? = null,
    val revision: Long = 1L,
    val syncState: SyncState = SyncState.LOCAL_ONLY
) {
    val isDeleted: Boolean
        get() = deletedAtUtc != null
}

enum class SyncEntityType {
    NOTE,
    FOLDER
}

enum class SyncOperation {
    CREATE,
    UPDATE,
    MOVE,
    ARCHIVE,
    RESTORE,
    DELETE
}

enum class OutboxStatus {
    PENDING
}

@Serializable
data class SyncOutboxEvent(
    val eventId: String = UUID.randomUUID().toString(),
    val entityId: String,
    val entityType: SyncEntityType,
    val operationType: SyncOperation,
    val deviceId: String,
    val localRevision: Long,
    val createdAtUtc: Long = System.currentTimeMillis(),
    val payloadJson: String,
    val syncStatus: OutboxStatus = OutboxStatus.PENDING
)

data class NoteMetadata(
    val noteId: Long,
    val globalId: String,
    val title: String,
    val preview: String,
    val updatedAt: Long,
    val isPinned: Boolean,
    val isFavorite: Boolean,
    val isArchived: Boolean,
    val deletedAtUtc: Long?,
    val folderId: Long?,
    val folderGlobalId: String?,
    val checklistChecked: Int = 0,
    val checklistTotal: Int = 0
) {
    val isDeleted: Boolean
        get() = deletedAtUtc != null
}
