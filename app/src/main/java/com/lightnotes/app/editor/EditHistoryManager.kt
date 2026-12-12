package com.lightnotes.app.editor

import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.widget.EditText
import java.util.ArrayDeque

data class EditSnapshot(
    val text: String,
    val selectionStart: Int,
    val selectionEnd: Int
)

class EditHistoryManager(
    private val editText: EditText,
    private val onStateChanged: (canUndo: Boolean, canRedo: Boolean) -> Unit
) {
    private val maxHistorySize = 100
    private val undoStack = ArrayDeque<EditSnapshot>()
    private val redoStack = ArrayDeque<EditSnapshot>()

    private var isRestoring = false
    private val coalesceThresholdMs = 450L
    private val handler = Handler(Looper.getMainLooper())
    private var pendingCoalesceRunnable: Runnable? = null

    private val watcher = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit

        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
            if (isRestoring) return
            val fullText = s?.toString().orEmpty()
            val top = undoStack.peek()
            if (top != null && top.text == fullText) return

            val inserted = if (count > 0 && start >= 0 && start + count <= fullText.length) {
                fullText.substring(start, start + count)
            } else {
                ""
            }

            val isMarkdownPrefixBoundary = inserted == " " && start > 0 && (
                fullText[start - 1] in charArrayOf('#', '-', '*', '+', '>', ']', '.')
            )
            val isSignificant = inserted.contains('\n') ||
                isMarkdownPrefixBoundary ||
                count > 2 ||
                before > 2

            if (isSignificant) {
                cancelPendingCoalesce()
                pushUndoState(
                    fullText,
                    editText.selectionStart.coerceIn(0, fullText.length),
                    editText.selectionEnd.coerceIn(0, fullText.length)
                )
            } else {
                scheduleCoalescedSnapshot()
            }
        }

        override fun afterTextChanged(s: Editable?) = Unit
    }

    init {
        editText.addTextChangedListener(watcher)
    }

    private fun scheduleCoalescedSnapshot() {
        cancelPendingCoalesce()
        val runnable = Runnable {
            pendingCoalesceRunnable = null
            val text = editText.text?.toString().orEmpty()
            pushUndoState(
                text,
                editText.selectionStart.coerceIn(0, text.length),
                editText.selectionEnd.coerceIn(0, text.length)
            )
        }
        pendingCoalesceRunnable = runnable
        handler.postDelayed(runnable, coalesceThresholdMs)
    }

    private fun cancelPendingCoalesce() {
        pendingCoalesceRunnable?.let { handler.removeCallbacks(it) }
        pendingCoalesceRunnable = null
    }

    private fun commitPendingIfDirty() {
        val hadPending = pendingCoalesceRunnable != null
        cancelPendingCoalesce()
        val text = editText.text?.toString().orEmpty()
        val top = undoStack.peek()
        if (hadPending || top == null || top.text != text) {
            pushUndoState(
                text,
                editText.selectionStart.coerceIn(0, text.length),
                editText.selectionEnd.coerceIn(0, text.length)
            )
        }
    }

    fun initHistory(initialText: String) {
        cancelPendingCoalesce()
        undoStack.clear()
        redoStack.clear()
        val selStart = editText.selectionStart.coerceIn(0, initialText.length)
        val selEnd = editText.selectionEnd.coerceIn(0, initialText.length)
        undoStack.push(EditSnapshot(initialText, selStart, selEnd))
        notifyState()
    }

    fun commitImmediateSnapshot() {
        cancelPendingCoalesce()
        val currentText = editText.text?.toString().orEmpty()
        val selStart = editText.selectionStart.coerceIn(0, currentText.length)
        val selEnd = editText.selectionEnd.coerceIn(0, currentText.length)
        val top = undoStack.peek()
        if (top != null && top.text == currentText) {
            if (top.selectionStart != selStart || top.selectionEnd != selEnd) {
                undoStack.pop()
                undoStack.push(EditSnapshot(currentText, selStart, selEnd))
            }
            return
        }
        pushUndoState(currentText, selStart, selEnd)
    }

    private fun pushUndoState(text: String, selStart: Int, selEnd: Int) {
        val top = undoStack.peek()
        if (top != null && top.text == text) return
        if (undoStack.size >= maxHistorySize) {
            undoStack.removeLast()
        }
        undoStack.push(EditSnapshot(text, selStart, selEnd))
        redoStack.clear()
        notifyState()
    }

    fun canUndo(): Boolean {
        val currentText = editText.text?.toString().orEmpty()
        val hasUncommittedEdit = undoStack.peek()?.text != currentText && undoStack.isNotEmpty()
        return undoStack.size > 1 || hasUncommittedEdit
    }

    fun canRedo(): Boolean = redoStack.isNotEmpty()

    fun undo() {
        commitPendingIfDirty()
        if (undoStack.size <= 1) return

        val removed = undoStack.pop()
        redoStack.push(removed)

        val target = undoStack.peek() ?: return
        restoreSnapshot(target)
    }

    fun redo() {
        cancelPendingCoalesce()
        if (!canRedo()) return

        val target = redoStack.pop()
        undoStack.push(target)
        restoreSnapshot(target)
    }

    private fun restoreSnapshot(snapshot: EditSnapshot) {
        isRestoring = true
        try {
            editText.setText(snapshot.text)
            val selStart = snapshot.selectionStart.coerceIn(0, snapshot.text.length)
            val selEnd = snapshot.selectionEnd.coerceIn(0, snapshot.text.length)
            editText.setSelection(selStart, selEnd)
        } finally {
            isRestoring = false
            notifyState()
        }
    }

    private fun notifyState() {
        onStateChanged(canUndo(), canRedo())
    }

    fun detach() {
        cancelPendingCoalesce()
        editText.removeTextChangedListener(watcher)
    }
}
