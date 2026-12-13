package com.lightnotes.app.ui

import android.annotation.SuppressLint
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import androidx.collection.MutableLongSet
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.lightnotes.app.R
import com.lightnotes.app.core.model.NoteMetadata
import com.lightnotes.app.databinding.ItemNoteCardBinding
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class NotesAdapter(
    private val onNoteClicked: (NoteMetadata) -> Unit,
    private val onNoteLongClicked: (NoteMetadata) -> Boolean
) : ListAdapter<NoteMetadata, NotesAdapter.NoteViewHolder>(NoteMetadataDiffCallback()) {

    companion object {
        private val PRESS_INTERPOLATOR = PathInterpolator(0.3f, 0.0f, 0.1f, 1.0f)
        const val PAYLOAD_SELECTION = "selection"
    }

    var isSelectionMode: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                if (itemCount > 0) {
                    notifyItemRangeChanged(0, itemCount, PAYLOAD_SELECTION)
                }
            }
        }

    val selectedNoteIds = MutableLongSet()
    var onSelectionChanged: ((count: Int) -> Unit)? = null

    fun reconcileSelectionWithCurrentList() {
        if (selectedNoteIds.isEmpty()) return
        val activeIds = MutableLongSet(currentList.size)
        for (item in currentList) activeIds.add(item.noteId)
        val toRemove = MutableLongSet()
        selectedNoteIds.forEach { id ->
            if (!activeIds.contains(id)) toRemove.add(id)
        }
        if (toRemove.isNotEmpty()) {
            selectedNoteIds.removeAll(toRemove)
            onSelectionChanged?.invoke(selectedNoteIds.size)
        }
    }

    fun restoreSelection(ids: LongArray, active: Boolean) {
        selectedNoteIds.clear()
        for (id in ids) selectedNoteIds.add(id)
        isSelectionMode = active
        if (itemCount > 0) {
            notifyItemRangeChanged(0, itemCount, PAYLOAD_SELECTION)
        }
        onSelectionChanged?.invoke(selectedNoteIds.size)
    }

    fun startSelection(noteId: Long) {
        selectedNoteIds.clear()
        selectedNoteIds.add(noteId)
        if (!isSelectionMode) {
            isSelectionMode = true
        } else if (itemCount > 0) {
            notifyItemRangeChanged(0, itemCount, PAYLOAD_SELECTION)
        }
        onSelectionChanged?.invoke(selectedNoteIds.size)
    }

    fun toggleSelection(noteId: Long, position: Int) {
        if (selectedNoteIds.contains(noteId)) {
            selectedNoteIds.remove(noteId)
        } else {
            selectedNoteIds.add(noteId)
        }
        if (position in 0 until itemCount) {
            notifyItemChanged(position, PAYLOAD_SELECTION)
        }
        onSelectionChanged?.invoke(selectedNoteIds.size)
    }

    fun selectAll() {
        val total = currentList.size
        if (selectedNoteIds.size == total && total > 0) {
            selectedNoteIds.clear()
        } else {
            selectedNoteIds.clear()
            for (item in currentList) {
                selectedNoteIds.add(item.noteId)
            }
        }
        if (itemCount > 0) {
            notifyItemRangeChanged(0, itemCount, PAYLOAD_SELECTION)
        }
        onSelectionChanged?.invoke(selectedNoteIds.size)
    }

    fun clearSelection() {
        selectedNoteIds.clear()
        if (isSelectionMode) {
            isSelectionMode = false
        } else if (itemCount > 0) {
            notifyItemRangeChanged(0, itemCount, PAYLOAD_SELECTION)
        }
        onSelectionChanged?.invoke(0)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): NoteViewHolder {
        val binding = ItemNoteCardBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return NoteViewHolder(binding)
    }

    override fun onViewRecycled(holder: NoteViewHolder) {
        holder.cancelAnimations()
        super.onViewRecycled(holder)
    }

    override fun onBindViewHolder(holder: NoteViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    override fun onBindViewHolder(holder: NoteViewHolder, position: Int, payloads: MutableList<Any>) {
        if (payloads.isNotEmpty() && payloads.all { it == PAYLOAD_SELECTION }) {
            holder.bindSelection(getItem(position).noteId)
        } else {
            onBindViewHolder(holder, position)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    inner class NoteViewHolder(private val binding: ItemNoteCardBinding) :
        RecyclerView.ViewHolder(binding.root) {

        private val context = binding.root.context
        private val density = context.resources.displayMetrics.density
        private val pad14 = (14 * density).toInt()
        private val pad38 = (38 * density).toInt()
        private val stroke1 = maxOf(1, (1 * density).toInt())
        private val stroke2 = maxOf(2, (2 * density).toInt())

        private val amberColor = ContextCompat.getColor(context, R.color.brand_amber)
        private val hintColor = ContextCompat.getColor(context, R.color.text_hint)
        private val borderColor = ContextCompat.getColor(context, R.color.card_border)
        private val checklistTextColor = ContextCompat.getColor(context, R.color.badge_checklist_text)
        private val checklistDoneTextColor = ContextCompat.getColor(context, R.color.badge_checklist_done_text)

        private val dateFormat = SimpleDateFormat("MMM d, yyyy", Locale.getDefault())
        private val reusableDate = Date()

        init {
            binding.cardNote.setOnTouchListener { v, event ->
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        v.animate()
                            .scaleX(0.96f)
                            .scaleY(0.96f)
                            .setDuration(120)
                            .setInterpolator(PRESS_INTERPOLATOR)
                            .start()
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        v.animate()
                            .scaleX(1.0f)
                            .scaleY(1.0f)
                            .setDuration(120)
                            .setInterpolator(PRESS_INTERPOLATOR)
                            .start()
                    }
                }
                false
            }

            binding.cardNote.setOnClickListener {
                val pos = bindingAdapterPosition
                if (pos == RecyclerView.NO_POSITION) return@setOnClickListener
                val item = getItem(pos)
                if (isSelectionMode) {
                    toggleSelection(item.noteId, pos)
                } else {
                    onNoteClicked(item)
                }
            }

            binding.cardNote.setOnLongClickListener {
                val pos = bindingAdapterPosition
                if (pos == RecyclerView.NO_POSITION) return@setOnLongClickListener false
                val item = getItem(pos)
                if (isSelectionMode) {
                    toggleSelection(item.noteId, pos)
                    true
                } else {
                    onNoteLongClicked(item)
                }
            }
        }

        private val colors = context.getSharedPreferences("card_colors", android.content.Context.MODE_PRIVATE)
        private val palette = intArrayOf(R.color.card_bg, R.color.peach, R.color.vanilla,
            R.color.mint, R.color.sky, R.color.lilac, R.color.rose)
        fun bind(item: NoteMetadata) {
            val journal = com.lightnotes.app.core.model.JournalKind.fromId(item.globalId)
            val defaultColor = when (journal) {
                com.lightnotes.app.core.model.JournalKind.SPORT -> 3
                com.lightnotes.app.core.model.JournalKind.MEDS -> 5
                com.lightnotes.app.core.model.JournalKind.CUSTOM -> 4
                else -> 0
            }
            val index = colors.getInt(item.noteId.toString(), defaultColor)
            binding.cardNote.setCardBackgroundColor(ContextCompat.getColor(context,
                palette.getOrElse(index) { R.color.card_bg }))
            binding.tvNoteTitle.text = if (item.title.isNotBlank()) item.title else "Без названия"

            if (item.preview.isNotEmpty()) {
                binding.tvNotePreview.visibility = View.VISIBLE
                binding.tvNotePreview.text = item.preview
            } else {
                binding.tvNotePreview.visibility = View.GONE
            }

            reusableDate.time = item.updatedAt
            binding.tvNoteDate.text = dateFormat.format(reusableDate)
            binding.ivPinnedBadge.visibility = if (item.isPinned) View.VISIBLE else View.GONE

            val totalChecklist = if (journal == null) item.checklistTotal else 0
            if (totalChecklist > 0) {
                val checked = item.checklistChecked
                binding.layoutChecklistChip.visibility = View.VISIBLE
                binding.tvChecklistProgress.text = "$checked/$totalChecklist"
                val lp = binding.layoutChecklistChip.layoutParams as? ViewGroup.MarginLayoutParams
                if (lp != null) {
                    lp.marginEnd = if (item.isPinned) (18 * density).toInt() else 0
                    binding.layoutChecklistChip.layoutParams = lp
                }
                if (checked == totalChecklist) {
                    binding.layoutChecklistChip.setBackgroundResource(R.drawable.bg_checklist_chip_done)
                    binding.tvChecklistProgress.setTextColor(checklistDoneTextColor)
                    binding.ivChecklistIcon.setColorFilter(checklistDoneTextColor)
                } else {
                    binding.layoutChecklistChip.setBackgroundResource(R.drawable.bg_checklist_chip)
                    binding.tvChecklistProgress.setTextColor(checklistTextColor)
                    binding.ivChecklistIcon.setColorFilter(checklistTextColor)
                }
            } else {
                binding.layoutChecklistChip.visibility = View.GONE
            }

            bindSelection(item.noteId)
        }

        fun cancelAnimations() {
            binding.cardNote.animate().cancel()
            binding.cardNote.scaleX = 1.0f
            binding.cardNote.scaleY = 1.0f
        }

        fun bindSelection(noteId: Long) {
            cancelAnimations()
            val isSelected = selectedNoteIds.contains(noteId)
            if (isSelectionMode) {
                binding.ivSelectionCheck.visibility = View.VISIBLE
                if (binding.layoutCardContent.paddingStart != pad38) {
                    binding.layoutCardContent.setPaddingRelative(pad38, pad14, pad14, pad14)
                }
                if (isSelected) {
                    binding.ivSelectionCheck.setImageResource(R.drawable.ic_check_circle)
                    binding.ivSelectionCheck.setColorFilter(amberColor)
                    binding.cardNote.strokeWidth = stroke2
                    binding.cardNote.strokeColor = amberColor
                } else {
                    binding.ivSelectionCheck.setImageResource(R.drawable.ic_check_circle_outline)
                    binding.ivSelectionCheck.setColorFilter(hintColor)
                    binding.cardNote.strokeWidth = stroke1
                    binding.cardNote.strokeColor = borderColor
                }
            } else {
                binding.ivSelectionCheck.visibility = View.GONE
                if (binding.layoutCardContent.paddingStart != pad14) {
                    binding.layoutCardContent.setPaddingRelative(pad14, pad14, pad14, pad14)
                }
                binding.cardNote.strokeWidth = stroke1
                binding.cardNote.strokeColor = borderColor
            }
        }
    }

    class NoteMetadataDiffCallback : DiffUtil.ItemCallback<NoteMetadata>() {
        override fun areItemsTheSame(oldItem: NoteMetadata, newItem: NoteMetadata): Boolean {
            return oldItem.noteId == newItem.noteId
        }

        override fun areContentsTheSame(oldItem: NoteMetadata, newItem: NoteMetadata): Boolean {
            return oldItem == newItem
        }
    }
}

// Modified for SOLCards, 2026-12-12.
