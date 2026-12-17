package com.wihub.tv.ui

import android.Manifest
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.Editable
import android.text.TextWatcher
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.PathInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.doOnNextLayout
import androidx.recyclerview.widget.RecyclerView
import com.wihub.tv.R
import com.wihub.tv.billing.BillingManager
import com.wihub.tv.catalog.CatalogCacheManager
import com.wihub.tv.catalog.AddonCatalogClient
import com.wihub.tv.catalog.SearchResultRanker
import com.wihub.tv.data.AppRepository
import com.wihub.tv.data.InstalledApp
import com.wihub.tv.data.WatchProgressDatabase
import com.wihub.tv.data.WiHubConfigStore
import com.wihub.tv.iptv.IptvRepository
import com.wihub.tv.player.PlayerActivity
import com.wihub.tv.telemetry.SearchSessionAuditTracker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray

class SearchActivity : WiHubBaseActivity() {

    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val addonClient = AddonCatalogClient()
    private lateinit var iptvRepo: IptvRepository
    private lateinit var appRepo: AppRepository
    private lateinit var configStore: WiHubConfigStore

    private lateinit var searchAcrylicBlurView: ImageView
    private lateinit var searchContentContainer: View
    private lateinit var searchSidebar: View
    private lateinit var searchBrandWordmark: View
    private lateinit var sidebarLabels: List<View>
    private lateinit var searchSideSearch: View
    private lateinit var searchSideHome: View
    private lateinit var searchSideMovies: View
    private lateinit var searchSideSeries: View
    private lateinit var searchSideLive: View
    private lateinit var searchSideProfile: View
    private lateinit var mediaActions: MediaActionsOverlay
    private lateinit var inlineTrailers: InlineTrailerController

    private lateinit var btnVoiceSearch: ImageButton
    private lateinit var searchInput: EditText
    private lateinit var btnClearSearch: ImageButton
    private lateinit var btnRunSearch: TextView
    private lateinit var searchHistorySection: View
    private lateinit var searchContextTitle: TextView
    private lateinit var btnClearHistory: TextView
    private lateinit var searchHistoryRecycler: RecyclerView
    private lateinit var searchStatus: TextView
    private lateinit var searchResultsScroll: HomeScrollView
    private lateinit var liveHeader: TextView
    private lateinit var liveRecycler: RecyclerView
    private lateinit var mediaHeader: TextView
    private lateinit var mediaRecycler: RecyclerView
    private lateinit var appsHeader: TextView
    private lateinit var appsRecycler: RecyclerView

    private lateinit var historyAdapter: SuggestionAdapter
    private lateinit var liveAdapter: LiveChannelAdapter
    private lateinit var mediaAdapter: PosterCatalogAdapter
    private lateinit var appsAdapter: AppsAdapter
    private var searchJob: Job? = null
    private var cachedSessionApps: List<InstalledApp>? = null
    private var cachedRecentHistory: List<String> = emptyList()
    private var suppressNextTextWatcher: Boolean = false

    private var isSidebarExpanded: Boolean = false
    private var sidebarWidthAnimator: ValueAnimator? = null
    private var lastSidebarReturnSlot: SearchFocusSlot? = null

    private data class SearchFocusSlot(
        val row: SearchRow,
        val adapterPosition: Int = 0,
        val preferClearHistory: Boolean = false
    )

