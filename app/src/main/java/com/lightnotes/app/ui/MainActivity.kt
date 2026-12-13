package com.lightnotes.app.ui

import android.content.Intent
import com.lightnotes.app.core.model.JournalKind
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.collection.MutableLongSet
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import com.lightnotes.app.R
import com.lightnotes.app.core.model.Folder
import com.lightnotes.app.core.model.NoteMetadata
import com.lightnotes.app.data.PreferencesRepository
import com.lightnotes.app.databinding.ActivityMainBinding
import com.lightnotes.app.export.BatchExportHelper
import com.lightnotes.app.security.BiometricHelper
import com.lightnotes.app.ui.viewmodel.NotesFilter
import com.lightnotes.app.ui.viewmodel.NotesFilterType
import com.lightnotes.app.ui.viewmodel.NotesViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val viewModel: NotesViewModel by viewModels()
    private val prefsRepo by lazy { PreferencesRepository.getInstance(this) }

    private lateinit var notesAdapter: NotesAdapter
    private lateinit var folderTabAdapter: FolderTabAdapter

    private var isGridView: Boolean = false
    private var isAppUnlocked: Boolean = false
    private var isAuthenticating: Boolean = false
    private var isLaunchingInternalScreen: Boolean = false
    private var pendingShortcutNoteId: Long = 0L
    private var pendingShortcutGlobalId: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        isGridView = savedInstanceState?.getBoolean(STATE_GRID_VIEW, true) ?: getSharedPreferences("layout", MODE_PRIVATE).getBoolean("grid", true)
        val savedFilterTypeName = savedInstanceState?.getString(STATE_FILTER_TYPE)
        val savedFolderId = savedInstanceState?.getString(STATE_FILTER_FOLDER_ID)
        if (!savedFilterTypeName.isNullOrBlank()) {
            val type = try { NotesFilterType.valueOf(savedFilterTypeName) } catch (_: Exception) { NotesFilterType.ALL }
            viewModel.setFilter(NotesFilter(type, savedFolderId))
        }

        extractShortcutTarget(intent)

        setupWindowInsets()
        setupBackPressHandler()
        setupRecyclerViews(savedInstanceState)
        setupListeners()
        observeData()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractShortcutTarget(intent)
        if (isAppUnlocked) {
            dispatchPendingShortcutIfNeeded()
        }
    }

    private fun extractShortcutTarget(intent: Intent?) {
        if (intent?.action == Intent.ACTION_VIEW) {
            val nId = intent.getLongExtra(NoteEditorActivity.EXTRA_NOTE_ID, 0L)
            val gId = intent.getStringExtra(NoteEditorActivity.EXTRA_GLOBAL_ID)
            if (nId > 0L || !gId.isNullOrBlank()) {
                pendingShortcutNoteId = nId
                pendingShortcutGlobalId = gId
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_GRID_VIEW, isGridView)
        outState.putString(STATE_FILTER_TYPE, viewModel.filter.value.type.name)
        outState.putString(STATE_FILTER_FOLDER_ID, viewModel.filter.value.folderGlobalId)
        outState.putBoolean(STATE_SELECTION_MODE, notesAdapter.isSelectionMode)
        val ids = LongArray(notesAdapter.selectedNoteIds.size)
        var i = 0
        notesAdapter.selectedNoteIds.forEach { ids[i++] = it }
        outState.putLongArray(STATE_SELECTED_IDS, ids)
    }

    override fun onResume() {
        super.onResume()
        isLaunchingInternalScreen = false
        checkAppLock()
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations && !isLaunchingInternalScreen && !isAuthenticating) {
            isAppUnlocked = false
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        HighRefreshRateHelper.applyHighRefreshRate(this)
    }

    private fun setLockOverlayVisible(locked: Boolean) {
        binding.rvNotes.visibility = if (locked) View.INVISIBLE else View.VISIBLE
        binding.fabAddNote.isEnabled = !locked
        binding.btnFolders.isEnabled = !locked
        binding.btnViewToggle.isEnabled = !locked
        binding.btnSettings.isEnabled = !locked
        binding.btnSelect.isEnabled = !locked
    }

    private fun dispatchPendingShortcutIfNeeded() {
        if (pendingShortcutNoteId > 0L || !pendingShortcutGlobalId.isNullOrBlank()) {
            val noteId = pendingShortcutNoteId
            val globalId = pendingShortcutGlobalId
            pendingShortcutNoteId = 0L
            pendingShortcutGlobalId = null
            isLaunchingInternalScreen = true
            startActivity(
                Intent(this, if (JournalKind.fromId(globalId) != null) JournalActivity::class.java
                    else NoteEditorActivity::class.java).apply {
                    if (noteId > 0L) putExtra(NoteEditorActivity.EXTRA_NOTE_ID, noteId)
                    if (!globalId.isNullOrBlank()) putExtra(NoteEditorActivity.EXTRA_GLOBAL_ID, globalId)
                }
            )
        }
    }

    private fun checkAppLock() {
        if (isAuthenticating) return
        lifecycleScope.launch {
            val isLockEnabled = withContext(Dispatchers.IO) {
                prefsRepo.biometricLockEnabledFlow.first()
            }
            if (isLockEnabled && !isAppUnlocked) {
                setLockOverlayVisible(true)
                if (BiometricHelper.canAuthenticate(this@MainActivity)) {
                    isAuthenticating = true
                    BiometricHelper.authenticate(
                        activity = this@MainActivity,
                        title = "SOLCards заблокирован",
                        subtitle = "Verify identity to view notes",
                        onSuccess = {
                            isAuthenticating = false
                            isAppUnlocked = true
                            setLockOverlayVisible(false)
                            dispatchPendingShortcutIfNeeded()
                        },
                        onError = {
                            isAuthenticating = false
                            finish()
                        }
                    )
                } else {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("App Lock Active")
                        .setMessage("Device credentials or biometrics are required to unlock your notes.")
                        .setCancelable(false)
                        .setPositiveButton("Close") { _, _ -> finish() }
                        .show()
                }
            } else {
                isAppUnlocked = true
                setLockOverlayVisible(false)
                dispatchPendingShortcutIfNeeded()
            }
        }
    }

    private fun setupBackPressHandler() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (notesAdapter.isSelectionMode) {
                    exitSelectionMode()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })
    }

    private fun setupWindowInsets() {
        val density = resources.displayMetrics.density
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val systemBars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )

            binding.toolbar.setPadding(
                binding.toolbar.paddingLeft,
                systemBars.top,
                binding.toolbar.paddingRight,
                binding.toolbar.paddingBottom
            )

            binding.selectionToolbar.setPadding(
                binding.selectionToolbar.paddingLeft,
                systemBars.top,
                binding.selectionToolbar.paddingRight,
                binding.selectionToolbar.paddingBottom
            )

            val listBottomPad = systemBars.bottom + (72 * density).toInt()
            binding.rvNotes.setPadding(
                binding.rvNotes.paddingLeft,
                binding.rvNotes.paddingTop,
                binding.rvNotes.paddingRight,
                listBottomPad
            )

            binding.rvFastScroll.setPadding(0, (4 * density).toInt(), 0, systemBars.bottom)

            val fabParams = binding.fabAddNote.layoutParams as ViewGroup.MarginLayoutParams
            fabParams.bottomMargin = systemBars.bottom + (16 * density).toInt()
            binding.fabAddNote.layoutParams = fabParams

            insets
        }
    }

    private fun setupRecyclerViews(savedInstanceState: Bundle?) {
        val initialFilter = viewModel.filter.value
        folderTabAdapter = FolderTabAdapter(
            initialFilterType = initialFilter.type,
            initialFolderGlobalId = initialFilter.folderGlobalId,
            onTabSelected = { selectedTab ->
                if (notesAdapter.isSelectionMode) {
                    exitSelectionMode()
                }
                viewModel.setFilter(
                    NotesFilter(
                        type = selectedTab.filterType,
                        folderGlobalId = selectedTab.folderGlobalId
                    )
                )
            }
        )
        binding.rvFolderTabs.layoutManager = object : GridLayoutManager(this, FIXED_FOLDER_TAB_COUNT) {
            override fun canScrollHorizontally(): Boolean = false
            override fun canScrollVertically(): Boolean = false
        }
        binding.rvFolderTabs.adapter = folderTabAdapter
        folderTabAdapter.submitTabs(buildFixedFolderTabs())

        notesAdapter = NotesAdapter(
            onNoteClicked = { item -> openNoteEditor(item) },
            onNoteLongClicked = { item ->
                enterSelectionMode(item.noteId)
                true
            }
        )
        notesAdapter.onSelectionChanged = { count -> updateSelectionUi(count) }

        val restoredSelection = savedInstanceState?.getBoolean(STATE_SELECTION_MODE, false) ?: false
        val restoredIds = savedInstanceState?.getLongArray(STATE_SELECTED_IDS) ?: LongArray(0)
        if (restoredSelection) {
            enterSelectionMode()
            notesAdapter.restoreSelection(restoredIds, true)
        }

        updateLayoutManager()
        (binding.rvNotes.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
        binding.rvNotes.adapter = notesAdapter
        binding.rvFastScroll.attachTo(binding.rvNotes)
    }

    private fun promptCreateFolderDialog() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            hint = "Folder name"
        }
        AlertDialog.Builder(this)
            .setTitle("New Folder")
            .setView(input)
            .setPositiveButton("Create") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) {
                    viewModel.createFolder(name) { folder ->
                        folderTabAdapter.selectFilter(NotesFilterType.FOLDER, folder.globalId)
                        viewModel.setFilter(NotesFilter(NotesFilterType.FOLDER, folder.globalId))
                    }
                } else {
                    Toast.makeText(this, "Folder name cannot be blank", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showAllFoldersDialog() {
        val folders = viewModel.folders.value
        val items = buildList {
            add("Все")
            folders.forEach { add(it.name) }
        }.toTypedArray()

        val builder = AlertDialog.Builder(this)
            .setTitle("Folders (${folders.size})")
            .setItems(items) { _, which ->
                if (notesAdapter.isSelectionMode) {
                    exitSelectionMode()
                }
                val newFilter = if (which == 0) {
                    NotesFilter(NotesFilterType.ALL, null)
                } else {
                    NotesFilter(NotesFilterType.FOLDER, folders[which - 1].globalId)
                }
                folderTabAdapter.selectFilter(newFilter.type, newFilter.folderGlobalId)
                viewModel.setFilter(newFilter)
                updateFolderHeaderUi(folders, newFilter)
            }
            .setPositiveButton("+ New Folder") { _, _ -> promptCreateFolderDialog() }
            .setNegativeButton("Close", null)

        if (folders.isNotEmpty()) {
            builder.setNeutralButton("Manage...") { _, _ ->
                promptManageFolderPickerDialog(folders)
            }
        }
        builder.show()
    }

    private fun promptManageFolderPickerDialog(folders: List<Folder>) {
        if (folders.isEmpty()) return
        val names = folders.map { it.name }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Manage Folder")
            .setItems(names) { _, which ->
                showManageFolderDialog(folders[which])
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showManageFolderDialog(folder: Folder) {
        val options = arrayOf("Rename folder", "Delete folder")
        AlertDialog.Builder(this)
            .setTitle(folder.name)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> promptRenameFolderDialog(folder)
                    1 -> confirmDeleteFolderDialog(folder)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun promptRenameFolderDialog(folder: Folder) {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            setText(folder.name)
            setSelection(folder.name.length)
        }
        AlertDialog.Builder(this)
            .setTitle("Rename Folder")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                val newName = input.text.toString().trim()
                if (newName.isNotEmpty()) {
                    viewModel.renameFolder(folder, newName)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmDeleteFolderDialog(folder: Folder) {
        AlertDialog.Builder(this)
            .setTitle("Delete Folder?")
            .setMessage("Notes inside \"${folder.name}\" will stay safe in All Notes.")
            .setPositiveButton("Delete") { _, _ ->
                viewModel.deleteFolder(folder.globalId) {
                    folderTabAdapter.selectFilter(NotesFilterType.ALL, null)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    override fun onDestroy() {
        binding.rvFastScroll.detach()
        super.onDestroy()
    }

    private fun updateLayoutManager() {
        if (isGridView) {
            binding.rvNotes.layoutManager =
                StaggeredGridLayoutManager(2, StaggeredGridLayoutManager.VERTICAL).apply {
                    gapStrategy = StaggeredGridLayoutManager.GAP_HANDLING_MOVE_ITEMS_BETWEEN_SPANS
                }
            binding.btnViewToggle.setImageResource(R.drawable.ic_list_view)
        } else {
            binding.rvNotes.layoutManager = LinearLayoutManager(this)
            binding.btnViewToggle.setImageResource(R.drawable.ic_grid_view)
        }
    }

    private fun setupListeners() {
        binding.btnFolders.setOnClickListener {
            showAllFoldersDialog()
        }

        binding.btnViewToggle.setOnClickListener {
            isGridView = !isGridView
            getSharedPreferences("layout", MODE_PRIVATE).edit().putBoolean("grid", isGridView).apply()
            updateLayoutManager()
        }

        binding.btnSettings.setOnClickListener {
            isLaunchingInternalScreen = true
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        binding.fabAddNote.setOnClickListener {
            creationPanel { option, title ->
                val kind = option.kind
                val target = if (kind == null) {
                    Intent(this, NoteEditorActivity::class.java).putExtra("creation", option.name)
                } else {
                    Intent(this, JournalActivity::class.java)
                        .putExtra(NoteEditorActivity.EXTRA_GLOBAL_ID, kind.newId())
                        .putExtra("newTitle", title)
                }
                val filter = viewModel.filter.value
                if (filter.type == NotesFilterType.FOLDER) {
                    target.putExtra(NoteEditorActivity.EXTRA_FOLDER_ID, filter.folderGlobalId)
                }
                isLaunchingInternalScreen = true
                startActivity(target)
            }
        }

        binding.etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val query = s?.toString().orEmpty()
                viewModel.setSearchQuery(query)
                binding.btnClearSearch.visibility = if (query.isNotEmpty()) View.VISIBLE else View.GONE
            }
        })

        binding.btnClearSearch.setOnClickListener { binding.etSearch.setText("") }
        binding.btnSelect.setOnClickListener { enterSelectionMode() }
        binding.btnCloseSelection.setOnClickListener { exitSelectionMode() }
        binding.btnSelectAll.setOnClickListener { handleSelectAll() }
        binding.btnColor.setOnClickListener {
            val ids = mutableListOf<Long>()
            notesAdapter.selectedNoteIds.forEach { ids.add(it) }
            if (ids.isEmpty()) return@setOnClickListener
            val names = arrayOf("Без цвета", "Персик", "Ваниль", "Мята", "Небо", "Сирень", "Роза")
            AlertDialog.Builder(this).setTitle("Цвет карточки")
                .setItems(names) { _, choice ->
                    val edit = getSharedPreferences("card_colors", MODE_PRIVATE).edit()
                    for (id in ids) {
                        if (choice == 0) edit.remove(id.toString())
                        else edit.putInt(id.toString(), choice)
                    }
                    edit.apply()
                    exitSelectionMode()
                    notesAdapter.notifyItemRangeChanged(0, notesAdapter.itemCount)
                }.show()
        }
        binding.btnPinSelected.setOnClickListener { handlePinSelected() }
        binding.btnShareSelected.setOnClickListener { handleShareSelected() }
        binding.btnDeleteSelected.setOnClickListener { handleDeleteSelected() }
    }

    private fun observeData() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.notesMetadata.collectLatest { items ->
                        notesAdapter.submitList(items) {
                            notesAdapter.reconcileSelectionWithCurrentList()
                        }
                        updateFolderHeaderUi(viewModel.folders.value, viewModel.filter.value, items.size)
                        binding.layoutEmpty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
                    }
                }

                launch {
                    combine(viewModel.folders, viewModel.filter) { folders, filter ->
                        folders to filter
                    }.collectLatest { (folders, filter) ->
                        updateFolderHeaderUi(folders, filter)
                    }
                }
            }
        }
    }

    private fun updateFolderHeaderUi(
        folders: List<Folder>,
        activeFilter: NotesFilter = viewModel.filter.value,
        noteCount: Int = notesAdapter.currentList.size
    ) {
        folderTabAdapter.submitTabs(buildFixedFolderTabs())
        val isCustomFolder = activeFilter.type == NotesFilterType.FOLDER && !activeFilter.folderGlobalId.isNullOrBlank()
        val folderName = if (isCustomFolder) {
            folders.firstOrNull { it.globalId == activeFilter.folderGlobalId }?.name
        } else {
            null
        }
        val tintRes = if (folderName != null) R.color.brand_amber else R.color.text_primary
        binding.btnFolders.setColorFilter(ContextCompat.getColor(this, tintRes))
        val baseCountText = "Всего $noteCount"
        binding.tvNoteCount.text = if (folderName != null) "$baseCountText • $folderName" else baseCountText
    }

    private fun openNoteEditor(item: NoteMetadata) {
        isLaunchingInternalScreen = true
        val journal = !item.isDeleted && JournalKind.fromId(item.globalId) != null
        val intent = Intent(this, if (journal) JournalActivity::class.java else NoteEditorActivity::class.java).apply {
            putExtra(NoteEditorActivity.EXTRA_NOTE_ID, item.noteId)
            putExtra(NoteEditorActivity.EXTRA_GLOBAL_ID, item.globalId)
        }
        startActivity(intent)
    }

    private fun enterSelectionMode(initialNoteId: Long = INVALID_NOTE_ID) {
        binding.toolbar.visibility = View.GONE
        binding.selectionToolbar.visibility = View.VISIBLE
        binding.searchContainer.visibility = View.GONE
        binding.fabAddNote.visibility = View.GONE

        when (viewModel.filter.value.type) {
            NotesFilterType.TRASH -> {
                binding.btnPinSelected.visibility = View.VISIBLE
                binding.btnPinSelected.setImageResource(R.drawable.ic_redo)
                binding.btnPinSelected.contentDescription = "Restore Selected"
            }
            NotesFilterType.ARCHIVE -> {
                binding.btnPinSelected.visibility = View.GONE
            }
            else -> {
                binding.btnPinSelected.visibility = View.VISIBLE
                binding.btnPinSelected.setImageResource(R.drawable.ic_pin)
                binding.btnPinSelected.contentDescription = "Pin Selected"
            }
        }

        if (initialNoteId != INVALID_NOTE_ID) {
            notesAdapter.startSelection(initialNoteId)
        } else {
            notesAdapter.isSelectionMode = true
            updateSelectionUi(notesAdapter.selectedNoteIds.size)
        }
    }

    private fun exitSelectionMode() {
        notesAdapter.clearSelection()
        binding.toolbar.visibility = View.VISIBLE
        binding.selectionToolbar.visibility = View.GONE
        binding.searchContainer.visibility = View.VISIBLE
        binding.fabAddNote.visibility = View.VISIBLE
    }

    private fun updateSelectionUi(count: Int) {
        binding.tvSelectedCount.text = "$count"
        val hasSelection = count > 0
        val actionAlpha = if (hasSelection) 1f else 0.4f
        for (btn in arrayOf(binding.btnColor, binding.btnPinSelected, binding.btnShareSelected, binding.btnDeleteSelected)) {
            btn.isEnabled = hasSelection
            btn.alpha = actionAlpha
        }

        val totalNotes = notesAdapter.itemCount
        if (count == totalNotes && totalNotes > 0) {
            binding.btnSelectAll.setImageResource(R.drawable.ic_check_circle)
            binding.btnSelectAll.setColorFilter(ContextCompat.getColor(this, R.color.brand_amber))
        } else {
            binding.btnSelectAll.setImageResource(R.drawable.ic_check_circle_outline)
            binding.btnSelectAll.setColorFilter(ContextCompat.getColor(this, R.color.text_primary))
        }
    }

    private fun handleSelectAll() {
        notesAdapter.selectAll()
    }

    private fun pluralNotes(count: Int): String = if (count == 1) "note" else "notes"

    private fun handlePinSelected() {
        val selected = notesAdapter.selectedNoteIds
        if (selected.isEmpty()) return
        val filterType = viewModel.filter.value.type
        if (filterType == NotesFilterType.TRASH) {
            viewModel.restoreFromTrash(selected) { count ->
                Toast.makeText(this, "Restored $count ${pluralNotes(count)}", Toast.LENGTH_SHORT).show()
            }
            exitSelectionMode()
            return
        }
        if (filterType == NotesFilterType.ARCHIVE) return

        viewModel.togglePin(selected) { pinned, count ->
            val msg = if (pinned) "Pinned $count ${pluralNotes(count)}" else "Unpinned $count ${pluralNotes(count)}"
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }
        exitSelectionMode()
    }

    private fun handleDeleteSelected() {
        val selected = notesAdapter.selectedNoteIds
        if (selected.isEmpty()) return
        val selectedCount = selected.size
        val isTrash = viewModel.filter.value.type == NotesFilterType.TRASH
        if (isTrash) {
            AlertDialog.Builder(this)
                .setTitle("Delete Permanently?")
                .setMessage("Permanently delete $selectedCount ${pluralNotes(selectedCount)}? This action cannot be undone.")
                .setPositiveButton("Delete") { _, _ ->
                    viewModel.permanentlyDelete(selected) { count ->
                        Toast.makeText(this, "Permanently deleted $count ${pluralNotes(count)}", Toast.LENGTH_SHORT).show()
                    }
                    exitSelectionMode()
                }
                .setNegativeButton("Cancel", null)
                .show()
        } else {
            AlertDialog.Builder(this)
                .setTitle("Move to Trash?")
                .setMessage("Move $selectedCount ${pluralNotes(selectedCount)} to Trash?")
                .setPositiveButton("Move") { _, _ ->
                    viewModel.moveToTrash(selected) { count ->
                        Toast.makeText(this, "Moved $count ${pluralNotes(count)} to Trash", Toast.LENGTH_SHORT).show()
                    }
                    exitSelectionMode()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private fun handleShareSelected() {
        val selected = notesAdapter.selectedNoteIds
        if (selected.isEmpty()) return

        val snapshot = MutableLongSet(selected.size).apply { addAll(selected) }
        val formats = BatchExportHelper.Format.values()
        val formatNames = formats.map { it.title }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("Batch Export as ZIP (${snapshot.size} ${pluralNotes(snapshot.size)})")
            .setItems(formatNames) { _, which ->
                performBatchExport(snapshot, formats[which])
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun performBatchExport(idsSnapshot: MutableLongSet, format: BatchExportHelper.Format) {
        lifecycleScope.launch {
            try {
                Toast.makeText(this@MainActivity, "Preparing ZIP export...", Toast.LENGTH_SHORT).show()
                val zipFile = withContext(Dispatchers.IO) {
                    val notes = viewModel.getNotesByIds(idsSnapshot)
                    val sharedDir = File(cacheDir, "shared_notes").apply { mkdirs() }
                    val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
                    val target = File(sharedDir, "lightnotes_export_$timestamp.zip")
                    BatchExportHelper.exportNotesToZip(this@MainActivity, notes, format, target)
                }

                UiFormatUtils.shareFileWithChooser(
                    context = this@MainActivity,
                    file = zipFile,
                    mimeType = "application/zip",
                    subject = "Экспорт SOLCards",
                    chooserTitle = "Share ZIP Archive"
                )
                exitSelectionMode()
            } catch (e: Exception) {
                Toast.makeText(this@MainActivity, "Export failed: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    companion object {
        private const val INVALID_NOTE_ID = -1L
        internal const val FIXED_FOLDER_TAB_COUNT = 4
        private const val STATE_GRID_VIEW = "state_grid_view"
        private const val STATE_FILTER_TYPE = "state_filter_type"
        private const val STATE_FILTER_FOLDER_ID = "state_filter_folder_id"
        private const val STATE_SELECTION_MODE = "state_selection_mode"
        private const val STATE_SELECTED_IDS = "state_selected_ids"

        internal fun buildFixedFolderTabs(): List<FolderTabItem> = listOf(
            FolderTabItem(NotesFilterType.ALL, null, "Все"),
            FolderTabItem(NotesFilterType.FAVORITES, null, "Избранное"),
            FolderTabItem(NotesFilterType.ARCHIVE, null, "Архив"),
            FolderTabItem(NotesFilterType.TRASH, null, "Корзина")
        )
    }
}

data class FolderTabItem(
    val filterType: NotesFilterType,
    val folderGlobalId: String? = null,
    val name: String
)

class FolderTabAdapter(
    initialFilterType: NotesFilterType = NotesFilterType.ALL,
    initialFolderGlobalId: String? = null,
    private val onTabSelected: (FolderTabItem) -> Unit
) : RecyclerView.Adapter<FolderTabAdapter.TabViewHolder>() {

    private val tabs = mutableListOf<FolderTabItem>()
    private var selectedFilterType: NotesFilterType = initialFilterType
    private var selectedFolderGlobalId: String? = initialFolderGlobalId

    fun submitTabs(newTabs: List<FolderTabItem>) {
        if (tabs == newTabs) {
            return
        }
        tabs.clear()
        tabs.addAll(newTabs)
        notifyDataSetChanged()
    }

    fun selectFilter(filterType: NotesFilterType, folderGlobalId: String?) {
        selectedFilterType = filterType
        selectedFolderGlobalId = folderGlobalId
        notifyDataSetChanged()
    }

    private fun isSameTab(item: FolderTabItem): Boolean {
        return item.filterType == selectedFilterType &&
            item.folderGlobalId == selectedFolderGlobalId
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): TabViewHolder {
        val binding = com.lightnotes.app.databinding.ItemFolderTabBinding.inflate(
            android.view.LayoutInflater.from(parent.context), parent, false
        )
        return TabViewHolder(binding)
    }

    override fun onBindViewHolder(holder: TabViewHolder, position: Int) {
        val item = tabs[position]
        holder.bind(item, isSameTab(item))
    }

    override fun getItemCount(): Int = tabs.size

    inner class TabViewHolder(private val binding: com.lightnotes.app.databinding.ItemFolderTabBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(item: FolderTabItem, isSelected: Boolean) {
            val context = binding.root.context
            binding.tvTabName.text = item.name

            if (isSelected) {
                binding.tvTabName.setBackgroundResource(R.drawable.bg_folder_tab_selected)
                binding.tvTabName.setTextColor(ContextCompat.getColor(context, R.color.brand_amber))
            } else {
                binding.tvTabName.setBackgroundResource(R.drawable.bg_folder_tab_unselected)
                binding.tvTabName.setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            }

            binding.root.setOnClickListener {
                val pos = bindingAdapterPosition
                if (pos == RecyclerView.NO_POSITION) return@setOnClickListener
                if (!isSameTab(item)) {
                    selectFilter(item.filterType, item.folderGlobalId)
                    onTabSelected(item)
                }
            }
        }
    }
}

// Modified for SOLCards, 2026-12-12.
