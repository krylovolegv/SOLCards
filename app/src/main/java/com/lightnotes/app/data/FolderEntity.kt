package com.lightnotes.app.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.lightnotes.app.core.model.Folder
import com.lightnotes.app.core.model.SyncState
import java.util.UUID

@Entity(
    tableName = "folders",
    indices = [
        Index(value = ["global_id"]),
        Index(value = ["name"])
    ]
)
data class FolderEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    @ColumnInfo(name = "global_id", defaultValue = "")
    var globalId: String = "",
    var name: String = "",
    var color: String = "#FFB200",
    var createdAt: Long = System.currentTimeMillis(),
    var updatedAt: Long = createdAt,
    @ColumnInfo(name = "deleted_at_utc")
    var deletedAtUtc: Long? = null,
    @ColumnInfo(name = "revision", defaultValue = "1")
    var revision: Long = 1L,
    @ColumnInfo(name = "sync_state", defaultValue = "LOCAL_ONLY")
    var syncState: String = "LOCAL_ONLY"
) {
    fun toDomain(): Folder {
        val effectiveGlobalId = globalId.ifBlank {
            UUID.nameUUIDFromBytes("folder:$id:$createdAt:$name".toByteArray()).toString()
        }
        val effectiveSyncState = try {
            SyncState.valueOf(syncState)
        } catch (_: Exception) {
            SyncState.LOCAL_ONLY
        }
        return Folder(
            localId = id,
            globalId = effectiveGlobalId,
            name = name,
            color = color,
            createdAtUtc = createdAt,
            updatedAtUtc = updatedAt,
            deletedAtUtc = deletedAtUtc,
            revision = revision,
            syncState = effectiveSyncState
        )
    }

    companion object {
        fun fromDomain(folder: Folder): FolderEntity {
            return FolderEntity(
                id = folder.localId,
                globalId = folder.globalId,
                name = folder.name,
                color = folder.color,
                createdAt = folder.createdAtUtc,
                updatedAt = folder.updatedAtUtc,
                deletedAtUtc = folder.deletedAtUtc,
                revision = folder.revision,
                syncState = folder.syncState.name
            )
        }
    }
}
