package com.lightnotes.app.data

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.PrimaryKey
import com.lightnotes.app.core.markdown.MarkdownTextUtils
import com.lightnotes.app.core.model.NoteMetadata
import com.lightnotes.app.core.model.JournalFormat
import com.lightnotes.app.core.model.JournalKind

@Entity(
    tableName = "note_metadata",
    foreignKeys = [
        ForeignKey(
            entity = NoteEntity::class,
            parentColumns = ["id"],
            childColumns = ["noteId"],
            onDelete = ForeignKey.CASCADE
        )
    ]
)
data class NoteMetadataEntity(
    @PrimaryKey
    val noteId: Long,
    val globalId: String = "",
    val title: String = "",
    val preview: String = "",
    val updatedAt: Long = 0L,
    val isPinned: Boolean = false,
    val isFavorite: Boolean = false,
    val isArchived: Boolean = false,
    val deletedAtUtc: Long? = null,
    val folderId: Long? = null,
    val folderGlobalId: String? = null,
    val checklistChecked: Int = 0,
    val checklistTotal: Int = 0
) {
    fun toDomain(): NoteMetadata = NoteMetadata(
        noteId = noteId,
        globalId = globalId,
        title = title,
        preview = preview,
        updatedAt = updatedAt,
        isPinned = isPinned,
        isFavorite = isFavorite,
        isArchived = isArchived,
        deletedAtUtc = deletedAtUtc,
        folderId = folderId,
        folderGlobalId = folderGlobalId,
        checklistChecked = checklistChecked,
        checklistTotal = checklistTotal
    )

    companion object {
        fun computePreview(content: String): String = MarkdownTextUtils.computePreview(content)

        fun fromNoteEntity(note: NoteEntity, resolvedNoteId: Long): NoteMetadataEntity {
            val counts = MarkdownTextUtils.countCheckboxes(note.content)
            return NoteMetadataEntity(
                noteId = resolvedNoteId,
                globalId = note.globalId,
                title = note.title,
                preview = JournalKind.fromId(note.globalId)?.let { kind ->
                    runCatching { JournalFormat.preview(JournalFormat.decode(note.content, kind)) }.getOrNull()
                } ?: computePreview(note.content),
                updatedAt = note.updatedAt,
                isPinned = note.isPinned,
                isFavorite = note.isFavorite,
                isArchived = note.isArchived,
                deletedAtUtc = note.deletedAtUtc,
                folderId = note.folderId,
                folderGlobalId = note.folderGlobalId,
                checklistChecked = counts.checked,
                checklistTotal = counts.total
            )
        }
    }
}
