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
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.wihub.tv.R
import com.wihub.tv.billing.BillingManager
import com.wihub.tv.catalog.CatalogCacheManager
import com.wihub.tv.catalog.AddonCatalogClient
import com.wihub.tv.data.AppRepository
import com.wihub.tv.data.InstalledApp
import com.wihub.tv.data.WatchProgressDatabase
import com.wihub.tv.data.WiHubConfigStore
import com.wihub.tv.iptv.IptvRepository
import com.wihub.tv.player.PlayerActivity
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
    private lateinit var btnClearHistory: TextView
    private lateinit var searchHistoryRecycler: RecyclerView
    private lateinit var searchSuggestionsRecycler: RecyclerView
    private lateinit var searchStatus: TextView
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

    private var isSidebarExpanded: Boolean = false
    private var sidebarWidthAnimator: ValueAnimator? = null
    private var lastContentFocusView: View? = null

    private var speechRecognizer: SpeechRecognizer? = null
    private var isListeningVoice: Boolean = false
    private var micPulseAnimator: AnimatorSet? = null
    private val defaultSearchHint = "Buscar filmes, séries, canais ao vivo ou apps..."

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
                animateVoiceTextIntoInput(spoken)
                runGlobalSearch(immediate = true, saveToHistory = true)
            }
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

    override fun onPause() {
        inlineTrailers.releaseAll()
        super.onPause()
    }

    override fun onDestroy() {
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
            if (focused != null) {
                if (isDescendantOf(focused, searchSidebar)) {
                    if (event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT || event.keyCode == KeyEvent.KEYCODE_BACK) {
                        setSidebarExpanded(false)
                        (lastContentFocusView?.takeIf { it.isShown } ?: searchInput).requestFocus()
                        return true
                    }
                    return super.dispatchKeyEvent(event)
                }

                if (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT && shouldOpenSidebarOnLeft(focused)) {
                    lastContentFocusView = focused
                    searchSideSearch.requestFocus()
                    return true
                }

                if (event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    listOf(searchHistoryRecycler, searchSuggestionsRecycler, mediaRecycler, liveRecycler, appsRecycler).forEach { rv ->
                        if (isDescendantOf(focused, rv)) {
                            val pos = rv.findContainingViewHolder(focused)?.bindingAdapterPosition ?: -1
                            val count = rv.adapter?.itemCount ?: 0
                            if (pos >= 0 && pos >= count - 1) return true
                        }
                    }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun shouldOpenSidebarOnLeft(focused: View): Boolean {
        if (focused === btnVoiceSearch) return true
        listOf(searchHistoryRecycler, searchSuggestionsRecycler, mediaRecycler, liveRecycler, appsRecycler).forEach { rv ->
            if (isDescendantOf(focused, rv)) {
                val holder = rv.findContainingViewHolder(focused)
                return holder == null || holder.bindingAdapterPosition <= 0
            }
        }
        return false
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
        btnClearHistory = findViewById(R.id.btnClearHistory)
        searchHistoryRecycler = findViewById(R.id.searchHistoryRecycler)
        searchSuggestionsRecycler = findViewById(R.id.searchSuggestionsRecycler)
        searchStatus = findViewById(R.id.searchStatus)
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
            searchInput.setText(term)
            searchInput.setSelection(term.length)
            runGlobalSearch(immediate = true, saveToHistory = true)
        }
        searchHistoryRecycler.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        searchHistoryRecycler.adapter = historyAdapter
        refreshSearchHistoryUi()

        btnClearHistory.setOnClickListener {
            SearchHistoryStore.clear(this)
            refreshSearchHistoryUi()
            searchInput.requestFocus()
            Toast.makeText(this, "Histórico de pesquisa limpo.", Toast.LENGTH_SHORT).show()
        }

        val quickTerms = listOf(
            "Homem-Aranha", "Interestelar", "Batman", "Avatar", "Pluto", "SBT", "Notícias", "Animação"
        )
        searchSuggestionsRecycler.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        searchSuggestionsRecycler.adapter = SuggestionAdapter(quickTerms) { term ->
            searchInput.setText(term)
            searchInput.setSelection(term.length)
            runGlobalSearch(immediate = true, saveToHistory = true)
        }

        mediaAdapter = PosterCatalogAdapter(
            onClick = { summary ->
                inlineTrailers.releaseAll()
                saveCurrentQueryToHistoryIfNeeded()
                MediaDetailActivity.launch(this, summary)
            },
            onLongClick = { summary, anchor ->
                inlineTrailers.cancelAllPreviews(immediate = true)
                mediaActions.showForMedia(summary, anchor)
            },
            onCardClick = { summary, cardView ->
                saveCurrentQueryToHistoryIfNeeded()
                val playing = inlineTrailers.handOffActiveTrailerForFullscreen(cardView, summary)
                if (playing != null) {
                    PlayerActivity.launchTrailer(
                        context = this,
                        summary = playing.item,
                        trailer = playing.trailer,
                        startPositionMs = playing.positionMs,
                        handoffPlayer = playing.livePlayer
                    )
                } else {
                    inlineTrailers.releaseAll()
                    MediaDetailActivity.launch(this, summary)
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
        mediaRecycler.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        mediaRecycler.setHasFixedSize(true)
        mediaRecycler.adapter = mediaAdapter

        liveAdapter = LiveChannelAdapter(
            matchParentWidth = false,
            onChannelClick = { list, index ->
                saveCurrentQueryToHistoryIfNeeded()
                PlayerActivity.launch(this, list, index)
            }
        )
        liveRecycler.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        liveRecycler.adapter = liveAdapter

        appsAdapter = AppsAdapter { app ->
            saveCurrentQueryToHistoryIfNeeded()
            runCatching { startActivity(app.launchIntent) }
        }
        appsRecycler.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        appsRecycler.adapter = appsAdapter

        btnRunSearch.setOnClickListener { runGlobalSearch(immediate = true, saveToHistory = true) }
        btnClearSearch.setOnClickListener {
            searchInput.setText("")
            searchInput.requestFocus()
            loadTrendingSuggestions()
        }

        searchInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                runGlobalSearch(immediate = true, saveToHistory = true)
                true
            } else false
        }

        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                val text = s?.toString()?.trim().orEmpty()
                btnClearSearch.visibility = if (text.isNotEmpty()) View.VISIBLE else View.GONE
                if (text.length >= 2) {
                    runGlobalSearch(immediate = false, saveToHistory = false)
                } else if (text.isEmpty()) {
                    loadTrendingSuggestions()
                }
            }
        })

        searchInput.requestFocus()
    }

    private fun startVoiceRecognition() {
        if (isListeningVoice) {
            stopInlineVoiceListening()
            return
        }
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
                    animateVoiceTextIntoInput(spoken)
                    runGlobalSearch(immediate = true, saveToHistory = true)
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
            historyAdapter.submit(history)
            searchHistorySection.visibility = if (history.isNotEmpty()) View.VISIBLE else View.GONE
        }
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
                mediaAdapter.submit(emptyList())
                mediaHeader.visibility = View.GONE
                mediaRecycler.visibility = View.GONE
                liveAdapter.submit(emptyList())
                liveHeader.visibility = View.GONE
                liveRecycler.visibility = View.GONE

                val installed = withContext(Dispatchers.IO) {
                    cachedSessionApps ?: run {
                        val hidden = configStore.load().hiddenPackages.toSet()
                        appRepo.loadInstalledApps(hidden).also { cachedSessionApps = it }
                    }
                }
                appsHeader.text = "Apps instalados (${installed.size})"
                appsAdapter.submit(installed)
                appsHeader.visibility = if (installed.isNotEmpty()) View.VISIBLE else View.GONE
                appsRecycler.visibility = if (installed.isNotEmpty()) View.VISIBLE else View.GONE
                searchStatus.visibility = View.VISIBLE
                searchStatus.text =
                    "Streaming pausado · Você continua podendo buscar e abrir todos os seus apps instalados."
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

            mediaHeader.text = "Em alta agora"
            mediaAdapter.submit(mixed)
            mediaHeader.visibility = if (mixed.isNotEmpty()) View.VISIBLE else View.GONE
            mediaRecycler.visibility = if (mixed.isNotEmpty()) View.VISIBLE else View.GONE

            val live = liveDef.await()
            liveHeader.text = "TV ao vivo recomendada"
            liveAdapter.submit(live)
            liveHeader.visibility = if (live.isNotEmpty()) View.VISIBLE else View.GONE
            liveRecycler.visibility = if (live.isNotEmpty()) View.VISIBLE else View.GONE

            appsHeader.visibility = View.GONE
            appsRecycler.visibility = View.GONE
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
        searchJob?.cancel()
        searchJob = uiScope.launch {
            if (!immediate) delay(420L)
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
                mediaAdapter.submit(emptyList())
                mediaHeader.visibility = View.GONE
                mediaRecycler.visibility = View.GONE
                liveAdapter.submit(emptyList())
                liveHeader.visibility = View.GONE
                liveRecycler.visibility = View.GONE

                appsHeader.text = "Apps instalados (${appHits.size})"
                appsAdapter.submit(appHits)
                appsHeader.visibility = if (appHits.isNotEmpty()) View.VISIBLE else View.GONE
                appsRecycler.visibility = if (appHits.isNotEmpty()) View.VISIBLE else View.GONE
                searchStatus.text = if (appHits.isNotEmpty()) {
                    "${appHits.size} app(s) encontrado(s) para \"$query\" · Streaming pausado (apoie em Ajustes para liberar filmes, séries e TV ao vivo)."
                } else {
                    "Nenhum app encontrado para \"$query\" · Streaming pausado (apoie em Ajustes para liberar filmes, séries e TV ao vivo)."
                }
                return@launch
            }

            searchStatus.visibility = View.VISIBLE
            searchStatus.text = "Buscando \"$query\" em filmes, séries, canais ao vivo e apps..."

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
            val moviesDeferred = async { addonClient.searchCatalog("movie", query, limit = 12) }
            val seriesDeferred = async { addonClient.searchCatalog("series", query, limit = 12) }

            val liveHits = liveDeferred.await()
            val appHits = appsDeferred.await()
            val mediaHits = (moviesDeferred.await() + seriesDeferred.await())
                .distinctBy { it.id }
                .map { item ->
                    val cachedPt = CatalogCacheManager.getCachedMeta(item.type, item.id)
                    if (cachedPt != null && cachedPt.sourceManifestUrl.contains("fenixflix", ignoreCase = true)) {
                        CatalogCacheManager.mergePreferPortuguese(item, cachedPt)
                    } else {
                        item
                    }
                }

            mediaHeader.text = "Filmes e séries (${mediaHits.size})"
            mediaAdapter.submit(mediaHits)
            mediaHeader.visibility = if (mediaHits.isNotEmpty()) View.VISIBLE else View.GONE
            mediaRecycler.visibility = if (mediaHits.isNotEmpty()) View.VISIBLE else View.GONE

            liveHeader.text = "Canais de TV ao vivo (${liveHits.size})"
            liveAdapter.submit(liveHits)
            liveHeader.visibility = if (liveHits.isNotEmpty()) View.VISIBLE else View.GONE
            liveRecycler.visibility = if (liveHits.isNotEmpty()) View.VISIBLE else View.GONE

            appsHeader.text = "Apps instalados (${appHits.size})"
            appsAdapter.submit(appHits)
            appsHeader.visibility = if (appHits.isNotEmpty()) View.VISIBLE else View.GONE
            appsRecycler.visibility = if (appHits.isNotEmpty()) View.VISIBLE else View.GONE

            val total = liveHits.size + mediaHits.size + appHits.size
            searchStatus.text = if (total > 0) {
                "$total resultado(s) para \"$query\"  •  ${mediaHits.size} títulos  •  ${liveHits.size} canais  •  ${appHits.size} apps"
            } else {
                "Nenhum resultado encontrado para \"$query\"."
            }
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
