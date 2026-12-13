package com.lightnotes.app.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import com.lightnotes.app.core.model.*
import com.lightnotes.app.storage.repository.LocalNoteRepository
import kotlinx.coroutines.*
import java.time.LocalDate

internal class JournalViewModel(app: Application) : AndroidViewModel(app) {
    private val repo = LocalNoteRepository.getInstance(app)
    private var started = false
    private var pending = false
    private var note: Note? = null
    var date: LocalDate = LocalDate.now()
    lateinit var title: String
        private set
    var days: JournalDays = emptyMap()
        private set
    enum class State { READY, SAVING, FAILED, UNREADABLE, MISSING }
    val state = MutableLiveData<State>()

    fun open(id: String, kind: JournalKind, newTitle: String?, folder: String?, initialDate: LocalDate) {
        if (started) return
        started = true
        date = initialDate
        viewModelScope.launch {
            try {
                val existing = repo.getNoteByGlobalId(id)
                if (existing?.isDeleted == true || (existing == null && newTitle == null)) {
                    state.value = State.MISSING
                    return@launch
                }
                val record = existing ?: Note(globalId = id, title = newTitle!!, folderGlobalId = folder)
                title = record.title
                days = withContext(Dispatchers.Default) { JournalFormat.decode(record.content, kind) }
                note = record
                state.value = State.READY
                if (existing == null && kind == JournalKind.CUSTOM) save()
                if (existing != null && kind == JournalKind.MEDS) JournalReminder.schedule(getApplication(), record, days)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                state.value = State.UNREADABLE
            }
        }
    }

    fun replace(rows: List<JournalItem>) {
        update(if (rows.isEmpty()) days - date else days + (date to rows))
    }

    fun update(next: JournalDays = days, name: String = title) {
        title = name
        days = next
        save()
    }

    // Coalesce rapid stepper taps. A subsequent write always uses the revision returned by the first.
    fun save() {
        pending = true
        if (state.value == State.SAVING) return
        state.value = State.SAVING
        viewModelScope.launch {
            try {
                while (pending) {
                    pending = false
                    val snapshot = days
                    val current = checkNotNull(note)
                    val name = title
                    val content = withContext(Dispatchers.Default) { JournalFormat.encode(snapshot) }
                    val saved = repo.saveNote(current.copy(title = name, content = content))
                    note = saved
                    if (JournalKind.fromId(saved.globalId) == JournalKind.MEDS) {
                        JournalReminder.schedule(getApplication(), saved, snapshot)
                    }
                }
                state.value = State.READY
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                state.value = State.FAILED
            }
        }
    }

    fun enableReminders(enabled: Boolean) {
        val app = getApplication<Application>()
        val record = checkNotNull(note)
        JournalReminder.enable(app, record.globalId, enabled)
        JournalReminder.schedule(app, record, days)
    }
}
