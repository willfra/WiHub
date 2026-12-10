package com.wihub.tv.ui

import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load
import com.wihub.tv.R
import com.wihub.tv.billing.BillingManager
import com.wihub.tv.billing.GraceBannerController
import com.wihub.tv.catalog.CachedShelf
import com.wihub.tv.catalog.CatalogAggregator
import com.wihub.tv.catalog.CatalogCacheManager
import com.wihub.tv.catalog.MediaCatalogSnapshot
import com.wihub.tv.catalog.MediaItemSummary
import com.wihub.tv.catalog.MediaSortMode
import com.wihub.tv.data.WatchProgressDatabase
import com.wihub.tv.player.PlayerActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.abs

class CatalogActivity : WiHubBaseActivity() {

    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private lateinit var catalogAcrylicBlurView: ImageView
    private lateinit var catalogContentContainer: View
    private lateinit var catalogSidebar: View
    private lateinit var catBrandWordmark: View
    private lateinit var sidebarLabels: List<View>
    private lateinit var catSideSearch: View
    private lateinit var catSideHome: View
    private lateinit var catSideMovies: View
    private lateinit var catSideSeries: View
    private lateinit var catSideLive: View
    private lateinit var catSideProfile: View
    private lateinit var catSideIconMovies: ImageView
    private lateinit var catSideIconSeries: ImageView
    private lateinit var catSideLabelMovies: TextView
    private lateinit var catSideLabelSeries: TextView
    private lateinit var mediaActions: MediaActionsOverlay
    private lateinit var inlineTrailers: InlineTrailerController

    private lateinit var catalogPageTitle: TextView
    private lateinit var btnCatalogCategory: TextView
    private lateinit var btnCatalogSort: TextView
    private lateinit var catalogHeroBackdrop: FeatheredHeroImageView
    private lateinit var catalogHeroLogo: ImageView
    private lateinit var catalogHeroTitle: TextView
    private lateinit var catalogHeroMeta: TextView
    private lateinit var catalogHeroDesc: TextView
    private lateinit var catalogShelvesRecycler: RecyclerView
    private lateinit var catalogEmptyText: TextView

    // Full-screen acrylic category picker overlay
    private lateinit var catalogCategoryOverlay: View
    private lateinit var catalogCategoryBlurBg: ImageView
    private lateinit var catalogCategoryPanel: View
    private lateinit var catalogCategoryModalTitle: TextView
    private lateinit var catalogCategoryGrid: RecyclerView

    private lateinit var categoryGridAdapter: CategoryGridAdapter
    private lateinit var shelfAdapter: CatalogShelfAdapter

    private var mediaType: String = TYPE_MOVIE
    private var allShelves: List<CachedShelf> = emptyList()
    private var selectedGenreFilter: String = FILTER_ALL
    private var sortMode: MediaSortMode = MediaSortMode.DEFAULT
    private var observeJob: Job? = null
    private var heroUpdateJob: Job? = null
    private var currentHeroId: String = ""
    private var initialContentFocusDone: Boolean = false

