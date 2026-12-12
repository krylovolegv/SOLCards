package com.lightnotes.app.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.lightnotes.app.core.model.Note
import com.lightnotes.app.core.model.SyncState
import java.util.UUID

@Entity(
    tableName = "notes",
    indices = [
        Index(value = ["global_id"]),
        Index(value = ["folder_global_id"])
    ]
)
data class NoteEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    @ColumnInfo(name = "global_id", defaultValue = "")
    var globalId: String = "",
    var title: String = "",
    var content: String = "",
    var folderId: Long? = null,
    @ColumnInfo(name = "folder_global_id")
    var folderGlobalId: String? = null,
    var isPinned: Boolean = false,
    var isFavorite: Boolean = false,
    var isArchived: Boolean = false,
    var createdAt: Long = System.currentTimeMillis(),
    var updatedAt: Long = System.currentTimeMillis(),
    @ColumnInfo(name = "schema_version", defaultValue = "1")
    var schemaVersion: Int = 1,
    @ColumnInfo(name = "revision", defaultValue = "1")
    var revision: Long = 1L,
    @ColumnInfo(name = "deleted_at_utc")
    var deletedAtUtc: Long? = null,
    @ColumnInfo(name = "sync_state", defaultValue = "LOCAL_ONLY")
    var syncState: String = "LOCAL_ONLY"
) {
    fun toDomain(): Note {
        val effectiveGlobalId = globalId.ifBlank {
            UUID.nameUUIDFromBytes("note:$id:$createdAt:$title".toByteArray()).toString()
        }
        val effectiveSyncState = try {
            SyncState.valueOf(syncState)
        } catch (_: Exception) {
            SyncState.LOCAL_ONLY
        }
        return Note(
            localId = id,
            globalId = effectiveGlobalId,
            title = title,
            content = content,
            folderId = folderId,
            folderGlobalId = folderGlobalId,
            createdAtUtc = createdAt,
            updatedAtUtc = updatedAt,
            isPinned = isPinned,
            isFavorite = isFavorite,
            isArchived = isArchived,
            deletedAtUtc = deletedAtUtc,
            schemaVersion = schemaVersion,
            revision = revision,
            syncState = effectiveSyncState
        )
    }

    companion object {
        fun fromDomain(note: Note): NoteEntity {
            return NoteEntity(
                id = note.localId,
                globalId = note.globalId,
                title = note.title,
                content = note.content,
                folderId = note.folderId,
                folderGlobalId = note.folderGlobalId,
                isPinned = note.isPinned,
                isFavorite = note.isFavorite,
                isArchived = note.isArchived,
                deletedAtUtc = note.deletedAtUtc,
                createdAt = note.createdAtUtc,
                updatedAt = note.updatedAtUtc,
                schemaVersion = note.schemaVersion,
                revision = note.revision,
                syncState = note.syncState.name
            )
        }
    }
}
