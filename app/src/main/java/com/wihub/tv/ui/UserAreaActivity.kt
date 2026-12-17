package com.wihub.tv.ui

import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.wihub.tv.R
import com.wihub.tv.billing.BillingManager
import com.wihub.tv.catalog.ReleaseDateUtils
import com.wihub.tv.data.CloudSyncManager
import com.wihub.tv.data.WatchProgressDatabase
import com.wihub.tv.data.WatchProgressItem
import com.wihub.tv.player.PlayerActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

class UserAreaActivity : WiHubBaseActivity() {

    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var watchDb: WatchProgressDatabase
    private lateinit var mediaActions: MediaActionsOverlay
    private lateinit var inlineTrailers: InlineTrailerController

    private lateinit var userAcrylicBlurView: ImageView
    private lateinit var userAreaScroll: ScrollView
    private lateinit var userContentContainer: View
    private lateinit var userSidebar: View
    private lateinit var userBrandWordmark: View
    private lateinit var userAreaSummary: TextView
    private lateinit var btnUserAccountStatus: TextView

    private lateinit var userSideSearch: View
    private lateinit var userSideHome: View
    private lateinit var userSideMovies: View
    private lateinit var userSideSeries: View
    private lateinit var userSideLive: View
    private lateinit var userSideProfile: View
    private lateinit var sidebarLabels: List<View>

    private lateinit var userWatchedEmpty: View
    private lateinit var userFavoritesEmpty: View
    private lateinit var userWatchLaterEmpty: View
    private lateinit var userWatchedRecycler: RecyclerView
    private lateinit var userFavoritesRecycler: RecyclerView
    private lateinit var userWatchLaterRecycler: RecyclerView

    private lateinit var watchedAdapter: ContinueWatchingAdapter
    private lateinit var favoritesAdapter: PosterCatalogAdapter
    private lateinit var watchLaterAdapter: PosterCatalogAdapter