    private var speechRecognizer: SpeechRecognizer? = null
    private var isListeningVoice: Boolean = false
    private var micPulseAnimator: AnimatorSet? = null
    private val defaultSearchHint = "Buscar filmes, séries, canais ao vivo ou apps..."
    private val searchAudit = SearchSessionAuditTracker()
    private var pendingInputMode: String = SearchSessionAuditTracker.MODE_TEXT

    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            startInlineVoiceListening()
        } else {
            Toast.makeText(
                this,
                "Permissão de microfone negada. Autorize para pesquisar por voz no controle.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private val voiceFallbackLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val spoken = result.data
                ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()
            if (spoken.isNotBlank()) {
                pendingInputMode = SearchSessionAuditTracker.MODE_VOICE_SYSTEM
                suppressNextTextWatcher = true
                animateVoiceTextIntoInput(spoken)
                suppressNextTextWatcher = false
                runGlobalSearch(immediate = true, saveToHistory = true)
            } else {
                searchAudit.recordAsrError(SearchSessionAuditTracker.MODE_VOICE_SYSTEM, "no_match")
            }
        } else if (result.resultCode != Activity.RESULT_CANCELED) {
            val errCode = when (result.resultCode) {
                RecognizerIntent.RESULT_AUDIO_ERROR -> "audio_error"
                RecognizerIntent.RESULT_CLIENT_ERROR -> "client_error"
                RecognizerIntent.RESULT_NETWORK_ERROR -> "network_error"
                RecognizerIntent.RESULT_NO_MATCH -> "no_match"
                RecognizerIntent.RESULT_SERVER_ERROR -> "server_error"
                else -> "system_error_${result.resultCode}"
            }
            searchAudit.recordAsrError(SearchSessionAuditTracker.MODE_VOICE_SYSTEM, errCode)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_search)

        iptvRepo = IptvRepository(this)
        appRepo = AppRepository(this)
        configStore = WiHubConfigStore(this)

        inlineTrailers = InlineTrailerController(this, uiScope)
        bindViews()
        setupSidebar()
        loadTrendingSuggestions()
    }

    override fun onResume() {
        super.onResume()
        if (::mediaAdapter.isInitialized) {
            uiScope.launch {
                WatchProgressDatabase.withDb {
                    WatchProgressDatabase.getInstance(this@SearchActivity).refreshLibraryMemoryCache()
                }
                if (!isFinishing && !isDestroyed) {
                    mediaAdapter.refreshBadgesOnly()
                }
            }
        }
    }

    override fun onPause() {
        inlineTrailers.releaseAll()
        super.onPause()
    }

    override fun onStop() {
        searchAudit.flushPendingAsAbandoned()
        super.onStop()
    }

    override fun onDestroy() {
        if (::searchResultsScroll.isInitialized) {
            searchResultsScroll.cancelScrollAnimation()
        }
        inlineTrailers.releaseAll()
        stopInlineVoiceListening()
        speechRecognizer?.destroy()
        speechRecognizer = null
        sidebarWidthAnimator?.cancel()
        searchJob?.cancel()
        uiScope.cancel()
        super.onDestroy()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (::mediaActions.isInitialized && mediaActions.handleKeyEvent(event)) return true
        if (event.action == KeyEvent.ACTION_DOWN) {
            val focused = currentFocus

            // 1. Dentro da sidebar lateral
            if (focused != null && isDescendantOf(focused, searchSidebar)) {
                if (event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT || event.keyCode == KeyEvent.KEYCODE_BACK) {
                    setSidebarExpanded(false)
                    restoreFocusSlotOrInput(lastSidebarReturnSlot)
                    return true
                }
                return super.dispatchKeyEvent(event)
            }

            // 2. Navegação vertical determinística sobre fileiras visíveis e não vazias.
            // Sempre consome DPAD_UP/DPAD_DOWN para travar nas pontas e nunca vazar para a sidebar.
            if (event.keyCode == KeyEvent.KEYCODE_DPAD_UP || event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (focused == null) {
                    searchInput.requestFocus()
                    return true
                }

                // Caso interno do bloco de Histórico: descer de "Limpar histórico" entra nos chips do histórico
                if (focused === btnClearHistory && event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN &&
                    searchHistorySection.visibility == View.VISIBLE && historyAdapter.itemCount > 0
                ) {
                    focusItemInRecycler(
                        searchHistoryRecycler,
                        targetCenterX = TvFocusRows.viewCenterXInWindow(btnClearHistory)
                    )
                    return true
                }

                val currentRow = currentSearchRow(focused)
                if (currentRow == null) {
                    searchInput.requestFocus()
                    return true
                }

                val visibleRows = visibleSearchRows()
                val direction = if (event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN) 1 else -1
                val nextRow = TvFocusRows.resolveNextSearchRow(visibleRows, currentRow, direction)
                if (nextRow == null || nextRow == currentRow) {
                    return true // trava na 1ª ou na última fileira visível
                }

                val targetX = TvFocusRows.viewCenterXInWindow(focused)
                if (currentRow == SearchRow.TOP_BAR && nextRow != SearchRow.TOP_BAR) {
                    hideSoftKeyboard()
                }
                if (focused === btnRunSearch && nextRow == SearchRow.HISTORY &&
                    btnClearHistory.visibility == View.VISIBLE
                ) {
                    searchResultsScroll.animateScrollToY(0, 220L)
                    btnClearHistory.requestFocus()
                    return true
                }

                focusSearchRow(nextRow, targetCenterX = targetX)
                return true
            }

            // 3. Navegação horizontal determinística nas fileiras e barra superior
            if (focused != null) {
                if (focused === btnClearHistory) {
                    when (event.keyCode) {
                        KeyEvent.KEYCODE_DPAD_LEFT -> {
                            val chip = TvFocusRows.bestVisibleChildByX(searchHistoryRecycler, Int.MAX_VALUE)
                            if (chip != null) {
                                chip.requestFocus()
                            } else {
                                lastSidebarReturnSlot = SearchFocusSlot(SearchRow.HISTORY, preferClearHistory = true)
                                searchSideSearch.requestFocus()
                            }
                            return true
                        }
                        KeyEvent.KEYCODE_DPAD_RIGHT -> return true
                    }
                }

                if (focused === btnRunSearch && event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    return true
                }

                if (focused === btnVoiceSearch && event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                    hideSoftKeyboard()
                    lastSidebarReturnSlot = SearchFocusSlot(SearchRow.TOP_BAR)
                    searchSideSearch.requestFocus()
                    return true
                }

                val hostRv = findContainingSearchRecycler(focused)
                if (hostRv != null &&
                    (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT || event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)
                ) {
                    val pos = TvFocusRows.safeAdapterPosition(hostRv, focused)
                    if (pos == RecyclerView.NO_POSITION) {
                        return true // ignora tecla durante atualização assíncrona do adapter
                    }
                    val count = hostRv.adapter?.itemCount ?: 0
                    if (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT && pos <= 0) {
                        lastSidebarReturnSlot = captureCurrentFocusSlot()
                        searchSideSearch.requestFocus()
                        return true
                    }
                    if (event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && pos >= count - 1) {
                        if (hostRv === searchHistoryRecycler && btnClearHistory.visibility == View.VISIBLE) {
                            btnClearHistory.requestFocus()
                        }
                        return true
                    }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun searchRecyclers(): List<RecyclerView> =
        listOf(searchHistoryRecycler, mediaRecycler, liveRecycler, appsRecycler)

    private fun findContainingSearchRecycler(view: View): RecyclerView? {
        for (rv in searchRecyclers()) {
            if (isDescendantOf(view, rv)) return rv
        }
        return null
    }

    private fun visibleSearchRows(): List<SearchRow> = buildList {
        add(SearchRow.TOP_BAR)
        if (searchHistorySection.visibility == View.VISIBLE && historyAdapter.itemCount > 0) {
            add(SearchRow.HISTORY)
        }
        if (mediaRecycler.visibility == View.VISIBLE && mediaAdapter.itemCount > 0) {
            add(SearchRow.MEDIA)
        }
        if (liveRecycler.visibility == View.VISIBLE && liveAdapter.itemCount > 0) {
            add(SearchRow.LIVE)
        }
        if (appsRecycler.visibility == View.VISIBLE && appsAdapter.itemCount > 0) {
            add(SearchRow.APPS)
        }
    }

    private fun currentSearchRow(focused: View): SearchRow? = when {
        focused === btnVoiceSearch ||
            focused === searchInput ||
            focused === btnClearSearch ||
            focused === btnRunSearch -> SearchRow.TOP_BAR
        focused === btnClearHistory || isDescendantOf(focused, searchHistoryRecycler) -> SearchRow.HISTORY
        isDescendantOf(focused, mediaRecycler) -> SearchRow.MEDIA
        isDescendantOf(focused, liveRecycler) -> SearchRow.LIVE
        isDescendantOf(focused, appsRecycler) -> SearchRow.APPS
        else -> null
    }

    private fun captureCurrentFocusSlot(): SearchFocusSlot? {
        val focused = currentFocus ?: return null
        if (isDescendantOf(focused, searchSidebar)) return null
        val row = currentSearchRow(focused) ?: return null
        if (focused === btnClearHistory) {
            return SearchFocusSlot(SearchRow.HISTORY, adapterPosition = 0, preferClearHistory = true)
        }
        val rv = findContainingSearchRecycler(focused)
        val pos = if (rv != null) {
            TvFocusRows.safeAdapterPosition(rv, focused).coerceAtLeast(0)
        } else {
            0
        }
        return SearchFocusSlot(row = row, adapterPosition = pos)
    }

    private fun focusSearchRow(
        row: SearchRow,
        targetCenterX: Int,
        preferredAdapterPosition: Int = -1
    ) {
        when (row) {
            SearchRow.TOP_BAR -> {
                searchResultsScroll.animateScrollToY(0, 220L)
                focusTopBarByX(targetCenterX)
            }
            SearchRow.HISTORY -> {
                searchResultsScroll.animateScrollToY(0, 220L)
                focusItemInRecycler(searchHistoryRecycler, targetCenterX, preferredAdapterPosition)
            }
            SearchRow.SUGGESTIONS -> {
                searchResultsScroll.animateScrollToY(0, 220L)
                focusItemInRecycler(searchHistoryRecycler, targetCenterX, preferredAdapterPosition)
            }
            SearchRow.MEDIA -> {
                scrollResultsToHeader(mediaHeader)
                focusItemInRecycler(mediaRecycler, targetCenterX, preferredAdapterPosition)
            }
            SearchRow.LIVE -> {
                scrollResultsToHeader(liveHeader)
                focusItemInRecycler(liveRecycler, targetCenterX, preferredAdapterPosition)
            }
            SearchRow.APPS -> {
                scrollResultsToHeader(appsHeader)
                focusItemInRecycler(appsRecycler, targetCenterX, preferredAdapterPosition)
            }
        }
    }

    private fun focusTopBarByX(targetCenterX: Int) {
        if (targetCenterX < 0) {
            searchInput.requestFocus()
            return
        }
        val controls = buildList<View> {
            add(btnVoiceSearch)
            add(searchInput)
            if (btnClearSearch.visibility == View.VISIBLE) add(btnClearSearch)
            add(btnRunSearch)
        }
        val candidates = controls.mapIndexed { idx, view ->
            VisibleCandidate(
                index = idx,
                centerX = TvFocusRows.viewCenterXInWindow(view),
                completelyVisible = view.visibility == View.VISIBLE && view.width > 0
            )
        }
        val bestIdx = TvFocusRows.selectBestVisibleIndex(candidates, targetCenterX)
        (if (bestIdx != null) controls[bestIdx] else searchInput).requestFocus()
    }

    private fun scrollResultsToHeader(header: View) {
        val perform = {
            if (!isFinishing && !isDestroyed && header.visibility == View.VISIBLE) {
                val topPaddingPx = (8f * resources.displayMetrics.density).toInt()
                val targetY = (header.top - topPaddingPx).coerceAtLeast(0)
                searchResultsScroll.animateScrollToY(targetY, durationMs = 260L)
            }
        }
        if (header.isLayoutRequested) {
            header.doOnNextLayout { perform() }
        } else {
            perform()
        }
    }

    private fun focusItemInRecycler(
        rv: RecyclerView,
        targetCenterX: Int,
        preferredAdapterPosition: Int = -1
    ): Boolean {
        val count = rv.adapter?.itemCount ?: 0
        if (count <= 0 || rv.visibility != View.VISIBLE) return false

        if (preferredAdapterPosition >= 0) {
            val clamped = preferredAdapterPosition.coerceIn(0, count - 1)
            val existing = rv.findViewHolderForAdapterPosition(clamped)?.itemView
            if (existing != null && existing.isAttachedToWindow && existing.visibility == View.VISIBLE && existing.hasFocusable()) {
                existing.requestFocus()
                return true
            }
            rv.scrollToPosition(clamped)
            rv.post {
                if (isFinishing || isDestroyed || rv.visibility != View.VISIBLE) return@post
                val target = rv.findViewHolderForAdapterPosition(clamped)?.itemView
                    ?: TvFocusRows.bestVisibleChildByX(rv, targetCenterX)
                target?.requestFocus()
            }
            return true
        }

        val immediate = TvFocusRows.bestVisibleChildByX(rv, targetCenterX)
        if (immediate != null) {
            immediate.requestFocus()
            return true
        }
        rv.post {
            if (isFinishing || isDestroyed || rv.visibility != View.VISIBLE) return@post
            TvFocusRows.bestVisibleChildByX(rv, targetCenterX)?.requestFocus()
        }
        return true
    }

    private fun restoreFocusSlotOrInput(slot: SearchFocusSlot?) {
        val visible = visibleSearchRows()
        if (slot != null && slot.row in visible) {
            if (slot.row == SearchRow.HISTORY && slot.preferClearHistory && btnClearHistory.visibility == View.VISIBLE) {
                btnClearHistory.requestFocus()
                return
            }
            if (slot.row == SearchRow.TOP_BAR) {
                searchInput.requestFocus()
                return
            }
            focusSearchRow(slot.row, targetCenterX = -1, preferredAdapterPosition = slot.adapterPosition)
            return
        }
        searchInput.requestFocus()
    }

    private fun restoreFocusIfLostAfterUpdate(previousSlot: SearchFocusSlot?) {
        searchResultsScroll.post {
            if (isFinishing || isDestroyed) return@post
            if (::mediaActions.isInitialized && mediaActions.isVisible) return@post

            val current = currentFocus
            val inSidebar = current != null && isDescendantOf(current, searchSidebar)
            // Se o usuário já estava na sidebar intencionalmente, não rouba o foco dela.
            if (previousSlot == null && inSidebar) return@post

            val currentRow = current?.let { currentSearchRow(it) }
            val focusHealthy = current != null &&
                current.isAttachedToWindow &&
                current.isShown &&
                current !== searchResultsScroll &&
                !inSidebar &&
                currentRow != null &&
                currentRow in visibleSearchRows()

            if (!focusHealthy) {
                restoreFocusSlotOrInput(previousSlot)
            }
        }
    }

    private fun isDescendantOf(child: View, ancestor: View): Boolean {
        var cur: View? = child
        while (cur != null) {
            if (cur === ancestor) return true
            cur = cur.parent as? View
        }
        return false
    }

    private fun bindViews() {
        searchAcrylicBlurView = findViewById(R.id.searchAcrylicBlurView)
        AcrylicBackdrop.cachedAcrylicBitmap?.let { searchAcrylicBlurView.setImageBitmap(it) }

        searchContentContainer = findViewById(R.id.searchContentContainer)
        searchSidebar = findViewById(R.id.searchSidebar)
        searchBrandWordmark = findViewById(R.id.searchBrandWordmark)
        searchSideSearch = findViewById(R.id.searchSideSearch)
        searchSideHome = findViewById(R.id.searchSideHome)
        searchSideMovies = findViewById(R.id.searchSideMovies)
        searchSideSeries = findViewById(R.id.searchSideSeries)
        searchSideLive = findViewById(R.id.searchSideLive)
        searchSideProfile = findViewById(R.id.searchSideProfile)
        searchSideSearch.isSelected = true
        sidebarLabels = listOf(
            findViewById(R.id.searchSideLabelSearch),
            findViewById(R.id.searchSideLabelHome),
            findViewById(R.id.searchSideLabelMovies),
            findViewById(R.id.searchSideLabelSeries),
            findViewById(R.id.searchSideLabelLive),
            findViewById(R.id.searchSideLabelProfile)
        )
        WatchProgressDatabase.ensureLibraryCacheLoadedAsync(this) {
            if (!isFinishing && !isDestroyed) mediaAdapter.refreshBadgesOnly()
        }
        mediaActions = MediaActionsOverlay(
            activity = this,
            hostRoot = findViewById(R.id.searchRoot),
            watchDb = WatchProgressDatabase.getInstance(this),
            onLibraryChanged = { mediaAdapter.refreshBadgesOnly() }
        )

        btnVoiceSearch = findViewById(R.id.btnVoiceSearch)
        searchInput = findViewById(R.id.searchInput)
        btnClearSearch = findViewById(R.id.btnClearSearch)
        btnRunSearch = findViewById(R.id.btnRunSearch)
        searchHistorySection = findViewById(R.id.searchHistorySection)
        searchContextTitle = findViewById(R.id.searchContextTitle)
        btnClearHistory = findViewById(R.id.btnClearHistory)
        searchHistoryRecycler = findViewById(R.id.searchHistoryRecycler)
        searchStatus = findViewById(R.id.searchStatus)
        searchResultsScroll = findViewById(R.id.searchResultsScroll)
        liveHeader = findViewById(R.id.searchLiveHeader)
        liveRecycler = findViewById(R.id.searchLiveRecycler)
        mediaHeader = findViewById(R.id.searchMediaHeader)
        mediaRecycler = findViewById(R.id.searchMediaRecycler)
        appsHeader = findViewById(R.id.searchAppsHeader)
        appsRecycler = findViewById(R.id.searchAppsRecycler)

        FocusAnimator.attach(btnVoiceSearch, 1.08f)
        FocusAnimator.attach(btnRunSearch, 1.04f)
        FocusAnimator.attach(btnClearSearch, 1.08f)
        FocusAnimator.attach(btnClearHistory, 1.04f)

        btnVoiceSearch.setOnClickListener { startVoiceRecognition() }

        historyAdapter = SuggestionAdapter(emptyList()) { term ->
            hideSoftKeyboard()
            pendingInputMode = SearchSessionAuditTracker.MODE_TEXT
            suppressNextTextWatcher = true
            searchInput.setText(term)
            searchInput.setSelection(term.length)
            suppressNextTextWatcher = false
            btnClearSearch.visibility = View.VISIBLE
            updateContextChipsForQuery(term)
            runGlobalSearch(immediate = true, saveToHistory = true)
        }
        searchHistoryRecycler.layoutManager = AlignedTvLinearLayoutManager(this)
        searchHistoryRecycler.itemAnimator = null
        searchHistoryRecycler.adapter = historyAdapter
        refreshSearchHistoryUi()

        btnClearHistory.setOnClickListener {
            SearchHistoryStore.clear(this)
            cachedRecentHistory = emptyList()
            refreshSearchHistoryUi()
            searchInput.requestFocus()
            Toast.makeText(this, "Histórico de pesquisa limpo.", Toast.LENGTH_SHORT).show()
        }

        mediaAdapter = PosterCatalogAdapter(
            onClick = { summary ->
                inlineTrailers.releaseAll()
                saveCurrentQueryToHistoryIfNeeded()
                searchAudit.onResultClicked(if (summary.type == "series") "series" else "movie")
                MediaDetailActivity.launch(this, summary, originSurface = "search")
            },
            onLongClick = { summary, anchor ->
                inlineTrailers.cancelAllPreviews(immediate = true)
                mediaActions.showForMedia(summary, anchor)
            },
            onCardClick = { summary, cardView ->
                saveCurrentQueryToHistoryIfNeeded()
                val playing = inlineTrailers.handOffActiveTrailerForFullscreen(cardView, summary)
                if (playing != null) {
                    searchAudit.onResultClicked("trailer")
                    PlayerActivity.launchTrailer(
                        context = this,
                        summary = playing.item,
                        trailer = playing.trailer,
                        startPositionMs = playing.positionMs,
                        handoffPlayer = playing.livePlayer
                    )
                } else {
                    inlineTrailers.releaseAll()
                    searchAudit.onResultClicked(if (summary.type == "series") "series" else "movie")
                    MediaDetailActivity.launch(this, summary, originSurface = "search")
                }
            },
            onCardFocusChanged = { summary, cardView, hasFocus ->
                if (hasFocus) {
                    if (!mediaActions.isVisible) {
                        inlineTrailers.onPosterCardFocused(cardView, mediaRecycler, summary)
                    }
                } else {
                    inlineTrailers.onPosterCardUnfocused(cardView)
                }
            }
        )
        mediaRecycler.layoutManager = AlignedTvLinearLayoutManager(this)
        mediaRecycler.itemAnimator = null
        mediaRecycler.setHasFixedSize(true)
        mediaRecycler.adapter = mediaAdapter

        liveAdapter = LiveChannelAdapter(
            matchParentWidth = false,
            onChannelClick = { list, index ->
                saveCurrentQueryToHistoryIfNeeded()
                searchAudit.onResultClicked("live")
                PlayerActivity.launch(this, list, index)
            }
        )
        liveRecycler.layoutManager = AlignedTvLinearLayoutManager(this)
        liveRecycler.itemAnimator = null
        liveRecycler.adapter = liveAdapter

        appsAdapter = AppsAdapter { app ->
            saveCurrentQueryToHistoryIfNeeded()
            searchAudit.onResultClicked("app")
            runCatching { startActivity(app.launchIntent) }
        }
        appsRecycler.layoutManager = AlignedTvLinearLayoutManager(this)
        appsRecycler.itemAnimator = null
        appsRecycler.adapter = appsAdapter

        btnRunSearch.setOnClickListener {
            hideSoftKeyboard()
            runGlobalSearch(immediate = true, saveToHistory = true)
        }
        btnClearSearch.setOnClickListener {
            hideSoftKeyboard()
            searchAudit.flushPendingAsAbandoned()
            pendingInputMode = SearchSessionAuditTracker.MODE_TEXT
            searchInput.setText("")
            searchInput.requestFocus()
            loadTrendingSuggestions()
        }

        // Never open the soft keyboard automatically on D-Pad focus; open ONLY on explicit click/OK on input.
        searchInput.showSoftInputOnFocus = false
        searchInput.setOnClickListener { showSoftKeyboard() }
        searchInput.setOnKeyListener { _, keyCode, event ->
            val isOk = keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER
            if (isOk && event.action == KeyEvent.ACTION_UP) {
                showSoftKeyboard()
                return@setOnKeyListener true
            }
            false
        }

        searchInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                hideSoftKeyboard()
                runGlobalSearch(immediate = true, saveToHistory = true)
                true
            } else false
        }

        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (suppressNextTextWatcher) return
                pendingInputMode = SearchSessionAuditTracker.MODE_TEXT
                val text = s?.toString()?.trim().orEmpty()
                btnClearSearch.visibility = if (text.isNotEmpty()) View.VISIBLE else View.GONE
                updateContextChipsForQuery(text)
                if (text.length >= 2) {
                    runGlobalSearch(immediate = false, saveToHistory = false)
                } else if (text.isEmpty()) {
                    loadTrendingSuggestions()
                }
            }
        })

        searchInput.requestFocus()
    }

    private fun showSoftKeyboard() {
        searchInput.requestFocus()
        searchInput.setSelection(searchInput.text?.length ?: 0)
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.showSoftInput(searchInput, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun hideSoftKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(searchInput.windowToken, 0)
    }

    private fun startVoiceRecognition() {
        hideSoftKeyboard()
        if (isListeningVoice) {
            stopInlineVoiceListening()
            return
        }

        // On Android TV / Google TV (Katniss), launching the system RECOGNIZE_SPEECH activity
        // is the only path that wakes and routes the Bluetooth TV remote's microphone reliably.
        val systemVoiceIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "pt-BR")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "pt-BR")
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Fale no microfone do controle...")
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
        }
        if (systemVoiceIntent.resolveActivity(packageManager) != null) {
            val launched = runCatching {
                voiceFallbackLauncher.launch(systemVoiceIntent)
                true
            }.getOrDefault(false)
            if (launched) return
        }

        // Fallback for AOSP TV boxes without a system voice search activity
        val hasMic = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasMic) {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        startInlineVoiceListening()
    }

    private fun startInlineVoiceListening() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            // Fallback to system recognizer intent only if no inline RecognitionService exists
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "pt-BR")
                putExtra(RecognizerIntent.EXTRA_PROMPT, "Fale no microfone do controle...")
            }
            runCatching { voiceFallbackLauncher.launch(intent) }.onFailure {
                Toast.makeText(this, "Serviço de voz não disponível nesta TV.", Toast.LENGTH_SHORT).show()
            }
            return
        }

        stopInlineVoiceListening()
        speechRecognizer?.destroy()
        val recognizer = SpeechRecognizer.createSpeechRecognizer(this)
        speechRecognizer = recognizer

        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                isListeningVoice = true
                searchInput.setText("")
                searchInput.hint = "Ouvindo... fale no controle"
                startMicPulseAnimation()
            }

            override fun onBeginningOfSpeech() = Unit

            override fun onRmsChanged(rmsdB: Float) {
                if (!isListeningVoice) return
                val boost = (rmsdB.coerceIn(0f, 10f) / 55f)
                btnVoiceSearch.scaleX = 1.06f + boost
                btnVoiceSearch.scaleY = 1.06f + boost
            }

            override fun onBufferReceived(buffer: ByteArray?) = Unit

            override fun onEndOfSpeech() {
                searchInput.hint = "Processando voz..."
            }

            override fun onError(error: Int) {
                stopInlineVoiceListening()
                val errLabel = when (error) {
                    SpeechRecognizer.ERROR_AUDIO -> "audio"
                    SpeechRecognizer.ERROR_CLIENT -> "client"
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "insufficient_permissions"
                    SpeechRecognizer.ERROR_NETWORK -> "network"
                    SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "network_timeout"
                    SpeechRecognizer.ERROR_NO_MATCH -> "no_match"
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "recognizer_busy"
                    SpeechRecognizer.ERROR_SERVER -> "server"
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "speech_timeout"
                    else -> "error_$error"
                }
                searchAudit.recordAsrError(SearchSessionAuditTracker.MODE_VOICE_INLINE, errLabel)
                when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH,
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                        searchInput.hint = "Não ouvi nada · tente novamente"
                    }
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    }
                    else -> {
                        searchInput.hint = defaultSearchHint
                        Toast.makeText(
                            this@SearchActivity,
                            "Não foi possível captar áudio do microfone. Tente novamente.",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }

            override fun onResults(results: Bundle?) {
                stopInlineVoiceListening()
                val spoken = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                    .orEmpty()
                if (spoken.isNotBlank()) {
                    pendingInputMode = SearchSessionAuditTracker.MODE_VOICE_INLINE
                    suppressNextTextWatcher = true
                    animateVoiceTextIntoInput(spoken)
                    suppressNextTextWatcher = false
                    runGlobalSearch(immediate = true, saveToHistory = true)
                } else {
                    searchAudit.recordAsrError(SearchSessionAuditTracker.MODE_VOICE_INLINE, "no_match")
                }
            }

            override fun onPartialResults(partialResults: Bundle?) {
                val partial = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                    .orEmpty()
                if (partial.isNotBlank()) {
                    animateVoiceTextIntoInput(partial)
                }
            }

            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })

        val listenIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "pt-BR")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
        }
        isListeningVoice = true
        searchInput.hint = "Ouvindo... fale no controle"
        startMicPulseAnimation()
        runCatching { recognizer.startListening(listenIntent) }.onFailure {
            stopInlineVoiceListening()
            Toast.makeText(this, "Não foi possível iniciar o microfone.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun stopInlineVoiceListening() {
        isListeningVoice = false
        runCatching { speechRecognizer?.stopListening() }
        stopMicPulseAnimation()
        searchInput.hint = defaultSearchHint
    }

    private fun startMicPulseAnimation() {
        stopMicPulseAnimation()
        btnVoiceSearch.setBackgroundResource(R.drawable.voice_btn_listening_bg)
        val sx = ObjectAnimator.ofFloat(btnVoiceSearch, View.SCALE_X, 1.0f, 1.15f).apply {
            duration = 560L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = AccelerateDecelerateInterpolator()
        }
        val sy = ObjectAnimator.ofFloat(btnVoiceSearch, View.SCALE_Y, 1.0f, 1.15f).apply {
            duration = 560L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = AccelerateDecelerateInterpolator()
        }
        micPulseAnimator = AnimatorSet().apply {
            playTogether(sx, sy)
            start()
        }
    }

    private fun stopMicPulseAnimation() {
        micPulseAnimator?.cancel()
        micPulseAnimator = null
        btnVoiceSearch.setBackgroundResource(R.drawable.voice_btn_bg)
        btnVoiceSearch.scaleX = if (btnVoiceSearch.hasFocus()) 1.08f else 1.0f
        btnVoiceSearch.scaleY = if (btnVoiceSearch.hasFocus()) 1.08f else 1.0f
    }

    private fun animateVoiceTextIntoInput(text: String) {
        if (searchInput.text?.toString() == text) return
        searchInput.alpha = 0.55f
        searchInput.setText(text)
        searchInput.setSelection(text.length)
        searchInput.animate().alpha(1f).setDuration(180L).start()
    }

    private fun saveCurrentQueryToHistoryIfNeeded() {
        val q = searchInput.text?.toString()?.trim().orEmpty()
        if (q.length >= 2) {
            SearchHistoryStore.add(this, q)
            refreshSearchHistoryUi()
        }
    }

    private fun refreshSearchHistoryUi() {
        uiScope.launch {
            val history = withContext(Dispatchers.IO) { SearchHistoryStore.load(this@SearchActivity) }
            if (isFinishing || isDestroyed) return@launch
            cachedRecentHistory = history
            val currentQuery = searchInput.text?.toString()?.trim().orEmpty()
            if (currentQuery.isEmpty()) {
                updateContextChipsForQuery("")
            }
        }
    }

    /**
     * Unified context bar below the search input:
     * - When input is empty: shows "Pesquisas recentes" + "Limpar histórico" button.
     * - When typing (1+ chars): morphs into live "Sugestões" autocomplete chips populated
     *   immediately from local catalog/app caches and refined with remote result titles.
     */
    private fun updateContextChipsForQuery(query: String, remoteTitles: List<String> = emptyList()) {
        val clean = query.trim()
        val prevSlot = captureCurrentFocusSlot()
        if (clean.isEmpty()) {
            searchContextTitle.text = "Pesquisas recentes"
            val hasHistory = cachedRecentHistory.isNotEmpty()
            btnClearHistory.visibility = if (hasHistory) View.VISIBLE else View.GONE
            historyAdapter.submit(cachedRecentHistory)
            searchHistorySection.visibility = if (hasHistory) View.VISIBLE else View.GONE
        } else {
            searchContextTitle.text = "Sugestões"
            btnClearHistory.visibility = View.GONE
            val localPool = buildList {
                addAll(CatalogCacheManager.getLocalTitleSuggestions(clean, limit = 16))
                addAll(cachedRecentHistory)
                cachedSessionApps?.forEach { add(it.label) }
            }
            val suggestions = SearchResultRanker.buildAutocompleteSuggestions(
                query = clean,
                localTitles = localPool,
                remoteTitles = remoteTitles,
                limit = 8
            )
            historyAdapter.submit(suggestions)
            searchHistorySection.visibility = if (suggestions.isNotEmpty()) View.VISIBLE else View.GONE
        }
        restoreFocusIfLostAfterUpdate(prevSlot)
    }

    private fun setupSidebar() {
        val items = listOf(
            searchSideSearch, searchSideHome, searchSideMovies, searchSideSeries, searchSideLive, searchSideProfile
        )
        items.forEach { v ->
            v.setOnFocusChangeListener { _, _ ->
                setSidebarExpanded(items.any { it.hasFocus() })
            }
        }

        searchSideSearch.setOnClickListener {
            setSidebarExpanded(false)
            searchInput.requestFocus()
        }
        searchSideHome.setOnClickListener { finish() }
        searchSideMovies.setOnClickListener {
            if (!BillingManager.ensureStreamingAccess(this)) return@setOnClickListener
            CatalogActivity.launch(this, CatalogActivity.TYPE_MOVIE)
            finish()
        }
        searchSideSeries.setOnClickListener {
            if (!BillingManager.ensureStreamingAccess(this)) return@setOnClickListener
            CatalogActivity.launch(this, CatalogActivity.TYPE_SERIES)
            finish()
        }
        searchSideLive.setOnClickListener {
            if (!BillingManager.ensureStreamingAccess(this)) return@setOnClickListener
            startActivity(Intent(this, LiveGuideActivity::class.java))
            finish()
        }
        searchSideProfile.setOnClickListener {
            UserAreaActivity.launch(this)
            finish()
        }
    }

    private fun setSidebarExpanded(expanded: Boolean) {
        if (isSidebarExpanded == expanded) return
        isSidebarExpanded = expanded

        val density = resources.displayMetrics.density
        sidebarWidthAnimator = SidebarAnimator.animate(
            sidebar = searchSidebar,
            contentToShift = searchContentContainer,
            expanded = expanded,
            collapsedDp = 76f,
            expandedDp = 212f,
            previousAnimator = sidebarWidthAnimator
        )

        if (expanded) {
            searchBrandWordmark.visibility = View.VISIBLE
            searchBrandWordmark.animate().alpha(1f).translationX(0f).setDuration(200L).start()
        } else {
            searchBrandWordmark.animate().alpha(0f).translationX(-8f * density).setDuration(150L)
                .withEndAction {
                    if (!isSidebarExpanded) searchBrandWordmark.visibility = View.GONE
                }.start()
        }

        sidebarLabels.forEach { label ->
            if (expanded) {
                label.visibility = View.VISIBLE
                label.animate().alpha(1f).setDuration(180L).start()
            } else {
                label.animate().alpha(0f).setDuration(120L).withEndAction {
                    if (!isSidebarExpanded) label.visibility = View.GONE
                }.start()
            }
        }
    }

    private fun loadTrendingSuggestions() {
        searchJob?.cancel()
        searchJob = uiScope.launch {
            if (!BillingManager.refreshLocalEvaluation(this@SearchActivity).isStreamingAllowed) {
                val installed = withContext(Dispatchers.IO) {
                    cachedSessionApps ?: run {
                        val hidden = configStore.load().hiddenPackages.toSet()
                        appRepo.loadInstalledApps(hidden).also { cachedSessionApps = it }
                    }
                }
                val prevSlot = captureCurrentFocusSlot()
                mediaAdapter.submit(emptyList())
                mediaHeader.visibility = View.GONE
                mediaRecycler.visibility = View.GONE
                liveAdapter.submit(emptyList())
                liveHeader.visibility = View.GONE
                liveRecycler.visibility = View.GONE

                appsHeader.text = "Apps instalados"
                appsAdapter.submit(installed)
                appsHeader.visibility = if (installed.isNotEmpty()) View.VISIBLE else View.GONE
                appsRecycler.visibility = if (installed.isNotEmpty()) View.VISIBLE else View.GONE
                searchStatus.visibility = View.VISIBLE
                searchStatus.text =
                    "Streaming pausado · Você continua podendo buscar e abrir todos os seus apps instalados."
                restoreFocusIfLostAfterUpdate(prevSlot)
                return@launch
            }

            searchStatus.visibility = View.GONE
            val liveDef = async(Dispatchers.IO) { iptvRepo.getHomeLiveNow(limit = 10) }

            val cachedHome = CatalogCacheManager.homeFlow.value
            val mixed = if (cachedHome != null && cachedHome.isNotEmpty()) {
                val m = cachedHome.popularMovies.take(10)
                val s = cachedHome.popularSeries.take(10)
                buildList {
                    val max = maxOf(m.size, s.size)
                    for (i in 0 until max) {
                        if (i < m.size) add(m[i])
                        if (i < s.size) add(s[i])
                    }
                }.distinctBy { it.id }
            } else {
                val moviesDef = async {
                    addonClient.fetchCatalog("movie", "populares_fenix", AddonCatalogClient.FENIXFLIX_MANIFEST, limit = 10)
                }
                val seriesDef = async {
                    addonClient.fetchCatalog("series", "populares_fenix", AddonCatalogClient.FENIXFLIX_MANIFEST, limit = 10)
                }
                buildList {
                    val m = moviesDef.await()
                    val s = seriesDef.await()
                    val max = maxOf(m.size, s.size)
                    for (i in 0 until max) {
                        if (i < m.size) add(m[i])
                        if (i < s.size) add(s[i])
                    }
                }.distinctBy { it.id }
            }

            val live = liveDef.await()
            val prevSlot = captureCurrentFocusSlot()

            mediaHeader.text = "Em alta agora"
            mediaAdapter.submit(mixed)
            mediaHeader.visibility = if (mixed.isNotEmpty()) View.VISIBLE else View.GONE
            mediaRecycler.visibility = if (mixed.isNotEmpty()) View.VISIBLE else View.GONE

            liveHeader.text = "TV ao vivo recomendada"
            liveAdapter.submit(live)
            liveHeader.visibility = if (live.isNotEmpty()) View.VISIBLE else View.GONE
            liveRecycler.visibility = if (live.isNotEmpty()) View.VISIBLE else View.GONE

            appsAdapter.submit(emptyList())
            appsHeader.visibility = View.GONE
            appsRecycler.visibility = View.GONE
            restoreFocusIfLostAfterUpdate(prevSlot)
        }
    }

    private fun runGlobalSearch(immediate: Boolean, saveToHistory: Boolean = false) {
        val query = searchInput.text?.toString()?.trim().orEmpty()
        if (query.length < 2) {
            searchStatus.visibility = View.GONE
            return
        }
        if (saveToHistory) {
            SearchHistoryStore.add(this, query)
            refreshSearchHistoryUi()
        }
        val activeInputMode = pendingInputMode
        searchJob?.cancel()
        searchJob = uiScope.launch {
            if (!immediate) delay(420L)
            val searchStartedMs = SystemClock.elapsedRealtime()
            val streamingAllowed = BillingManager.refreshLocalEvaluation(this@SearchActivity).isStreamingAllowed
            if (!streamingAllowed) {
                searchStatus.visibility = View.VISIBLE
                searchStatus.text = "Buscando \"$query\" nos seus apps instalados..."
                val appHits = withContext(Dispatchers.IO) {
                    val allApps = cachedSessionApps ?: run {
                        val hidden = configStore.load().hiddenPackages.toSet()
                        appRepo.loadInstalledApps(hidden).also { cachedSessionApps = it }
                    }
                    allApps.filter { it.label.contains(query, ignoreCase = true) }
                }
                val prevSlot = captureCurrentFocusSlot()
                mediaAdapter.submit(emptyList())
                mediaHeader.visibility = View.GONE
                mediaRecycler.visibility = View.GONE
                liveAdapter.submit(emptyList())
                liveHeader.visibility = View.GONE
                liveRecycler.visibility = View.GONE

                appsHeader.text = "Apps instalados"
                appsAdapter.submit(appHits)
                appsHeader.visibility = if (appHits.isNotEmpty()) View.VISIBLE else View.GONE
                appsRecycler.visibility = if (appHits.isNotEmpty()) View.VISIBLE else View.GONE
                updateContextChipsForQuery(query, remoteTitles = appHits.map { it.label })
                if (appHits.isNotEmpty()) {
                    searchStatus.visibility = View.GONE
                } else {
                    searchStatus.visibility = View.VISIBLE
                    searchStatus.text = "Nenhum app encontrado para \"$query\"."
                }
                val latencyMs = (SystemClock.elapsedRealtime() - searchStartedMs).coerceIn(0L, 60_000L).toInt()
                searchAudit.onSearchCompleted(
                    rawQuery = query,
                    inputMode = activeInputMode,
                    resultsCount = appHits.size,
                    verifiedCount = appHits.size,
                    latencyMs = latencyMs
                )
                restoreFocusIfLostAfterUpdate(prevSlot)
                return@launch
            }

            searchStatus.visibility = View.GONE

            val addons = withContext(Dispatchers.IO) { configStore.load().addons }
            val liveDeferred = async(Dispatchers.IO) {
                iptvRepo.searchChannelsWithNow(query, limit = 20)
            }
            val appsDeferred = async(Dispatchers.IO) {
                val allApps = cachedSessionApps ?: run {
                    val hidden = configStore.load().hiddenPackages.toSet()
                    appRepo.loadInstalledApps(hidden).also { cachedSessionApps = it }
                }
                allApps.filter { it.label.contains(query, ignoreCase = true) }
            }
            val mediaDeferred = async {
                addonClient.searchAllSources(query = query, addons = addons, limit = 24)
            }

            val liveHits = liveDeferred.await()
            val appHits = appsDeferred.await()
            val mediaHits = mediaDeferred.await()
            val latencyMs = (SystemClock.elapsedRealtime() - searchStartedMs).coerceIn(0L, 60_000L).toInt()

            val prevSlot = captureCurrentFocusSlot()

            mediaHeader.text = "Filmes e séries"
            mediaAdapter.submit(mediaHits)
            mediaHeader.visibility = if (mediaHits.isNotEmpty()) View.VISIBLE else View.GONE
            mediaRecycler.visibility = if (mediaHits.isNotEmpty()) View.VISIBLE else View.GONE

            liveHeader.text = "Canais de TV ao vivo"
            liveAdapter.submit(liveHits)
            liveHeader.visibility = if (liveHits.isNotEmpty()) View.VISIBLE else View.GONE
            liveRecycler.visibility = if (liveHits.isNotEmpty()) View.VISIBLE else View.GONE

            appsHeader.text = "Apps instalados"
            appsAdapter.submit(appHits)
            appsHeader.visibility = if (appHits.isNotEmpty()) View.VISIBLE else View.GONE
            appsRecycler.visibility = if (appHits.isNotEmpty()) View.VISIBLE else View.GONE

            // Refresh live autocomplete chips with top real titles found for this query
            val remoteSuggestionTitles = buildList {
                mediaHits.forEach { add(it.name) }
                liveHits.forEach { add(it.channel.name) }
                appHits.forEach { add(it.label) }
            }
            if (searchInput.text?.toString()?.trim().equals(query, ignoreCase = true)) {
                updateContextChipsForQuery(query, remoteTitles = remoteSuggestionTitles)
            }

            val total = liveHits.size + mediaHits.size + appHits.size
            searchAudit.onSearchCompleted(
                rawQuery = query,
                inputMode = activeInputMode,
                resultsCount = total,
                verifiedCount = mediaHits.size + liveHits.size,
                latencyMs = latencyMs
            )
            if (total == 0) {
                searchStatus.visibility = View.VISIBLE
                searchStatus.text = "Nenhum resultado encontrado para \"$query\"."
            } else {
                searchStatus.visibility = View.GONE
            }
            restoreFocusIfLostAfterUpdate(prevSlot)
        }
    }

    private class SuggestionAdapter(
        initialItems: List<String>,
        private val onClick: (String) -> Unit
    ) : RecyclerView.Adapter<SuggestionAdapter.Holder>() {

        private var items: List<String> = initialItems

        fun submit(newItems: List<String>) {
            if (items == newItems) return
            items = newItems
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val v = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_category_clean, parent, false)
            FocusAnimator.attach(v, 1.04f)
            return Holder(v)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val term = items[position]
            holder.label.text = term
            holder.label.setTextColor(ContextCompat.getColor(holder.itemView.context, R.color.text_secondary))
            holder.activeBar.visibility = View.INVISIBLE
            holder.itemView.setOnClickListener { onClick(term) }
        }

        override fun getItemCount(): Int = items.size

        class Holder(v: View) : RecyclerView.ViewHolder(v) {
            val label: TextView = v.findViewById(R.id.categoryLabel)
            val activeBar: View = v.findViewById(R.id.categoryActiveBar)
        }
    }

    object SearchHistoryStore {
        private const val PREFS = "wihub_search_history"
        private const val KEY = "recent_queries"
        private const val MAX_ITEMS = 10

        fun load(context: Context): List<String> {
            val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null) ?: return emptyList()
            val out = mutableListOf<String>()
            runCatching {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    arr.optString(i).trim().takeIf { it.length >= 2 }?.let { out.add(it) }
                }
            }
            return out
        }

        fun add(context: Context, query: String) {
            val clean = query.trim()
            if (clean.length < 2) return
            val merged = mergeHistory(load(context), clean, MAX_ITEMS)
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY, JSONArray(merged).toString())
                .apply()
        }

        fun clear(context: Context) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .remove(KEY)
                .apply()
        }

        fun mergeHistory(existing: List<String>, newQuery: String, maxItems: Int = MAX_ITEMS): List<String> {
            val clean = newQuery.trim()
            if (clean.length < 2) return existing.take(maxItems)
            val filtered = existing.filterNot { it.equals(clean, ignoreCase = true) }
            return (listOf(clean) + filtered).take(maxItems)
        }
    }
}
