package com.wihub.tv.ui

import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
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
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load
import com.wihub.tv.R
import com.wihub.tv.billing.BillingManager
import com.wihub.tv.catalog.CatalogCacheManager
import com.wihub.tv.catalog.EpisodeItem
import com.wihub.tv.catalog.MediaItemSummary
import com.wihub.tv.catalog.ReleaseDateUtils
import com.wihub.tv.catalog.ResolvedStream
import com.wihub.tv.catalog.ResolvedTrailer
import com.wihub.tv.catalog.AddonCatalogClient
import com.wihub.tv.catalog.MissingSourceReason
import com.wihub.tv.catalog.TheatricalStatus
import com.wihub.tv.catalog.TrailerRepository
import com.wihub.tv.data.RemoteRulesHolder
import com.wihub.tv.data.WatchProgressDatabase
import com.wihub.tv.data.WiHubConfigStore
import com.wihub.tv.telemetry.TelemetryReporter
import com.wihub.tv.player.DeviceCodecCapabilities
import com.wihub.tv.player.PlayerActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MediaDetailActivity : WiHubBaseActivity() {

    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val addonClient = AddonCatalogClient()
    private lateinit var configStore: WiHubConfigStore

    private lateinit var detailContentContainer: View
    private lateinit var detailSidebar: View
    private lateinit var detailBrandWordmark: View
    private lateinit var sidebarLabels: List<View>
    private lateinit var detailSideSearch: View
    private lateinit var detailSideHome: View
    private lateinit var detailSideMovies: View
    private lateinit var detailSideSeries: View
    private lateinit var detailSideLive: View
    private lateinit var detailSideProfile: View
    private lateinit var detailSideIconMovies: ImageView
    private lateinit var detailSideIconSeries: ImageView
    private lateinit var detailSideLabelMovies: TextView
    private lateinit var detailSideLabelSeries: TextView
    private lateinit var watchDb: WatchProgressDatabase
    private lateinit var mediaActions: MediaActionsOverlay
    private lateinit var btnDetailFavorite: ImageButton
    private lateinit var btnDetailWatchLater: ImageButton
    private lateinit var btnDetailWatched: ImageButton
    private var episodeAdapter: EpisodeAdapter? = null

    private lateinit var detailAcrylicBlurView: ImageView
    private lateinit var detailBackdrop: FeatheredHeroImageView
    private lateinit var detailLogo: ImageView
    private lateinit var detailTitle: TextView
    private lateinit var detailMetaLine: TextView
    private lateinit var detailOverview: TextView
    private lateinit var selectedSourceLabel: TextView
    private lateinit var btnPlayDirect: TextView
    private lateinit var btnChangeSource: ImageButton
    private lateinit var btnWatchTrailer: TextView

    private lateinit var sourcesModalScrim: View
    private lateinit var sourcesModal: View
    private lateinit var streamsStatus: TextView
    private lateinit var streamsRecycler: RecyclerView

    private lateinit var seriesSection: View
    private lateinit var seasonsRecycler: RecyclerView
    private lateinit var episodesRecycler: RecyclerView

    private lateinit var item: MediaItemSummary
    private var originSurface: String = ""
    private var allEpisodes: List<EpisodeItem> = emptyList()
    private var selectedEpisode: EpisodeItem? = null
    private var resolvedStreams: List<ResolvedStream> = emptyList()
    private var resolvedStreamsMediaId: String = ""
    private var lastStreamsResolvedAtMs: Long = 0L
    private val reportedMissingSourceIds = HashSet<String>()
    private var activeResolvingMediaId: String = ""
    private var selectedStream: ResolvedStream? = null
    private var resolvedTrailer: ResolvedTrailer? = null
    private var streamsResolvedOnce: Boolean = false
    private var theatricalStatus: TheatricalStatus = TheatricalStatus.NONE

    private var isSidebarExpanded: Boolean = false
    private var sidebarWidthAnimator: ValueAnimator? = null
    private var lastContentFocusView: View? = null
    private var streamResolveJob: Job? = null
    private var lastRenderedLogoUrl: String? = null
    private var lastRenderedBackdropUrl: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_media_detail)

        configStore = WiHubConfigStore(this)
        originSurface = intent.getStringExtra(EXTRA_ORIGIN_SURFACE)
            ?.takeIf { it.isNotBlank() }
            ?: SessionItem.originSurface
        WatchProgressDatabase.ensureLibraryCacheLoadedAsync(this) {
            if (!isFinishing && !isDestroyed && ::btnDetailFavorite.isInitialized) {
                refreshLibraryButtons()
            }
        }

        val current = SessionItem.item
        if (current == null) {
            finish()
            return
        }
        item = current

        bindViews()
        setupSidebar()
        renderSummary(item)
        loadDetailsAndStreams()
    }

    override fun onResume() {
        super.onResume()
        if (!BillingManager.ensureStreamingAccess(this, finishIfBlocked = true)) return
        if (::watchDb.isInitialized && ::btnDetailWatched.isInitialized) {
            uiScope.launch {
                withContext(Dispatchers.IO) { watchDb.refreshLibraryMemoryCache() }
                refreshLibraryButtons()
                episodeAdapter?.notifyDataSetChanged()
            }
        }
    }

    override fun onDestroy() {
        streamResolveJob?.cancel()
        sidebarWidthAnimator?.cancel()
        uiScope.cancel()
        if (isFinishing && ::item.isInitialized && SessionItem.item === item) {
            SessionItem.item = null
        }
        super.onDestroy()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (::mediaActions.isInitialized && mediaActions.handleKeyEvent(event)) return true
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (sourcesModal.visibility == View.VISIBLE) {
                if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                    closeSourcesModal()
                    return true
                }
                if (FocusAnimator.trapFocusInside(sourcesModal, currentFocus, event)) {
                    return true
                }
                return super.dispatchKeyEvent(event)
            }

            val focused = currentFocus
            if (focused != null) {
                if (isDescendantOf(focused, detailSidebar)) {
                    if (event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT || event.keyCode == KeyEvent.KEYCODE_BACK) {
                        setSidebarExpanded(false)
                        (lastContentFocusView?.takeIf { it.isShown } ?: btnPlayDirect).requestFocus()
                        return true
                    }
                    return super.dispatchKeyEvent(event)
                }

                if (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT && shouldOpenSidebarOnLeft(focused)) {
                    lastContentFocusView = focused
                    detailSideHome.requestFocus()
                    return true
                }

                if (event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    val rv = findParentRecycler(focused)
                    if (rv === seasonsRecycler || rv === episodesRecycler) {
                        val pos = rv.findContainingViewHolder(focused)?.bindingAdapterPosition ?: -1
                        val count = rv.adapter?.itemCount ?: 0
                        if (pos >= 0 && pos >= count - 1) return true
                    }
                }

                if (event.keyCode == KeyEvent.KEYCODE_DPAD_UP &&
                    (focused == btnPlayDirect || focused == btnChangeSource ||
                        focused == btnWatchTrailer || focused == btnDetailFavorite ||
                        focused == btnDetailWatchLater || focused == btnDetailWatched)
                ) {
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun shouldOpenSidebarOnLeft(focused: View): Boolean {
        if (focused === btnPlayDirect) return true
        val rv = findParentRecycler(focused) ?: return false
        if (rv === seasonsRecycler || rv === episodesRecycler) {
            return rv.getChildAdapterPosition(focused) == 0
        }
        return false
    }

    private fun findParentRecycler(view: View): RecyclerView? {
        var cur: View? = view.parent as? View
        while (cur != null) {
            if (cur is RecyclerView) return cur
            cur = cur.parent as? View
        }
        return null
    }

    private fun isDescendantOf(view: View, ancestor: View): Boolean {
        var cur: View? = view
        while (cur != null) {
            if (cur === ancestor) return true
            cur = cur.parent as? View
        }
        return false
    }

    private fun bindViews() {
        detailContentContainer = findViewById(R.id.detailContentContainer)
        detailSidebar = findViewById(R.id.detailSidebar)
        detailBrandWordmark = findViewById(R.id.detailBrandWordmark)

        detailSideSearch = findViewById(R.id.detailSideSearch)
        detailSideHome = findViewById(R.id.detailSideHome)
        detailSideMovies = findViewById(R.id.detailSideMovies)
        detailSideSeries = findViewById(R.id.detailSideSeries)
        detailSideLive = findViewById(R.id.detailSideLive)
        detailSideProfile = findViewById(R.id.detailSideProfile)
        detailSideIconMovies = findViewById(R.id.detailSideIconMovies)
        detailSideIconSeries = findViewById(R.id.detailSideIconSeries)
        detailSideLabelMovies = findViewById(R.id.detailSideLabelMovies)
        detailSideLabelSeries = findViewById(R.id.detailSideLabelSeries)
        sidebarLabels = listOf(
            findViewById(R.id.detailSideLabelSearch),
            findViewById(R.id.detailSideLabelHome),
            detailSideLabelMovies,
            detailSideLabelSeries,
            findViewById(R.id.detailSideLabelLive),
            findViewById(R.id.detailSideLabelProfile)
        )
        watchDb = WatchProgressDatabase.getInstance(this)
        mediaActions = MediaActionsOverlay(
            activity = this,
            hostRoot = findViewById(R.id.detailRoot),
            watchDb = watchDb,
            onLibraryChanged = {
                refreshLibraryButtons()
                episodeAdapter?.notifyDataSetChanged()
            }
        )

        val isSeries = item.type == "series"
        val lime = ContextCompat.getColor(this, R.color.brand_lime)
        val ivory = ContextCompat.getColor(this, R.color.brand_ivory)
        detailSideMovies.isSelected = !isSeries
        detailSideSeries.isSelected = isSeries
        detailSideIconMovies.setColorFilter(if (!isSeries) lime else ivory)
        detailSideIconSeries.setColorFilter(if (isSeries) lime else ivory)
        detailSideLabelMovies.setTextColor(if (!isSeries) lime else ivory)
        detailSideLabelSeries.setTextColor(if (isSeries) lime else ivory)

        detailAcrylicBlurView = findViewById(R.id.detailAcrylicBlurView)
        AcrylicBackdrop.cachedAcrylicBitmap?.let { detailAcrylicBlurView.setImageBitmap(it) }

        detailBackdrop = findViewById(R.id.detailBackdrop)
        // Full-height backdrop for movies; switches to bottom-faded if series has episodes
        detailBackdrop.fadeBottom = false
        detailLogo = findViewById(R.id.detailLogo)
        detailTitle = findViewById(R.id.detailTitle)
        detailMetaLine = findViewById(R.id.detailMetaLine)
        detailOverview = findViewById(R.id.detailOverview)
        selectedSourceLabel = findViewById(R.id.selectedSourceLabel)
        btnPlayDirect = findViewById(R.id.btnPlayDirect)
        btnChangeSource = findViewById(R.id.btnChangeSource)
        btnWatchTrailer = findViewById(R.id.btnWatchTrailer)
        btnDetailFavorite = findViewById(R.id.btnDetailFavorite)
        btnDetailWatchLater = findViewById(R.id.btnDetailWatchLater)
        btnDetailWatched = findViewById(R.id.btnDetailWatched)

        sourcesModalScrim = findViewById(R.id.sourcesModalScrim)
        sourcesModal = findViewById(R.id.sourcesModal)
        streamsStatus = findViewById(R.id.streamsStatus)
        streamsRecycler = findViewById(R.id.streamsRecycler)

        seriesSection = findViewById(R.id.seriesSection)
        seasonsRecycler = findViewById(R.id.seasonsRecycler)
        episodesRecycler = findViewById(R.id.episodesRecycler)

        listOf(btnPlayDirect, btnWatchTrailer).forEach {
            FocusAnimator.attach(it, 1.05f)
        }
        btnWatchTrailer.setOnClickListener {
            val tr = resolvedTrailer
            if (tr != null) {
                PlayerActivity.launchTrailer(this, item, tr, startPositionMs = 0L)
            } else {
                Toast.makeText(this, "Trailer não disponível para este título.", Toast.LENGTH_SHORT).show()
            }
        }
        listOf(btnChangeSource, btnDetailFavorite, btnDetailWatchLater, btnDetailWatched).forEach {
            FocusAnimator.attach(it, 1.09f)
        }
        refreshLibraryButtons()
        btnDetailFavorite.setOnClickListener {
            val added = watchDb.toggleLibraryCached(WatchProgressDatabase.LIST_FAVORITE, item)
            refreshLibraryButtons()
            Toast.makeText(
                this,
                if (added) "Adicionado aos Favoritos" else "Removido dos Favoritos",
                Toast.LENGTH_SHORT
            ).show()
        }
        btnDetailWatchLater.setOnClickListener {
            toggleWatchLaterWithFeedback()
        }
        btnDetailWatched.setOnClickListener {
            toggleTitleWatchedWithFeedback()
        }

        streamsRecycler.layoutManager = LinearLayoutManager(this)
        seasonsRecycler.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        episodesRecycler.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)

        sourcesModalScrim.setOnClickListener { closeSourcesModal() }

        btnPlayDirect.setOnClickListener {
            handlePrimaryActionClick()
        }
        btnChangeSource.setOnClickListener { openSourcesModal() }

        btnPlayDirect.requestFocus()
    }

    private fun toggleWatchLaterWithFeedback() {
        val isUpcoming = item.isUpcoming()
        val added = watchDb.toggleLibraryCached(WatchProgressDatabase.LIST_WATCH_LATER, item)
        refreshLibraryButtons()
        updatePrimaryActionsUi()
        Toast.makeText(
            this,
            when {
                added && isUpcoming -> "Lembrete salvo! Vamos destacar quando estrear"
                added -> "Salvo em Assistir depois"
                isUpcoming -> "Lembrete de estreia removido"
                else -> "Removido de Assistir depois"
            },
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun isCurrentTargetUpcoming(): Boolean {
        val ep = selectedEpisode
        return if (ep != null) ep.isUpcoming() else item.isUpcoming()
    }

    private fun hasPlayableDirectStreamForCurrentTarget(): Boolean {
        val targetId = selectedEpisode?.id ?: item.id
        return resolvedStreamsMediaId == targetId && resolvedStreams.any { it.isDirectHttp }
    }

    private fun handlePrimaryActionClick() {
        val ep = selectedEpisode
        val targetId = ep?.id ?: item.id
        val stream = selectedStream ?: resolvedStreams.firstOrNull { it.isDirectHttp }
        val hasDirectForTarget = stream != null && stream.isDirectHttp && resolvedStreamsMediaId == targetId

        if (hasDirectForTarget) {
            playDirectStream(stream!!, ep)
            return
        }

        if (isCurrentTargetUpcoming()) {
            val tr = resolvedTrailer
            if (tr != null) {
                PlayerActivity.launchTrailer(this, item, tr, startPositionMs = 0L)
            } else {
                toggleWatchLaterWithFeedback()
            }
            return
        }

        // Avoid redundant 18s double-fetch when streams for this exact target just resolved empty
        if (streamsResolvedOnce &&
            resolvedStreamsMediaId == targetId &&
            resolvedStreams.isEmpty() &&
            (System.currentTimeMillis() - lastStreamsResolvedAtMs) < 30_000L
        ) {
            Toast.makeText(
                this,
                "Nenhuma fonte disponível no momento — tentando novamente...",
                Toast.LENGTH_SHORT
            ).show()
            scheduleResolveStreamsFor(targetId)
            return
        }

        // Opens PlayerActivity directly so the cinematic loader resolves fresh sources
        playTargetImmediately(ep)
    }

    private fun updatePrimaryActionsUi() {
        val ep = selectedEpisode
        val isTargetUpcoming = isCurrentTargetUpcoming()
        val hasDirect = hasPlayableDirectStreamForCurrentTarget()
        val hasTrailer = resolvedTrailer != null

        if (isTargetUpcoming && !hasDirect) {
            if (hasTrailer) {
                btnPlayDirect.text = "Ver trailer"
                btnPlayDirect.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_play_dark, 0, 0, 0)
                btnWatchTrailer.visibility = View.GONE
            } else {
                val saved = WatchProgressDatabase.isWatchLaterCached(item.id)
                btnPlayDirect.text = if (saved) "Na sua lista ✓" else "Lembrar na estreia"
                btnPlayDirect.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, 0, 0)
                btnWatchTrailer.visibility = View.GONE
            }
        } else {
            btnPlayDirect.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_play_dark, 0, 0, 0)
            btnPlayDirect.text = when {
                ep != null && isTargetUpcoming -> "Pré-estreia T${ep.season} E${ep.episode}"
                ep != null -> "Assistir T${ep.season} E${ep.episode}"
                isTargetUpcoming -> "Assistir (Pré-estreia)"
                else -> "Assistir"
            }
            if (hasTrailer) {
                if (btnWatchTrailer.visibility != View.VISIBLE) {
                    btnWatchTrailer.alpha = 0f
                    btnWatchTrailer.visibility = View.VISIBLE
                    btnWatchTrailer.animate().alpha(1f).setDuration(240L).start()
                }
            } else {
                btnWatchTrailer.visibility = View.GONE
            }
        }
        updateSelectedSourceLine()
    }

    private fun toggleTitleWatchedWithFeedback() {
        val wasWatched = WatchProgressDatabase.isTitleWatchedCached(item.type, item.id)
        val releasedEpisodes = allEpisodes.filter { !it.isUpcoming() }
        uiScope.launch {
            withContext(Dispatchers.IO) {
                if (item.type == "series") {
                    if (wasWatched) {
                        watchDb.unmarkSeriesWatched(item.id, allEpisodes)
                    } else {
                        watchDb.markSeriesWatched(item, releasedEpisodes)
                    }
                } else {
                    if (wasWatched) {
                        watchDb.unmarkTitleWatched(item.type, item.id)
                    } else {
                        watchDb.markTitleWatched(item)
                    }
                }
            }
            refreshLibraryButtons()
            episodeAdapter?.notifyDataSetChanged()
            Toast.makeText(
                this@MediaDetailActivity,
                when {
                    !wasWatched && item.type == "series" -> "Série e episódios lançados marcados como assistidos"
                    !wasWatched -> "Filme marcado como assistido"
                    item.type == "series" -> "Série desmarcada de assistidos"
                    else -> "Filme desmarcado de assistidos"
                },
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun refreshLibraryButtons() {
        val fav = WatchProgressDatabase.isFavoriteCached(item.id)
        val later = WatchProgressDatabase.isWatchLaterCached(item.id)
        val watched = WatchProgressDatabase.isTitleWatchedCached(item.type, item.id)
        btnDetailFavorite.setImageResource(
            if (fav) R.drawable.ic_nav_favorite_filled else R.drawable.ic_nav_favorite
        )
        btnDetailWatched.setImageResource(
            if (watched) R.drawable.ic_check_circle_lime else R.drawable.ic_check_circle_outline
        )
        btnDetailWatchLater.setImageResource(
            if (later) R.drawable.ic_nav_watch_later_filled else R.drawable.ic_nav_watch_later
        )
    }

    private fun setupSidebar() {
        val items = listOf(
            detailSideSearch,
            detailSideHome,
            detailSideMovies,
            detailSideSeries,
            detailSideLive,
            detailSideProfile
        )
        items.forEach { v ->
            v.setOnFocusChangeListener { _, _ ->
                setSidebarExpanded(items.any { it.hasFocus() })
            }
        }

        detailSideSearch.setOnClickListener {
            startActivity(Intent(this, SearchActivity::class.java))
        }
        detailSideHome.setOnClickListener { finish() }
        detailSideMovies.setOnClickListener {
            CatalogActivity.launch(this, CatalogActivity.TYPE_MOVIE)
        }
        detailSideSeries.setOnClickListener {
            CatalogActivity.launch(this, CatalogActivity.TYPE_SERIES)
        }
        detailSideLive.setOnClickListener {
            startActivity(Intent(this, LiveGuideActivity::class.java))
        }
        detailSideProfile.setOnClickListener {
            UserAreaActivity.launch(this)
        }
    }

    private fun setSidebarExpanded(expanded: Boolean) {
        if (isSidebarExpanded == expanded) return
        isSidebarExpanded = expanded

        val density = resources.displayMetrics.density
        sidebarWidthAnimator = SidebarAnimator.animate(
            sidebar = detailSidebar,
            contentToShift = detailContentContainer,
            expanded = expanded,
            collapsedDp = 82f,
            expandedDp = 224f,
            previousAnimator = sidebarWidthAnimator
        )

        detailBrandWordmark.animate().cancel()
        if (expanded) {
            detailBrandWordmark.visibility = View.VISIBLE
            detailBrandWordmark.animate().alpha(1f).translationX(0f).setDuration(220L).start()
        } else {
            detailBrandWordmark.animate().alpha(0f).translationX(-14f * density).setDuration(180L).withEndAction {
                if (!isSidebarExpanded) detailBrandWordmark.visibility = View.GONE
            }.start()
        }

        sidebarLabels.forEach { label ->
            label.animate().cancel()
            if (expanded) {
                label.visibility = View.VISIBLE
                label.animate().alpha(1f).setDuration(200L).start()
            } else {
                label.animate().alpha(0f).setDuration(120L).withEndAction {
                    if (!isSidebarExpanded) label.visibility = View.GONE
                }.start()
            }
        }
    }

    private fun openSourcesModal() {
        if (resolvedStreams.isEmpty()) {
            Toast.makeText(this, "Nenhuma fonte HTTP encontrada para este título.", Toast.LENGTH_SHORT).show()
            return
        }
        streamsRecycler.adapter = StreamsAdapter(
            items = resolvedStreams,
            selected = selectedStream,
            onClick = { s ->
                selectedStream = s
                updateSelectedSourceLine()
                closeSourcesModal()
                Toast.makeText(this, "Fonte selecionada!", Toast.LENGTH_SHORT).show()
            }
        )
        FocusAnimator.showPopoverElastic(sourcesModal, sourcesModalScrim, btnChangeSource)
        streamsRecycler.post {
            streamsRecycler.getChildAt(0)?.requestFocus()
        }
    }

    private fun closeSourcesModal() {
        if (sourcesModal.visibility != View.VISIBLE) return
        FocusAnimator.hidePopover(sourcesModal, sourcesModalScrim, btnChangeSource)
        btnPlayDirect.requestFocus()
    }

    private fun renderSummary(summary: MediaItemSummary) {
        detailTitle.text = summary.name
        if (summary.logoUrl != lastRenderedLogoUrl) {
            lastRenderedLogoUrl = summary.logoUrl
            detailTitle.visibility = View.VISIBLE
            detailLogo.visibility = View.GONE
            if (summary.logoUrl.isNotBlank()) {
                detailLogo.load(summary.logoUrl) {
                    crossfade(false)
                    bitmapConfig(Bitmap.Config.ARGB_8888)
                    size(420, 120)
                    listener(
                        onSuccess = { _, _ ->
                            detailLogo.visibility = View.VISIBLE
                            detailTitle.visibility = View.GONE
                        },
                        onError = { _, _ ->
                            detailLogo.visibility = View.GONE
                            detailTitle.visibility = View.VISIBLE
                        }
                    )
                }
            } else {
                detailLogo.dispose()
                detailLogo.setImageDrawable(null)
            }
        }

        // Single clean metadata line: Em breve / Filme/Série (Lime) • Estreia/Ano • ★ Nota • Gêneros • Nos cinemas
        val sb = SpannableStringBuilder()
        val isUpcoming = summary.isUpcoming()
        val leadLabel = when {
            isUpcoming -> "Em breve"
            theatricalStatus == TheatricalStatus.CAM_ONLY -> "Nos cinemas · CAM"
            theatricalStatus == TheatricalStatus.NO_DIGITAL_YET -> "Nos cinemas"
            else -> summary.typeLabelPt()
        }
        sb.append(leadLabel)
        sb.setSpan(ForegroundColorSpan(Color.parseColor("#DDF477")), 0, leadLabel.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.setSpan(StyleSpan(Typeface.BOLD), 0, leadLabel.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)

        val parts = if (isUpcoming) {
            buildList {
                add(summary.typeLabelPt())
                add(summary.upcomingCountdownText())
                if (summary.genres.isNotEmpty()) add(summary.genres.take(3).joinToString(" · "))
            }
        } else {
            buildList {
                if (theatricalStatus != TheatricalStatus.NONE) add(summary.typeLabelPt())
                if (summary.releaseInfo.isNotBlank()) add(summary.releaseInfo)
                if (summary.imdbRating.isNotBlank()) add("★ ${summary.imdbRating.replace('.', ',')}")
                if (summary.genres.isNotEmpty()) add(summary.genres.take(3).joinToString(" · "))
                add("PT-BR")
            }
        }
        sb.append("   •   ")
        sb.append(parts.joinToString("   •   "))
        detailMetaLine.text = sb

        detailOverview.text = summary.description.ifBlank {
            if (isUpcoming) {
                "Título previsto para estrear em breve. Assista ao trailer oficial ou salve na sua lista para ser avisado."
            } else {
                "Sinopse disponível ao carregar detalhes."
            }
        }
        updatePrimaryActionsUi()

        val bg = ImageUrlOptimizer.optimizeBackdropUrl(summary.bestBackdrop())
        if (bg != lastRenderedBackdropUrl) {
            lastRenderedBackdropUrl = bg
            if (bg.isNotBlank()) {
                detailBackdrop.load(bg) {
                    crossfade(false)
                    bitmapConfig(Bitmap.Config.RGB_565)
                    size(1180, 620)
                }
            } else {
                detailBackdrop.dispose()
                detailBackdrop.setImageDrawable(null)
            }
        }
    }

    private fun loadDetailsAndStreams() {
        // Resolve official trailer in parallel so "Ver trailer" appears as soon as available
        uiScope.launch {
            val trailer = TrailerRepository.resolveTrailer(item)
            if (trailer != null) {
                resolvedTrailer = trailer
                updatePrimaryActionsUi()
            }
        }
        uiScope.launch {
            val isSeries = item.type == "series"
            val hasEpisodeSuffix = item.id.contains(":")
            val optimisticTargetId = when {
                !isSeries || hasEpisodeSuffix -> item.id
                item.id.startsWith("tt", ignoreCase = true) -> "${item.id}:1:1"
                else -> null
            }
            if (optimisticTargetId != null) {
                scheduleResolveStreamsFor(optimisticTargetId)
            }

            val preferredManifest = if (!item.id.startsWith("tt", ignoreCase = true) && item.sourceManifestUrl.isNotBlank()) {
                item.sourceManifestUrl
            } else {
                AddonCatalogClient.FENIXFLIX_MANIFEST
            }
            val details = addonClient.fetchMeta(item.type, item.id, preferredManifest)
            if (details != null) {
                item = if (details.summary.sourceManifestUrl.contains("fenixflix", ignoreCase = true)) {
                    // Always prefer FenixFlix PT-BR title & synopsis over English Cinemeta text
                    CatalogCacheManager.mergePreferPortuguese(item, details.summary)
                } else {
                    details.summary.copy(
                        name = item.name.ifBlank { details.summary.name },
                        description = item.description.ifBlank { details.summary.description },
                        posterUrl = item.posterUrl.ifBlank { details.summary.posterUrl },
                        imdbRating = details.summary.imdbRating.ifBlank { item.imdbRating },
                        sourceManifestUrl = item.sourceManifestUrl.ifBlank { details.summary.sourceManifestUrl },
                        releasedAt = ReleaseDateUtils.preferRicherDate(item.releasedAt, details.summary.releasedAt)
                    )
                }
                CatalogCacheManager.putCachedMeta(item)
                if (item.releasedAt.isNotBlank()) {
                    val itemId = item.id
                    val relAt = item.releasedAt
                    WatchProgressDatabase.ioScope.launch {
                        runCatching { watchDb.updateLibraryReleaseDate(itemId, relAt) }
                    }
                }
                renderSummary(item)
                if (isSeries && details.episodes.isNotEmpty()) {
                    allEpisodes = details.episodes
                    setupSeriesUi(details.episodes)
                }
            }

            val ep = selectedEpisode
            if (ep != null) {
                if (ep.id != resolvedStreamsMediaId && ep.id != activeResolvingMediaId) {
                    scheduleResolveStreamsFor(ep.id)
                }
            } else if (isSeries && !hasEpisodeSuffix) {
                if (optimisticTargetId == null) {
                    resolveStreamsFor(item.id)
                    if (resolvedStreams.isEmpty()) {
                        resolveStreamsFor("${item.id}:1:1")
                    }
                } else {
                    streamResolveJob?.join()
                    if (resolvedStreams.isEmpty()) {
                        resolveStreamsFor(item.id)
                    }
                }
            }
        }
    }

    private fun setupSeriesUi(episodes: List<EpisodeItem>) {
        seriesSection.visibility = View.VISIBLE
        // Series with episodes: keep top edge 100% clean (no top shadow!) and extend both image &
        // bottom feathering further down toward the episodes row
        val density = resources.displayMetrics.density
        detailBackdrop.fadeTop = false
        detailBackdrop.fadeBottom = true
        detailBackdrop.bottomFadeStartFraction = 0.68f
        val lp = (detailBackdrop.layoutParams as? FrameLayout.LayoutParams)
            ?: FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (560f * density).toInt())
        lp.height = (560f * density).toInt()
        lp.topMargin = 0
        detailBackdrop.layoutParams = lp

        val seasons = episodes.map { it.season }.distinct().sorted()
        var currentSeason = seasons.firstOrNull() ?: 1
        val initialSeasonEps = episodes.filter { it.season == currentSeason }
        selectedEpisode = initialSeasonEps.firstOrNull { !it.isUpcoming() } ?: initialSeasonEps.firstOrNull()

        lateinit var seasonAdapter: SeasonAdapter
        val openEpisode: (EpisodeItem) -> Unit = { ep ->
            selectedEpisode = ep
            updatePrimaryActionsUi()
            val hasDirectForEp = resolvedStreamsMediaId == ep.id && resolvedStreams.any { it.isDirectHttp }
            if (hasDirectForEp) {
                val stream = selectedStream?.takeIf { it.isDirectHttp }
                    ?: resolvedStreams.first { it.isDirectHttp }
                playDirectStream(stream, ep)
            } else if (ep.isUpcoming()) {
                val countdown = ReleaseDateUtils.formatDetailCountdown(ep.releasedAt)
                Toast.makeText(
                    this,
                    "T${ep.season} E${ep.episode} · $countdown",
                    Toast.LENGTH_SHORT
                ).show()
                if (resolvedStreamsMediaId != ep.id && activeResolvingMediaId != ep.id) {
                    scheduleResolveStreamsFor(ep.id)
                }
            } else {
                playTargetImmediately(ep)
            }
        }
        val epAdapter = EpisodeAdapter(
            onClick = openEpisode,
            onLongClick = { ep, anchor ->
                if (!ep.isUpcoming()) {
                    val released = allEpisodes.filter { !it.isUpcoming() }
                    mediaActions.showForEpisode(
                        series = item,
                        episode = ep,
                        allReleasedEpisodes = released,
                        anchor = anchor,
                        onPlay = { openEpisode(ep) },
                        onChanged = {
                            refreshLibraryButtons()
                            episodeAdapter?.notifyDataSetChanged()
                        }
                    )
                }
            }
        )
        episodeAdapter = epAdapter
        episodesRecycler.adapter = epAdapter

        seasonAdapter = SeasonAdapter(seasons, currentSeason) { s ->
            currentSeason = s
            seasonAdapter.setSelected(s)
            val filtered = episodes.filter { it.season == s }
            epAdapter.submit(filtered)
            selectedEpisode = filtered.firstOrNull { !it.isUpcoming() } ?: filtered.firstOrNull()
            updatePrimaryActionsUi()
            selectedEpisode?.let { ep ->
                scheduleResolveStreamsFor(ep.id)
            }
        }
        seasonsRecycler.adapter = seasonAdapter
        epAdapter.submit(initialSeasonEps)
        updatePrimaryActionsUi()
    }

    private fun scheduleResolveStreamsFor(mediaId: String) {
        streamResolveJob?.cancel()
        streamResolveJob = uiScope.launch {
            resolveStreamsFor(mediaId)
        }
    }

    private suspend fun resolveStreamsFor(mediaId: String) {
        activeResolvingMediaId = mediaId
        streamsResolvedOnce = false
        val addons = withContext(Dispatchers.IO) { configStore.load().addons }
        val streamAddons = addons.filter { it.enabled && !AddonCatalogClient.isPureCatalogAddon(it.manifestUrl) }
        if (streamAddons.isEmpty()) {
            resolvedStreams = emptyList()
            resolvedStreamsMediaId = mediaId
            selectedStream = null
            streamsResolvedOnce = true
            theatricalStatus = ReleaseDateUtils.detectTheatricalStatus(item, emptyList())
            btnChangeSource.visibility = View.GONE
            renderSummary(item)
            selectedSourceLabel.text = "Nenhuma fonte HTTP configurada · ajuste em wihub.app/conta"
            return
        }
        selectedSourceLabel.text = if (isCurrentTargetUpcoming()) {
            "Ainda não lançado · verificando pré-estreia e trailer..."
        } else {
            "Buscando fontes em PT-BR..."
        }
        val diag = addonClient.fetchStreamsFromAddonsWithDiagnostics(
            addons = streamAddons,
            type = item.type,
            mediaId = mediaId,
            preferredSourceManifestUrl = item.sourceManifestUrl
        )
        val caps = DeviceCodecCapabilities.inspect(this)
        val rules = RemoteRulesHolder.get()
        val streams = ResolvedStream.prioritizeStreams(
            streams = diag.streams,
            failedServerKeys = PlayerActivity.SessionHolder.failedServersSnapshot(),
            supports4k = caps.supports4kVideo,
            supportsDts = caps.supportsDtsAudio,
            supportsTrueHd = caps.supportsTrueHdAudio,
            demotedStreamHosts = rules.demotedStreamHosts.toSet(),
            blockedStreamHosts = rules.blockedStreamHosts.toSet()
        )
        resolvedStreams = streams
        resolvedStreamsMediaId = mediaId
        lastStreamsResolvedAtMs = System.currentTimeMillis()
        selectedStream = streams.firstOrNull()
        streamsResolvedOnce = true
        theatricalStatus = ReleaseDateUtils.detectTheatricalStatus(item, streams)

        // Report missing/unplayable source diagnostics once per mediaId per screen session
        if (!isCurrentTargetUpcoming() && reportedMissingSourceIds.add(mediaId)) {
            val missingReason = MissingSourceReason.classify(
                playableHttpStreams = streams,
                torrentOnlyCount = diag.torrentOnlyCount,
                hadTimeout = diag.hadTimeout,
                theatricalStatus = theatricalStatus
            )
            if (missingReason != null) {
                TelemetryReporter.recordMissingSource(
                    contentId = mediaId,
                    title = item.name,
                    mediaType = item.type,
                    reason = missingReason.wireValue,
                    addonsTried = diag.addonsTried,
                    sourcesCount = diag.rawTotalCount
                )
            }
        }

        btnChangeSource.visibility = if (streams.size > 1) View.VISIBLE else View.GONE
        streamsStatus.text = "${streams.size} fonte(s) disponível(is) direto no WiHub · OK para selecionar"
        renderSummary(item)
    }

    private fun updateSelectedSourceLine() {
        val sel = selectedStream
        val ep = selectedEpisode
        val isTargetUpcoming = isCurrentTargetUpcoming()
        selectedSourceLabel.text = when {
            sel != null && isTargetUpcoming ->
                "Pré-estreia disponível: ${sel.title}"
            sel != null && theatricalStatus == TheatricalStatus.CAM_ONLY ->
                "Em cartaz nos cinemas · apenas versão CAM/TS no momento: ${sel.title}"
            sel != null ->
                "Fonte selecionada: ${sel.title}"
            isTargetUpcoming && !streamsResolvedOnce ->
                "Ainda não lançado · verificando pré-estreia e trailer..."
            isTargetUpcoming -> {
                val countdown = if (ep != null && ep.isUpcoming()) {
                    "T${ep.season} E${ep.episode} · ${ReleaseDateUtils.formatDetailCountdown(ep.releasedAt)}"
                } else {
                    item.upcomingCountdownText()
                }
                val hint = if (WatchProgressDatabase.isWatchLaterCached(item.id)) {
                    "salvo na sua lista para aviso na estreia"
                } else {
                    "salve em Assistir depois para ser avisado"
                }
                "$countdown · $hint"
            }
            !streamsResolvedOnce ->
                "Buscando fontes em PT-BR..."
            theatricalStatus == TheatricalStatus.NO_DIGITAL_YET ->
                "Em cartaz nos cinemas · aguardando versão digital — salve em Assistir depois"
            else ->
                "Nenhuma fonte disponível no momento"
        }
    }

    private fun playDirectStream(stream: ResolvedStream, ep: EpisodeItem?) {
        val url = stream.directHttpUrl ?: return
        val subtitle = if (ep != null) "T${ep.season} E${ep.episode} · ${ep.title}" else item.releaseInfo
        val contentId = ep?.id ?: item.id
        val directList = resolvedStreams.filter { it.isDirectHttp }
        val startIdx = directList.indexOfFirst { it.directHttpUrl == url }.coerceAtLeast(0)
        val epIdx = if (ep != null) allEpisodes.indexOfFirst { it.id == ep.id } else -1
        PlayerActivity.launchVod(
            context = this,
            contentId = contentId,
            mediaType = item.type,
            title = item.name,
            subtitle = subtitle,
            backdropUrl = ep?.thumbnailUrl?.ifBlank { item.bestBackdrop() } ?: item.bestBackdrop(),
            streamUrl = url,
            streamLabel = stream.title,
            startPositionMs = 0L,
            logoUrl = item.logoUrl,
            candidateStreams = directList,
            initialStreamIndex = startIdx,
            seriesEpisodes = if (item.type == "series") allEpisodes else emptyList(),
            currentEpisodeIndex = epIdx,
            streamsPreloaded = true,
            httpHeaders = stream.httpHeaders,
            sourceManifestUrl = item.sourceManifestUrl,
            originSurface = originSurface
        )
    }

    private fun playTargetImmediately(ep: EpisodeItem?) {
        val subtitle = if (ep != null) "T${ep.season} E${ep.episode} · ${ep.title}" else item.releaseInfo
        val contentId = ep?.id ?: item.id
        val epIdx = if (ep != null) allEpisodes.indexOfFirst { it.id == ep.id } else -1
        PlayerActivity.launchVod(
            context = this,
            contentId = contentId,
            mediaType = item.type,
            title = item.name,
            subtitle = subtitle,
            backdropUrl = ep?.thumbnailUrl?.ifBlank { item.bestBackdrop() } ?: item.bestBackdrop(),
            streamUrl = "",
            streamLabel = "",
            startPositionMs = 0L,
            logoUrl = item.logoUrl,
            candidateStreams = emptyList(),
            initialStreamIndex = 0,
            seriesEpisodes = if (item.type == "series") allEpisodes else emptyList(),
            currentEpisodeIndex = epIdx,
            sourceManifestUrl = item.sourceManifestUrl,
            originSurface = originSurface
        )
    }

    private class StreamsAdapter(
        private val items: List<ResolvedStream>,
        private val selected: ResolvedStream?,
        private val onClick: (ResolvedStream) -> Unit
    ) : RecyclerView.Adapter<StreamsAdapter.Holder>() {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_stream_option, parent, false)
            FocusAnimator.attach(v, 1.02f)
            return Holder(v)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val s = items[position]
            val isSel = selected != null && s.directHttpUrl == selected.directHttpUrl && s.title == selected.title
            holder.check.visibility = if (isSel) View.VISIBLE else View.INVISIBLE
            holder.badge.text = "WIHUB"
            holder.title.text = s.title
            holder.addon.text = s.addonName
            holder.itemView.setOnClickListener { onClick(s) }
        }

        override fun getItemCount(): Int = items.size

        class Holder(v: View) : RecyclerView.ViewHolder(v) {
            val check: TextView = v.findViewById(R.id.streamSelectedCheck)
            val badge: TextView = v.findViewById(R.id.streamTypeBadge)
            val title: TextView = v.findViewById(R.id.streamTitle)
            val addon: TextView = v.findViewById(R.id.streamAddon)
        }
    }

    private class SeasonAdapter(
        private val seasons: List<Int>,
        private var selected: Int,
        private val onSelect: (Int) -> Unit
    ) : RecyclerView.Adapter<SeasonAdapter.Holder>() {

        fun setSelected(s: Int) {
            selected = s
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val tv = LayoutInflater.from(parent.context).inflate(R.layout.item_category_pill, parent, false) as TextView
            tv.layoutParams = ViewGroup.MarginLayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                (38 * parent.resources.displayMetrics.density).toInt()
            ).apply {
                marginEnd = (8 * parent.resources.displayMetrics.density).toInt()
            }
            FocusAnimator.attach(tv, 1.04f)
            return Holder(tv)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val s = seasons[position]
            holder.tv.text = "Temporada $s"
            holder.tv.isSelected = (s == selected)
            holder.tv.setOnClickListener { onSelect(s) }
        }

        override fun getItemCount(): Int = seasons.size

        class Holder(val tv: TextView) : RecyclerView.ViewHolder(tv)
    }

    private class EpisodeAdapter(
        private val onClick: (EpisodeItem) -> Unit,
        private val onLongClick: ((EpisodeItem, View) -> Unit)? = null
    ) : RecyclerView.Adapter<EpisodeAdapter.Holder>() {

        private var items: List<EpisodeItem> = emptyList()

        init {
            setHasStableIds(true)
        }

        override fun getItemId(position: Int): Long = items[position].id.hashCode().toLong()

        fun submit(list: List<EpisodeItem>) {
            if (items == list) return
            val oldList = items
            val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
                override fun getOldListSize(): Int = oldList.size
                override fun getNewListSize(): Int = list.size
                override fun areItemsTheSame(oldPos: Int, newPos: Int): Boolean =
                    oldList[oldPos].id == list[newPos].id
                override fun areContentsTheSame(oldPos: Int, newPos: Int): Boolean =
                    oldList[oldPos] == list[newPos]
            })
            items = list
            diff.dispatchUpdatesTo(this)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_media_card, parent, false)
            RoundedOutline.apply(v, 14f)
            FocusAnimator.attach(v, 1.05f)
            val holder = Holder(v)
            FocusAnimator.attachLongPressOk(
                view = v,
                onClick = { holder.boundEp?.let(onClick) },
                onLongClick = onLongClick?.let { cb ->
                    { view -> holder.boundEp?.let { ep -> cb(ep, view) } }
                }
            )
            return holder
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val ep = items[position]
            holder.boundEp = ep
            holder.title.text = "E${ep.episode} · ${ep.title}"
            val upcoming = ep.isUpcoming()
            val watched = !upcoming && WatchProgressDatabase.isEpisodeWatchedCached(ep.id)
            holder.watchedBadge.visibility = if (watched) View.VISIBLE else View.GONE
            if (upcoming) {
                val dateLabel = ReleaseDateUtils.formatCompactDate(ep.releasedAt)
                holder.meta.text = "T${ep.season} · Estreia $dateLabel"
                holder.rating.text = "EM BREVE"
                holder.rating.visibility = View.VISIBLE
                holder.backdrop.alpha = 0.62f
            } else {
                holder.meta.text = "Temporada ${ep.season}"
                holder.rating.visibility = View.GONE
                holder.backdrop.alpha = if (watched) 0.78f else 1.0f
            }
            val thumb = ImageUrlOptimizer.optimizeBackdropUrl(ep.thumbnailUrl)
            if (thumb.isNotBlank()) {
                holder.backdrop.load(thumb) {
                    crossfade(false)
                    bitmapConfig(Bitmap.Config.RGB_565)
                    size(320, 180)
                }
            } else {
                holder.backdrop.dispose()
                holder.backdrop.setImageDrawable(null)
            }
        }

        override fun getItemCount(): Int = items.size

        class Holder(v: View) : RecyclerView.ViewHolder(v) {
            var boundEp: EpisodeItem? = null
            val backdrop: ImageView = v.findViewById(R.id.mediaBackdrop)
            val title: TextView = v.findViewById(R.id.mediaTitle)
            val meta: TextView = v.findViewById(R.id.mediaMeta)
            val rating: TextView = v.findViewById(R.id.mediaRating)
            val watchedBadge: TextView = v.findViewById(R.id.mediaWatchedBadge)
        }
    }

    object SessionItem {
        var item: MediaItemSummary? = null
        var originSurface: String = ""
    }

    companion object {
        private const val EXTRA_ORIGIN_SURFACE = "extra_origin_surface"

        fun launch(context: Context, summary: MediaItemSummary, originSurface: String = "") {
            SessionItem.item = summary
            SessionItem.originSurface = originSurface
            context.startActivity(
                Intent(context, MediaDetailActivity::class.java).apply {
                    if (originSurface.isNotBlank()) {
                        putExtra(EXTRA_ORIGIN_SURFACE, originSurface)
                    }
                }
            )
        }
    }
}