    private var isSidebarExpanded: Boolean = false
    private var sidebarWidthAnimator: ValueAnimator? = null
    private var lastContentFocusView: View? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_catalog)

        CatalogCacheManager.ensureDiskCacheLoadedAsync(this)
        WatchProgressDatabase.ensureLibraryCacheLoadedAsync(this) {
            if (!isFinishing && !isDestroyed) refreshVisiblePosterBadges()
        }
        mediaType = intent.getStringExtra(EXTRA_MEDIA_TYPE)?.takeIf { it == TYPE_MOVIE || it == TYPE_SERIES }
            ?: TYPE_MOVIE

        inlineTrailers = InlineTrailerController(this, uiScope)
        bindViews()
        mediaActions = MediaActionsOverlay(
            activity = this,
            hostRoot = findViewById(R.id.catalogRoot),
            watchDb = WatchProgressDatabase.getInstance(this),
            onLibraryChanged = { refreshVisiblePosterBadges() }
        )
        setupSidebar()
        bindCatalogType(mediaType)
    }

    override fun onResume() {
        super.onResume()
        if (!BillingManager.ensureStreamingAccess(this, finishIfBlocked = true)) return
        GraceBannerController.bind(this, findViewById(R.id.catalogGraceBanner), BillingManager.currentSnapshot(this))
        refreshVisiblePosterBadges()
        // Silently refresh in background only if cache became stale (>20 min)
        CatalogCacheManager.triggerBackgroundRefresh(this, force = false)
    }

    private fun refreshVisiblePosterBadges() {
        for (i in 0 until catalogShelvesRecycler.childCount) {
            val child = catalogShelvesRecycler.getChildAt(i) ?: continue
            val rv = child.findViewById<RecyclerView>(R.id.shelfRecycler) ?: continue
            (rv.adapter as? PosterCatalogAdapter)?.refreshBadgesOnly()
        }
    }

    override fun onPause() {
        inlineTrailers.releaseAll()
        super.onPause()
    }

    override fun onDestroy() {
        inlineTrailers.releaseAll()
        sidebarWidthAnimator?.cancel()
        heroUpdateJob?.cancel()
        observeJob?.cancel()
        uiScope.cancel()
        super.onDestroy()
    }

    // -----------------------------------------------------------------------
    // Deterministic TV D-Pad Navigation & Accessibility
    // -----------------------------------------------------------------------
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (mediaActions.handleKeyEvent(event)) return true
        if (event.action == KeyEvent.ACTION_DOWN) {
            // 0. Full-screen category selector page active — keep focus strictly inside
            if (catalogCategoryOverlay.visibility == View.VISIBLE) {
                if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                    closeCategoryOverlay(focusShelves = false)
                    return true
                }
                if (FocusAnimator.trapFocusInside(catalogCategoryPanel, currentFocus, event)) {
                    return true
                }
                return super.dispatchKeyEvent(event)
            }

            val focused = currentFocus
            if (focused != null) {
                // 1. Inside Sidebar
                if (isDescendantOf(focused, catalogSidebar)) {
                    if (event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT || event.keyCode == KeyEvent.KEYCODE_BACK) {
                        setSidebarExpanded(false)
                        focusFirstAvailableCardOrRestore()
                        return true
                    }
                    return super.dispatchKeyEvent(event)
                }

                // 2. Inside top header buttons (Categoria / Ordenar)
                if (focused === btnCatalogCategory || focused === btnCatalogSort) {
                    when (event.keyCode) {
                        KeyEvent.KEYCODE_DPAD_UP -> return true // clamp at top bar
                        KeyEvent.KEYCODE_DPAD_DOWN -> {
                            val centerX = viewCenterX(focused)
                            focusShelfAt(0, preferredCenterX = if (focused === btnCatalogSort) centerX else -1)
                            return true
                        }
                        KeyEvent.KEYCODE_DPAD_RIGHT -> {
                            if (focused === btnCatalogCategory) {
                                btnCatalogSort.requestFocus()
                            }
                            return true
                        }
                        KeyEvent.KEYCODE_DPAD_LEFT -> {
                            if (focused === btnCatalogSort) {
                                btnCatalogCategory.requestFocus()
                                return true
                            }
                            lastContentFocusView = focused
                            (if (mediaType == TYPE_SERIES) catSideSeries else catSideMovies).requestFocus()
                            return true
                        }
                    }
                    return super.dispatchKeyEvent(event)
                }

                // 3. Inside a horizontal poster shelf
                val innerShelfRv = findParentRecycler(focused)
                if (innerShelfRv != null && innerShelfRv !== catalogShelvesRecycler &&
                    isDescendantOf(innerShelfRv, catalogShelvesRecycler)
                ) {
                    val cardHolder = innerShelfRv.findContainingViewHolder(focused)
                    val cardPos = cardHolder?.bindingAdapterPosition ?: 0
                    val cardCount = innerShelfRv.adapter?.itemCount ?: 0

                    val shelfHolder = catalogShelvesRecycler.findContainingViewHolder(innerShelfRv)
                    val shelfIdx = shelfHolder?.bindingAdapterPosition ?: 0
                    val shelfCount = shelfAdapter.itemCount

                    when (event.keyCode) {
                        KeyEvent.KEYCODE_DPAD_LEFT -> {
                            if (cardPos <= 0) {
                                lastContentFocusView = focused
                                (if (mediaType == TYPE_SERIES) catSideSeries else catSideMovies).requestFocus()
                                return true
                            }
                        }
                        KeyEvent.KEYCODE_DPAD_RIGHT -> {
                            // Strictly clamp at the end of the row — NEVER jump into another shelf!
                            if (cardPos >= cardCount - 1) {
                                return true
                            }
                        }
                        KeyEvent.KEYCODE_DPAD_UP -> {
                            val centerX = viewCenterX(focused)
                            if (shelfIdx <= 0) {
                                btnCatalogCategory.requestFocus()
                                return true
                            }
                            focusShelfAt(shelfIdx - 1, preferredCenterX = centerX)
                            return true
                        }
                        KeyEvent.KEYCODE_DPAD_DOWN -> {
                            val centerX = viewCenterX(focused)
                            if (shelfIdx >= shelfCount - 1) {
                                return true // clamp on bottom shelf
                            }
                            focusShelfAt(shelfIdx + 1, preferredCenterX = centerX)
                            return true
                        }
                    }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun viewCenterX(view: View): Int {
        val r = Rect()
        view.getGlobalVisibleRect(r)
        return r.centerX()
    }

    private fun openCategoryOverlay() {
        inlineTrailers.cancelAllPreviews(immediate = true)
        val labelType = if (mediaType == TYPE_SERIES) "Séries" else "Filmes"
        catalogCategoryModalTitle.text = "$labelType · Categorias"
        // Use the exact same ambient streaming page background (NOT a modal blur!)
        AcrylicBackdrop.cachedAcrylicBitmap?.let { catalogCategoryBlurBg.setImageBitmap(it) }
        catalogCategoryOverlay.animate().cancel()
        catalogCategoryOverlay.alpha = 0f
        catalogCategoryOverlay.visibility = View.VISIBLE
        catalogCategoryOverlay.animate()
            .alpha(1f)
            .setDuration(220L)
            .setInterpolator(PathInterpolator(0.22f, 1f, 0.36f, 1f))
            .start()

        val selIdx = categoryGridAdapter.selectedIndex().coerceAtLeast(0)
        catalogCategoryGrid.scrollToPosition(selIdx)
        catalogCategoryGrid.post {
            val vh = catalogCategoryGrid.findViewHolderForAdapterPosition(selIdx)
            (vh?.itemView?.findViewById<View>(R.id.categoryFullLabel)
                ?: catalogCategoryGrid.getChildAt(0)?.findViewById(R.id.categoryFullLabel))
                ?.requestFocus()
        }
    }

    private fun closeCategoryOverlay(focusShelves: Boolean) {
        if (catalogCategoryOverlay.visibility != View.VISIBLE) return
        catalogCategoryOverlay.animate().cancel()
        catalogCategoryOverlay.animate()
            .alpha(0f)
            .setDuration(170L)
            .setInterpolator(PathInterpolator(0.4f, 0f, 0.2f, 1f))
            .withEndAction {
                catalogCategoryOverlay.visibility = View.GONE
                catalogCategoryOverlay.alpha = 1f
            }
            .start()
        if (focusShelves) {
            catalogShelvesRecycler.post { focusShelfAt(0, preferredCenterX = -1) }
        } else {
            btnCatalogCategory.requestFocus()
        }
    }

    private fun focusShelfAt(targetShelfIdx: Int, preferredCenterX: Int) {
        if (targetShelfIdx !in 0 until shelfAdapter.itemCount) return
        (catalogShelvesRecycler.layoutManager as? LinearLayoutManager)
            ?.scrollToPositionWithOffset(targetShelfIdx, 0)
        catalogShelvesRecycler.post {
            val vh = catalogShelvesRecycler.findViewHolderForAdapterPosition(targetShelfIdx)
            if (vh != null) {
                focusClosestCardInShelf(vh.itemView, preferredCenterX)
            }
        }
    }

    private fun focusClosestCardInShelf(shelfRoot: View, preferredCenterX: Int) {
        val rv = shelfRoot.findViewById<RecyclerView>(R.id.shelfRecycler) ?: return
        if (rv.childCount == 0) {
            rv.post { focusClosestCardInShelf(shelfRoot, preferredCenterX) }
            return
        }
        if (preferredCenterX < 0) {
            rv.getChildAt(0)?.requestFocus()
            return
        }
        var bestChild: View? = null
        var bestDist = Int.MAX_VALUE
        val rect = Rect()
        for (i in 0 until rv.childCount) {
            val child = rv.getChildAt(i) ?: continue
            if (!child.getGlobalVisibleRect(rect)) continue
            val dist = abs(rect.centerX() - preferredCenterX)
            if (dist < bestDist) {
                bestDist = dist
                bestChild = child
            }
        }
        (bestChild ?: rv.getChildAt(0))?.requestFocus()
    }

    private fun focusFirstAvailableCardOrRestore() {
        val saved = lastContentFocusView
        if (saved != null && saved.isAttachedToWindow && saved.isShown) {
            saved.requestFocus()
            return
        }
        focusShelfAt(0, preferredCenterX = -1)
    }

    private fun findParentRecycler(view: View): RecyclerView? {
        var cur: View? = view.parent as? View
        while (cur != null) {
            if (cur is RecyclerView) return cur
            cur = cur.parent as? View
        }
        return null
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
        catalogAcrylicBlurView = findViewById(R.id.catalogAcrylicBlurView)
        AcrylicBackdrop.cachedAcrylicBitmap?.let { catalogAcrylicBlurView.setImageBitmap(it) }

        catalogContentContainer = findViewById(R.id.catalogContentContainer)
        catalogSidebar = findViewById(R.id.catalogSidebar)
        catBrandWordmark = findViewById(R.id.catBrandWordmark)
        catSideSearch = findViewById(R.id.catSideSearch)
        catSideHome = findViewById(R.id.catSideHome)
        catSideMovies = findViewById(R.id.catSideMovies)
        catSideSeries = findViewById(R.id.catSideSeries)
        catSideLive = findViewById(R.id.catSideLive)
        catSideProfile = findViewById(R.id.catSideProfile)
        catSideIconMovies = findViewById(R.id.catSideIconMovies)
        catSideIconSeries = findViewById(R.id.catSideIconSeries)
        catSideLabelMovies = findViewById(R.id.catSideLabelMovies)
        catSideLabelSeries = findViewById(R.id.catSideLabelSeries)
        sidebarLabels = listOf(
            findViewById(R.id.catSideLabelSearch),
            findViewById(R.id.catSideLabelHome),
            catSideLabelMovies,
            catSideLabelSeries,
            findViewById(R.id.catSideLabelLive),
            findViewById(R.id.catSideLabelProfile)
        )

        catalogPageTitle = findViewById(R.id.catalogPageTitle)
        btnCatalogCategory = findViewById(R.id.btnCatalogCategory)
        btnCatalogSort = findViewById(R.id.btnCatalogSort)
        catalogHeroBackdrop = findViewById(R.id.catalogHeroBackdrop)
        catalogHeroLogo = findViewById(R.id.catalogHeroLogo)
        catalogHeroTitle = findViewById(R.id.catalogHeroTitle)
        catalogHeroMeta = findViewById(R.id.catalogHeroMeta)
        catalogHeroDesc = findViewById(R.id.catalogHeroDesc)
        catalogShelvesRecycler = findViewById(R.id.catalogShelvesRecycler)
        catalogEmptyText = findViewById(R.id.catalogEmptyText)

        catalogCategoryOverlay = findViewById(R.id.catalogCategoryOverlay)
        catalogCategoryBlurBg = findViewById(R.id.catalogCategoryBlurBg)
        catalogCategoryPanel = findViewById(R.id.catalogCategoryPanel)
        catalogCategoryModalTitle = findViewById(R.id.catalogCategoryModalTitle)
        catalogCategoryGrid = findViewById(R.id.catalogCategoryGrid)
        AcrylicBackdrop.cachedAcrylicBitmap?.let { catalogCategoryBlurBg.setImageBitmap(it) }

        FocusAnimator.attach(btnCatalogCategory, 1.04f)
        btnCatalogCategory.setOnClickListener { openCategoryOverlay() }

        FocusAnimator.attach(btnCatalogSort, 1.04f)
        btnCatalogSort.setOnClickListener {
            sortMode = sortMode.next()
            btnCatalogSort.text = "Ordenar: ${sortMode.labelPt}"
            applyGenreFilterAndSort(preserveFocus = false)
        }

        categoryGridAdapter = CategoryGridAdapter { filterTitle ->
            selectedGenreFilter = filterTitle
            categoryGridAdapter.setSelected(filterTitle)
            btnCatalogCategory.text = "Categoria: $filterTitle ▾"
            applyGenreFilterAndSort(preserveFocus = false)
            closeCategoryOverlay(focusShelves = true)
        }
        catalogCategoryGrid.layoutManager = LinearLayoutManager(this)
        catalogCategoryGrid.adapter = categoryGridAdapter

        shelfAdapter = CatalogShelfAdapter(
            onItemClick = { item ->
                inlineTrailers.releaseAll()
                MediaDetailActivity.launch(this, item)
            },
            onCardClick = { item, cardView ->
                val playing = inlineTrailers.handOffActiveTrailerForFullscreen(cardView, item)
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
                    MediaDetailActivity.launch(this, item)
                }
            },
            onItemFocused = { item -> scheduleDynamicHeroUpdate(item) },
            onCardFocusChanged = { item, cardView, hasFocus ->
                if (hasFocus) {
                    if (!mediaActions.isVisible && catalogCategoryOverlay.visibility != View.VISIBLE) {
                        findParentRecycler(cardView)?.let { rv ->
                            inlineTrailers.onPosterCardFocused(cardView, rv, item)
                        }
                    }
                } else {
                    inlineTrailers.onPosterCardUnfocused(cardView)
                }
            },
            onItemLongClick = { item, anchor ->
                inlineTrailers.cancelAllPreviews(immediate = true)
                mediaActions.showForMedia(item, anchor)
            }
        )
        catalogShelvesRecycler.layoutManager = LinearLayoutManager(this)
        catalogShelvesRecycler.adapter = shelfAdapter
    }

    private fun setupSidebar() {
        val items = listOf(
            catSideSearch, catSideHome, catSideMovies, catSideSeries, catSideLive, catSideProfile
        )
        items.forEach { v ->
            v.setOnFocusChangeListener { _, _ ->
                setSidebarExpanded(items.any { it.hasFocus() })
            }
        }

        catSideSearch.setOnClickListener {
            startActivity(Intent(this, SearchActivity::class.java))
        }
        catSideHome.setOnClickListener { finish() }
        catSideMovies.setOnClickListener {
            setSidebarExpanded(false)
            if (mediaType != TYPE_MOVIE) {
                bindCatalogType(TYPE_MOVIE)
            } else {
                focusFirstAvailableCardOrRestore()
            }
        }
        catSideSeries.setOnClickListener {
            setSidebarExpanded(false)
            if (mediaType != TYPE_SERIES) {
                bindCatalogType(TYPE_SERIES)
            } else {
                focusFirstAvailableCardOrRestore()
            }
        }
        catSideLive.setOnClickListener {
            startActivity(Intent(this, LiveGuideActivity::class.java))
            finish()
        }
        catSideProfile.setOnClickListener {
            UserAreaActivity.launch(this)
            finish()
        }
    }

    private fun setSidebarExpanded(expanded: Boolean) {
        if (isSidebarExpanded == expanded) return
        isSidebarExpanded = expanded

        val density = resources.displayMetrics.density
        sidebarWidthAnimator = SidebarAnimator.animate(
            sidebar = catalogSidebar,
            contentToShift = catalogContentContainer,
            expanded = expanded,
            collapsedDp = 76f,
            expandedDp = 212f,
            previousAnimator = sidebarWidthAnimator
        )

        if (expanded) {
            catBrandWordmark.visibility = View.VISIBLE
            catBrandWordmark.animate().alpha(1f).translationX(0f).setDuration(200L).start()
        } else {
            catBrandWordmark.animate().alpha(0f).translationX(-8f * density).setDuration(150L)
                .withEndAction {
                    if (!isSidebarExpanded) catBrandWordmark.visibility = View.GONE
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

    /**
     * Binds Filmes or Séries INSTANTLY (0ms) from [CatalogCacheManager] memory/disk cache,
     * and seamlessly receives background updates without resetting user focus.
     */
    private fun bindCatalogType(type: String) {
        mediaType = type
        selectedGenreFilter = FILTER_ALL
        btnCatalogCategory.text = "Categoria: $FILTER_ALL ▾"
        sortMode = MediaSortMode.DEFAULT
        btnCatalogSort.text = "Ordenar: ${sortMode.labelPt}"
        currentHeroId = ""
        initialContentFocusDone = false
        lastContentFocusView = null

        val isSeries = type == TYPE_SERIES
        catalogPageTitle.text = if (isSeries) "Séries" else "Filmes"
        val lime = ContextCompat.getColor(this, R.color.brand_lime)
        val ivory = ContextCompat.getColor(this, R.color.brand_ivory)
        catSideMovies.isSelected = !isSeries
        catSideSeries.isSelected = isSeries
        catSideIconMovies.setColorFilter(if (!isSeries) lime else ivory)
        catSideIconSeries.setColorFilter(if (isSeries) lime else ivory)
        catSideLabelMovies.setTextColor(if (!isSeries) lime else ivory)
        catSideLabelSeries.setTextColor(if (isSeries) lime else ivory)

        val flow = if (isSeries) CatalogCacheManager.seriesFlow else CatalogCacheManager.moviesFlow
        val immediateSnap = flow.value
        if (immediateSnap != null && immediateSnap.isNotEmpty()) {
            applySnapshot(immediateSnap, isInitialBind = true)
        } else {
            catalogEmptyText.text = if (isSeries) "Carregando séries em PT-BR..." else "Carregando filmes em PT-BR..."
            catalogEmptyText.visibility = View.VISIBLE
            shelfAdapter.submit(emptyList())
            CatalogCacheManager.triggerBackgroundRefresh(this, force = true)
        }

        observeJob?.cancel()
        observeJob = uiScope.launch {
            flow.collectLatest { snap ->
                if (snap != null && snap.isNotEmpty()) {
                    applySnapshot(snap, isInitialBind = !initialContentFocusDone)
                }
            }
        }
    }

    private fun applySnapshot(snap: MediaCatalogSnapshot, isInitialBind: Boolean) {
        val hadData = allShelves.isNotEmpty()
        allShelves = snap.shelves
        val tabs = buildList {
            add(FILTER_ALL)
            snap.shelves.forEach { add(it.title) }
        }
        categoryGridAdapter.submit(tabs, selectedGenreFilter)
        catalogEmptyText.visibility = View.GONE

        applyGenreFilterAndSort(preserveFocus = hadData && !isInitialBind)

        if (!initialContentFocusDone) {
            initialContentFocusDone = true
            val firstItem = snap.shelves.firstOrNull()?.items?.firstOrNull()
            if (firstItem != null) {
                scheduleDynamicHeroUpdate(firstItem, immediate = true)
            }
            catalogShelvesRecycler.post {
                focusShelfAt(0, preferredCenterX = -1)
            }
        }
    }

    private fun applyGenreFilterAndSort(preserveFocus: Boolean) {
        val filtered = if (selectedGenreFilter == FILTER_ALL) {
            allShelves
        } else {
            allShelves.filter { it.title == selectedGenreFilter }
        }
        val sortedShelves = filtered.map { shelf ->
            shelf.copy(items = CatalogAggregator.sortItems(shelf.items, sortMode))
        }
        shelfAdapter.submit(sortedShelves, catalogShelvesRecycler, preserveFocus = preserveFocus)
        if (!preserveFocus) {
            catalogShelvesRecycler.scrollToPosition(0)
            sortedShelves.firstOrNull()?.items?.firstOrNull()?.let { first ->
                scheduleDynamicHeroUpdate(first, immediate = true)
            }
        }
    }

    private fun scheduleDynamicHeroUpdate(item: MediaItemSummary, immediate: Boolean = false) {
        if (item.id == currentHeroId && !immediate) return
        currentHeroId = item.id
        heroUpdateJob?.cancel()

        val cached = CatalogCacheManager.getCachedMeta(item.type, item.id)
        val bestNow = if (cached != null && cached.sourceManifestUrl.contains("fenixflix", ignoreCase = true)) {
            CatalogCacheManager.mergePreferPortuguese(item, cached)
        } else {
            item
        }
        renderHero(bestNow)

        // Already translated PT-BR with description? Zero extra network call!
        if (bestNow.sourceManifestUrl.contains("fenixflix", ignoreCase = true) && bestNow.description.isNotBlank()) {
            return
        }

        heroUpdateJob = uiScope.launch {
            if (!immediate) delay(200L)
            val enriched = CatalogCacheManager.enrichSingleItemPortuguese(item)
            if (currentHeroId == item.id) {
                renderHero(enriched)
            }
        }
    }

    private fun renderHero(hero: MediaItemSummary) {
        catalogHeroTitle.text = hero.name
        catalogHeroTitle.visibility = View.VISIBLE
        catalogHeroLogo.visibility = View.GONE

        val logoUrl = hero.logoUrl.ifBlank {
            if (hero.id.startsWith("tt", ignoreCase = true)) "https://images.metahub.space/logo/medium/${hero.id}/img" else ""
        }
        if (logoUrl.isNotBlank()) {
            catalogHeroLogo.load(logoUrl) {
                crossfade(false)
                bitmapConfig(Bitmap.Config.ARGB_8888)
                size(420, 100)
                listener(
                    onSuccess = { _, _ ->
                        if (currentHeroId == hero.id) {
                            catalogHeroLogo.visibility = View.VISIBLE
                            catalogHeroTitle.visibility = View.GONE
                        }
                    },
                    onError = { _, _ ->
                        catalogHeroLogo.visibility = View.GONE
                        catalogHeroTitle.visibility = View.VISIBLE
                    }
                )
            }
        }

        val sb = SpannableStringBuilder()
        val isUpcoming = hero.isUpcoming()
        val leadLabel = if (isUpcoming) "Em breve" else hero.typeLabelPt()
        sb.append(leadLabel)
        sb.setSpan(ForegroundColorSpan(Color.parseColor("#DDF477")), 0, leadLabel.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.setSpan(StyleSpan(Typeface.BOLD), 0, leadLabel.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)

        val parts = if (isUpcoming) {
            buildList {
                add(hero.typeLabelPt())
                add(hero.upcomingCountdownText())
                if (hero.genres.isNotEmpty()) add(hero.genres.take(3).joinToString(" · "))
            }
        } else {
            buildList {
                hero.releaseInfo.takeIf { it.isNotBlank() }?.let { add(it) }
                val score = hero.numericImdbRating()
                if (score > 0.0) add("★ ${String.format("%.1f", score).replace('.', ',')} IMDb")
                if (hero.genres.isNotEmpty()) add(hero.genres.take(3).joinToString(" · "))
                add("PT-BR")
            }
        }
        if (parts.isNotEmpty()) {
            sb.append("   •   ")
            sb.append(parts.joinToString("   •   "))
        }
        catalogHeroMeta.text = sb

        catalogHeroDesc.text = hero.description.ifBlank {
            if (isUpcoming) {
                "Título ainda não lançado. Foque para assistir ao trailer ou salve em Assistir depois para ser avisado na estreia."
            } else {
                "Disponível em HD/1080p Dublado e Legendado direto no WiHub."
            }
        }

        val bg = ImageUrlOptimizer.optimizeBackdropUrl(hero.bestBackdrop())
        if (bg.isNotBlank()) {
            catalogHeroBackdrop.load(bg) {
                crossfade(false)
                bitmapConfig(Bitmap.Config.RGB_565)
                size(1120, 520)
            }
        } else {
            catalogHeroBackdrop.dispose()
            catalogHeroBackdrop.setImageDrawable(null)
        }
    }

    private class CategoryGridAdapter(
        private val onClick: (String) -> Unit
    ) : RecyclerView.Adapter<CategoryGridAdapter.Holder>() {

        private var items: List<String> = emptyList()
        private var selected: String = FILTER_ALL

        fun submit(newItems: List<String>, sel: String) {
            items = newItems
            selected = sel
            notifyDataSetChanged()
        }

        fun setSelected(sel: String) {
            selected = sel
            notifyDataSetChanged()
        }

        fun selectedIndex(): Int = items.indexOf(selected).coerceAtLeast(0)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val v = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_category_fullscreen, parent, false)
            val label = v.findViewById<TextView>(R.id.categoryFullLabel)
            FocusAnimator.attach(label, 1.03f)
            return Holder(v)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val label = items[position]
            val isSel = label == selected
            holder.label.text = label
            holder.label.isSelected = isSel
            holder.label.setTypeface(null, if (isSel) Typeface.BOLD else Typeface.NORMAL)
            holder.label.setTextColor(
                ContextCompat.getColor(
                    holder.itemView.context,
                    if (isSel) R.color.brand_lime else R.color.brand_ivory
                )
            )
            holder.label.setOnClickListener { onClick(label) }
        }

        override fun getItemCount(): Int = items.size

        class Holder(v: View) : RecyclerView.ViewHolder(v) {
            val label: TextView = v.findViewById(R.id.categoryFullLabel)
        }
    }

    private class CatalogShelfAdapter(
        private val onItemClick: (MediaItemSummary) -> Unit,
        private val onCardClick: (MediaItemSummary, View) -> Unit,
        private val onItemFocused: (MediaItemSummary) -> Unit,
        private val onCardFocusChanged: (MediaItemSummary, View, Boolean) -> Unit,
        private val onItemLongClick: (MediaItemSummary, View) -> Unit
    ) : RecyclerView.Adapter<CatalogShelfAdapter.Holder>() {

        private val viewPool = RecyclerView.RecycledViewPool().apply {
            setMaxRecycledViews(0, 32)
        }
        private var shelves: List<CachedShelf> = emptyList()

        fun submit(
            newShelves: List<CachedShelf>,
            hostRecycler: RecyclerView? = null,
            preserveFocus: Boolean = false
        ) {
            val sameStructure = preserveFocus &&
                shelves.size == newShelves.size &&
                shelves.indices.all { shelves[it].title == newShelves[it].title }
            shelves = newShelves
            if (sameStructure && hostRecycler != null) {
                for (i in 0 until hostRecycler.childCount) {
                    val child = hostRecycler.getChildAt(i) ?: continue
                    val holder = hostRecycler.getChildViewHolder(child) as? Holder ?: continue
                    val pos = holder.bindingAdapterPosition
                    if (pos in newShelves.indices) {
                        holder.posterAdapter.setShowRankBadges(newShelves[pos].showRankBadges)
                        holder.posterAdapter.submit(newShelves[pos].items)
                    }
                }
            } else {
                notifyDataSetChanged()
            }
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val v = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_catalog_shelf, parent, false)
            val posterAdapter = PosterCatalogAdapter(
                showRankBadges = false,
                onClick = onItemClick,
                onFocused = onItemFocused,
                onLongClick = onItemLongClick,
                onCardClick = onCardClick,
                onCardFocusChanged = onCardFocusChanged
            )
            val holder = Holder(v, posterAdapter)
            holder.recycler.layoutManager = LinearLayoutManager(parent.context, LinearLayoutManager.HORIZONTAL, false)
            holder.recycler.setRecycledViewPool(viewPool)
            holder.recycler.setHasFixedSize(true)
            holder.recycler.adapter = posterAdapter
            return holder
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val shelf = shelves[position]
            holder.title.text = shelf.title
            holder.posterAdapter.setShowRankBadges(shelf.showRankBadges)
            holder.posterAdapter.submit(shelf.items)
        }

        override fun getItemCount(): Int = shelves.size

        class Holder(v: View, val posterAdapter: PosterCatalogAdapter) : RecyclerView.ViewHolder(v) {
            val title: TextView = v.findViewById(R.id.shelfTitle)
            val recycler: RecyclerView = v.findViewById(R.id.shelfRecycler)
        }
    }

    companion object {
        const val EXTRA_MEDIA_TYPE = "media_type"
        const val TYPE_MOVIE = "movie"
        const val TYPE_SERIES = "series"
        private const val FILTER_ALL = "Todos"

        fun launch(context: Context, mediaType: String) {
            val intent = Intent(context, CatalogActivity::class.java).apply {
                putExtra(EXTRA_MEDIA_TYPE, mediaType)
            }
            context.startActivity(intent)
        }
    }
}