    private var isSidebarExpanded: Boolean = false
    private var sidebarWidthAnimator: ValueAnimator? = null
    private var lastContentFocusView: View? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_user_area)

        watchDb = WatchProgressDatabase.getInstance(this)
        WatchProgressDatabase.ensureLibraryCacheLoadedAsync(this)
        inlineTrailers = InlineTrailerController(this, uiScope)
        val rootFrame = findViewById<FrameLayout>(R.id.userAreaRoot)
        mediaActions = MediaActionsOverlay(this, rootFrame, watchDb) {
            loadAllSections()
        }

        bindViews()
        setupSidebar()
        setupRecyclers()
    }

    override fun onResume() {
        super.onResume()
        refreshAccountBadge()
        BillingManager.syncInBackground(this, force = false)
        CloudSyncManager.syncAllInBackground(this, force = false)
        loadAllSections()
    }

    private fun refreshAccountBadge() {
        if (!::btnUserAccountStatus.isInitialized) return
        val snap = BillingManager.refreshLocalEvaluation(this)
        btnUserAccountStatus.text = snap.shortStatusBadge()
    }

    override fun onPause() {
        inlineTrailers.releaseAll()
        super.onPause()
    }

    override fun onDestroy() {
        inlineTrailers.releaseAll()
        sidebarWidthAnimator?.cancel()
        uiScope.cancel()
        super.onDestroy()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (mediaActions.handleKeyEvent(event)) return true
        if (event.action == KeyEvent.ACTION_DOWN) {
            val focused = currentFocus
            if (focused != null) {
                if (isDescendantOf(focused, userSidebar)) {
                    if (event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT || event.keyCode == KeyEvent.KEYCODE_BACK) {
                        setSidebarExpanded(false)
                        focusFirstAvailableContent()
                        return true
                    }
                    return super.dispatchKeyEvent(event)
                }

                if (focused === btnUserAccountStatus) {
                    when (event.keyCode) {
                        KeyEvent.KEYCODE_DPAD_LEFT -> {
                            lastContentFocusView = focused
                            userSideProfile.requestFocus()
                            return true
                        }
                        KeyEvent.KEYCODE_DPAD_DOWN -> {
                            val firstRow = listOf(userWatchedRecycler, userFavoritesRecycler, userWatchLaterRecycler)
                                .firstOrNull { it.visibility == View.VISIBLE && (it.adapter?.itemCount ?: 0) > 0 }
                            if (firstRow != null) {
                                (firstRow.findViewHolderForAdapterPosition(0)?.itemView ?: firstRow.getChildAt(0))
                                    ?.requestFocus()
                                return true
                            }
                        }
                    }
                }

                val rv = findParentRecycler(focused)
                if (rv != null) {
                    val pos = rv.findContainingViewHolder(focused)?.bindingAdapterPosition ?: 0
                    val count = rv.adapter?.itemCount ?: 0
                    when (event.keyCode) {
                        KeyEvent.KEYCODE_DPAD_LEFT -> {
                            if (pos <= 0) {
                                lastContentFocusView = focused
                                userSideProfile.requestFocus()
                                return true
                            }
                        }
                        KeyEvent.KEYCODE_DPAD_RIGHT -> {
                            if (pos >= count - 1) return true
                        }
                        KeyEvent.KEYCODE_DPAD_UP -> {
                            if (moveVerticalRow(rv, focused, down = false)) return true
                        }
                        KeyEvent.KEYCODE_DPAD_DOWN -> {
                            if (moveVerticalRow(rv, focused, down = true)) return true
                        }
                    }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun moveVerticalRow(currentRv: RecyclerView, focused: View, down: Boolean): Boolean {
        val visibleRows = listOf(userWatchedRecycler, userFavoritesRecycler, userWatchLaterRecycler)
            .filter { it.visibility == View.VISIBLE && (it.adapter?.itemCount ?: 0) > 0 }
        val idx = visibleRows.indexOf(currentRv)
        if (idx < 0) return false
        val nextIdx = if (down) idx + 1 else idx - 1
        if (nextIdx !in visibleRows.indices) {
            if (!down && idx == 0) {
                userAreaScroll.smoothScrollTo(0, 0)
                btnUserAccountStatus.requestFocus()
            }
            return true
        }

        val rect = Rect()
        val centerX = if (focused.getGlobalVisibleRect(rect)) rect.centerX() else -1
        val targetRv = visibleRows[nextIdx]
        val best = findClosestChildByCenterX(targetRv, centerX)
            ?: targetRv.findViewHolderForAdapterPosition(0)?.itemView
            ?: targetRv.getChildAt(0)
        best?.requestFocus()
        if (!down && nextIdx == 0) {
            // Returning to the top row must scroll all the way back to y=0 so the
            // "Minha área" header and "Assistidos e onde parou" title are fully visible.
            userAreaScroll.post { userAreaScroll.smoothScrollTo(0, 0) }
        } else if (down && nextIdx == visibleRows.lastIndex) {
            // Reaching the bottom section reveals the generous bottom breathing space cleanly.
            userAreaScroll.post { userAreaScroll.smoothScrollTo(0, userContentContainer.height) }
        }
        return true
    }

    private fun findClosestChildByCenterX(rv: RecyclerView, preferredCenterX: Int): View? {
        if (preferredCenterX < 0 || rv.childCount == 0) return null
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
        return bestChild
    }

    private fun bindViews() {
        userAcrylicBlurView = findViewById(R.id.userAcrylicBlurView)
        AcrylicBackdrop.cachedAcrylicBitmap?.let { userAcrylicBlurView.setImageBitmap(it) }

        userAreaScroll = findViewById(R.id.userAreaScroll)
        userContentContainer = findViewById(R.id.userContentContainer)
        userSidebar = findViewById(R.id.userSidebar)
        userBrandWordmark = findViewById(R.id.userBrandWordmark)
        userAreaSummary = findViewById(R.id.userAreaSummary)
        btnUserAccountStatus = findViewById(R.id.btnUserAccountStatus)
        FocusAnimator.attach(btnUserAccountStatus, 1.05f)
        btnUserAccountStatus.setOnClickListener {
            BillingManager.openAccountOrSupport(this)
        }

        userSideSearch = findViewById(R.id.userSideSearch)
        userSideHome = findViewById(R.id.userSideHome)
        userSideMovies = findViewById(R.id.userSideMovies)
        userSideSeries = findViewById(R.id.userSideSeries)
        userSideLive = findViewById(R.id.userSideLive)
        userSideProfile = findViewById(R.id.userSideProfile)
        userSideProfile.isSelected = true

        sidebarLabels = listOf(
            findViewById(R.id.userSideLabelSearch),
            findViewById(R.id.userSideLabelHome),
            findViewById(R.id.userSideLabelMovies),
            findViewById(R.id.userSideLabelSeries),
            findViewById(R.id.userSideLabelLive),
            findViewById(R.id.userSideLabelProfile)
        )

        userWatchedEmpty = findViewById(R.id.userWatchedEmpty)
        userFavoritesEmpty = findViewById(R.id.userFavoritesEmpty)
        userWatchLaterEmpty = findViewById(R.id.userWatchLaterEmpty)
        userWatchedRecycler = findViewById(R.id.userWatchedRecycler)
        userFavoritesRecycler = findViewById(R.id.userFavoritesRecycler)
        userWatchLaterRecycler = findViewById(R.id.userWatchLaterRecycler)
    }

    private fun setupSidebar() {
        val items = listOf(
            userSideSearch, userSideHome, userSideMovies, userSideSeries, userSideLive, userSideProfile
        )
        items.forEach { v ->
            v.setOnFocusChangeListener { _, _ ->
                setSidebarExpanded(items.any { it.hasFocus() })
            }
        }

        userSideSearch.setOnClickListener {
            startActivity(Intent(this, SearchActivity::class.java))
            finish()
        }
        userSideHome.setOnClickListener { finish() }
        userSideMovies.setOnClickListener {
            if (!BillingManager.ensureStreamingAccess(this)) return@setOnClickListener
            CatalogActivity.launch(this, CatalogActivity.TYPE_MOVIE)
            finish()
        }
        userSideSeries.setOnClickListener {
            if (!BillingManager.ensureStreamingAccess(this)) return@setOnClickListener
            CatalogActivity.launch(this, CatalogActivity.TYPE_SERIES)
            finish()
        }
        userSideLive.setOnClickListener {
            if (!BillingManager.ensureStreamingAccess(this)) return@setOnClickListener
            startActivity(Intent(this, LiveGuideActivity::class.java))
            finish()
        }
        userSideProfile.setOnClickListener {
            setSidebarExpanded(false)
            focusFirstAvailableContent()
        }
    }

    private fun setSidebarExpanded(expanded: Boolean) {
        if (isSidebarExpanded == expanded) return
        isSidebarExpanded = expanded

        val density = resources.displayMetrics.density
        sidebarWidthAnimator = SidebarAnimator.animate(
            sidebar = userSidebar,
            contentToShift = userAreaScroll,
            expanded = expanded,
            collapsedDp = 76f,
            expandedDp = 212f,
            previousAnimator = sidebarWidthAnimator
        )

        if (expanded) {
            userBrandWordmark.visibility = View.VISIBLE
            userBrandWordmark.animate().alpha(1f).translationX(0f).setDuration(200L).start()
        } else {
            userBrandWordmark.animate().alpha(0f).translationX(-8f * density).setDuration(150L)
                .withEndAction {
                    if (!isSidebarExpanded) userBrandWordmark.visibility = View.GONE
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

    private fun setupRecyclers() {
        watchedAdapter = ContinueWatchingAdapter(
            onClick = { item -> resumeOrOpenWatchItem(item) },
            onLongClick = { item, anchor ->
                mediaActions.showForContinueWatching(
                    item = item,
                    anchor = anchor,
                    removeLabel = "Remover do histórico",
                    deleteFromHistory = true
                ) {
                    loadAllSections()
                }
            }
        )
        userWatchedRecycler.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        userWatchedRecycler.adapter = watchedAdapter

        val onUserPosterClick: (com.wihub.tv.catalog.MediaItemSummary, View) -> Unit = click@{ item, cardView ->
            if (!BillingManager.ensureStreamingAccess(this)) return@click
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
                MediaDetailActivity.launch(this, item, originSurface = "user_area")
            }
        }

        val sharedPool = RecyclerView.RecycledViewPool().apply { setMaxRecycledViews(0, 16) }

        favoritesAdapter = PosterCatalogAdapter(
            onClick = { item -> MediaDetailActivity.launch(this, item, originSurface = "user_area") },
            onLongClick = { item, anchor ->
                inlineTrailers.cancelAllPreviews(immediate = true)
                mediaActions.showForMedia(item, anchor)
            },
            onCardClick = onUserPosterClick,
            onCardFocusChanged = { item, cardView, hasFocus ->
                if (hasFocus && !mediaActions.isVisible) {
                    inlineTrailers.onPosterCardFocused(cardView, userFavoritesRecycler, item)
                } else if (!hasFocus) {
                    inlineTrailers.onPosterCardUnfocused(cardView)
                }
            }
        )
        userFavoritesRecycler.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        userFavoritesRecycler.setRecycledViewPool(sharedPool)
        userFavoritesRecycler.setHasFixedSize(true)
        userFavoritesRecycler.adapter = favoritesAdapter

        watchLaterAdapter = PosterCatalogAdapter(
            onClick = { item -> MediaDetailActivity.launch(this, item, originSurface = "user_area") },
            onLongClick = { item, anchor ->
                inlineTrailers.cancelAllPreviews(immediate = true)
                mediaActions.showForMedia(item, anchor)
            },
            onCardClick = onUserPosterClick,
            onCardFocusChanged = { item, cardView, hasFocus ->
                if (hasFocus && !mediaActions.isVisible) {
                    inlineTrailers.onPosterCardFocused(cardView, userWatchLaterRecycler, item)
                } else if (!hasFocus) {
                    inlineTrailers.onPosterCardUnfocused(cardView)
                }
            }
        )
        userWatchLaterRecycler.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        userWatchLaterRecycler.setRecycledViewPool(sharedPool)
        userWatchLaterRecycler.setHasFixedSize(true)
        userWatchLaterRecycler.adapter = watchLaterAdapter
    }

    private fun loadAllSections() {
        uiScope.launch {
            val nowMs = System.currentTimeMillis()
            val (watched, favs, laterEntries) = WatchProgressDatabase.withDb {
                watchDb.refreshLibraryMemoryCache(nowMs)
                Triple(
                    watchDb.listWatchedHistory(30),
                    watchDb.listLibrary(WatchProgressDatabase.LIST_FAVORITE, 50),
                    watchDb.listLibraryEntries(WatchProgressDatabase.LIST_WATCH_LATER, 50)
                )
            }

            // Order "Assistir depois": newly premiered reminders first, then available items, then upcoming soonest first
            val orderedLater = laterEntries.sortedWith(
                compareBy<com.wihub.tv.data.LibraryEntry> { e ->
                    val justReleased = ReleaseDateUtils.isNewlyReleasedSinceSaved(
                        e.item.releasedAt, e.item.releaseInfo, e.savedAsUpcoming, nowMs
                    )
                    when {
                        justReleased -> 0
                        !e.item.isUpcoming(nowMs) -> 1
                        else -> 2
                    }
                }.thenBy { e ->
                    if (e.item.isUpcoming(nowMs)) {
                        ReleaseDateUtils.upcomingSortEpochDay(e.item.releasedAt, e.item.releaseInfo)
                    } else {
                        -e.addedAt
                    }
                }
            )
            val later = orderedLater.map { it.item }
            val justReleasedCount = orderedLater.count { e ->
                ReleaseDateUtils.isNewlyReleasedSinceSaved(
                    e.item.releasedAt, e.item.releaseInfo, e.savedAsUpcoming, nowMs
                )
            }
            val upcomingCount = orderedLater.count { it.item.isUpcoming(nowMs) }

            watchedAdapter.submit(watched)
            userWatchedRecycler.visibility = if (watched.isNotEmpty()) View.VISIBLE else View.GONE
            userWatchedEmpty.visibility = if (watched.isEmpty()) View.VISIBLE else View.GONE

            favoritesAdapter.submit(favs)
            userFavoritesRecycler.visibility = if (favs.isNotEmpty()) View.VISIBLE else View.GONE
            userFavoritesEmpty.visibility = if (favs.isEmpty()) View.VISIBLE else View.GONE

            watchLaterAdapter.submit(later)
            watchLaterAdapter.refreshBadgesOnly()
            userWatchLaterRecycler.visibility = if (later.isNotEmpty()) View.VISIBLE else View.GONE
            userWatchLaterEmpty.visibility = if (later.isEmpty()) View.VISIBLE else View.GONE

            val parts = buildList {
                add("${watched.size} assistido(s)")
                add("${favs.size} favorito(s)")
                add("${later.size} para assistir depois")
                if (justReleasedCount > 0) {
                    add("$justReleasedCount estreia(s) já disponível(is)!")
                }
                if (upcomingCount > 0) {
                    add("$upcomingCount aguardando estreia")
                }
            }
            userAreaSummary.text = parts.joinToString("  ·  ")

            if (currentFocus == null || !currentFocus!!.isShown) {
                userContentContainer.post { focusFirstAvailableContent() }
            }
        }
    }

    private fun focusFirstAvailableContent() {
        val saved = lastContentFocusView
        if (saved != null && saved.isAttachedToWindow && saved.isShown) {
            saved.requestFocus()
            return
        }
        val firstRow = listOf(userWatchedRecycler, userFavoritesRecycler, userWatchLaterRecycler)
            .firstOrNull { it.visibility == View.VISIBLE && (it.adapter?.itemCount ?: 0) > 0 }
        if (firstRow != null) {
            firstRow.post {
                (firstRow.findViewHolderForAdapterPosition(0)?.itemView ?: firstRow.getChildAt(0))
                    ?.requestFocus()
            }
        } else {
            userSideProfile.requestFocus()
        }
    }

    private fun resumeOrOpenWatchItem(item: WatchProgressItem) {
        if (!BillingManager.ensureStreamingAccess(this)) return
        if (item.isCompleted()) {
            MediaDetailActivity.launch(this, item.toMediaSummary(), originSurface = "user_area")
            return
        }
        PlayerActivity.launchVod(
            context = this,
            contentId = item.contentId,
            mediaType = item.mediaType,
            title = item.title,
            subtitle = item.subtitle,
            backdropUrl = item.backdropUrl,
            streamUrl = item.streamUrl,
            streamLabel = item.streamLabel,
            startPositionMs = item.positionMs,
            logoUrl = item.logoUrl,
            sourceManifestUrl = item.sourceManifestUrl
        )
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

    companion object {
        fun launch(context: Context) {
            context.startActivity(Intent(context, UserAreaActivity::class.java))
        }
    }
}
