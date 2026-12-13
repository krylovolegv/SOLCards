package com.lightnotes.app.ui

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.BackgroundColorSpan
import android.text.style.URLSpan
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.webkit.MimeTypeMap
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListPopupWindow
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.lightnotes.app.R
import com.lightnotes.app.core.markdown.MarkdownTextUtils
import com.lightnotes.app.core.model.Note
import com.lightnotes.app.data.PreferencesRepository
import com.lightnotes.app.databinding.ActivityNoteEditorBinding
import com.lightnotes.app.editor.EditHistoryManager
import com.lightnotes.app.markdown.MarkdownEngine
import com.lightnotes.app.markdown.MarkdownSegment
import com.lightnotes.app.markdown.MarkdownTableHelper
import com.lightnotes.app.ui.dialogs.ShareBottomSheet
import com.lightnotes.app.ui.viewmodel.EditorViewModel
import io.noties.markwon.ext.tasklist.TaskListSpan
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

class NoteEditorActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_NOTE_ID = "extra_note_id"
        const val EXTRA_GLOBAL_ID = "extra_global_id"
        const val EXTRA_FOLDER_ID = "extra_folder_id"

        private const val STATE_PREVIEW_MODE = "state_preview_mode"
        private const val STATE_SEARCH_OPEN = "state_search_open"
        private const val STATE_SEARCH_QUERY = "state_search_query"
    }

    private lateinit var binding: ActivityNoteEditorBinding
    private val viewModel: EditorViewModel by viewModels()
    private val prefsRepo by lazy { PreferencesRepository.getInstance(this) }

    private var isPreviewMode = false
    private var isPinned = false
    private var isFavorite = false
    private var isArchived = false
    private var isDeletedNote = false
    private var selectedFolderGlobalId: String? = null
    private var hasPopulatedInitialUi = false
    private var hasRestoredInstanceState = false
    private var isFinishingExplicitly = false

    private lateinit var editHistoryManager: EditHistoryManager
    private val markdownEngineLazy = lazy { MarkdownEngine.getInstance(this) }
    private val markdownEngine: MarkdownEngine
        get() = markdownEngineLazy.value

    internal fun isMarkdownEngineInitialized(): Boolean = markdownEngineLazy.isInitialized()

    private var renderedRevision = -1L
    private var renderPreviewJob: Job? = null
    private var isUserTyping = false

    // AI Preferences (Off by default when blank)
    private var aiApiKey: String = ""
    private var aiEndpoint: String = "https://api.openai.com/v1/chat/completions"
    private var aiModel: String = "gpt-4o-mini"

    private var activeDialog: AlertDialog? = null
    private var activeOverflowPopup: ListPopupWindow? = null
    private var activeAiConnection: HttpURLConnection? = null

    private val pickImageLauncher = registerForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        if (uri != null) {
            insertImageFromUri(uri)
        }
    }

    private data class SearchMatch(
        val inTitle: Boolean,
        val viewIndex: Int,
        val start: Int,
        val end: Int
    )

    private val searchMatches = mutableListOf<SearchMatch>()
    private var currentSearchIndex = -1

    private data class SlashCommand(
        val title: String,
        val subtitle: String,
        val badge: String,
        val prefix: String,
        val suffix: String = ""
    )
    private var slashPopup: ListPopupWindow? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        HighRefreshRateHelper.applyHighRefreshRate(this)
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivityNoteEditorBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val localId = intent.getLongExtra(EXTRA_NOTE_ID, 0L).takeIf { it > 0 }
        val globalId = intent.getStringExtra(EXTRA_GLOBAL_ID)
        val initialFolderId = intent.getStringExtra(EXTRA_FOLDER_ID)?.takeIf { it.isNotBlank() }

        hasRestoredInstanceState = savedInstanceState != null
        isPreviewMode = savedInstanceState?.getBoolean(STATE_PREVIEW_MODE, false) ?: false
        val wasSearchOpen = savedInstanceState?.getBoolean(STATE_SEARCH_OPEN, false) ?: false
        val savedSearchQuery = savedInstanceState?.getString(STATE_SEARCH_QUERY).orEmpty()

        initViews()
        setupBackPressHandler()
        initKeyboardInsets()
        initEditHistory()
        observePreferences()

        viewModel.initNote(globalId, localId, initialFolderId)
        observeViewModel()

        if (wasSearchOpen) {
            binding.layoutSearchBar.visibility = View.VISIBLE
            binding.etSearchQuery.setText(savedSearchQuery)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_PREVIEW_MODE, isPreviewMode)
        outState.putBoolean(STATE_SEARCH_OPEN, binding.layoutSearchBar.visibility == View.VISIBLE)
        outState.putString(STATE_SEARCH_QUERY, binding.etSearchQuery.text?.toString().orEmpty())
    }

    private fun setupBackPressHandler() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (binding.layoutSearchBar.visibility == View.VISIBLE) {
                    closeSearchBar()
                } else {
                    saveAndClose()
                }
            }
        })
    }

    private fun observePreferences() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    prefsRepo.aiApiKeyFlow.collect { key ->
                        aiApiKey = key
                        setupSlashCommandPopup()
                    }
                }
                launch {
                    prefsRepo.aiEndpointFlow.collect { endpoint ->
                        aiEndpoint = endpoint
                    }
                }
                launch {
                    prefsRepo.aiModelFlow.collect { model ->
                        aiModel = model
                    }
                }
            }
        }
    }

    private fun launchImagePicker() {
        pickImageLauncher.launch(
            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
        )
    }

    private fun initViews() {
        binding.btnBack.setOnClickListener { saveAndClose() }
        binding.btnToggleMode.setOnClickListener { togglePreviewMode() }
        binding.btnShare.setOnClickListener { openShareSheet() }
        binding.btnOverflowMenu.setOnClickListener { showOverflowMenu() }
        binding.ivInlinePin.setOnClickListener { togglePinState() }

        // SOLCards quantity editor
        binding.btnQuantityTable.setOnClickListener {
            if (!isPreviewMode && !isDeletedNote) QuantityTable(this, binding.etNoteContent).open()
        }
        binding.btnFormatBold.setOnClickListener { applyFormatting("**", "**") }
        binding.btnFormatItalic.setOnClickListener { applyFormatting("*", "*") }
        binding.btnFormatHeading.setOnClickListener { applyLinePrefix("# ") }
        binding.btnFormatBullet.setOnClickListener { applyLinePrefix("- ") }
        binding.btnFormatNumber.setOnClickListener { applyLinePrefix("1. ") }
        binding.btnFormatChecklist.setOnClickListener { applyLinePrefix("- [ ] ") }
        binding.btnFormatImage.setOnClickListener {
            if (!isEditingBlocked()) launchImagePicker()
        }
        binding.btnFormatLink.setOnClickListener { applyLinkFormatting() }
        binding.btnFormatCode.setOnClickListener { applyCodeFormatting() }
        binding.btnFormatQuote.setOnClickListener { applyLinePrefix("> ") }
        binding.btnInsertDivider.setOnClickListener { insertHorizontalDivider() }

        binding.btnUndo.setOnClickListener { editHistoryManager.undo() }
        binding.btnRedo.setOnClickListener { editHistoryManager.redo() }

        setupSlashCommandPopup()

        val titleWatcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (isUserTyping) {
                    val title = binding.etNoteTitle.text.toString()
                    val content = binding.etNoteContent.text.toString()
                    updateMetadataBar(content)
                    viewModel.onContentChanged(title, content)
                    if (binding.layoutSearchBar.visibility == View.VISIBLE) {
                        performSearchInNote(binding.etSearchQuery.text?.toString().orEmpty(), moveSelection = false)
                    }
                }
            }
        }

        val contentWatcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (isPreviewMode || isDeletedNote) return
                val text = binding.etNoteContent.text ?: return
                val pos = binding.etNoteContent.selectionStart
                if (pos > 0 && text.length >= pos) {
                    val charBefore = text[pos - 1]
                    if (charBefore == '/') {
                        val isStartOfLine = pos == 1 || text[pos - 2] == '\n'
                        val isAfterSpace = pos > 1 && (text[pos - 2] == ' ' || text[pos - 2] == '\t')
                        if (isStartOfLine || isAfterSpace) {
                            if (slashPopup?.isShowing != true) {
                                slashPopup?.show()
                            }
                            return
                        }
                    }
                }
                if (slashPopup?.isShowing == true) {
                    slashPopup?.dismiss()
                }
            }
            override fun afterTextChanged(s: Editable?) {
                if (isUserTyping) {
                    val title = binding.etNoteTitle.text.toString()
                    val content = binding.etNoteContent.text.toString()
                    updateMetadataBar(content)
                    viewModel.onContentChanged(title, content)
                    if (binding.layoutSearchBar.visibility == View.VISIBLE) {
                        performSearchInNote(binding.etSearchQuery.text?.toString().orEmpty(), moveSelection = false)
                    }
                }
            }
        }

        binding.etNoteTitle.addTextChangedListener(titleWatcher)
        binding.etNoteContent.addTextChangedListener(contentWatcher)

        binding.etSearchQuery.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                performSearchInNote(s?.toString().orEmpty(), moveSelection = true)
            }
        })

        binding.btnSearchNext.setOnClickListener { navigateSearchMatch(1) }
        binding.btnSearchPrev.setOnClickListener { navigateSearchMatch(-1) }
        binding.btnCloseSearch.setOnClickListener { closeSearchBar() }

        setupScrollThumb()
    }

    private fun closeSearchBar() {
        binding.layoutSearchBar.visibility = View.GONE
        binding.etSearchQuery.setText("")
        searchMatches.clear()
        currentSearchIndex = -1
        binding.tvSearchMatches.text = ""
        clearPreviewSearchHighlights()
        binding.etSearchQuery.clearFocus()
        hideKeyboard()
    }

    private var triggerScrollThumbOnOpen: (() -> Unit)? = null

    private fun setupScrollThumb() {
        val scrollView = binding.scrollView
        val scrollThumb = binding.scrollThumb

        var isDragging = false
        var initialTouchY = 0f
        var initialThumbY = 0f
        var cachedMaxScroll = 1
        var cachedMaxThumbY = 1
        var hasShownOnOpen = false

        val fadeOutRunnable = Runnable {
            if (!isDragging) {
                scrollThumb.animate()
                    .alpha(0f)
                    .setDuration(250L)
                    .withEndAction {
                        if (!isDragging) {
                            scrollThumb.visibility = View.INVISIBLE
                        }
                    }
                    .start()
            }
        }

        fun computeMaxScroll(): Int {
            val childHeight = scrollView.getChildAt(0)?.height ?: 0
            val availableHeight = (scrollView.height - scrollView.paddingTop - scrollView.paddingBottom).coerceAtLeast(0)
            return (childHeight - availableHeight).coerceAtLeast(0)
        }

        fun computeMaxThumbY(): Int {
            val thumbH = scrollThumb.height.takeIf { it > 0 } ?: (68 * resources.displayMetrics.density).toInt()
            val verticalMargin = (16 * resources.displayMetrics.density).toInt() // 8dp top + 8dp bottom
            val availableHeight = (scrollView.height - scrollView.paddingTop - scrollView.paddingBottom).coerceAtLeast(0)
            return (availableHeight - thumbH - verticalMargin).coerceAtLeast(1)
        }

        fun showThumbAndScheduleFade() {
            if (computeMaxScroll() > 0) {
                scrollThumb.visibility = View.VISIBLE
                scrollThumb.removeCallbacks(fadeOutRunnable)
                scrollThumb.animate().cancel()
                scrollThumb.alpha = 1f
                if (!isDragging) {
                    scrollThumb.postDelayed(fadeOutRunnable, 4000L)
                }
            }
        }

        fun syncThumbPosition(scrollY: Int) {
            val maxScroll = computeMaxScroll()
            if (maxScroll <= 0) {
                scrollThumb.removeCallbacks(fadeOutRunnable)
                scrollThumb.animate().cancel()
                scrollThumb.alpha = 0f
                scrollThumb.visibility = View.INVISIBLE
                return
            }
            val maxThumbY = computeMaxThumbY()
            scrollThumb.translationY = (scrollY.toFloat() / maxScroll.toFloat()).coerceIn(0f, 1f) * maxThumbY
        }

        triggerScrollThumbOnOpen = {
            scrollView.post {
                val maxScroll = computeMaxScroll()
                if (maxScroll > 0) {
                    syncThumbPosition(scrollView.scrollY)
                    showThumbAndScheduleFade()
                }
            }
        }

        val updateThumbVisibility = {
            val maxScroll = computeMaxScroll()
            if (maxScroll > 0) {
                syncThumbPosition(scrollView.scrollY)
                if (!hasShownOnOpen) {
                    hasShownOnOpen = true
                    showThumbAndScheduleFade()
                }
            } else {
                scrollThumb.removeCallbacks(fadeOutRunnable)
                scrollThumb.animate().cancel()
                scrollThumb.alpha = 0f
                scrollThumb.visibility = View.INVISIBLE
            }
        }

        scrollThumb.alpha = 0f
        scrollThumb.visibility = View.INVISIBLE
        scrollView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateThumbVisibility() }
        scrollView.getChildAt(0)?.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateThumbVisibility() }

        scrollView.setOnScrollChangeListener { _, _, scrollY, _, _ ->
            if (!isDragging) {
                val maxScroll = computeMaxScroll()
                if (maxScroll > 0) {
                    syncThumbPosition(scrollY)
                    showThumbAndScheduleFade()
                }
            }
        }

        scrollThumb.setOnTouchListener { view, event ->
            val maxScroll = computeMaxScroll()
            if (maxScroll <= 0 || scrollThumb.visibility != View.VISIBLE) return@setOnTouchListener false

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    isDragging = true
                    view.isPressed = true
                    view.parent.requestDisallowInterceptTouchEvent(true)
                    showThumbAndScheduleFade()

                    cachedMaxScroll = maxScroll.coerceAtLeast(1)
                    cachedMaxThumbY = computeMaxThumbY()

                    initialTouchY = event.rawY
                    initialThumbY = view.translationY
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val deltaY = event.rawY - initialTouchY
                    val newThumbY = (initialThumbY + deltaY).coerceIn(0f, cachedMaxThumbY.toFloat())
                    view.translationY = newThumbY

                    val scrollFraction = newThumbY / cachedMaxThumbY
                    val targetScrollY = Math.round(scrollFraction * cachedMaxScroll)
                    scrollView.scrollTo(0, targetScrollY)
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    isDragging = false
                    view.isPressed = false
                    view.parent.requestDisallowInterceptTouchEvent(false)
                    showThumbAndScheduleFade()
                    view.performClick()
                    true
                }

                else -> false
            }
        }
    }

    private fun initEditHistory() {
        editHistoryManager = EditHistoryManager(binding.etNoteContent) { canUndo, canRedo ->
            binding.btnUndo.isEnabled = canUndo
            binding.btnUndo.alpha = if (canUndo) 1.0f else 0.35f
            binding.btnRedo.isEnabled = canRedo
            binding.btnRedo.alpha = if (canRedo) 1.0f else 0.35f
        }
    }

    private fun initKeyboardInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.editorRoot) { _, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())

            // 1. Status bar inset: paddingTop = sysBars.top so toolbar buttons sit cleanly below clock and battery icons
            binding.editorToolbar.setPadding(
                binding.editorToolbar.paddingLeft,
                sysBars.top,
                binding.editorToolbar.paddingRight,
                binding.editorToolbar.paddingBottom
            )

            // 2. Bottom nav/IME inset: paddingBottom = maxOf(sysBars.bottom, ime.bottom) on bottom toolbar
            val bottomInset = maxOf(sysBars.bottom, ime.bottom)
            val extraPadding = if (ime.bottom > 0) (8 * resources.displayMetrics.density).toInt() else 0
            binding.bottomToolbar.setPadding(
                binding.bottomToolbar.paddingLeft,
                binding.bottomToolbar.paddingTop,
                binding.bottomToolbar.paddingRight,
                bottomInset + extraPadding
            )

            // 3. Scroll view bottom padding clears the nav bar in preview mode
            val previewBottomPadding = if (isPreviewMode) sysBars.bottom else 0
            binding.scrollView.setPadding(
                binding.scrollView.paddingLeft,
                binding.scrollView.paddingTop,
                binding.scrollView.paddingRight,
                previewBottomPadding + (24 * resources.displayMetrics.density).toInt()
            )

            insets
        }
    }

    private fun observeViewModel() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.currentNote.collect { note ->
                        if (note != null && !isUserTyping) {
                            populateNoteUI(note)
                        }
                    }
                }
                launch {
                    viewModel.folders.collect {
                        updateMetadataBar(
                            binding.etNoteContent.text?.toString().orEmpty(),
                            viewModel.currentNote.value?.updatedAtUtc ?: System.currentTimeMillis()
                        )
                    }
                }
            }
        }
    }

    private fun populateNoteUI(note: Note) {
        isUserTyping = false
        if (!hasPopulatedInitialUi) {
            if (!hasRestoredInstanceState ||
                (binding.etNoteTitle.text.isNullOrEmpty() && binding.etNoteContent.text.isNullOrEmpty())
            ) {
                binding.etNoteTitle.setText(note.title)
                binding.etNoteContent.setText(note.content)
            }
            editHistoryManager.initHistory(binding.etNoteContent.text?.toString().orEmpty())
            hasPopulatedInitialUi = true
            if (!hasRestoredInstanceState && note.localId == 0L && note.content.isEmpty()) {
                binding.root.post {
                    when (intent.getStringExtra("creation")) {
                        Creation.TASKS.name -> {
                            binding.etNoteContent.requestFocus()
                            binding.btnFormatChecklist.performClick()
                        }
                        Creation.TABLE.name -> binding.btnQuantityTable.performClick()
                    }
                }
            }
        }

        isPinned = note.isPinned
        isFavorite = note.isFavorite
        isArchived = note.isArchived
        isDeletedNote = note.isDeleted
        selectedFolderGlobalId = note.folderGlobalId

        binding.etNoteTitle.isEnabled = !isDeletedNote
        binding.etNoteContent.isEnabled = !isDeletedNote
        binding.ivInlinePin.visibility = if (isDeletedNote || isArchived) View.GONE else View.VISIBLE

        updatePinIcon()
        updateMetadataBar(binding.etNoteContent.text?.toString().orEmpty(), note.updatedAtUtc)
        isUserTyping = true

        if (isPreviewMode) {
            applyPreviewUiState(renderNow = true)
        } else {
            applyPreviewUiState(renderNow = false)
        }
        triggerScrollThumbOnOpen?.invoke()
    }

    private fun updateMetadataBar(content: String, timestamp: Long = System.currentTimeMillis()) {
        val dateStr = UiFormatUtils.formatEditorMetadataDate(timestamp)
        val words = MarkdownTextUtils.countWords(content)
        val folderName = getFolderName(selectedFolderGlobalId).takeIf { it.isNotBlank() }
        binding.tvEditorDate.text = UiFormatUtils.formatMetadataBanner(dateStr, words, folderName)
    }

    private fun getFolderName(folderGlobalId: String?): String {
        if (folderGlobalId.isNullOrBlank()) return ""
        return viewModel.folders.value.firstOrNull { it.globalId == folderGlobalId }?.name ?: ""
    }

    private fun updatePinIcon() {
        if (isPinned) {
            binding.ivInlinePin.setImageResource(R.drawable.ic_pin)
            binding.ivInlinePin.setColorFilter(ContextCompat.getColor(this, R.color.brand_amber))
        } else {
            binding.ivInlinePin.setImageResource(R.drawable.ic_pin_outline)
            binding.ivInlinePin.setColorFilter(ContextCompat.getColor(this, R.color.text_hint))
        }
    }

    private fun togglePinState() {
        if (isArchived || isDeletedNote) {
            Toast.makeText(this, "Archived or trashed notes cannot be pinned", Toast.LENGTH_SHORT).show()
            return
        }
        isPinned = !isPinned
        updatePinIcon()
        viewModel.togglePin(
            binding.etNoteTitle.text.toString(),
            binding.etNoteContent.text.toString()
        )
    }

    private fun applyPreviewUiState(renderNow: Boolean) {
        if (isPreviewMode) {
            hideKeyboard()
            binding.etNoteContent.visibility = View.GONE
            binding.layoutPreviewContainer.visibility = View.VISIBLE
            binding.bottomToolbar.visibility = View.GONE
            binding.btnToggleMode.text = getString(R.string.edit_label)
            binding.btnToggleMode.setIconResource(R.drawable.ic_edit)
            if (renderNow) renderMarkdownPreview()
        } else {
            renderPreviewJob?.cancel()
            binding.layoutPreviewContainer.visibility = View.GONE
            binding.etNoteContent.visibility = View.VISIBLE
            binding.bottomToolbar.visibility = if (isDeletedNote) View.GONE else View.VISIBLE
            binding.btnToggleMode.text = getString(R.string.preview_label)
            binding.btnToggleMode.setIconResource(R.drawable.ic_eye)
            clearPreviewSearchHighlights()
        }
    }

    private fun togglePreviewMode() {
        isPreviewMode = !isPreviewMode
        applyPreviewUiState(renderNow = isPreviewMode)
        if (!isPreviewMode && !isDeletedNote) {
            binding.etNoteContent.requestFocus()
        }
        ViewCompat.requestApplyInsets(binding.editorRoot)
        triggerScrollThumbOnOpen?.invoke()
    }

    private fun renderMarkdownPreview() {
        renderPreviewJob?.cancel()
        val content = binding.etNoteContent.text?.toString().orEmpty()
        val currentRev = viewModel.documentRevision.value
        val isNight = UiFormatUtils.isNightMode(this)
        val segments = MarkdownTableHelper.parseSegments(content)
        val hasComplexBlocks = segments.any { it is MarkdownSegment.Table || it is MarkdownSegment.Image }

        while (binding.layoutPreviewContainer.childCount > 1) {
            binding.layoutPreviewContainer.removeViewAt(1)
        }

        if (!hasComplexBlocks) {
            binding.tvNoteRendered.visibility = View.VISIBLE
            renderPreviewJob = lifecycleScope.launch {
                val spanned = markdownEngine.parseMarkdownAsync(content, isNight)
                if (currentRev >= renderedRevision) {
                    renderedRevision = currentRev
                    markdownEngine.markwonFor(isNight).setParsedMarkdown(binding.tvNoteRendered, spanned)
                    attachPreviewCheckboxTouchListener(binding.tvNoteRendered, 0)
                    if (binding.layoutSearchBar.visibility == View.VISIBLE) {
                        performSearchInNote(binding.etSearchQuery.text?.toString().orEmpty(), moveSelection = false)
                    }
                }
            }
        } else {
            binding.tvNoteRendered.visibility = View.GONE
            val screenWidth = resources.displayMetrics.widthPixels.coerceAtLeast(512)
            val proseColor = ContextCompat.getColor(this, R.color.text_primary)
            val engine = markdownEngine.markwonFor(isNight)

            renderPreviewJob = lifecycleScope.launch {
                val (parsedProse, decodedImages) = withContext(Dispatchers.Default) {
                    val proseMap = mutableMapOf<Int, Spanned>()
                    val imgMap = mutableMapOf<Int, Bitmap>()
                    segments.forEachIndexed { idx, seg ->
                        when (seg) {
                            is MarkdownSegment.Prose -> {
                                if (seg.text.isNotBlank() || segments.size == 1) {
                                    proseMap[idx] = engine.toMarkdown(seg.text)
                                }
                            }
                            is MarkdownSegment.Image -> {
                                MarkdownTableHelper.decodeSampledBitmap(
                                    this@NoteEditorActivity, seg.uriString, screenWidth
                                )?.let { imgMap[idx] = it }
                            }
                            is MarkdownSegment.Table -> Unit
                        }
                    }
                    proseMap to imgMap
                }

                while (binding.layoutPreviewContainer.childCount > 1) {
                    binding.layoutPreviewContainer.removeViewAt(1)
                }
                renderedRevision = currentRev
                MarkdownTableHelper.renderSegmentsIntoContainer(
                    context = this@NoteEditorActivity,
                    container = binding.layoutPreviewContainer,
                    segments = segments,
                    preParsedProse = parsedProse,
                    preDecodedImages = decodedImages,
                    markwon = engine,
                    isNight = isNight,
                    isPrint = false,
                    textColor = proseColor,
                    imageDecodeWidth = screenWidth
                ) { tv, checkboxOffset ->
                    attachPreviewCheckboxTouchListener(tv, checkboxOffset)
                }
                if (binding.layoutSearchBar.visibility == View.VISIBLE) {
                    performSearchInNote(binding.etSearchQuery.text?.toString().orEmpty(), moveSelection = false)
                }
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachPreviewCheckboxTouchListener(tv: TextView, checkboxOffset: Int) {
        var downX = 0f
        var downY = 0f

        tv.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    downY = event.y
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val dx = event.x - downX
                    val dy = event.y - downY
                    val distance = Math.hypot(dx.toDouble(), dy.toDouble())
                    val touchSlop = ViewConfiguration.get(tv.context).scaledTouchSlop

                    if (distance < touchSlop) {
                        val x = event.x.toInt() - tv.totalPaddingLeft + tv.scrollX
                        val y = event.y.toInt() - tv.totalPaddingTop + tv.scrollY
                        val layout = tv.layout
                        if (layout != null) {
                            val line = layout.getLineForVertical(y)
                            val lineStart = layout.getLineStart(line)
                            val lineEnd = layout.getLineEnd(line)

                            val spanned = tv.text as? Spanned
                            if (spanned != null) {
                                val offset = layout.getOffsetForHorizontal(line, x.toFloat())
                                val urlSpans = spanned.getSpans(offset, offset, URLSpan::class.java)
                                if (urlSpans.isNullOrEmpty()) {
                                    if (!isDeletedNote) {
                                        val lineTaskSpans = spanned.getSpans(lineStart, lineEnd, TaskListSpan::class.java)
                                        if (!lineTaskSpans.isNullOrEmpty()) {
                                            val allTaskSpans = spanned.getSpans(0, spanned.length, TaskListSpan::class.java)
                                                .sortedBy { spanned.getSpanStart(it) }
                                            val targetSpan = lineTaskSpans.minByOrNull { spanned.getSpanStart(it) }!!
                                            val localIndex = allTaskSpans.indexOf(targetSpan)

                                            if (localIndex >= 0) {
                                                val currentText = binding.etNoteContent.text.toString()
                                                val targetIndex = checkboxOffset + localIndex
                                                val updated = MarkdownEngine.toggleTaskItem(currentText, targetIndex)
                                                if (updated != currentText) {
                                                    val savedScrollY = binding.scrollView.scrollY
                                                    editHistoryManager.commitImmediateSnapshot()
                                                    isUserTyping = false
                                                    binding.etNoteContent.setText(updated)
                                                    isUserTyping = true
                                                    editHistoryManager.commitImmediateSnapshot()
                                                    val title = binding.etNoteTitle.text.toString()
                                                    viewModel.onContentChanged(title, updated)
                                                    updateMetadataBar(updated)
                                                    renderMarkdownPreview()
                                                    binding.scrollView.post {
                                                        binding.scrollView.scrollY = savedScrollY
                                                    }
                                                    return@setOnTouchListener true
                                                }
                                            }
                                        }
                                    }
                                } else {
                                    urlSpans.first().onClick(tv)
                                    return@setOnTouchListener true
                                }
                            }
                        }
                    }
                    v.performClick()
                    false
                }
                MotionEvent.ACTION_CANCEL -> false
                else -> false
            }
        }
    }

    private fun isEditingBlocked(): Boolean {
        return isPreviewMode || isDeletedNote ||
            (binding.layoutSearchBar.visibility == View.VISIBLE && binding.etSearchQuery.hasFocus())
    }

    private fun insertHorizontalDivider() {
        if (isEditingBlocked()) return
        editHistoryManager.commitImmediateSnapshot()
        val text = binding.etNoteContent.text ?: return
        val pos = binding.etNoteContent.selectionStart.coerceIn(0, text.length)
        val divider = "\n---\n"
        text.insert(pos, divider)
        binding.etNoteContent.setSelection((pos + divider.length).coerceAtMost(text.length))
        editHistoryManager.commitImmediateSnapshot()
    }

    private fun setupSlashCommandPopup() {
        val commands = mutableListOf(
            SlashCommand("H1 Title", "Big section heading", "#", "# "),
            SlashCommand("H2 Subtitle", "Medium subsection heading", "##", "## "),
            SlashCommand("To-do Checkbox", "Interactive task checklist item", "[ ]", "- [ ] "),
            SlashCommand("Bullet List", "Unordered bulleted point", "•", "- "),
            SlashCommand("Numbered List", "Ordered list item", "1.", "1. "),
            SlashCommand("Insert Image", "Pick photo from gallery", "IMG", "", ""),
            SlashCommand("Code Block", "Fenced code block", "</>", "```\n", "\n```"),
            SlashCommand("Quote", "Blockquote / excerpt", "”", "> "),
            SlashCommand("Divider", "Insert horizontal divider line", "---", "\n---\n")
        )
        if (aiApiKey.isNotBlank()) {
            commands.add(SlashCommand("AI Summarize", "Summarize note with AI", "AI", "", ""))
            commands.add(SlashCommand("AI Fix Grammar", "Clean grammar and tone with AI", "AI", "", ""))
            commands.add(SlashCommand("AI Format Markdown", "Format as clean Markdown", "AI", "", ""))
        }

        slashPopup?.dismiss()
        val popup = ListPopupWindow(this).apply {
            anchorView = binding.bottomToolbar
            isModal = false
            setBackgroundDrawable(ContextCompat.getDrawable(this@NoteEditorActivity, R.drawable.bg_m3_popup_surface))
            width = (240 * resources.displayMetrics.density).toInt()
            height = ListPopupWindow.WRAP_CONTENT

            val adapter = object : BaseAdapter() {
                override fun getCount(): Int = commands.size
                override fun getItem(position: Int): Any = commands[position]
                override fun getItemId(position: Int): Long = position.toLong()
                override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                    val view = convertView ?: layoutInflater.inflate(R.layout.item_slash_command, parent, false)
                    val item = commands[position]
                    view.findViewById<TextView>(R.id.tvCommandBadge).text = item.badge
                    view.findViewById<TextView>(R.id.tvCommandTitle).text = item.title
                    view.findViewById<TextView>(R.id.tvCommandSubtitle).text = item.subtitle
                    return view
                }
            }

            setAdapter(adapter)
            setOnItemClickListener { _, _, position, _ ->
                applySlashCommand(commands[position])
                dismiss()
            }
        }
        slashPopup = popup
    }

    private fun applySlashCommand(cmd: SlashCommand) {
        val text = binding.etNoteContent.text ?: return
        val pos = binding.etNoteContent.selectionStart
        if (pos > 0 && text.length >= pos && text[pos - 1] == '/') {
            editHistoryManager.commitImmediateSnapshot()
            text.delete(pos - 1, pos)
            when (cmd.title) {
                "Insert Image" -> launchImagePicker()
                "AI Summarize" -> executeAiAction(AiAction.SUMMARIZE)
                "AI Fix Grammar" -> executeAiAction(AiAction.FIX_GRAMMAR)
                "AI Format Markdown" -> executeAiAction(AiAction.FORMAT_MARKDOWN)
                else -> {
                    val replacement = "${cmd.prefix}${cmd.suffix}"
                    text.insert(pos - 1, replacement)
                    binding.etNoteContent.setSelection(pos - 1 + cmd.prefix.length)
                    editHistoryManager.commitImmediateSnapshot()
                }
            }
        }
    }

    private fun insertImageFromUri(uri: Uri) {
        lifecycleScope.launch(Dispatchers.IO) {
            var targetFile: File? = null
            try {
                val mimeType = contentResolver.getType(uri)
                val ext = mimeType?.let { MimeTypeMap.getSingleton().getExtensionFromMimeType(it) }
                    ?.takeIf { it.isNotBlank() } ?: "jpg"
                val imagesDir = File(filesDir, "images").apply { mkdirs() }
                val imageFile = File(imagesDir, "img_${System.currentTimeMillis()}.$ext")
                targetFile = imageFile

                val input = contentResolver.openInputStream(uri)
                    ?: throw IllegalStateException("Cannot open selected image")
                input.use { stream ->
                    FileOutputStream(imageFile).use { output ->
                        stream.copyTo(output)
                    }
                }
                if (!imageFile.exists() || imageFile.length() == 0L) {
                    imageFile.delete()
                    throw IllegalStateException("Empty image file")
                }

                withContext(Dispatchers.Main) {
                    editHistoryManager.commitImmediateSnapshot()
                    val markdown = "\n![image](file://${imageFile.absolutePath})\n"
                    val start = binding.etNoteContent.selectionStart.coerceIn(0, binding.etNoteContent.length())
                    binding.etNoteContent.text?.insert(start, markdown)
                    binding.etNoteContent.setSelection((start + markdown.length).coerceAtMost(binding.etNoteContent.length()))
                    editHistoryManager.commitImmediateSnapshot()
                }
            } catch (e: Exception) {
                targetFile?.delete()
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@NoteEditorActivity, "Failed to import image: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun applyFormatting(prefix: String, suffix: String, defaultPlaceholder: String = "") {
        if (isEditingBlocked()) return
        val start = binding.etNoteContent.selectionStart
        val end = binding.etNoteContent.selectionEnd
        val text = binding.etNoteContent.text ?: return

        editHistoryManager.commitImmediateSnapshot()
        if (start >= 0 && end >= 0 && start != end) {
            val min = Math.min(start, end)
            val max = Math.max(start, end)
            val selected = text.subSequence(min, max).toString()
            val replacement = "$prefix$selected$suffix"
            text.replace(min, max, replacement)
            binding.etNoteContent.setSelection(min + prefix.length, min + prefix.length + selected.length)
        } else {
            val pos = start.coerceIn(0, text.length)
            val insertText = "$prefix$defaultPlaceholder$suffix"
            text.insert(pos, insertText)
            binding.etNoteContent.setSelection(pos + prefix.length, pos + prefix.length + defaultPlaceholder.length)
        }
        editHistoryManager.commitImmediateSnapshot()
    }

    private fun applyLinkFormatting() {
        if (isEditingBlocked()) return
        val start = binding.etNoteContent.selectionStart
        val end = binding.etNoteContent.selectionEnd
        val text = binding.etNoteContent.text ?: return

        editHistoryManager.commitImmediateSnapshot()
        if (start >= 0 && end >= 0 && start != end) {
            val min = Math.min(start, end)
            val max = Math.max(start, end)
            val selected = text.subSequence(min, max).toString()
            val replacement = "[$selected](url)"
            text.replace(min, max, replacement)
            val urlStart = min + selected.length + 3
            binding.etNoteContent.setSelection(urlStart, urlStart + 3)
        } else {
            val pos = start.coerceIn(0, text.length)
            val snippet = "[text](url)"
            text.insert(pos, snippet)
            binding.etNoteContent.setSelection(pos + 1, pos + 5)
        }
        editHistoryManager.commitImmediateSnapshot()
    }

    private fun applyCodeFormatting() {
        if (isEditingBlocked()) return
        val start = binding.etNoteContent.selectionStart
        val end = binding.etNoteContent.selectionEnd
        val text = binding.etNoteContent.text ?: return

        editHistoryManager.commitImmediateSnapshot()
        val min = Math.min(start.coerceAtLeast(0), end.coerceAtLeast(0)).coerceAtMost(text.length)
        val max = Math.max(start.coerceAtLeast(0), end.coerceAtLeast(0)).coerceAtMost(text.length)
        val insertion = MarkdownTextUtils.buildCodeFormattingReplacement(text, min, max)
        text.replace(min, max, insertion.replacement)
        binding.etNoteContent.setSelection(
            (min + insertion.cursorStartOffset).coerceIn(0, text.length),
            (min + insertion.cursorEndOffset).coerceIn(0, text.length)
        )
        editHistoryManager.commitImmediateSnapshot()
    }

    private fun applyLinePrefix(linePrefix: String) {
        if (isEditingBlocked()) return
        val text = binding.etNoteContent.text ?: return
        val rawStart = binding.etNoteContent.selectionStart.coerceIn(0, text.length)
        val rawEnd = binding.etNoteContent.selectionEnd.coerceIn(0, text.length)
        val selMin = Math.min(rawStart, rawEnd)
        val selMax = Math.max(rawStart, rawEnd)

        val blockStart = if (selMin <= 0) 0 else text.lastIndexOf('\n', selMin - 1).let { if (it == -1) 0 else it + 1 }
        val blockEnd = text.indexOf('\n', selMax).let { if (it == -1) text.length else it }
        val blockLenBefore = blockEnd - blockStart

        val replaced = MarkdownTextUtils.transformBlockLinePrefix(text, blockStart, blockEnd, linePrefix)
        editHistoryManager.commitImmediateSnapshot()
        text.replace(blockStart, blockEnd, replaced)
        if (selMin == selMax) {
            val delta = replaced.length - blockLenBefore
            binding.etNoteContent.setSelection((selMin + delta).coerceIn(blockStart, blockStart + replaced.length))
        } else {
            binding.etNoteContent.setSelection(blockStart, blockStart + replaced.length)
        }
        editHistoryManager.commitImmediateSnapshot()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.isCtrlPressed) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_B -> {
                    if (!isEditingBlocked()) applyFormatting("**", "**")
                    return true
                }
                KeyEvent.KEYCODE_I -> {
                    if (!isEditingBlocked()) applyFormatting("*", "*")
                    return true
                }
                KeyEvent.KEYCODE_Z -> {
                    if (!isEditingBlocked()) {
                        if (event.isShiftPressed) editHistoryManager.redo() else editHistoryManager.undo()
                    }
                    return true
                }
                KeyEvent.KEYCODE_Y -> {
                    if (!isEditingBlocked()) editHistoryManager.redo()
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun openShareSheet() {
        val title = binding.etNoteTitle.text.toString()
        val content = binding.etNoteContent.text.toString()
        val updatedAt = viewModel.currentNote.value?.updatedAtUtc ?: System.currentTimeMillis()
        val folderName = getFolderName(selectedFolderGlobalId).takeIf { it.isNotBlank() }
        val sheet = ShareBottomSheet.newInstance(title, content, updatedAt, folderName)
        sheet.show(supportFragmentManager, "ShareBottomSheet")
    }

    private data class OverflowMenuItem(
        val id: Int,
        val title: CharSequence,
        val isDestructive: Boolean = false
    )

    private fun showOverflowMenu() {
        val density = resources.displayMetrics.density
        // Keep attachments are available from the note menu.

        val items = mutableListOf(OverflowMenuItem(1, "Найти в заметке"))
        // SOLCards – only share a selected audio file from the private media directory.
        val audioFiles = Regex("""(?m)^Аудио Keep · (keep_[0-9a-f-]{36}\.[a-z0-9]{2,5})\r?$""")
            .findAll(binding.etNoteContent.text.toString())
            .map { File(filesDir, "images/" + it.groupValues[1]) }
            .filter { it.isFile }.distinct().toList()
        if (audioFiles.isNotEmpty()) items.add(OverflowMenuItem(12, "Аудио Google Keep"))
        if (isDeletedNote) {
            items.add(OverflowMenuItem(10, "Восстановить заметку"))
            items.add(OverflowMenuItem(11, "Удалить навсегда", isDestructive = true))
        } else {
            if (!isArchived) {
                items.add(OverflowMenuItem(2, if (isPinned) "Открепить" else "Закрепить"))
            }
            items.add(OverflowMenuItem(3, if (isFavorite) "Убрать из избранного" else "Добавить в избранное"))
            items.add(OverflowMenuItem(4, "Переместить в папку"))
            items.add(OverflowMenuItem(8, "На главный экран"))
            if (aiApiKey.isNotBlank()) {
                items.add(OverflowMenuItem(9, "ИИ-ассистент"))
            }
            items.add(OverflowMenuItem(5, if (isArchived) "Вернуть из архива" else "В архив"))
            items.add(OverflowMenuItem(6, "Настройки"))
            items.add(OverflowMenuItem(7, "Удалить заметку", isDestructive = true))
        }

        activeOverflowPopup?.dismiss()
        val listPopup = ListPopupWindow(this).apply {
            anchorView = binding.btnOverflowMenu
            setDropDownGravity(Gravity.END)
            width = (220 * density).toInt()
            isModal = true
            setBackgroundDrawable(ContextCompat.getDrawable(this@NoteEditorActivity, R.drawable.bg_m3_popup_surface))
        }
        activeOverflowPopup = listPopup

        val adapter = object : BaseAdapter() {
            override fun getCount(): Int = items.size
            override fun getItem(position: Int): OverflowMenuItem = items[position]
            override fun getItemId(position: Int): Long = items[position].id.toLong()

            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val item = items[position]
                val textView = (convertView as? TextView) ?: TextView(this@NoteEditorActivity).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        (48 * density).toInt()
                    )
                    gravity = Gravity.CENTER_VERTICAL or Gravity.START
                    val padH = (16 * density).toInt()
                    setPadding(padH, 0, padH, 0)
                    textSize = 14f
                    val typedValue = android.util.TypedValue()
                    theme.resolveAttribute(android.R.attr.selectableItemBackground, typedValue, true)
                    setBackgroundResource(typedValue.resourceId)
                }
                textView.text = item.title
                textView.setTextColor(
                    if (item.isDestructive) Color.parseColor("#FF453A")
                    else ContextCompat.getColor(this@NoteEditorActivity, R.color.text_primary)
                )
                return textView
            }
        }

        listPopup.setAdapter(adapter)
        listPopup.setOnItemClickListener { _, _, position, _ ->
            val item = items[position]
            listPopup.dismiss()
            val title = binding.etNoteTitle.text.toString()
            val content = binding.etNoteContent.text.toString()
            when (item.id) {
                1 -> {
                    binding.layoutSearchBar.visibility = View.VISIBLE
                    binding.etSearchQuery.requestFocus()
                }
                12 -> {
                    val options = audioFiles.indices.map { "Запись " + (it+1) }.toTypedArray()
                    AlertDialog.Builder(this).setTitle("Аудио Google Keep").setItems(options) { _, index ->
                        val file = audioFiles[index]
                        val uri = androidx.core.content.FileProvider.getUriForFile(this, packageName + ".fileprovider", file)
                        try {
                            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "audio/*")
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                        } catch (_: android.content.ActivityNotFoundException) {
                            Toast.makeText(this, "Не найден аудиоплеер", Toast.LENGTH_SHORT).show()
                        }
                    }.show()
                }
                2 -> togglePinState()
                3 -> {
                    isFavorite = !isFavorite
                    viewModel.toggleFavorite(title, content)
                }
                4 -> showMoveToFolderDialog(title, content)
                8 -> pinToHomeScreen()
                9 -> showAiAssistantMenu()
                5 -> {
                    val targetArchive = !isArchived
                    isFinishingExplicitly = true
                    viewModel.archiveNote(title, content, archive = targetArchive) {
                        val msg = if (targetArchive) "Note archived" else "Restored from archive"
                        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                        finish()
                    }
                }
                6 -> startActivity(Intent(this, SettingsActivity::class.java))
                7 -> {
                    isFinishingExplicitly = true
                    viewModel.moveToTrash {
                        Toast.makeText(this, "Note moved to trash", Toast.LENGTH_SHORT).show()
                        finish()
                    }
                }
                10 -> {
                    isDeletedNote = false
                    viewModel.restoreFromTrash {
                        Toast.makeText(this, "Note restored", Toast.LENGTH_SHORT).show()
                        recreate()
                    }
                }
                11 -> {
                    isFinishingExplicitly = true
                    viewModel.permanentlyDelete {
                        Toast.makeText(this, "Note deleted permanently", Toast.LENGTH_SHORT).show()
                        finish()
                    }
                }
            }
        }
        listPopup.show()
    }

    private fun pinToHomeScreen() {
        if (ShortcutManagerCompat.isRequestPinShortcutSupported(this)) {
            val currentNote = viewModel.currentNote.value
            val title = binding.etNoteTitle.text.toString().ifBlank { "Untitled Note" }
            val shortcutIntent = Intent(this, MainActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                putExtra(EXTRA_GLOBAL_ID, currentNote?.globalId)
                putExtra(EXTRA_NOTE_ID, currentNote?.localId ?: 0L)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val icon = IconCompat.createWithResource(this, R.drawable.ic_app_icon)
            val shortcutId = "note_${currentNote?.globalId ?: System.currentTimeMillis()}"
            val pinShortcutInfo = ShortcutInfoCompat.Builder(this, shortcutId)
                .setShortLabel(title.take(25))
                .setLongLabel(title)
                .setIcon(icon)
                .setIntent(shortcutIntent)
                .build()
            val pinned = ShortcutManagerCompat.requestPinShortcut(this, pinShortcutInfo, null)
            if (pinned) {
                Toast.makeText(this, "Shortcut pinned to Home screen", Toast.LENGTH_SHORT).show()
            }
        } else {
            Toast.makeText(this, "Home screen shortcuts not supported on this launcher", Toast.LENGTH_SHORT).show()
        }
    }

    private enum class AiAction {
        SUMMARIZE, FIX_GRAMMAR, FORMAT_MARKDOWN
    }

    private fun showAiAssistantMenu() {
        val options = arrayOf("Summarize Note", "Fix Grammar & Tone", "Format as Clean Markdown")
        activeDialog?.dismiss()
        activeDialog = MaterialAlertDialogBuilder(this)
            .setTitle("AI Assistant ($aiModel)")
            .setItems(options) { _, which ->
                val action = when (which) {
                    0 -> AiAction.SUMMARIZE
                    1 -> AiAction.FIX_GRAMMAR
                    else -> AiAction.FORMAT_MARKDOWN
                }
                executeAiAction(action)
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun executeAiAction(action: AiAction) {
        val start = binding.etNoteContent.selectionStart
        val end = binding.etNoteContent.selectionEnd
        val text = binding.etNoteContent.text.toString()
        val isSelection = (start in 0 until end)
        val targetText = if (isSelection) text.substring(start, end).trim() else text.trim()

        if (targetText.isBlank()) {
            Toast.makeText(this, "No content for AI to process", Toast.LENGTH_SHORT).show()
            return
        }

        val endpointUrl = if (aiEndpoint.isBlank()) "https://api.openai.com/v1/chat/completions" else aiEndpoint
        val progressDialog = MaterialAlertDialogBuilder(this)
            .setTitle("ИИ-ассистент")
            .setMessage("Processing with $aiModel...")
            .setCancelable(false)
            .create()
        activeDialog?.dismiss()
        activeDialog = progressDialog
        progressDialog.show()

        lifecycleScope.launch(Dispatchers.IO) {
            var conn: HttpURLConnection? = null
            try {
                val systemPrompt = when (action) {
                    AiAction.SUMMARIZE -> "You are a concise executive assistant. Provide a clear, bulleted summary of the following text in markdown. Output only the summary."
                    AiAction.FIX_GRAMMAR -> "Fix any grammar, spelling, punctuation, and tone issues in the following text while preserving its original meaning and markdown formatting. Output only the corrected text."
                    AiAction.FORMAT_MARKDOWN -> "Structure and format the following notes cleanly using standard Markdown headings, lists, and bold text. Output only the formatted markdown."
                }

                val url = URL(endpointUrl)
                conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 15000
                    readTimeout = 30000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("Authorization", "Bearer $aiApiKey")
                }
                activeAiConnection = conn

                val requestBody = JSONObject().apply {
                    put("model", if (aiModel.isBlank()) "gpt-4o-mini" else aiModel)
                    val messages = JSONArray().apply {
                        put(JSONObject().put("role", "system").put("content", systemPrompt))
                        put(JSONObject().put("role", "user").put("content", targetText))
                    }
                    put("messages", messages)
                    put("temperature", 0.3)
                }

                conn.outputStream.use { os ->
                    os.write(requestBody.toString().toByteArray(Charsets.UTF_8))
                }

                val responseCode = conn.responseCode
                if (responseCode in 200..299) {
                    val responseStr = conn.inputStream.bufferedReader().use { it.readText() }
                    val responseJson = JSONObject(responseStr)
                    val choices = responseJson.optJSONArray("choices")
                    val resultText = choices?.optJSONObject(0)?.optJSONObject("message")?.optString("content") ?: ""

                    withContext(Dispatchers.Main) {
                        if (!isFinishing && !isDestroyed) {
                            progressDialog.dismiss()
                            showAiResultDialog(action, resultText, isSelection, start, end)
                        }
                    }
                } else {
                    val errStr = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: "HTTP $responseCode"
                    withContext(Dispatchers.Main) {
                        if (!isFinishing && !isDestroyed) {
                            progressDialog.dismiss()
                            Toast.makeText(this@NoteEditorActivity, "AI request failed ($responseCode): $errStr", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    if (!isFinishing && !isDestroyed) {
                        progressDialog.dismiss()
                        Toast.makeText(this@NoteEditorActivity, "AI error: ${e.message}", Toast.LENGTH_SHORT).show()
                    }
                }
            } finally {
                activeAiConnection = null
                conn?.disconnect()
            }
        }
    }

    private fun showAiResultDialog(
        action: AiAction,
        resultText: String,
        isSelection: Boolean,
        selStart: Int,
        selEnd: Int
    ) {
        val dialogBinding = com.lightnotes.app.databinding.DialogAiResultBinding.inflate(layoutInflater)
        dialogBinding.tvAiDialogTitle.text = when (action) {
            AiAction.SUMMARIZE -> "AI Summary"
            AiAction.FIX_GRAMMAR -> "Grammar & Tone"
            AiAction.FORMAT_MARKDOWN -> "Clean Markdown"
        }
        val modelLabel = aiModel.ifBlank { "gpt-4o-mini" }
        val scopeLabel = if (isSelection) "Selection" else "Full Note"
        dialogBinding.tvAiDialogSubtitle.text = "$modelLabel • $scopeLabel"
        dialogBinding.tvAiResultBody.text = resultText
        dialogBinding.btnAiReplace.text = if (isSelection) "Replace Selection" else "Replace Note"

        val maxScrollHeight = (resources.displayMetrics.heightPixels * 0.50f).toInt()
        val scrollLp = dialogBinding.cardAiOutputContainer.layoutParams as? androidx.constraintlayout.widget.ConstraintLayout.LayoutParams
        if (scrollLp != null) {
            scrollLp.matchConstraintMaxHeight = maxScrollHeight
            dialogBinding.cardAiOutputContainer.layoutParams = scrollLp
        }

        val dialog = MaterialAlertDialogBuilder(this)
            .setView(dialogBinding.root)
            .create()
        activeDialog?.dismiss()
        activeDialog = dialog

        dialogBinding.btnAiClose.setOnClickListener { dialog.dismiss() }

        dialogBinding.btnAiCopy.setOnClickListener {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("AI Result", resultText))
            Toast.makeText(this, "Copied to clipboard", Toast.LENGTH_SHORT).show()
            dialog.dismiss()
        }

        dialogBinding.btnAiReplace.setOnClickListener {
            editHistoryManager.commitImmediateSnapshot()
            val len = binding.etNoteContent.length()
            if (isSelection && selStart in 0..len && selEnd in selStart..len) {
                binding.etNoteContent.text?.replace(selStart, selEnd, resultText)
            } else {
                binding.etNoteContent.setText(resultText)
            }
            editHistoryManager.commitImmediateSnapshot()
            Toast.makeText(this, "Content updated", Toast.LENGTH_SHORT).show()
            dialog.dismiss()
        }

        dialogBinding.btnAiAppend.setOnClickListener {
            editHistoryManager.commitImmediateSnapshot()
            val wrappedOutput = "\n---\n$resultText\n---\n"
            val current = binding.etNoteContent.text?.toString().orEmpty()
            val updated = "$current$wrappedOutput"
            binding.etNoteContent.setText(updated)
            binding.etNoteContent.setSelection(updated.length)
            editHistoryManager.commitImmediateSnapshot()
            Toast.makeText(this, "Appended to note", Toast.LENGTH_SHORT).show()
            dialog.dismiss()
        }

        dialog.show()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        val maxDialogWidth = (520 * resources.displayMetrics.density).toInt()
        val targetWidth = minOf((resources.displayMetrics.widthPixels * 0.92f).toInt(), maxDialogWidth)
        dialog.window?.setLayout(targetWidth, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    private fun showMoveToFolderDialog(title: String, content: String) {
        val folders = viewModel.folders.value
        val folderNames = mutableListOf("No Folder (Root)")
        folderNames.addAll(folders.map { it.name })

        activeDialog?.dismiss()
        activeDialog = AlertDialog.Builder(this)
            .setTitle("Move to Folder")
            .setItems(folderNames.toTypedArray()) { _, which ->
                val selectedId = if (which == 0) null else folders[which - 1].globalId
                selectedFolderGlobalId = selectedId
                updateMetadataBar(content)
                viewModel.setFolder(selectedId, title, content)
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun clearPreviewSearchHighlights() {
        val count = binding.layoutPreviewContainer.childCount
        for (i in 0 until count) {
            val child = binding.layoutPreviewContainer.getChildAt(i) as? TextView ?: continue
            val spannable = child.text as? android.text.Spannable ?: continue
            val spans = spannable.getSpans(0, spannable.length, BackgroundColorSpan::class.java)
            for (span in spans) {
                spannable.removeSpan(span)
            }
        }
    }

    private fun performSearchInNote(query: String, moveSelection: Boolean = true) {
        searchMatches.clear()
        currentSearchIndex = -1
        clearPreviewSearchHighlights()

        if (query.isBlank()) {
            binding.tvSearchMatches.text = ""
            return
        }

        // Title matches (searchable in both Edit & Preview mode)
        val titleText = binding.etNoteTitle.text?.toString().orEmpty()
        var idx = titleText.indexOf(query, 0, ignoreCase = true)
        while (idx >= 0) {
            searchMatches.add(SearchMatch(inTitle = true, viewIndex = -1, start = idx, end = idx + query.length))
            idx = titleText.indexOf(query, idx + query.length, ignoreCase = true)
        }

        if (isPreviewMode) {
            val highlightColor = ContextCompat.getColor(this, R.color.brand_amber_ripple)
            for (vIdx in 0 until binding.layoutPreviewContainer.childCount) {
                val tv = binding.layoutPreviewContainer.getChildAt(vIdx) as? TextView ?: continue
                if (tv.visibility != View.VISIBLE) continue
                val text = tv.text?.toString().orEmpty()
                val ssb = (tv.text as? android.text.Spannable) ?: SpannableStringBuilder(tv.text ?: "").also { tv.text = it }
                var pIdx = text.indexOf(query, 0, ignoreCase = true)
                while (pIdx >= 0) {
                    val end = (pIdx + query.length).coerceAtMost(ssb.length)
                    ssb.setSpan(BackgroundColorSpan(highlightColor), pIdx, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    searchMatches.add(SearchMatch(inTitle = false, viewIndex = vIdx, start = pIdx, end = end))
                    pIdx = text.indexOf(query, pIdx + query.length, ignoreCase = true)
                }
            }
        } else {
            val bodyText = binding.etNoteContent.text?.toString().orEmpty()
            var bIdx = bodyText.indexOf(query, 0, ignoreCase = true)
            while (bIdx >= 0) {
                searchMatches.add(SearchMatch(inTitle = false, viewIndex = -1, start = bIdx, end = bIdx + query.length))
                bIdx = bodyText.indexOf(query, bIdx + query.length, ignoreCase = true)
            }
        }

        if (searchMatches.isNotEmpty()) {
            if (moveSelection) {
                navigateSearchMatch(1)
            } else {
                currentSearchIndex = 0
                binding.tvSearchMatches.text = "1/${searchMatches.size}"
            }
        } else {
            binding.tvSearchMatches.text = "0/0"
        }
    }

    private fun navigateSearchMatch(direction: Int) {
        if (searchMatches.isEmpty()) return
        currentSearchIndex = (currentSearchIndex + direction).let {
            if (it < 0) searchMatches.size - 1
            else if (it >= searchMatches.size) 0
            else it
        }
        val match = searchMatches[currentSearchIndex]
        binding.tvSearchMatches.text = "${currentSearchIndex + 1}/${searchMatches.size}"

        if (match.inTitle) {
            val len = binding.etNoteTitle.length()
            val s = match.start.coerceIn(0, len)
            val e = match.end.coerceIn(s, len)
            binding.etNoteTitle.requestFocus()
            binding.etNoteTitle.setSelection(s, e)
            binding.scrollView.smoothScrollTo(0, 0)
        } else if (isPreviewMode && match.viewIndex >= 0) {
            val tv = binding.layoutPreviewContainer.getChildAt(match.viewIndex) as? TextView ?: return
            val layout = tv.layout
            if (layout != null && match.start <= tv.text.length) {
                val line = layout.getLineForOffset(match.start)
                scrollSearchMatchIntoView(tv, layout.getLineTop(line))
            }
        } else {
            val len = binding.etNoteContent.length()
            val s = match.start.coerceIn(0, len)
            val e = match.end.coerceIn(s, len)
            binding.etNoteContent.requestFocus()
            binding.etNoteContent.setSelection(s, e)
            binding.etNoteContent.layout?.let { layout ->
                val line = layout.getLineForOffset(s)
                scrollSearchMatchIntoView(binding.etNoteContent, layout.getLineTop(line))
            }
        }
    }

    private fun scrollSearchMatchIntoView(targetView: View, lineTop: Int) {
        val rect = Rect(0, lineTop, 0, (lineTop + 1).coerceAtLeast(1))
        binding.scrollView.offsetDescendantRectToMyCoords(targetView, rect)
        val topMarginPx = (24 * resources.displayMetrics.density).toInt()
        binding.scrollView.smoothScrollTo(0, (rect.top - topMarginPx).coerceAtLeast(0))
    }

    private fun hideKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(binding.root.windowToken, 0)
    }

    private fun saveAndClose() {
        if (isFinishingExplicitly) return
        isFinishingExplicitly = true
        val title = binding.etNoteTitle.text.toString()
        val content = binding.etNoteContent.text.toString()
        lifecycleScope.launch {
            viewModel.flushSync(title, content)
            finish()
        }
    }

    override fun onPause() {
        super.onPause()
        if (!isFinishingExplicitly && !isDeletedNote) {
            val title = binding.etNoteTitle.text.toString()
            val content = binding.etNoteContent.text.toString()
            lifecycleScope.launch {
                viewModel.flushSync(title, content)
            }
        }
    }

    override fun onDestroy() {
        renderPreviewJob?.cancel()
        activeAiConnection?.disconnect()
        activeAiConnection = null
        activeDialog?.dismiss()
        activeDialog = null
        activeOverflowPopup?.dismiss()
        activeOverflowPopup = null
        slashPopup?.dismiss()
        slashPopup = null
        editHistoryManager.detach()
        binding.tvNoteRendered.setOnTouchListener(null)
        binding.tvNoteRendered.text = null
        while (binding.layoutPreviewContainer.childCount > 1) {
            binding.layoutPreviewContainer.removeViewAt(1)
        }
        searchMatches.clear()
        hideKeyboard()
        super.onDestroy()
    }
}

