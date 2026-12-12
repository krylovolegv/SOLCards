package com.lightnotes.app.ui.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.lightnotes.app.core.model.Folder
import com.lightnotes.app.core.model.Note
import com.lightnotes.app.core.repository.FolderRepository
import com.lightnotes.app.core.repository.NoteRepository
import com.lightnotes.app.storage.repository.LocalFolderRepository
import com.lightnotes.app.storage.repository.LocalNoteRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

class EditorViewModel @JvmOverloads constructor(
    application: Application,
    private val noteRepository: NoteRepository = LocalNoteRepository.getInstance(application),
    private val folderRepository: FolderRepository = LocalFolderRepository.getInstance(application)
) : AndroidViewModel(application) {

    private val _currentNote = MutableStateFlow<Note?>(null)
    val currentNote: StateFlow<Note?> = _currentNote.asStateFlow()

    private val _documentRevision = MutableStateFlow(1L)
    val documentRevision: StateFlow<Long> = _documentRevision.asStateFlow()

    val folders: StateFlow<List<Folder>> = folderRepository.observeAllFolders()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private var initialized = false
    private var hasUnsavedChanges = false
    private var autosaveJob: Job? = null

    fun initNote(globalId: String?, localId: Long?, initialFolderGlobalId: String? = null) {
        if (initialized) return
        initialized = true
        viewModelScope.launch {
            val existing = when {
                localId != null && localId > 0L -> noteRepository.getNoteByLocalId(localId)
                !globalId.isNullOrBlank() -> noteRepository.getNoteByGlobalId(globalId)
                else -> null
            }

            if (existing != null) {
                _currentNote.value = existing
                _documentRevision.value = existing.revision
                hasUnsavedChanges = false
            } else {
                val now = System.currentTimeMillis()
                _currentNote.value = Note(
                    globalId = globalId?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString(),
                    folderGlobalId = initialFolderGlobalId,
                    createdAtUtc = now,
                    updatedAtUtc = now
                )
                _documentRevision.value = 1L
                hasUnsavedChanges = false
            }
        }
    }

    fun onContentChanged(title: String, content: String) {
        val current = _currentNote.value ?: return
        if (current.isDeleted) return
        if (title.trim() == current.title && content == current.content && !hasUnsavedChanges) return
        hasUnsavedChanges = true
        _documentRevision.value += 1
        autosaveJob?.cancel()
        autosaveJob = viewModelScope.launch {
            delay(400)
            persistNote(title, content)
        }
    }

    suspend fun flushSync(title: String, content: String): Note? {
        autosaveJob?.cancel()
        return withContext(NonCancellable) {
            persistNote(title, content)
        }
    }

    private suspend fun persistNote(title: String, content: String): Note? {
        val current = _currentNote.value ?: return null
        if (current.isDeleted) return current
        val trimmedTitle = title.trim()
        if (trimmedTitle.isBlank() && content.isBlank() && current.localId == 0L) {
            hasUnsavedChanges = false
            return null
        }
        val unchanged = !hasUnsavedChanges && current.localId > 0L &&
            trimmedTitle == current.title && content == current.content
        if (unchanged) return current

        val updated = current.copy(
            title = trimmedTitle,
            content = content
        )

        val saved = noteRepository.saveNote(updated)
        _currentNote.value = saved
        hasUnsavedChanges = false
        return saved
    }

    private fun updateAndSaveState(
        title: String,
        content: String,
        mutate: suspend (Note) -> Note?,
        onComplete: (Note) -> Unit = {}
    ) {
        autosaveJob?.cancel()
        viewModelScope.launch {
            val existing = _currentNote.value ?: return@launch
            if (existing.localId == 0L && title.isBlank() && content.isBlank()) {
                val updated = existing.copy(title = "", content = "")
                _currentNote.value = updated
                val result = mutate(updated)
                if (result != null) {
                    _currentNote.value = result
                    onComplete(result)
                }
                return@launch
            }
            if (hasUnsavedChanges || title.trim() != existing.title || content != existing.content || existing.localId == 0L) {
                hasUnsavedChanges = true
                persistNote(title, content)
            }
            val base = _currentNote.value ?: return@launch
            val saved = mutate(base)
            if (saved != null) {
                _currentNote.value = saved
                onComplete(saved)
            }
        }
    }

    fun togglePin(title: String, content: String, onComplete: (Boolean) -> Unit = {}) {
        updateAndSaveState(title, content, { note ->
            if (note.isArchived || note.isDeleted) note else noteRepository.togglePin(note.globalId)
        }) { saved ->
            onComplete(saved.isPinned)
        }
    }

    fun toggleFavorite(title: String, content: String, onComplete: (Boolean) -> Unit = {}) {
        updateAndSaveState(title, content, { note ->
            if (note.isDeleted) note else noteRepository.toggleFavorite(note.globalId)
        }) { saved ->
            onComplete(saved.isFavorite)
        }
    }

    fun setFolder(folderGlobalId: String?, title: String, content: String) {
        updateAndSaveState(title, content, { note ->
            noteRepository.setFolder(note.globalId, null, folderGlobalId)
        })
    }

    fun archiveNote(
        title: String,
        content: String,
        archive: Boolean = true,
        onComplete: () -> Unit = {}
    ) {
        updateAndSaveState(title, content, { note ->
            if (archive) noteRepository.archiveNote(note.globalId)
            else noteRepository.unarchiveNote(note.globalId)
        }) {
            onComplete()
        }
    }

    fun moveToTrash(onComplete: () -> Unit = {}) {
        autosaveJob?.cancel()
        val current = _currentNote.value ?: run {
            onComplete()
            return
        }
        hasUnsavedChanges = false
        if (current.localId == 0L) {
            _currentNote.value = current.copy(deletedAtUtc = System.currentTimeMillis(), isPinned = false)
            onComplete()
            return
        }
        viewModelScope.launch {
            val trashed = noteRepository.moveToTrash(current.globalId)
            if (trashed != null) {
                _currentNote.value = trashed
            }
            onComplete()
        }
    }

    fun restoreFromTrash(onComplete: () -> Unit = {}) {
        autosaveJob?.cancel()
        val current = _currentNote.value ?: return
        viewModelScope.launch {
            val restored = noteRepository.restoreFromTrash(current.globalId)
            if (restored != null) {
                _currentNote.value = restored
            }
            onComplete()
        }
    }

    fun permanentlyDelete(onComplete: () -> Unit = {}) {
        autosaveJob?.cancel()
        val current = _currentNote.value ?: run {
            onComplete()
            return
        }
        hasUnsavedChanges = false
        if (current.localId == 0L) {
            onComplete()
            return
        }
        viewModelScope.launch {
            noteRepository.permanentlyDelete(current.globalId)
            _currentNote.value = current.copy(deletedAtUtc = System.currentTimeMillis())
            onComplete()
        }
    }
}
