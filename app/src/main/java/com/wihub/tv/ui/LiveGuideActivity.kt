package com.wihub.tv.ui

import android.animation.ValueAnimator
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.wihub.tv.R
import com.wihub.tv.billing.BillingManager
import com.wihub.tv.billing.GraceBannerController
import com.wihub.tv.iptv.IptvRepository
import com.wihub.tv.iptv.LiveChannelWithNow
import com.wihub.tv.iptv.LiveChannelWithSchedule
import com.wihub.tv.player.PlayerActivity
import com.wihub.tv.setup.SetupServerActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class LiveGuideActivity : WiHubBaseActivity() {

    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var iptvRepo: IptvRepository

    private lateinit var liveAcrylicBlurView: ImageView
    private lateinit var liveContentContainer: View
    private lateinit var liveSidebar: View
    private lateinit var liveBrandWordmark: View
    private lateinit var sidebarLabels: List<View>
    private lateinit var liveSideSearch: View
    private lateinit var liveSideHome: View
    private lateinit var liveSideMovies: View
    private lateinit var liveSideSeries: View
    private lateinit var liveSideLive: View
    private lateinit var liveSideProfile: View

    private lateinit var statusText: TextView
    private lateinit var emptyText: TextView
    private lateinit var btnToggleViewMode: TextView
    private lateinit var btnRefresh: TextView
    private lateinit var btnSetup: TextView
    private lateinit var categoriesRecycler: RecyclerView

    private lateinit var guideCombinedContainer: View
    private lateinit var quickChannelsRecycler: RecyclerView
    private lateinit var epgTimeHeader: EpgTimeHeaderView
    private lateinit var epgGridRecycler: RecyclerView
    private lateinit var channelsGridRecycler: RecyclerView

    private lateinit var categoryAdapter: CategoryAdapter
    private lateinit var quickChannelAdapter: LiveChannelAdapter
    private lateinit var cardsGridAdapter: LiveChannelAdapter
    private lateinit var epgScheduleAdapter: EpgScheduleAdapter

    private var selectedCategory: String = CAT_ALL
    private var showCardsOnlyMode: Boolean = false
    private var currentWindow: EpgTimeWindow = EpgTimeWindow.current()
    private var currentScheduleList: List<LiveChannelWithSchedule> = emptyList()
    private var loadJob: Job? = null

    private var isSidebarExpanded: Boolean = false
    private var sidebarWidthAnimator: ValueAnimator? = null
    private var lastContentFocusView: View? = null

    private val epgClockTicker = object : Runnable {
        override fun run() {
            currentWindow = EpgTimeWindow.current()
            epgTimeHeader.setTimeWindow(currentWindow)
            epgScheduleAdapter.updateWindow(currentWindow)
            mainHandler.postDelayed(this, 60_000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_live_guide)

        iptvRepo = IptvRepository(this)
        bindViews()
        setupSidebar()
        applyViewMode()
    }

    override fun onResume() {
        super.onResume()
        if (!BillingManager.ensureStreamingAccess(this, finishIfBlocked = true)) return
        GraceBannerController.bind(this, findViewById(R.id.liveGraceBanner), BillingManager.currentSnapshot(this))
        currentWindow = EpgTimeWindow.current()
        epgTimeHeader.setTimeWindow(currentWindow)
        mainHandler.removeCallbacks(epgClockTicker)
        mainHandler.postDelayed(epgClockTicker, 60_000L)
        syncAndLoad(force = false)
    }

    override fun onPause() {
        mainHandler.removeCallbacks(epgClockTicker)
        super.onPause()
    }

    override fun onDestroy() {
        sidebarWidthAnimator?.cancel()
        mainHandler.removeCallbacks(epgClockTicker)
        uiScope.cancel()
        super.onDestroy()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            val focused = currentFocus
            if (focused != null) {
                if (isDescendantOf(focused, liveSidebar)) {
                    if (event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT || event.keyCode == KeyEvent.KEYCODE_BACK) {
                        setSidebarExpanded(false)
                        val fallback = if (showCardsOnlyMode) channelsGridRecycler else epgGridRecycler
                        (lastContentFocusView?.takeIf { it.isShown } ?: fallback).requestFocus()
                        return true
                    }
                    return super.dispatchKeyEvent(event)
                }

                if (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT && shouldOpenSidebarOnLeft(focused)) {
                    lastContentFocusView = focused
                    liveSideLive.requestFocus()
                    return true
                }

                if (event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    listOf(categoriesRecycler, quickChannelsRecycler).forEach { rv ->
                        if (isDescendantOf(focused, rv)) {
                            val pos = rv.findContainingViewHolder(focused)?.bindingAdapterPosition ?: -1
                            val count = rv.adapter?.itemCount ?: 0
                            if (pos >= 0 && pos >= count - 1) return true
                        }
                    }
                }

                // Prevent pressing UP on top header buttons from jumping sideways into Sidebar
                if (event.keyCode == KeyEvent.KEYCODE_DPAD_UP &&
                    (focused == btnToggleViewMode || focused == btnRefresh || focused == btnSetup)
                ) {
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun shouldOpenSidebarOnLeft(focused: View): Boolean {
        if (focused == btnToggleViewMode) return true
        if (isDescendantOf(focused, epgGridRecycler)) return true
        if (isDescendantOf(focused, categoriesRecycler)) {
            val holder = categoriesRecycler.findContainingViewHolder(focused)
            return holder == null || holder.bindingAdapterPosition <= 0
        }
        if (isDescendantOf(focused, quickChannelsRecycler)) {
            val holder = quickChannelsRecycler.findContainingViewHolder(focused)
            return holder == null || holder.bindingAdapterPosition <= 0
        }
        if (isDescendantOf(focused, channelsGridRecycler)) {
            val holder = channelsGridRecycler.findContainingViewHolder(focused)
            val pos = holder?.bindingAdapterPosition ?: 0
            return pos % 4 == 0
        }
        return false
    }

    private fun isDescendantOf(child: View, ancestor: View): Boolean {
        var curr: View? = child
        while (curr != null) {
            if (curr === ancestor) return true
            curr = curr.parent as? View
        }
        return false
    }

    private fun bindViews() {
        liveAcrylicBlurView = findViewById(R.id.liveAcrylicBlurView)
        AcrylicBackdrop.cachedAcrylicBitmap?.let { liveAcrylicBlurView.setImageBitmap(it) }

        liveContentContainer = findViewById(R.id.liveContentContainer)
        liveSidebar = findViewById(R.id.liveSidebar)
        liveBrandWordmark = findViewById(R.id.liveBrandWordmark)
        liveSideSearch = findViewById(R.id.liveSideSearch)
        liveSideHome = findViewById(R.id.liveSideHome)
        liveSideMovies = findViewById(R.id.liveSideMovies)
        liveSideSeries = findViewById(R.id.liveSideSeries)
        liveSideLive = findViewById(R.id.liveSideLive)
        liveSideProfile = findViewById(R.id.liveSideProfile)
        liveSideLive.isSelected = true
        sidebarLabels = listOf(
            findViewById(R.id.liveSideLabelSearch),
            findViewById(R.id.liveSideLabelHome),
            findViewById(R.id.liveSideLabelMovies),
            findViewById(R.id.liveSideLabelSeries),
            findViewById(R.id.liveSideLabelLive),
            findViewById(R.id.liveSideLabelProfile)
        )

        statusText = findViewById(R.id.guideStatus)
        emptyText = findViewById(R.id.emptyGuideText)
        btnToggleViewMode = findViewById(R.id.btnToggleViewMode)
        btnRefresh = findViewById(R.id.btnRefreshIptv)
        btnSetup = findViewById(R.id.btnGuideSetup)
        categoriesRecycler = findViewById(R.id.categoriesRecycler)

        guideCombinedContainer = findViewById(R.id.guideCombinedContainer)
        quickChannelsRecycler = findViewById(R.id.quickChannelsRecycler)
        epgTimeHeader = findViewById(R.id.epgTimeHeader)
        epgGridRecycler = findViewById(R.id.epgGridRecycler)
        channelsGridRecycler = findViewById(R.id.channelsGridRecycler)

        listOf(btnToggleViewMode, btnRefresh, btnSetup).forEach {
            FocusAnimator.attach(it, 1.04f)
        }

        btnToggleViewMode.setOnClickListener {
            showCardsOnlyMode = !showCardsOnlyMode
            applyViewMode()
        }
        btnRefresh.setOnClickListener { syncAndLoad(force = true) }
        btnSetup.setOnClickListener { startActivity(Intent(this, SetupServerActivity::class.java)) }

        categoryAdapter = CategoryAdapter { cat ->
            selectedCategory = cat
            categoryAdapter.setSelected(cat)
            loadChannelsForCategory(cat)
        }
        categoriesRecycler.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        categoriesRecycler.adapter = categoryAdapter

        quickChannelAdapter = LiveChannelAdapter(
            matchParentWidth = false,
            onChannelClick = { list, index -> openPlayer(list, index) },
            onChannelLongClick = { entry -> toggleFavorite(entry) }
        )
        quickChannelsRecycler.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        quickChannelsRecycler.adapter = quickChannelAdapter

        epgScheduleAdapter = EpgScheduleAdapter(
            window = currentWindow,
            onChannelClick = { index ->
                val list = currentScheduleList.map { it.toWithNow() }
                if (index in list.indices) openPlayer(list, index)
            },
            onChannelLongClick = { entry -> toggleFavorite(entry.toWithNow()) }
        )
        epgGridRecycler.layoutManager = LinearLayoutManager(this)
        epgGridRecycler.adapter = epgScheduleAdapter

        cardsGridAdapter = LiveChannelAdapter(
            matchParentWidth = true,
            onChannelClick = { list, index -> openPlayer(list, index) },
            onChannelLongClick = { entry -> toggleFavorite(entry) }
        )
        channelsGridRecycler.layoutManager = GridLayoutManager(this, 4)
        channelsGridRecycler.adapter = cardsGridAdapter
    }

    private fun setupSidebar() {
        val items = listOf(
            liveSideSearch,
            liveSideHome,
            liveSideMovies,
            liveSideSeries,
            liveSideLive,
            liveSideProfile
        )
        items.forEach { v ->
            v.setOnFocusChangeListener { _, _ ->
                setSidebarExpanded(items.any { it.hasFocus() })
            }
        }

        liveSideSearch.setOnClickListener {
            startActivity(Intent(this, SearchActivity::class.java))
        }
        liveSideHome.setOnClickListener { finish() }
        liveSideMovies.setOnClickListener {
            CatalogActivity.launch(this, CatalogActivity.TYPE_MOVIE)
            finish()
        }
        liveSideSeries.setOnClickListener {
            CatalogActivity.launch(this, CatalogActivity.TYPE_SERIES)
            finish()
        }
        liveSideLive.setOnClickListener {
            setSidebarExpanded(false)
            epgGridRecycler.requestFocus()
        }
        liveSideProfile.setOnClickListener {
            UserAreaActivity.launch(this)
            finish()
        }
    }

    private fun setSidebarExpanded(expanded: Boolean) {
        if (isSidebarExpanded == expanded) return
        isSidebarExpanded = expanded

        val density = resources.displayMetrics.density
        sidebarWidthAnimator = SidebarAnimator.animate(
            sidebar = liveSidebar,
            contentToShift = liveContentContainer,
            expanded = expanded,
            collapsedDp = 76f,
            expandedDp = 212f,
            previousAnimator = sidebarWidthAnimator
        )

        if (expanded) {
            liveBrandWordmark.visibility = View.VISIBLE
            liveBrandWordmark.animate().alpha(1f).translationX(0f).setDuration(200L).start()
        } else {
            liveBrandWordmark.animate().alpha(0f).translationX(-8f * density).setDuration(150L)
                .withEndAction {
                    if (!isSidebarExpanded) liveBrandWordmark.visibility = View.GONE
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

    private fun applyViewMode() {
        if (showCardsOnlyMode) {
            guideCombinedContainer.visibility = View.GONE
            channelsGridRecycler.visibility = View.VISIBLE
            btnToggleViewMode.text = "Ver grade TV"
        } else {
            guideCombinedContainer.visibility = View.VISIBLE
            channelsGridRecycler.visibility = View.GONE
            btnToggleViewMode.text = "Ver em cards"
        }
    }

    private fun syncAndLoad(force: Boolean) {
        loadJob?.cancel()
        loadJob = uiScope.launch {
            if (force || iptvRepo.getChannelCount() == 0) {
                statusText.text = "Sincronizando canais e guia EPG..."
                emptyText.text = "Baixando canais e programação..."
                emptyText.visibility = View.VISIBLE
            }
            val sync = iptvRepo.syncIfStale(force = force)
            val groups = iptvRepo.getGroups()
            val allCats = buildList {
                add(CAT_FAVS)
                add(CAT_ALL)
                addAll(groups)
            }
            categoryAdapter.submit(allCats, selectedCategory)
            statusText.text = "${sync.channelCount} canais  •  Segure OK para favoritar"
            loadChannelsForCategory(selectedCategory)
        }
    }

    private fun loadChannelsForCategory(cat: String) {
        uiScope.launch {
            currentWindow = EpgTimeWindow.current()
            epgTimeHeader.setTimeWindow(currentWindow)

            val scheduled = when (cat) {
                CAT_FAVS -> iptvRepo.getChannelsWithSchedule(
                    favoritesOnly = true,
                    windowStartMs = currentWindow.startMs,
                    windowEndMs = currentWindow.endMs,
                    nowMs = currentWindow.nowMs
                )
                CAT_ALL -> iptvRepo.getChannelsWithSchedule(
                    windowStartMs = currentWindow.startMs,
                    windowEndMs = currentWindow.endMs,
                    nowMs = currentWindow.nowMs
                )
                else -> iptvRepo.getChannelsWithSchedule(
                    group = cat,
                    windowStartMs = currentWindow.startMs,
                    windowEndMs = currentWindow.endMs,
                    nowMs = currentWindow.nowMs
                )
            }

            currentScheduleList = scheduled
            val withNow = scheduled.map { it.toWithNow() }
            quickChannelAdapter.submit(withNow.take(18))
            cardsGridAdapter.submit(withNow)
            epgScheduleAdapter.submit(scheduled, currentWindow)

            if (scheduled.isEmpty()) {
                emptyText.text = if (cat == CAT_FAVS) {
                    "Nenhum favorito ainda.\nSegure OK em qualquer canal para favoritar."
                } else {
                    "Nenhum canal nesta categoria.\nUse 'Playlists' para adicionar listas M3U."
                }
                emptyText.visibility = View.VISIBLE
            } else {
                emptyText.visibility = View.GONE
            }
        }
    }

    private fun toggleFavorite(entry: LiveChannelWithNow) {
        uiScope.launch {
            val isNowFav = iptvRepo.toggleFavorite(entry.channel.id)
            val msg = if (isNowFav) "${entry.channel.name} adicionado aos favoritos"
            else "${entry.channel.name} removido dos favoritos"
            Toast.makeText(this@LiveGuideActivity, msg, Toast.LENGTH_SHORT).show()
            loadChannelsForCategory(selectedCategory)
        }
    }

    private fun openPlayer(list: List<LiveChannelWithNow>, index: Int) {
        PlayerActivity.launch(this, list, index)
    }

    private class CategoryAdapter(
        private val onClick: (String) -> Unit
    ) : RecyclerView.Adapter<CategoryAdapter.Holder>() {

        private var items: List<String> = emptyList()
        private var selected: String = CAT_ALL

        fun submit(newItems: List<String>, sel: String) {
            items = newItems
            selected = sel
            notifyDataSetChanged()
        }

        fun setSelected(sel: String) {
            selected = sel
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val v = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_category_clean, parent, false)
            FocusAnimator.attach(v, 1.04f)
            return Holder(v)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val label = items[position]
            val isSel = (label == selected)
            holder.label.text = label
            holder.label.setTextColor(
                ContextCompat.getColor(
                    holder.itemView.context,
                    if (isSel) R.color.brand_lime else R.color.text_secondary
                )
            )
            holder.activeBar.visibility = if (isSel) View.VISIBLE else View.INVISIBLE
            holder.itemView.setOnClickListener { onClick(label) }
        }

        override fun getItemCount(): Int = items.size

        class Holder(v: View) : RecyclerView.ViewHolder(v) {
            val label: TextView = v.findViewById(R.id.categoryLabel)
            val activeBar: View = v.findViewById(R.id.categoryActiveBar)
        }
    }

    private class EpgScheduleAdapter(
        private var window: EpgTimeWindow,
        private val onChannelClick: (Int) -> Unit,
        private val onChannelLongClick: (LiveChannelWithSchedule) -> Unit
    ) : RecyclerView.Adapter<EpgScheduleAdapter.Holder>() {

        private var items: List<LiveChannelWithSchedule> = emptyList()

        fun submit(newItems: List<LiveChannelWithSchedule>, newWindow: EpgTimeWindow) {
            items = newItems
            window = newWindow
            notifyDataSetChanged()
        }

        fun updateWindow(newWindow: EpgTimeWindow) {
            window = newWindow
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val v = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_epg_channel_row, parent, false)
            val holder = Holder(v)
            v.setOnFocusChangeListener { _, hasFocus ->
                holder.timeline.setRowFocused(hasFocus)
            }
            return holder
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val entry = items[position]
            val ch = entry.channel

            holder.channelName.text = ch.name
            holder.channelGroup.text = ch.groupTitle
            holder.favIcon.visibility = if (ch.isFavorite) View.VISIBLE else View.GONE

            if (ch.logoUrl.isNotBlank()) {
                holder.channelLogo.load(ch.logoUrl) {
                    crossfade(false)
                    bitmapConfig(Bitmap.Config.ARGB_8888)
                    size(128, 128)
                    placeholder(R.drawable.ic_tv)
                    error(R.drawable.ic_tv)
                }
            } else {
                holder.channelLogo.setImageResource(R.drawable.ic_tv)
            }

            holder.timeline.bind(
                timeWindow = window,
                channelPrograms = entry.programsInWindow,
                emptyTitle = ch.name,
                emptySubtitle = "Programação ao vivo  •  OK para assistir"
            )
            holder.timeline.setRowFocused(holder.itemView.hasFocus())

            holder.itemView.setOnClickListener {
                val pos = holder.bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) onChannelClick(pos)
            }
            holder.itemView.setOnLongClickListener {
                onChannelLongClick(entry)
                true
            }
        }

        override fun getItemCount(): Int = items.size

        class Holder(v: View) : RecyclerView.ViewHolder(v) {
            val channelLogo: ImageView = v.findViewById(R.id.epgChannelLogo)
            val channelName: TextView = v.findViewById(R.id.epgChannelName)
            val channelGroup: TextView = v.findViewById(R.id.epgChannelGroup)
            val favIcon: View = v.findViewById(R.id.epgFavIcon)
            val timeline: EpgTimelineRowView = v.findViewById(R.id.epgTimelineRow)
        }
    }

    companion object {
        private const val CAT_FAVS = "Favoritos"
        private const val CAT_ALL = "Todos"
    }
}
