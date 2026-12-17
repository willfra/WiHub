package com.wihub.tv

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.media.tv.TvInputInfo
import android.os.Bundle
import android.os.SystemClock
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.doOnPreDraw
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DefaultItemAnimator
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load
import com.wihub.tv.billing.BillingManager
import com.wihub.tv.billing.BillingSnapshot
import com.wihub.tv.billing.GraceBannerController
import com.wihub.tv.billing.OnboardingActivity
import com.wihub.tv.catalog.CatalogAggregator
import com.wihub.tv.catalog.CatalogCacheManager
import com.wihub.tv.catalog.HomeCatalogSnapshot
import com.wihub.tv.catalog.MediaItemSummary
import com.wihub.tv.catalog.MediaSortMode
import com.wihub.tv.catalog.ReleaseDateUtils
import com.wihub.tv.catalog.ResolvedStream
import com.wihub.tv.catalog.AddonCatalogClient
import com.wihub.tv.data.AppRepository
import com.wihub.tv.data.CloudSyncManager
import com.wihub.tv.data.InstalledApp
import com.wihub.tv.data.SmartDeviceKind
import com.wihub.tv.data.SmartDeviceMonitor
import com.wihub.tv.data.SmartDockItem
import com.wihub.tv.data.UiScalePreferences
import com.wihub.tv.data.WallpaperCatalog
import com.wihub.tv.data.WatchNowKind
import com.wihub.tv.data.WatchProgressDatabase
import com.wihub.tv.data.WatchProgressItem
import com.wihub.tv.data.WeatherIconType
import com.wihub.tv.data.WeatherRepository
import com.wihub.tv.data.WiHubConfig
import com.wihub.tv.data.WiHubConfigStore
import com.wihub.tv.iptv.IptvRepository
import com.wihub.tv.player.PlayerActivity
import com.wihub.tv.telemetry.ColdStartTracker
import com.wihub.tv.telemetry.PosterFailureAggregator
import com.wihub.tv.telemetry.TelemetryReporter
import com.wihub.tv.ui.SettingsActivity
import com.wihub.tv.ui.AlignedTvLinearLayoutManager
import com.wihub.tv.ui.AllAppsActivity
import com.wihub.tv.ui.AppsAdapter
import com.wihub.tv.ui.CatalogActivity
import com.wihub.tv.ui.ContinueWatchingAdapter
import com.wihub.tv.ui.FeatheredHeroImageView
import com.wihub.tv.ui.FeatheredVideoContainer
import com.wihub.tv.ui.AcrylicBackdrop
import com.wihub.tv.ui.FocusAnimator
import com.wihub.tv.ui.HomeScrollView
import com.wihub.tv.ui.ImageUrlOptimizer
import com.wihub.tv.ui.InlineTrailerController
import com.wihub.tv.ui.InputsAdapter
import com.wihub.tv.ui.LiveChannelAdapter
import com.wihub.tv.ui.LiveGuideActivity
import com.wihub.tv.ui.MediaActionsOverlay
import com.wihub.tv.ui.MediaDetailActivity
import com.wihub.tv.ui.PosterCatalogAdapter
import com.wihub.tv.ui.RoundedOutline
import com.wihub.tv.ui.SearchActivity
import com.wihub.tv.ui.SidebarAnimator
import com.wihub.tv.ui.SmartDevicesAdapter
import com.wihub.tv.ui.TvFocusRows
import com.wihub.tv.ui.UserAreaActivity
import com.wihub.tv.ui.WiHubBaseActivity
import java.util.Calendar
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.min

class MainActivity : WiHubBaseActivity() {

    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var configStore: WiHubConfigStore
    private lateinit var appRepo: AppRepository
    private lateinit var weatherRepo: WeatherRepository
    private lateinit var iptvRepo: IptvRepository
    private lateinit var watchDb: WatchProgressDatabase
    private lateinit var smartDeviceMonitor: SmartDeviceMonitor
    private val addonClient = AddonCatalogClient()

    private lateinit var wallpaperView: ImageView
    private lateinit var acrylicBackdropLayer: View
    private lateinit var acrylicBlurWallpaperView: ImageView
    private lateinit var topBar: ViewGroup
    private lateinit var brandLogoPersistent: View
    private lateinit var brandLogoText: View
    private lateinit var hubSidebar: ViewGroup
    private lateinit var homeScroll: HomeScrollView
    private lateinit var firstFoldContainer: ViewGroup
    private lateinit var bottomDockRow: View
    private lateinit var btnQuickLiveTv: View
    private lateinit var btnQuickInputs: View
    private lateinit var btnQuickInputsLabel: View
    private lateinit var hubPageContainer: ViewGroup
    private lateinit var homeGraceBanner: View
    private lateinit var hubRowsContainer: View
    private lateinit var scrollHintIcon: ImageView

    private lateinit var weatherBox: View
    private lateinit var weatherDivider: View
    private lateinit var weatherIcon: ImageView
    private lateinit var weatherTemp: TextView
    private lateinit var weatherDesc: TextView
    private lateinit var liveSectionHeader: View
    private lateinit var liveNowStatus: TextView
    private lateinit var continueSection: View
    private lateinit var continueBlock: View
    private lateinit var continueWatchNowDivider: View
    private lateinit var watchNowBlock: View
    private lateinit var watchNowHeaderTitle: TextView
    private lateinit var watchNowCard: View
    private lateinit var watchNowTagText: TextView
    private lateinit var watchNowThumb: ImageView
    private lateinit var watchNowTitle: TextView
    private lateinit var watchNowSubtitle: TextView
    private var latestWatchLaterItem: MediaItemSummary? = null

    private lateinit var heroBannerSection: View
    private lateinit var heroBannerVideoContainer: FeatheredVideoContainer
    private lateinit var heroBannerBackdrop: FeatheredHeroImageView
    private lateinit var inlineTrailers: InlineTrailerController
    private lateinit var heroBannerLogo: ImageView
    private lateinit var heroBannerTitle: TextView
    private lateinit var heroBannerMeta: TextView
    private lateinit var heroBannerDesc: TextView
    private lateinit var popularHeaderRow: View
    private lateinit var seriesHeaderTitle: View
    private lateinit var recommendedHeaderTitle: View
    private lateinit var yearReleasesHeaderTitle: TextView
    private lateinit var upcomingHeaderTitle: View
    private lateinit var topRatedHeaderTitle: View
    private lateinit var btnHeroWatch: TextView
    private lateinit var btnHeroDetails: TextView

    // Sidebar items & labels
    private lateinit var sideSearch: View
    private lateinit var sideHome: View
    private lateinit var sideMovies: View
    private lateinit var sideSeries: View
    private lateinit var sideLive: View
    private lateinit var sideProfile: View
    private lateinit var sidebarLabels: List<View>
    private lateinit var mediaActions: MediaActionsOverlay

    private lateinit var popoverScrim: View
    private lateinit var inputsPopover: View
    private lateinit var settingsPopover: View
    private lateinit var appActionsPopover: View
    private lateinit var appActionsTitle: TextView
    private lateinit var optAppReorder: TextView
    private lateinit var optAppHide: TextView
    private lateinit var optAppUninstall: TextView
    private lateinit var reorderHintBanner: View
    private lateinit var btnTopSettings: ImageButton
    private lateinit var optSettingsAccount: TextView
    private lateinit var optSettingsAutoLocation: TextView
    private var autoLocationSyncedThisSession: Boolean = false
    private var onboardingCheckedThisBoot: Boolean = false

    // Cold-start animated splash overlay
    private lateinit var launchSplashOverlay: View
    private lateinit var splashExitBlurLayer: ImageView
    private lateinit var splashLogoContainer: View
    private lateinit var splashLogoPieces: List<View>
    private var splashAnimJob: Job? = null
    private var splashActive: Boolean = false
    private var splashMinCycleDone: Boolean = false
    private var readyWallpaper: Boolean = false
    private var readyAppsLaidOut: Boolean = false
    private var readyContinue: Boolean = false
    private var readyWeather: Boolean = false
    private var readyCatalog: Boolean = false
    @Volatile
    private var pendingAcrylicSourceBitmap: Bitmap? = null
    @Volatile
    private var pendingAcrylicSourceKey: String? = null
    private var deferredAcrylicBlurJob: Job? = null

    // App context modal & drag-and-drop reorder state
    private var selectedAppForModal: InstalledApp? = null
    private var selectedAppAnchorView: View? = null
    private var reorderingAppPkg: String? = null
    private var reorderSnapshotOrder: List<String> = emptyList()

    private val locationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        // Even if Android TV doesn't have GPS or denies coarse location, run automatic detection
        // (uses Android LocationManager when granted, with graceful IP-city fallback)
        applyAutomaticLocationAndSave()
    }

    private lateinit var appsRecycler: RecyclerView
    private lateinit var smartDevicesRecycler: RecyclerView
    private lateinit var continueRecycler: RecyclerView
    private lateinit var liveNowRecycler: RecyclerView
    private lateinit var popularRecycler: RecyclerView
    private lateinit var seriesRecycler: RecyclerView
    private lateinit var recommendedRecycler: RecyclerView
    private lateinit var yearReleasesRecycler: RecyclerView
    private lateinit var upcomingRecycler: RecyclerView
    private lateinit var topRatedRecycler: RecyclerView
    private lateinit var popoverInputsRecycler: RecyclerView

    private lateinit var appsAdapter: AppsAdapter
    private lateinit var smartDevicesAdapter: SmartDevicesAdapter
    private lateinit var continueAdapter: ContinueWatchingAdapter
    private lateinit var liveNowAdapter: LiveChannelAdapter
    private lateinit var popularAdapter: PosterCatalogAdapter
    private lateinit var seriesAdapter: PosterCatalogAdapter
    private lateinit var recommendedAdapter: PosterCatalogAdapter
    private lateinit var yearReleasesAdapter: PosterCatalogAdapter
    private lateinit var upcomingAdapter: PosterCatalogAdapter
    private lateinit var topRatedAdapter: PosterCatalogAdapter
    private lateinit var popoverInputsAdapter: InputsAdapter

    private var scrollHintAnimator: ObjectAnimator? = null
    private var sidebarWidthAnimator: ValueAnimator? = null
    private var focusChangeListener: ViewTreeObserver.OnGlobalFocusChangeListener? = null
    private var firstAppLayoutListener: ViewTreeObserver.OnGlobalLayoutListener? = null
    private var isHubPageActive: Boolean = false
    private var isResumedState: Boolean = false
    private var isSidebarExpanded: Boolean = false
    private var initialFocusAssigned: Boolean = false
    private var lastHubFocusTarget: HubFocusTarget? = null
    private var lastFocusedSectionId: Int = -1

    private data class HubFocusTarget(
        val rowId: Int,
        val itemId: String? = null
    )

    private var currentConfig: WiHubConfig = WiHubConfig()
    private var loadedWallpaperKey: String? = null
    private var featuredMedia: MediaItemSummary? = null
    private var boundHeroId: String? = null
    private var boundHeroLogoUrl: String = ""
    private var boundHeroBackdropUrl: String = ""
    private var loadJob: Job? = null
    private var smartScanJob: Job? = null
    private var bootIptvSyncJob: Job? = null
    private val wakingConsoleIds = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private var appsDirty: Boolean = true
    private var allLoadedApps: List<InstalledApp> = emptyList()
    private var lastLoadedHiddenPackages: Set<String>? = null
    private var lastLoadedUserHidden: Set<String>? = null
    private var lastLoadedAppOrder: List<String>? = null
    private var lastWatchDataVersion: Long = -1L
    private var lastBadgeDataVersion: Long = -1L
    private var hasInitialLiveLoaded: Boolean = false
    private var bootIptvSyncStarted: Boolean = false
    private var bootIptvSyncCompleted: Boolean = false
    private var splashDismissedAtMs: Long = 0L
    private var lastLiveNowSyncCheckMs: Long = 0L

    private val smartPollHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val smartPollRunnable = object : Runnable {
        override fun run() {
            if (!isHubPageActive &&
                !splashActive &&
                settingsPopover.visibility != View.VISIBLE &&
                inputsPopover.visibility != View.VISIBLE &&
                appActionsPopover.visibility != View.VISIBLE &&
                !mediaActions.isVisible
            ) {
                triggerSmartDevicesRefresh(withLan = true)
            }
            val nextPollMs = if (currentConfig.knownConsoles.isEmpty()) 45_000L else 25_000L
            smartPollHandler.postDelayed(this, nextPollMs)
        }
    }
    private var wakeReceiverRegistered: Boolean = false
    private var packageReceiverRegistered: Boolean = false
    private var lastWakeRefreshMs: Long = 0L

    private val packageChangeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            appsDirty = true
            val action = intent?.action ?: return
            if (action == Intent.ACTION_PACKAGE_REMOVED &&
                !intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)
            ) {
                val removedPkg = intent.data?.schemeSpecificPart?.trim().orEmpty()
                if (removedPkg.isNotEmpty()) {
                    cleanupRemovedPackage(removedPkg)
                    return
                }
            }
            if (isResumedState) {
                refreshAll()
            }
        }
    }

    private fun cleanupRemovedPackage(removedPkg: String) {
        uiScope.launch {
            val cleanedCfg = withContext(Dispatchers.IO) {
                val cfg = configStore.load()
                if (removedPkg in cfg.userHiddenApps || removedPkg in cfg.appOrder) {
                    cfg.copy(
                        userHiddenApps = cfg.userHiddenApps.filterNot { it == removedPkg },
                        appOrder = cfg.appOrder.filterNot { it == removedPkg }
                    ).also { configStore.save(it) }
                } else {
                    null
                }
            }
            if (cleanedCfg != null && !isFinishing && !isDestroyed) {
                currentConfig = cleanedCfg
            }
            if (!isFinishing && !isDestroyed && isResumedState) {
                refreshAll()
            }
        }
    }

    private val wakeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            if (action == Intent.ACTION_SCREEN_ON || action == Intent.ACTION_USER_PRESENT) {
                val now = System.currentTimeMillis()
                // Debounce rapid boot/wake broadcast bursts so launcher never reloads 3x-4x
                if (now - lastWakeRefreshMs < 90_000L) return
                lastWakeRefreshMs = now
                CatalogCacheManager.triggerBackgroundRefresh(this@MainActivity, force = false)
                if (bootIptvSyncCompleted) {
                    uiScope.launch { syncAndLoadLiveNow() }
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        ColdStartTracker.processInstance.markProcessStart(SystemClock.elapsedRealtime())
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_home)

        CatalogCacheManager.ensureDiskCacheLoadedAsync(this)

        configStore = WiHubConfigStore(this)
        appRepo = AppRepository(this)
        weatherRepo = WeatherRepository(this)
        iptvRepo = IptvRepository(this)
        watchDb = WatchProgressDatabase.getInstance(this)
        WatchProgressDatabase.ensureLibraryCacheLoadedAsync(this) {
            if (!isFinishing && !isDestroyed) {
                refreshAllPosterBadges()
            }
        }
        smartDeviceMonitor = SmartDeviceMonitor(this) {
            triggerSmartDevicesRefresh(withLan = true)
        }

        bindViews()
        inlineTrailers = InlineTrailerController(this, uiScope)
        mediaActions = MediaActionsOverlay(
            activity = this,
            hostRoot = findViewById(R.id.root),
            watchDb = watchDb,
            onLibraryChanged = {
                refreshAllPosterBadges()
                uiScope.launch { refreshContinueRow() }
            }
        )
        setupTopBar()
        setupSidebar()
        setupPopovers()
        setupRecyclers()
        setupPageNavigation()
        setupScrollHintAnimation()
        startColdLaunchSplashIfNeeded()

        // Immediately bind disk-cached Home snapshot (0ms) and observe background refreshes
        observeCachedHome()
        observeWatchProgressChanges()
        observeBillingState()

        // Register TV wake-from-suspend listener (ACTION_SCREEN_ON / ACTION_USER_PRESENT)
        lastWakeRefreshMs = System.currentTimeMillis()
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        runCatching {
            registerReceiver(wakeReceiver, filter)
            wakeReceiverRegistered = true
        }

        val pkgFilter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        runCatching {
            registerReceiver(packageChangeReceiver, pkgFilter)
            packageReceiverRegistered = true
        }

        // Start session background preloader only if disk cache is missing or stale (>20 min)
        // so cold boot / relaunch is instant with zero 3x-4x visual reloads!
        CatalogCacheManager.triggerBackgroundRefresh(this, force = false)
    }

    override fun onResume() {
        super.onResume()
        isResumedState = true
        updateScrollHintAnimationState(restartPulse = !isHubPageActive)
        smartDeviceMonitor.start()
        smartPollHandler.removeCallbacks(smartPollRunnable)
        val nextPollMs = if (currentConfig.knownConsoles.isEmpty()) 45_000L else 25_000L
        smartPollHandler.postDelayed(smartPollRunnable, nextPollMs)
        refreshAll()
        BillingManager.refreshLocalEvaluation(this)
        BillingManager.syncInBackground(this, force = false)
        CloudSyncManager.syncAllInBackground(this, force = false)
        launchOnboardingIfNeeded()
        // Refresh silently if cache became stale after inactivity (>20 min)
        CatalogCacheManager.triggerBackgroundRefresh(this, force = false)
    }

    private fun observeBillingState() {
        applyBillingSnapshot(BillingManager.currentSnapshot(this))
        uiScope.launch {
            BillingManager.snapshot.collectLatest { snap ->
                applyBillingSnapshot(snap)
            }
        }
        uiScope.launch {
            var lastSeenVer = CloudSyncManager.configVersion.value
            CloudSyncManager.configVersion.collectLatest { ver ->
                if (ver != lastSeenVer && isResumedState) {
                    lastSeenVer = ver
                    loadedWallpaperKey = null
                    lastWatchDataVersion = -1L
                    refreshAll()
                }
            }
        }
    }

    private fun applyBillingSnapshot(snap: BillingSnapshot) {
        if (::homeGraceBanner.isInitialized) {
            GraceBannerController.bind(this, homeGraceBanner, snap)
        }
        if (::optSettingsAccount.isInitialized) {
            optSettingsAccount.text = snap.shortStatusBadge()
        }
        if (isHubPageActive && !snap.isStreamingAllowed) {
            returnToHomePage()
        }
    }

    private fun launchOnboardingIfNeeded() {
        if (splashActive || onboardingCheckedThisBoot || isFinishing || isDestroyed) return
        onboardingCheckedThisBoot = true
        if (BillingManager.shouldShowInitialOnboarding(this)) {
            startActivity(Intent(this, OnboardingActivity::class.java))
        }
    }

    override fun onPause() {
        isResumedState = false
        inlineTrailers.releaseAll()
        smartPollHandler.removeCallbacks(smartPollRunnable)
        smartDeviceMonitor.stop()
        updateScrollHintAnimationState(restartPulse = false)
        super.onPause()
    }

    override fun onStop() {
        if (!isChangingConfigurations) {
            deferredAcrylicBlurJob?.cancel()
            deferredAcrylicBlurJob = null
            pendingAcrylicSourceBitmap = null
            pendingAcrylicSourceKey = null
            wallpaperView.setImageDrawable(null)
            loadedWallpaperKey = null
            PosterFailureAggregator.shared.flushIfPending()
            TelemetryReporter.flushAsync(force = false)
        }
        super.onStop()
    }

    override fun onDestroy() {
        inlineTrailers.releaseAll()
        smartPollHandler.removeCallbacksAndMessages(null)
        if (wakeReceiverRegistered) {
            runCatching { unregisterReceiver(wakeReceiver) }
            wakeReceiverRegistered = false
        }
        if (packageReceiverRegistered) {
            runCatching { unregisterReceiver(packageChangeReceiver) }
            packageReceiverRegistered = false
        }
        focusChangeListener?.let {
            homeScroll.viewTreeObserver.removeOnGlobalFocusChangeListener(it)
        }
        firstAppLayoutListener?.let {
            appsRecycler.viewTreeObserver.removeOnGlobalLayoutListener(it)
        }
        firstAppLayoutListener = null
        scrollHintAnimator?.cancel()
        sidebarWidthAnimator?.cancel()
        splashAnimJob?.cancel()
        bootIptvSyncJob?.cancel()
        homeScroll.cancelScrollAnimation()
        uiScope.cancel()
        super.onDestroy()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (splashActive) {
            return true
        }

        // Interactive drag-and-drop reorder mode in "Seus apps"
        val movingPkg = reorderingAppPkg
        if (movingPkg != null) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        moveReorderingApp(movingPkg, -1)
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        moveReorderingApp(movingPkg, +1)
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_CENTER,
                    KeyEvent.KEYCODE_ENTER -> {
                        finishAppReorder(save = true)
                        return true
                    }
                    KeyEvent.KEYCODE_BACK -> {
                        finishAppReorder(save = false)
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_UP,
                    KeyEvent.KEYCODE_DPAD_DOWN -> return true
                }
            } else if (event.action == KeyEvent.ACTION_UP) {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT,
                    KeyEvent.KEYCODE_DPAD_RIGHT,
                    KeyEvent.KEYCODE_DPAD_CENTER,
                    KeyEvent.KEYCODE_ENTER,
                    KeyEvent.KEYCODE_BACK,
                    KeyEvent.KEYCODE_DPAD_UP,
                    KeyEvent.KEYCODE_DPAD_DOWN -> return true
                }
            }
        }

        if (mediaActions.handleKeyEvent(event)) {
            return true
        }

        // Strictly trap D-Pad navigation inside whichever popover is open — only BACK or action exits!
        val openPopover: View? = when {
            appActionsPopover.visibility == View.VISIBLE -> appActionsPopover
            settingsPopover.visibility == View.VISIBLE -> settingsPopover
            inputsPopover.visibility == View.VISIBLE -> inputsPopover
            else -> null
        }
        if (openPopover != null) {
            if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_BACK) {
                closeOpenPopover()
                return true
            }
            if (FocusAnimator.trapFocusInside(openPopover, currentFocus, event)) {
                return true
            }
            return super.dispatchKeyEvent(event)
        }

        if (event.action == KeyEvent.ACTION_DOWN) {
            val focused = currentFocus
            if (focused != null) {
                // Sidebar <-> Hub horizontal navigation
                if (isDescendantOf(focused, hubSidebar)) {
                    when (event.keyCode) {
                        KeyEvent.KEYCODE_DPAD_RIGHT -> {
                            restoreHubFocusFromSidebar()
                            return true
                        }
                        KeyEvent.KEYCODE_DPAD_LEFT -> return true
                        KeyEvent.KEYCODE_DPAD_UP -> if (focused === sideSearch) return true
                        KeyEvent.KEYCODE_DPAD_DOWN -> if (focused === sideProfile) return true
                    }
                    return super.dispatchKeyEvent(event)
                }

                // Top Bar (Page 1): contain LEFT/RIGHT/UP strictly inside topBar
                if (isDescendantOf(focused, topBar)) {
                    when (event.keyCode) {
                        KeyEvent.KEYCODE_DPAD_LEFT,
                        KeyEvent.KEYCODE_DPAD_RIGHT,
                        KeyEvent.KEYCODE_DPAD_UP -> return true
                        KeyEvent.KEYCODE_DPAD_DOWN -> return handleVerticalMove(down = true)
                    }
                    return super.dispatchKeyEvent(event)
                }

                // Top Dock (Page 1): Continuar assistindo (scroll) <-> Assista agora (fixed right)
                if (isDescendantOf(focused, continueSection)) {
                    when (event.keyCode) {
                        KeyEvent.KEYCODE_DPAD_RIGHT -> {
                            if (focused === watchNowCard) return true
                            val rvContinue = findParentRecycler(focused)
                            if (rvContinue === continueRecycler) {
                                val pos = TvFocusRows.safeAdapterPosition(rvContinue, focused)
                                val count = rvContinue.adapter?.itemCount ?: 0
                                if (pos == RecyclerView.NO_POSITION) return true
                                if (pos >= count - 1) {
                                    if (watchNowBlock.visibility == View.VISIBLE) {
                                        watchNowCard.requestFocus()
                                    }
                                    return true
                                }
                            }
                        }
                        KeyEvent.KEYCODE_DPAD_LEFT -> {
                            if (focused === watchNowCard) {
                                if (continueBlock.visibility == View.VISIBLE && continueAdapter.itemCount > 0) {
                                    focusLastContinueCard()
                                }
                                return true
                            }
                            val rvContinue = findParentRecycler(focused)
                            if (rvContinue === continueRecycler) {
                                val pos = TvFocusRows.safeAdapterPosition(rvContinue, focused)
                                if (pos == RecyclerView.NO_POSITION || pos <= 0) {
                                    return true
                                }
                            }
                        }
                    }
                }

                // Bottom Dock (Page 1): btnQuickLiveTv <-> btnQuickInputs <-> smartDevices <-> appsRecycler
                // Strictly clamp BOTH edges so FocusFinder NEVER jumps into Page 2 cards!
                if (isDescendantOf(focused, bottomDockRow)) {
                    when (event.keyCode) {
                        KeyEvent.KEYCODE_DPAD_RIGHT -> {
                            when {
                                focused === btnQuickLiveTv -> {
                                    btnQuickInputs.requestFocus()
                                    return true
                                }
                                focused === btnQuickInputs -> {
                                    focusFirstSmartDeviceOrApps()
                                    return true
                                }
                                else -> {
                                    val rvRight = findParentRecycler(focused)
                                    if (rvRight === smartDevicesRecycler) {
                                        val pos = TvFocusRows.safeAdapterPosition(rvRight, focused)
                                        val count = rvRight.adapter?.itemCount ?: 0
                                        if (pos == RecyclerView.NO_POSITION) return true
                                        if (pos >= count - 1) {
                                            focusFirstAppCard()
                                            return true
                                        }
                                    } else if (rvRight === appsRecycler) {
                                        val pos = TvFocusRows.safeAdapterPosition(rvRight, focused)
                                        val count = rvRight.adapter?.itemCount ?: 0
                                        if (pos == RecyclerView.NO_POSITION || pos >= count - 1) {
                                            return true
                                        }
                                    } else {
                                        return true
                                    }
                                }
                            }
                        }
                        KeyEvent.KEYCODE_DPAD_LEFT -> {
                            when {
                                focused === btnQuickLiveTv -> return true
                                focused === btnQuickInputs -> {
                                    btnQuickLiveTv.requestFocus()
                                    return true
                                }
                                else -> {
                                    val rvLeft = findParentRecycler(focused)
                                    if (rvLeft === smartDevicesRecycler) {
                                        val pos = TvFocusRows.safeAdapterPosition(rvLeft, focused)
                                        if (pos == RecyclerView.NO_POSITION) return true
                                        if (pos <= 0) {
                                            btnQuickInputs.requestFocus()
                                            return true
                                        }
                                    } else if (rvLeft === appsRecycler) {
                                        val pos = TvFocusRows.safeAdapterPosition(rvLeft, focused)
                                        if (pos == RecyclerView.NO_POSITION) return true
                                        if (pos <= 0) {
                                            focusSmartDevicesLastOrInputs()
                                            return true
                                        }
                                    } else {
                                        return true
                                    }
                                }
                            }
                        }
                    }
                }

                // Page 2 horizontal containment & Sidebar entry on left edge
                if (isDescendantOf(focused, hubPageContainer)) {
                    when {
                        isDescendantOf(focused, homeGraceBanner) -> {
                            if (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                                openSidebarFromHub(focused)
                                return true
                            }
                            if (event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) return true
                        }
                        focused === btnHeroWatch -> {
                            if (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                                openSidebarFromHub(focused)
                                return true
                            }
                            if (event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                                if (btnHeroDetails.isShown) btnHeroDetails.requestFocus()
                                return true
                            }
                        }
                        focused === btnHeroDetails -> {
                            if (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                                btnHeroWatch.requestFocus()
                                return true
                            }
                            if (event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) return true
                        }
                        else -> {
                            val rvHub = findParentRecycler(focused)
                            if (rvHub != null && isHubShelfRecycler(rvHub)) {
                                if (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                                    val pos = TvFocusRows.safeAdapterPosition(rvHub, focused)
                                    if (pos == RecyclerView.NO_POSITION) return true
                                    if (pos <= 0) {
                                        openSidebarFromHub(focused)
                                        return true
                                    }
                                } else if (event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                                    val pos = TvFocusRows.safeAdapterPosition(rvHub, focused)
                                    val count = rvHub.adapter?.itemCount ?: 0
                                    if (pos == RecyclerView.NO_POSITION || pos >= count - 1) {
                                        return true
                                    }
                                }
                            }
                        }
                    }
                }

                // Deterministic vertical row navigation across Page 1 & Page 2 (preserving X column!)
                if (event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN && handleVerticalMove(down = true)) {
                    return true
                }
                if (event.keyCode == KeyEvent.KEYCODE_DPAD_UP && handleVerticalMove(down = false)) {
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun isHubShelfRecycler(rv: RecyclerView?): Boolean =
        rv === popularRecycler || rv === seriesRecycler || rv === recommendedRecycler ||
            rv === yearReleasesRecycler || rv === upcomingRecycler || rv === topRatedRecycler ||
            rv === liveNowRecycler

    private fun focusLastContinueCard() {
        val lastIdx = continueAdapter.itemCount - 1
        if (lastIdx < 0) return
        val target = continueRecycler.findViewHolderForAdapterPosition(lastIdx)?.itemView
            ?: continueRecycler.getChildAt(continueRecycler.childCount - 1)
        target?.requestFocus()
    }

    private fun focusFirstSmartDeviceOrApps() {
        if (smartDevicesRecycler.visibility == View.VISIBLE && smartDevicesAdapter.itemCount > 0) {
            val firstSmart = smartDevicesRecycler.findViewHolderForAdapterPosition(0)?.itemView
                ?: smartDevicesRecycler.getChildAt(0)
            if (firstSmart?.requestFocus() == true) return
        }
        if (!focusFirstAppCard()) {
            btnQuickInputs.requestFocus()
        }
    }

    private fun focusSmartDevicesLastOrInputs() {
        if (smartDevicesRecycler.visibility == View.VISIBLE && smartDevicesAdapter.itemCount > 0) {
            val lastIdx = smartDevicesAdapter.itemCount - 1
            val lastSmart = smartDevicesRecycler.findViewHolderForAdapterPosition(lastIdx)?.itemView
                ?: smartDevicesRecycler.getChildAt(smartDevicesRecycler.childCount - 1)
            if (lastSmart?.requestFocus() == true) return
        }
        btnQuickInputs.requestFocus()
    }

    private fun captureHubFocusTarget(focused: View?) {
        if (focused == null || !isDescendantOf(focused, hubPageContainer)) return
        lastHubFocusTarget = when {
            focused === btnHeroWatch -> HubFocusTarget(R.id.btnHeroWatch)
            focused === btnHeroDetails -> HubFocusTarget(R.id.btnHeroDetails)
            isDescendantOf(focused, homeGraceBanner) -> HubFocusTarget(R.id.homeGraceBanner)
            else -> {
                val rv = findParentRecycler(focused)
                if (rv != null && isHubShelfRecycler(rv)) {
                    val pos = TvFocusRows.safeAdapterPosition(rv, focused)
                    val stableItemId = when (val holder = rv.findContainingViewHolder(focused)) {
                        is PosterCatalogAdapter.Holder -> holder.boundItem?.let { "${it.type}:${it.id}" }
                        else -> if (pos != RecyclerView.NO_POSITION) rv.adapter?.getItemId(pos)?.toString() else null
                    }
                    HubFocusTarget(rv.id, stableItemId)
                } else {
                    HubFocusTarget(R.id.btnHeroWatch)
                }
            }
        }
    }

    private fun openSidebarFromHub(focused: View) {
        captureHubFocusTarget(focused)
        TvFocusRows.setContainerFocusEnabled(hubSidebar, true)
        sideHome.requestFocus()
    }

    private fun restoreHubFocusFromSidebar() {
        setSidebarExpanded(false)
        TvFocusRows.setContainerFocusEnabled(hubPageContainer, true)
        restoreHubFocusTarget()
        applyPageFocusIsolation(true)
    }

    private fun restoreHubFocusTarget(): Boolean {
        val target = lastHubFocusTarget
        if (target == null) {
            return btnHeroWatch.requestFocus()
        }
        when (target.rowId) {
            R.id.btnHeroWatch -> return btnHeroWatch.requestFocus()
            R.id.btnHeroDetails -> return (if (btnHeroDetails.isShown) btnHeroDetails else btnHeroWatch).requestFocus()
            R.id.homeGraceBanner -> {
                if (homeGraceBanner.visibility == View.VISIBLE) {
                    val btn = homeGraceBanner.findViewById<View>(R.id.btnGraceSupportNow)
                    if (btn?.requestFocus() == true) return true
                }
                return btnHeroWatch.requestFocus()
            }
            else -> {
                val rv = when (target.rowId) {
                    R.id.popularRecycler -> popularRecycler
                    R.id.seriesRecycler -> seriesRecycler
                    R.id.recommendedRecycler -> recommendedRecycler
                    R.id.yearReleasesRecycler -> yearReleasesRecycler
                    R.id.upcomingRecycler -> upcomingRecycler
                    R.id.topRatedRecycler -> topRatedRecycler
                    R.id.liveNowRecycler -> liveNowRecycler
                    else -> null
                }
                if (rv != null && rv.visibility == View.VISIBLE && (rv.adapter?.itemCount ?: 0) > 0) {
                    val itemKey = target.itemId
                    if (itemKey != null) {
                        for (i in 0 until rv.childCount) {
                            val child = rv.getChildAt(i) ?: continue
                            val holder = rv.findContainingViewHolder(child)
                            val matches = if (holder is PosterCatalogAdapter.Holder) {
                                holder.boundItem?.let { "${it.type}:${it.id}" } == itemKey
                            } else {
                                val pos = TvFocusRows.safeAdapterPosition(rv, child)
                                pos != RecyclerView.NO_POSITION && rv.adapter?.getItemId(pos)?.toString() == itemKey
                            }
                            if (matches && child.isAttachedToWindow && child.visibility == View.VISIBLE && child.hasFocusable()) {
                                if (child.requestFocus()) return true
                            }
                        }
                    }
                    val fallbackChild = TvFocusRows.bestVisibleChildByX(rv, -1)
                        ?: rv.findViewHolderForAdapterPosition(0)?.itemView
                        ?: rv.getChildAt(0)
                    if (fallbackChild?.requestFocus() == true) return true
                }
                return btnHeroWatch.requestFocus()
            }
        }
    }

    private fun applyPageFocusIsolation(hubActive: Boolean) {
        if (splashActive) {
            TvFocusRows.setContainerFocusEnabled(topBar, false)
            TvFocusRows.setContainerFocusEnabled(firstFoldContainer, false)
            TvFocusRows.setContainerFocusEnabled(hubPageContainer, false)
            TvFocusRows.setContainerFocusEnabled(hubSidebar, false)
            return
        }
        TvFocusRows.setContainerFocusEnabled(topBar, !hubActive)
        TvFocusRows.setContainerFocusEnabled(firstFoldContainer, !hubActive)
        TvFocusRows.setContainerFocusEnabled(hubPageContainer, hubActive)
        TvFocusRows.setContainerFocusEnabled(hubSidebar, hubActive)
    }

    private fun findParentRecycler(view: View): RecyclerView? {
        var cur: View? = view.parent as? View
        while (cur != null) {
            if (cur is RecyclerView) return cur
            cur = cur.parent as? View
        }
        return null
    }

    private fun handleVerticalMove(down: Boolean): Boolean {
        val focused = currentFocus ?: return false
        val rows = buildList<View> {
            add(topBar)
            if (continueSection.visibility == View.VISIBLE &&
                (continueAdapter.itemCount > 0 || watchNowBlock.visibility == View.VISIBLE)
            ) {
                add(continueSection)
            }
            add(bottomDockRow)
            if (homeGraceBanner.visibility == View.VISIBLE) {
                add(homeGraceBanner)
            }
            add(heroBannerSection)
            if (popularRecycler.visibility == View.VISIBLE && popularAdapter.itemCount > 0) {
                add(popularRecycler)
            }
            if (seriesRecycler.visibility == View.VISIBLE && seriesAdapter.itemCount > 0) {
                add(seriesRecycler)
            }
            if (recommendedRecycler.visibility == View.VISIBLE && recommendedAdapter.itemCount > 0) {
                add(recommendedRecycler)
            }
            if (yearReleasesRecycler.visibility == View.VISIBLE && yearReleasesAdapter.itemCount > 0) {
                add(yearReleasesRecycler)
            }
            if (upcomingRecycler.visibility == View.VISIBLE && upcomingAdapter.itemCount > 0) {
                add(upcomingRecycler)
            }
            if (topRatedRecycler.visibility == View.VISIBLE && topRatedAdapter.itemCount > 0) {
                add(topRatedRecycler)
            }
            add(liveNowRecycler)
        }

        val preferredCenterX = if (focused.isShown) TvFocusRows.viewCenterXInWindow(focused) else -1

        val currentIdx = rows.indexOfFirst { isDescendantOf(focused, it) }
        if (currentIdx == -1) return false

        val nextIdx = if (down) currentIdx + 1 else currentIdx - 1
        if (nextIdx !in rows.indices) return true

        if (down && currentIdx == 0 && isHubPageActive) {
            return focusRow(heroBannerSection, -1)
        }
        val targetRow = rows[nextIdx]
        if (down && !isHubPageActive && (targetRow === homeGraceBanner || targetRow === heroBannerSection)) {
            if (!BillingManager.ensureStreamingAccess(this)) return true
        }
        val fromHorizontalRow = findParentRecycler(focused) != null ||
            focused === watchNowCard ||
            focused === btnQuickLiveTv ||
            focused === btnQuickInputs
        return focusRow(targetRow, if (fromHorizontalRow) preferredCenterX else -1)
    }

    private fun focusRow(row: View, preferredCenterX: Int = -1): Boolean {
        val targetIsHub = row === homeGraceBanner ||
            row === heroBannerSection ||
            isHubShelfRecycler(row as? RecyclerView)

        // SEMPRE liberar o container de destino -> requestFocus no alvo -> bloquear a página que ficou para trás!
        if (targetIsHub) {
            TvFocusRows.setContainerFocusEnabled(hubPageContainer, true)
            TvFocusRows.setContainerFocusEnabled(hubSidebar, true)
        } else {
            TvFocusRows.setContainerFocusEnabled(topBar, true)
            TvFocusRows.setContainerFocusEnabled(firstFoldContainer, true)
        }

        val focusedOk = when (row) {
            continueSection -> {
                val hasContinue = continueBlock.visibility == View.VISIBLE && continueAdapter.itemCount > 0
                val hasWatchNow = watchNowBlock.visibility == View.VISIBLE
                if (hasWatchNow && !hasContinue) {
                    watchNowCard.requestFocus()
                } else if (hasWatchNow && hasContinue && preferredCenterX >= 0) {
                    val wnDist = if (watchNowCard.isShown) {
                        abs(TvFocusRows.viewCenterXInWindow(watchNowCard) - preferredCenterX)
                    } else Int.MAX_VALUE
                    val closestContinue = TvFocusRows.bestVisibleChildByX(continueRecycler, preferredCenterX)
                    val cDist = if (closestContinue != null && closestContinue.isShown) {
                        abs(TvFocusRows.viewCenterXInWindow(closestContinue) - preferredCenterX)
                    } else Int.MAX_VALUE
                    if (wnDist < cDist) {
                        watchNowCard.requestFocus()
                    } else {
                        (closestContinue ?: continueRecycler.getChildAt(0) ?: watchNowCard).requestFocus()
                    }
                } else {
                    val child = TvFocusRows.bestVisibleChildByX(continueRecycler, preferredCenterX)
                        ?: continueRecycler.findViewHolderForAdapterPosition(0)?.itemView
                        ?: continueRecycler.getChildAt(0)
                    (child ?: watchNowCard).requestFocus()
                }
            }
            bottomDockRow -> {
                if (preferredCenterX >= 0) {
                    val candidates = buildList<View> {
                        if (btnQuickLiveTv.isShown && btnQuickLiveTv.hasFocusable()) add(btnQuickLiveTv)
                        if (btnQuickInputs.isShown && btnQuickInputs.hasFocusable()) add(btnQuickInputs)
                        if (smartDevicesRecycler.isShown && smartDevicesAdapter.itemCount > 0) {
                            TvFocusRows.bestVisibleChildByX(smartDevicesRecycler, preferredCenterX)?.let { add(it) }
                        }
                        val appCandidate = TvFocusRows.bestVisibleChildByX(appsRecycler, preferredCenterX)
                            ?: appsRecycler.findViewHolderForAdapterPosition(0)?.itemView
                            ?: appsRecycler.getChildAt(0)
                        if (appCandidate != null && appCandidate.isShown && appCandidate.hasFocusable()) {
                            add(appCandidate)
                        }
                    }
                    val best = candidates.minByOrNull { abs(TvFocusRows.viewCenterXInWindow(it) - preferredCenterX) }
                    (best ?: btnQuickLiveTv).requestFocus()
                } else {
                    val child = TvFocusRows.bestVisibleChildByX(appsRecycler, -1)
                        ?: appsRecycler.findViewHolderForAdapterPosition(0)?.itemView
                        ?: appsRecycler.getChildAt(0)
                    if (child != null) {
                        child.requestFocus()
                    } else {
                        btnQuickLiveTv.requestFocus()
                    }
                }
            }
            is RecyclerView -> {
                val child = TvFocusRows.bestVisibleChildByX(row, preferredCenterX)
                    ?: row.findViewHolderForAdapterPosition(0)?.itemView
                    ?: row.getChildAt(0)
                if (child != null) {
                    child.requestFocus()
                } else {
                    row.requestFocus()
                }
            }
            homeGraceBanner -> homeGraceBanner.findViewById<View>(R.id.btnGraceSupportNow)?.requestFocus() == true
            heroBannerSection -> btnHeroWatch.requestFocus()
            else -> btnTopSettings.requestFocus()
        }

        if (focusedOk) {
            applyPageFocusIsolation(targetIsHub)
        } else {
            applyPageFocusIsolation(isHubPageActive)
        }
        return focusedOk
    }

    private fun focusFirstAppCard(): Boolean {
        val target = appsRecycler.findViewHolderForAdapterPosition(0)?.itemView
            ?: appsRecycler.getChildAt(0)
        return target?.requestFocus() == true
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (mediaActions.dismiss()) return true
            if (closeOpenPopover()) return true
            val focused = currentFocus
            if (focused != null && isDescendantOf(focused, hubSidebar)) {
                restoreHubFocusFromSidebar()
                return true
            }
            if (isHubPageActive || homeScroll.scrollY > 20) {
                returnToHomePage()
            }
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun returnToHomePage() {
        lastFocusedSectionId = 0
        lastHubFocusTarget = null
        setSidebarExpanded(false)
        TvFocusRows.setContainerFocusEnabled(topBar, true)
        TvFocusRows.setContainerFocusEnabled(firstFoldContainer, true)
        if (!focusRow(appsRecycler)) {
            btnQuickLiveTv.requestFocus()
        }
        setHubPageActive(false)
        homeScroll.animateScrollToY(0, 380L)
    }

    private fun bindViews() {
        wallpaperView = findViewById(R.id.wallpaperView)
        acrylicBackdropLayer = findViewById(R.id.acrylicBackdropLayer)
        acrylicBlurWallpaperView = findViewById(R.id.acrylicBlurWallpaperView)
        topBar = findViewById(R.id.topBar)
        brandLogoPersistent = findViewById(R.id.brandLogoPersistent)
        brandLogoText = findViewById(R.id.brandLogoText)
        hubSidebar = findViewById(R.id.hubSidebar)
        homeScroll = findViewById(R.id.homeScroll)
        firstFoldContainer = findViewById(R.id.firstFoldContainer)
        bottomDockRow = findViewById(R.id.bottomDockRow)
        btnQuickLiveTv = findViewById(R.id.btnQuickLiveTv)
        btnQuickInputs = findViewById(R.id.btnQuickInputs)
        btnQuickInputsLabel = findViewById(R.id.btnQuickInputsLabel)
        hubPageContainer = findViewById(R.id.hubPageContainer)
        homeGraceBanner = findViewById(R.id.homeGraceBanner)
        hubRowsContainer = findViewById(R.id.hubRowsContainer)
        scrollHintIcon = findViewById(R.id.scrollHintIcon)

        weatherBox = findViewById(R.id.weatherBox)
        weatherDivider = findViewById(R.id.weatherDivider)
        weatherIcon = findViewById(R.id.weatherIcon)
        weatherTemp = findViewById(R.id.weatherTemp)
        weatherDesc = findViewById(R.id.weatherDesc)
        liveSectionHeader = findViewById(R.id.liveSectionHeader)
        liveNowStatus = findViewById(R.id.liveNowStatus)
        continueSection = findViewById(R.id.continueSection)
        continueBlock = findViewById(R.id.continueBlock)
        continueWatchNowDivider = findViewById(R.id.continueWatchNowDivider)
        watchNowBlock = findViewById(R.id.watchNowBlock)
        watchNowHeaderTitle = findViewById(R.id.watchNowHeaderTitle)
        watchNowCard = findViewById(R.id.watchNowCard)
        watchNowTagText = findViewById(R.id.watchNowTagText)
        watchNowThumb = findViewById(R.id.watchNowThumb)
        watchNowTitle = findViewById(R.id.watchNowTitle)
        watchNowSubtitle = findViewById(R.id.watchNowSubtitle)
        RoundedOutline.apply(watchNowCard, 12f)
        FocusAnimator.attach(watchNowCard, 1.04f)
        FocusAnimator.attachLongPressOk(
            view = watchNowCard,
            onClick = {
                if (!BillingManager.ensureStreamingAccess(this)) return@attachLongPressOk
                latestWatchLaterItem?.let { MediaDetailActivity.launch(this, it, originSurface = "watch_now") }
            },
            onLongClick = { v -> latestWatchLaterItem?.let { mediaActions.showForMedia(it, v) } }
        )

        heroBannerSection = findViewById(R.id.heroBannerSection)
        heroBannerVideoContainer = findViewById(R.id.heroBannerVideoContainer)
        heroBannerVideoContainer.fadeBottom = true
        heroBannerVideoContainer.bottomFadeStartFraction = 0.68f
        heroBannerBackdrop = findViewById(R.id.heroBannerBackdrop)
        // Same lowered image + bottom fade without top shadow as Series detail
        heroBannerBackdrop.fadeTop = false
        heroBannerBackdrop.fadeBottom = true
        heroBannerBackdrop.bottomFadeStartFraction = 0.68f
        heroBannerLogo = findViewById(R.id.heroBannerLogo)
        heroBannerTitle = findViewById(R.id.heroBannerTitle)
        heroBannerMeta = findViewById(R.id.heroBannerMeta)
        heroBannerDesc = findViewById(R.id.heroBannerDesc)
        popularHeaderRow = findViewById(R.id.popularHeaderRow)
        seriesHeaderTitle = findViewById(R.id.seriesHeaderTitle)
        recommendedHeaderTitle = findViewById(R.id.recommendedHeaderTitle)
        yearReleasesHeaderTitle = findViewById(R.id.yearReleasesHeaderTitle)
        upcomingHeaderTitle = findViewById(R.id.upcomingHeaderTitle)
        topRatedHeaderTitle = findViewById(R.id.topRatedHeaderTitle)

        sideSearch = findViewById(R.id.sideSearch)
        sideHome = findViewById(R.id.sideHome)
        sideMovies = findViewById(R.id.sideMovies)
        sideSeries = findViewById(R.id.sideSeries)
        sideLive = findViewById(R.id.sideLive)
        sideProfile = findViewById(R.id.sideProfile)
        sideHome.isSelected = true
        sidebarLabels = listOf(
            findViewById(R.id.sideLabelSearch),
            findViewById(R.id.sideLabelHome),
            findViewById(R.id.sideLabelMovies),
            findViewById(R.id.sideLabelSeries),
            findViewById(R.id.sideLabelLive),
            findViewById(R.id.sideLabelProfile)
        )

        popoverScrim = findViewById(R.id.popoverScrim)
        inputsPopover = findViewById(R.id.inputsPopover)
        settingsPopover = findViewById(R.id.settingsPopover)
        appActionsPopover = findViewById(R.id.appActionsPopover)
        appActionsTitle = findViewById(R.id.appActionsTitle)
        optAppReorder = findViewById(R.id.optAppReorder)
        optAppHide = findViewById(R.id.optAppHide)
        optAppUninstall = findViewById(R.id.optAppUninstall)
        reorderHintBanner = findViewById(R.id.reorderHintBanner)
        btnTopSettings = findViewById(R.id.btnTopSettings)

        launchSplashOverlay = findViewById(R.id.launchSplashOverlay)
        splashExitBlurLayer = findViewById(R.id.splashExitBlurLayer)
        splashLogoContainer = findViewById(R.id.splashLogoContainer)
        splashLogoPieces = listOf(
            findViewById(R.id.splashLogoMark),
            findViewById(R.id.splashLetterW),
            findViewById(R.id.splashLetterI),
            findViewById(R.id.splashLetterH),
            findViewById(R.id.splashLetterU),
            findViewById(R.id.splashLetterB)
        )

        appsRecycler = findViewById(R.id.appsRecycler)
        smartDevicesRecycler = findViewById(R.id.smartDevicesRecycler)
        continueRecycler = findViewById(R.id.continueRecycler)
        liveNowRecycler = findViewById(R.id.liveNowRecycler)
        popularRecycler = findViewById(R.id.popularRecycler)
        seriesRecycler = findViewById(R.id.seriesRecycler)
        recommendedRecycler = findViewById(R.id.recommendedRecycler)
        yearReleasesRecycler = findViewById(R.id.yearReleasesRecycler)
        upcomingRecycler = findViewById(R.id.upcomingRecycler)
        topRatedRecycler = findViewById(R.id.topRatedRecycler)
        popoverInputsRecycler = findViewById(R.id.popoverInputsRecycler)

        btnHeroWatch = findViewById(R.id.btnHeroWatch)
        btnHeroDetails = findViewById(R.id.btnHeroDetails)
        listOf(btnHeroWatch, btnHeroDetails).forEach {
            FocusAnimator.attach(it, 1.05f, limeGlowElevation = 8f)
        }
        btnHeroWatch.setOnClickListener {
            if (!BillingManager.ensureStreamingAccess(this)) return@setOnClickListener
            inlineTrailers.releaseAll()
            playFeaturedDirectOrDetails()
        }
        btnHeroDetails.setOnClickListener {
            if (!BillingManager.ensureStreamingAccess(this)) return@setOnClickListener
            inlineTrailers.releaseAll()
            featuredMedia?.let { MediaDetailActivity.launch(this, it, originSurface = "home_hero") }
        }
    }

    private fun setupTopBar() {
        FocusAnimator.attach(btnTopSettings, 1.10f)
        FocusAnimator.attach(btnQuickLiveTv, 1.07f)
        FocusAnimator.attach(btnQuickInputs, 1.07f)

        btnTopSettings.setOnClickListener { toggleSettingsPopover() }
        btnQuickLiveTv.setOnClickListener { openLiveGuide() }
        btnQuickInputs.setOnClickListener { toggleInputsPopover() }
    }

    private fun setupSidebar() {
        val items = listOf(sideSearch, sideHome, sideMovies, sideSeries, sideLive, sideProfile)
        items.forEach { item ->
            item.setOnFocusChangeListener { _, _ ->
                val anyFocused = items.any { it.hasFocus() }
                setSidebarExpanded(anyFocused)
            }
        }

        sideSearch.setOnClickListener {
            setSidebarExpanded(false)
            openSearch()
        }
        sideHome.setOnClickListener {
            returnToHomePage()
        }
        sideMovies.setOnClickListener {
            setSidebarExpanded(false)
            if (!BillingManager.ensureStreamingAccess(this)) return@setOnClickListener
            CatalogActivity.launch(this, CatalogActivity.TYPE_MOVIE)
        }
        sideSeries.setOnClickListener {
            setSidebarExpanded(false)
            if (!BillingManager.ensureStreamingAccess(this)) return@setOnClickListener
            CatalogActivity.launch(this, CatalogActivity.TYPE_SERIES)
        }
        sideLive.setOnClickListener {
            setSidebarExpanded(false)
            openLiveGuide()
        }
        sideProfile.setOnClickListener {
            setSidebarExpanded(false)
            UserAreaActivity.launch(this)
        }
    }

    private fun setSidebarExpanded(expanded: Boolean) {
        if (isSidebarExpanded == expanded) return
        isSidebarExpanded = expanded
        if (expanded) {
            inlineTrailers.cancelAllPreviews(immediate = false)
        }

        val density = resources.displayMetrics.density
        sidebarWidthAnimator = SidebarAnimator.animate(
            sidebar = hubSidebar,
            contentToShift = hubPageContainer,
            expanded = expanded,
            collapsedDp = 82f,
            expandedDp = 224f,
            previousAnimator = sidebarWidthAnimator
        )

        // Show/hide wordmark next to the persistent W mark smoothly when sidebar opens/closes
        animateBrandWordmark(visible = !isHubPageActive || expanded)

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

    private fun animateBrandWordmark(visible: Boolean) {
        val density = resources.displayMetrics.density
        brandLogoText.animate().cancel()
        if (visible) {
            brandLogoText.visibility = View.VISIBLE
            brandLogoText.animate()
                .alpha(1f)
                .translationX(0f)
                .setDuration(240L)
                .setInterpolator(PathInterpolator(0.22f, 1f, 0.36f, 1f))
                .start()
        } else {
            brandLogoText.animate()
                .alpha(0f)
                .translationX(-16f * density)
                .setDuration(200L)
                .setInterpolator(PathInterpolator(0.22f, 1f, 0.36f, 1f))
                .withEndAction {
                    if (isHubPageActive && !isSidebarExpanded) {
                        brandLogoText.visibility = View.GONE
                    }
                }
                .start()
        }
    }

    private fun setupPageNavigation() {
        homeScroll.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            val viewportHeight = bottom - top
            if (viewportHeight > 0 && viewportHeight != (oldBottom - oldTop)) {
                firstFoldContainer.minimumHeight = viewportHeight
                hubPageContainer.minimumHeight = viewportHeight
                if (!isHubPageActive) {
                    homeScroll.scrollTo(0, 0)
                }
            }
        }

        val listener = ViewTreeObserver.OnGlobalFocusChangeListener { _, newFocus ->
            if (newFocus == null) return@OnGlobalFocusChangeListener
            if (splashActive) return@OnGlobalFocusChangeListener
            if (!initialFocusAssigned) return@OnGlobalFocusChangeListener
            if (inputsPopover.visibility == View.VISIBLE ||
                settingsPopover.visibility == View.VISIBLE ||
                appActionsPopover.visibility == View.VISIBLE ||
                reorderingAppPkg != null
            ) {
                return@OnGlobalFocusChangeListener
            }
            if (isDescendantOf(newFocus, hubSidebar)) {
                return@OnGlobalFocusChangeListener
            }
            handleFocusNavigation(newFocus)
        }
        focusChangeListener = listener
        homeScroll.viewTreeObserver.addOnGlobalFocusChangeListener(listener)
    }

    private fun handleFocusNavigation(focused: View) {
        val sectionId = when {
            isDescendantOf(focused, firstFoldContainer) || isDescendantOf(focused, topBar) -> 0
            isDescendantOf(focused, homeGraceBanner) || isDescendantOf(focused, heroBannerSection) -> 1
            isDescendantOf(focused, popularHeaderRow) || isDescendantOf(focused, popularRecycler) -> 2
            isDescendantOf(focused, seriesRecycler) -> 3
            isDescendantOf(focused, recommendedRecycler) -> 4
            isDescendantOf(focused, yearReleasesRecycler) -> 5
            isDescendantOf(focused, upcomingRecycler) -> 6
            isDescendantOf(focused, topRatedRecycler) -> 7
            isDescendantOf(focused, liveNowRecycler) -> 8
            isDescendantOf(focused, hubPageContainer) -> 9
            else -> -1
        }
        if (sectionId == -1 || sectionId == lastFocusedSectionId) return
        lastFocusedSectionId = sectionId

        when (sectionId) {
            0 -> {
                inlineTrailers.cancelAllPreviews(immediate = false)
                setHubPageActive(false)
                homeScroll.animateScrollToY(0, 400L)
            }
            1 -> {
                inlineTrailers.collapseActiveCard(animate = true)
                setHubPageActive(true)
                homeScroll.animateScrollToY(hubPageContainer.top, 420L)
                featuredMedia?.let { hero ->
                    inlineTrailers.scheduleHeroTrailer(hero, heroBannerBackdrop, heroBannerVideoContainer)
                }
            }
            else -> {
                inlineTrailers.stopHeroTrailer(immediate = false)
                setHubPageActive(true)
                val targetY = computeHubSectionScrollY(focused)
                homeScroll.animateScrollToY(targetY, 380L)
            }
        }
    }

    private fun computeHubSectionScrollY(focused: View): Int {
        val pageTop = hubPageContainer.top
        val rowsOffset = pageTop + hubRowsContainer.top
        val density = resources.displayMetrics.density
        // Keep 16dp breathing room (< 28dp inter-row gap) so ZERO pixels of the row above ever peek at the top
        val pad = (16 * density).toInt()
        val desired = when {
            isDescendantOf(focused, popularHeaderRow) || isDescendantOf(focused, popularRecycler) ->
                rowsOffset + popularHeaderRow.top - pad
            isDescendantOf(focused, seriesRecycler) ->
                rowsOffset + seriesHeaderTitle.top - pad
            isDescendantOf(focused, recommendedRecycler) ->
                rowsOffset + recommendedHeaderTitle.top - pad
            isDescendantOf(focused, yearReleasesRecycler) ->
                rowsOffset + yearReleasesHeaderTitle.top - pad
            isDescendantOf(focused, upcomingRecycler) ->
                rowsOffset + upcomingHeaderTitle.top - pad
            isDescendantOf(focused, topRatedRecycler) ->
                rowsOffset + topRatedHeaderTitle.top - pad
            isDescendantOf(focused, liveNowRecycler) ->
                rowsOffset + liveSectionHeader.top - pad
            else -> pageTop
        }
        return desired.coerceAtLeast(pageTop)
    }

    private fun setHubPageActive(active: Boolean) {
        if (isHubPageActive == active) {
            applyPageFocusIsolation(active)
            return
        }
        isHubPageActive = active
        applyPageFocusIsolation(active)

        acrylicBackdropLayer.animate().cancel()
        acrylicBackdropLayer.animate()
            .alpha(if (active) 1f else 0f)
            .setDuration(if (active) 340L else 280L)
            .start()

        scrollHintIcon.animate().cancel()
        scrollHintIcon.animate()
            .alpha(if (active) 0f else 0.72f)
            .setDuration(220L)
            .start()
        updateScrollHintAnimationState(restartPulse = !active)

        topBar.animate().cancel()
        val density = resources.displayMetrics.density
        brandLogoPersistent.animate().cancel()
        if (active) {
            topBar.animate()
                .alpha(0f)
                .translationY(-26f)
                .setDuration(220L)
                .withEndAction { if (isHubPageActive) topBar.visibility = View.GONE }
                .start()

            // Keep W mark at exact same size & top alignment, nudging slightly left to center over 82dp sidebar
            brandLogoPersistent.animate()
                .translationX(-12f * density)
                .setDuration(260L)
                .setInterpolator(PathInterpolator(0.22f, 1f, 0.36f, 1f))
                .start()
            animateBrandWordmark(visible = isSidebarExpanded)

            hubSidebar.visibility = View.VISIBLE
            hubSidebar.animate().cancel()
            hubSidebar.animate().alpha(1f).setDuration(260L).start()
        } else {
            setSidebarExpanded(false)
            hubPageContainer.translationX = 0f
            hubSidebar.animate().cancel()
            hubSidebar.animate()
                .alpha(0f)
                .setDuration(200L)
                .withEndAction { if (!isHubPageActive) hubSidebar.visibility = View.GONE }
                .start()

            brandLogoPersistent.animate()
                .translationX(0f)
                .setDuration(260L)
                .setInterpolator(PathInterpolator(0.22f, 1f, 0.36f, 1f))
                .start()
            animateBrandWordmark(visible = true)

            topBar.visibility = View.VISIBLE
            topBar.animate().alpha(1f).translationY(0f).setDuration(240L).start()
        }
    }

    private fun setupScrollHintAnimation() {
        val travelPx = 5.5f * resources.displayMetrics.density
        scrollHintAnimator = ObjectAnimator.ofFloat(
            scrollHintIcon,
            View.TRANSLATION_Y,
            0f,
            travelPx
        ).apply {
            duration = 1400L
            // Continuous gentle pulse while visible on Page 1 (paused on Page 2, popovers, and onPause)
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = AccelerateDecelerateInterpolator()
        }
    }

    private fun hasAnyPopoverVisible(): Boolean =
        inputsPopover.visibility == View.VISIBLE ||
            settingsPopover.visibility == View.VISIBLE ||
            appActionsPopover.visibility == View.VISIBLE ||
            mediaActions.isVisible

    private fun updateScrollHintAnimationState(restartPulse: Boolean = false) {
        val anim = scrollHintAnimator ?: return
        val shouldRun = isResumedState && !isHubPageActive && !splashActive && !hasAnyPopoverVisible()
        if (!shouldRun) {
            anim.cancel()
            scrollHintIcon.translationY = 0f
        } else if (restartPulse || !anim.isRunning) {
            anim.cancel()
            scrollHintIcon.translationY = 0f
            anim.start()
        }
    }

    private fun isDescendantOf(view: View, ancestor: View): Boolean {
        var cur: View? = view
        while (cur != null) {
            if (cur === ancestor) return true
            cur = cur.parent as? View
        }
        return false
    }

    private fun setupPopovers() {
        popoverScrim.setOnClickListener { closeOpenPopover() }

        optSettingsAccount = findViewById(R.id.optSettingsAccount)
        val optFullSettings: TextView = findViewById(R.id.optSettingsFull)
        val optQr: TextView = findViewById(R.id.optSettingsQr)
        val optWall: TextView = findViewById(R.id.optSettingsWallpaper)
        val optRefresh: TextView = findViewById(R.id.optSettingsRefreshIptv)
        optSettingsAutoLocation = findViewById(R.id.optSettingsAutoLocation)
        val optAndroid: TextView = findViewById(R.id.optSettingsAndroidTv)
        val btnScaleMinus: TextView = findViewById(R.id.btnUiScaleMinus)
        val btnScalePlus: TextView = findViewById(R.id.btnUiScalePlus)
        val txtScaleValue: TextView = findViewById(R.id.txtUiScaleValue)
        val txtVersion: TextView = findViewById(R.id.txtSettingsAppVersion)
        listOf(optSettingsAccount, optFullSettings, optQr, optWall, optRefresh, optSettingsAutoLocation, optAndroid, btnScaleMinus, btnScalePlus).forEach {
            FocusAnimator.attach(it, 1.04f)
        }
        optSettingsAccount.setOnClickListener {
            closeOpenPopover()
            BillingManager.openAccountOrSupport(this)
        }
        optFullSettings.setOnClickListener {
            closeOpenPopover()
            SettingsActivity.launch(this, SettingsActivity.TAB_APPEARANCE)
        }

        val verName = runCatching {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(packageName, 0).versionName ?: "1.12.0"
        }.getOrDefault("1.12.0")
        txtVersion.text = "${getString(R.string.app_name)}  •  v$verName"

        fun updateScaleLabel() {
            txtScaleValue.text = "${UiScalePreferences.getPercent(this)}%"
        }
        updateScaleLabel()

        optSettingsAutoLocation.setOnClickListener {
            if (currentConfig.autoLocation) {
                val updated = currentConfig.copy(autoLocation = false)
                currentConfig = updated
                updateAutoLocationLabel()
                uiScope.launch {
                    withContext(Dispatchers.IO) { configStore.save(updated) }
                    CloudSyncManager.pushAccountConfigChangeAsync(
                        context = this@MainActivity,
                        weatherAuto = false,
                        weatherCity = updated.cityName,
                        weatherLat = updated.latitude,
                        weatherLon = updated.longitude
                    )
                    toast("Localização automática desativada")
                }
            } else {
                val hasPerm = ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                ) == PackageManager.PERMISSION_GRANTED
                if (hasPerm) {
                    applyAutomaticLocationAndSave()
                } else {
                    locationPermissionLauncher.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
                }
            }
        }

        fun adjustUiScale(delta: Int) {
            val current = UiScalePreferences.getPercent(this)
            val next = (current + delta).coerceIn(UiScalePreferences.MIN_PERCENT, UiScalePreferences.MAX_PERCENT)
            if (next == current) {
                toast("Limite de escala atingido ($next%)")
                return
            }
            UiScalePreferences.setPercent(this, next)
            val updated = currentConfig.copy(uiScalePercent = next)
            currentConfig = updated
            uiScope.launch {
                withContext(Dispatchers.IO) { configStore.save(updated) }
                toast("Tamanho da interface: $next%")
                recreate()
            }
        }

        btnScaleMinus.setOnClickListener { adjustUiScale(-UiScalePreferences.STEP_PERCENT) }
        btnScalePlus.setOnClickListener { adjustUiScale(+UiScalePreferences.STEP_PERCENT) }

        optQr.setOnClickListener {
            closeOpenPopover()
            openSetupQr()
        }
        optWall.setOnClickListener {
            cycleWallpaper()
        }
        optRefresh.setOnClickListener {
            closeOpenPopover()
            toast("Atualizando canais e guia EPG...")
            uiScope.launch {
                val res = iptvRepo.syncIfStale(force = true)
                refreshLiveNowRow(res.channelCount)
                toast("${res.channelCount} canais atualizados!")
            }
        }
        optAndroid.setOnClickListener {
            closeOpenPopover()
            appRepo.openTvSettings()
        }

        listOf(optAppReorder, optAppHide, optAppUninstall).forEach {
            FocusAnimator.attach(it, 1.04f)
        }
        optAppReorder.setOnClickListener {
            val targetApp = selectedAppForModal
            closeOpenPopover(restoreFocus = false)
            if (targetApp != null) {
                startAppReorder(targetApp)
            }
        }
        optAppHide.setOnClickListener {
            if (reorderingAppPkg != null) return@setOnClickListener
            val targetApp = selectedAppForModal
            if (targetApp != null) {
                hideAppFromHome(targetApp)
            }
        }
        optAppUninstall.setOnClickListener {
            val targetApp = selectedAppForModal
            closeOpenPopover(restoreFocus = true)
            if (targetApp != null) {
                uninstallApp(targetApp)
            }
        }
    }

    private fun toggleInputsPopover() {
        if (inputsPopover.visibility == View.VISIBLE) {
            closeOpenPopover()
            return
        }
        settingsPopover.visibility = View.GONE
        appActionsPopover.visibility = View.GONE
        FocusAnimator.showPopoverElastic(inputsPopover, popoverScrim, btnQuickInputs)
        updateScrollHintAnimationState(restartPulse = false)
        popoverInputsRecycler.post {
            popoverInputsRecycler.getChildAt(0)?.requestFocus()
        }
    }

    private fun toggleSettingsPopover() {
        if (settingsPopover.visibility == View.VISIBLE) {
            closeOpenPopover()
            return
        }
        if (isHubPageActive) {
            captureHubFocusTarget(currentFocus)
        }
        inputsPopover.visibility = View.GONE
        appActionsPopover.visibility = View.GONE
        FocusAnimator.showPopoverElastic(settingsPopover, popoverScrim, btnTopSettings)
        updateScrollHintAnimationState(restartPulse = false)
        optSettingsAccount.requestFocus()
    }

    private fun openAppActionsModal(app: InstalledApp, anchorView: View) {
        if (reorderingAppPkg != null) return
        inputsPopover.visibility = View.GONE
        settingsPopover.visibility = View.GONE

        selectedAppForModal = app
        selectedAppAnchorView = anchorView
        appActionsTitle.text = app.label

        val root = findViewById<View>(R.id.root)
        val density = resources.displayMetrics.density
        val popW = (270f * density).toInt()
        val popH = (212f * density).toInt()
        val margin = (24f * density).toInt()

        val anchorLoc = IntArray(2)
        anchorView.getLocationInWindow(anchorLoc)
        val desiredLeft = (anchorLoc[0] + anchorView.width / 2 - popW / 2)
            .coerceIn(margin, (root.width - popW - margin).coerceAtLeast(margin))
        val desiredTop = (anchorLoc[1] - popH - (14f * density).toInt())
            .coerceIn(margin, (root.height - popH - margin).coerceAtLeast(margin))

        val lp = appActionsPopover.layoutParams as FrameLayout.LayoutParams
        lp.leftMargin = desiredLeft
        lp.topMargin = desiredTop
        appActionsPopover.layoutParams = lp

        FocusAnimator.showPopoverElastic(appActionsPopover, popoverScrim, anchorView)
        updateScrollHintAnimationState(restartPulse = false)
        optAppReorder.requestFocus()
    }

    private fun startAppReorder(app: InstalledApp) {
        val pos = appsAdapter.adapterPositionOf(app.packageName)
        if (pos < 0) return
        reorderSnapshotOrder = appsAdapter.currentAppOrder()
        reorderingAppPkg = app.packageName
        appsAdapter.setReorderingPackage(app.packageName)

        reorderHintBanner.animate().cancel()
        reorderHintBanner.alpha = 0f
        reorderHintBanner.translationY = 14f * resources.displayMetrics.density
        reorderHintBanner.visibility = View.VISIBLE
        reorderHintBanner.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(220L)
            .setInterpolator(PathInterpolator(0.22f, 1f, 0.36f, 1f))
            .start()

        appsRecycler.post {
            appsRecycler.findViewHolderForAdapterPosition(pos)?.itemView?.requestFocus()
        }
    }

    private fun moveReorderingApp(packageName: String, delta: Int) {
        val newPos = appsAdapter.moveApp(packageName, delta)
        if (newPos < 0) return
        appsRecycler.smoothScrollToPosition(newPos)
        appsRecycler.post {
            val vh = appsRecycler.findViewHolderForAdapterPosition(newPos)
            vh?.itemView?.let { card ->
                card.requestFocus()
                val nudge = delta * 8f * resources.displayMetrics.density
                card.translationX = nudge
                card.animate()
                    .translationX(0f)
                    .setDuration(210L)
                    .setInterpolator(PathInterpolator(0.22f, 1f, 0.36f, 1f))
                    .start()
            }
        }
    }

    private fun finishAppReorder(save: Boolean) {
        val movingPkg = reorderingAppPkg ?: return
        reorderingAppPkg = null
        appsAdapter.setReorderingPackage(null)

        reorderHintBanner.animate().cancel()
        reorderHintBanner.animate()
            .alpha(0f)
            .translationY(10f * resources.displayMetrics.density)
            .setDuration(160L)
            .withEndAction { reorderHintBanner.visibility = View.GONE }
            .start()

        if (save) {
            val newOrder = WiHubConfigStore.mergeAppOrderPreservingHidden(
                previousOrder = currentConfig.appOrder,
                newVisibleOrder = appsAdapter.currentAppOrder(),
                hiddenSet = currentConfig.userHiddenApps.toSet()
            )
            val updated = currentConfig.copy(appOrder = newOrder)
            currentConfig = updated
            lastLoadedAppOrder = newOrder
            val orderRank = newOrder.withIndex().associate { it.value to it.index }
            allLoadedApps = allLoadedApps.withIndex()
                .sortedWith(
                    compareBy<IndexedValue<InstalledApp>> {
                        orderRank[it.value.packageName] ?: Int.MAX_VALUE
                    }.thenBy { it.index }
                )
                .map { it.value }
            uiScope.launch {
                withContext(Dispatchers.IO) { configStore.save(updated) }
                toast("Ordem dos aplicativos salva")
            }
            val pos = appsAdapter.adapterPositionOf(movingPkg)
            appsRecycler.post {
                if (pos >= 0) appsRecycler.findViewHolderForAdapterPosition(pos)?.itemView?.requestFocus()
            }
        } else {
            appsAdapter.restoreOrder(reorderSnapshotOrder)
            toast("Reordenação cancelada")
            val pos = appsAdapter.adapterPositionOf(movingPkg)
            appsRecycler.post {
                if (pos >= 0) appsRecycler.findViewHolderForAdapterPosition(pos)?.itemView?.requestFocus()
            }
        }
    }

    private fun hideAppFromHome(app: InstalledApp) {
        if (reorderingAppPkg != null) return
        val posBefore = appsAdapter.adapterPositionOf(app.packageName)
        closeOpenPopover(restoreFocus = false)

        val pkg = app.packageName
        val updatedHidden = (currentConfig.userHiddenApps + pkg).distinct()
        val updatedCfg = currentConfig.copy(userHiddenApps = updatedHidden)
        currentConfig = updatedCfg
        lastLoadedUserHidden = updatedHidden.toSet()

        val userHiddenSet = updatedHidden.toSet()
        val (visibleApps, hiddenApps) = allLoadedApps.partition { it.packageName !in userHiddenSet }
        appsAdapter.submit(visibleApps, emptyList(), hiddenCount = hiddenApps.size)

        val totalAfter = appsAdapter.itemCount
        if (totalAfter > 0) {
            val targetPos = min(posBefore.coerceAtLeast(0), totalAfter - 1)
            appsRecycler.post {
                val vh = appsRecycler.findViewHolderForAdapterPosition(targetPos)
                if (vh != null) {
                    vh.itemView.requestFocus()
                } else {
                    appsRecycler.scrollToPosition(targetPos)
                    appsRecycler.post {
                        appsRecycler.findViewHolderForAdapterPosition(targetPos)?.itemView?.requestFocus()
                            ?: btnQuickInputs.requestFocus()
                    }
                }
            }
        } else {
            btnQuickInputs.requestFocus()
        }

        uiScope.launch {
            withContext(Dispatchers.IO) { configStore.save(updatedCfg) }
        }
        toast("${app.label} oculto · veja em Mostrar tudo")
    }

    private fun uninstallApp(app: InstalledApp) {
        if (!AppRepository.canUninstall(this, app.packageName)) {
            toast("${app.label} é um app do sistema e não pode ser desinstalado")
            return
        }
        if (!AppRepository.launchUninstall(this, app.packageName)) {
            toast("Não foi possível desinstalar ${app.label}")
        }
    }

    private fun closeOpenPopover(restoreFocus: Boolean = true): Boolean {
        if (appActionsPopover.visibility == View.VISIBLE) {
            val anchor = selectedAppAnchorView
            FocusAnimator.hidePopover(appActionsPopover, popoverScrim, anchor) {
                updateScrollHintAnimationState(restartPulse = true)
            }
            if (restoreFocus) {
                anchor?.takeIf { it.isAttachedToWindow && it.isShown }?.requestFocus()
                    ?: focusRow(appsRecycler)
            }
            return true
        }
        if (inputsPopover.visibility == View.VISIBLE) {
            FocusAnimator.hidePopover(inputsPopover, popoverScrim, btnQuickInputs) {
                updateScrollHintAnimationState(restartPulse = true)
            }
            if (restoreFocus) btnQuickInputs.requestFocus()
            return true
        }
        if (settingsPopover.visibility == View.VISIBLE) {
            FocusAnimator.hidePopover(settingsPopover, popoverScrim, btnTopSettings) {
                updateScrollHintAnimationState(restartPulse = true)
            }
            if (restoreFocus) {
                if (isHubPageActive) {
                    TvFocusRows.setContainerFocusEnabled(hubPageContainer, true)
                    restoreHubFocusTarget()
                    applyPageFocusIsolation(true)
                } else {
                    btnTopSettings.requestFocus()
                }
            }
            return true
        }
        return false
    }

    private fun cycleWallpaper() {
        uiScope.launch {
            val (next, updated) = withContext(Dispatchers.IO) {
                val hasCustom = configStore.customWallpaperFile.exists()
                val nextId = WallpaperCatalog.nextWallpaperId(
                    currentId = currentConfig.wallpaperId,
                    hasCustom = hasCustom
                )
                val nextCfg = currentConfig.copy(wallpaperId = nextId)
                configStore.save(nextCfg)
                nextId to nextCfg
            }
            currentConfig = updated
            loadWallpaperIfNeeded(updated)
            if (next != "custom") {
                CloudSyncManager.pushAccountConfigChangeAsync(
                    context = this@MainActivity,
                    deviceWallpaperMode = if (next == "auto") "auto" else "fixed",
                    deviceWallpaperId = next
                )
            }
            toast("Papel de parede: ${WallpaperCatalog.labelFor(next)}")
        }
    }

    private fun setupRecyclers() {
        appsAdapter = AppsAdapter(
            showAllTile = true,
            onShowAllClick = {
                startActivity(AllAppsActivity.createIntent(this, focusFirstHidden = true))
            },
            onAppClick = { app ->
                if (reorderingAppPkg != null) {
                    finishAppReorder(save = true)
                    return@AppsAdapter
                }
                runCatching { startActivity(app.launchIntent) }
                    .onFailure { toast("Não foi possível abrir ${app.label}") }
            },
            onAppLongClick = { app, anchor ->
                openAppActionsModal(app, anchor)
            }
        )
        appsRecycler.layoutManager = AlignedTvLinearLayoutManager(this)
        appsRecycler.itemAnimator = DefaultItemAnimator().apply {
            moveDuration = 240L
            changeDuration = 160L
            supportsChangeAnimations = false
        }
        appsRecycler.adapter = appsAdapter

        smartDevicesAdapter = SmartDevicesAdapter(
            onClick = { item -> handleSmartDeviceClick(item) },
            onLongClick = { item, anchor -> handleSmartDeviceLongClick(item, anchor) }
        )
        smartDevicesRecycler.layoutManager = AlignedTvLinearLayoutManager(this, minLeadingMarginDp = 0f)
        smartDevicesRecycler.adapter = smartDevicesAdapter

        continueAdapter = ContinueWatchingAdapter(
            onClick = { item -> resumeWatchItem(item) },
            onLongClick = { item, anchor ->
                mediaActions.showForContinueWatching(item, anchor) {
                    uiScope.launch { refreshContinueRow() }
                }
            }
        )
        continueRecycler.layoutManager = AlignedTvLinearLayoutManager(this)
        continueRecycler.itemAnimator = null
        continueRecycler.adapter = continueAdapter

        val onPosterLongClick: (MediaItemSummary, View) -> Unit = { summary, anchor ->
            if (!isPlaceholderMedia(summary)) {
                inlineTrailers.cancelAllPreviews(immediate = true)
                mediaActions.showForMedia(summary, anchor)
            }
        }
        val onPosterCardClick: (MediaItemSummary, View) -> Unit = click@{ summary, cardView ->
            if (isPlaceholderMedia(summary)) return@click
            if (!BillingManager.ensureStreamingAccess(this)) return@click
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
                MediaDetailActivity.launch(this, summary, originSurface = "home_shelf")
            }
        }
        val onPosterCardFocus: (MediaItemSummary, View, Boolean) -> Unit = { summary, cardView, hasFocus ->
            if (hasFocus) {
                if (!isPlaceholderMedia(summary) &&
                    !splashActive && !mediaActions.isVisible &&
                    inputsPopover.visibility != View.VISIBLE &&
                    settingsPopover.visibility != View.VISIBLE &&
                    appActionsPopover.visibility != View.VISIBLE
                ) {
                    findParentRecycler(cardView)?.let { rv ->
                        inlineTrailers.onPosterCardFocused(cardView, rv, summary)
                    }
                }
            } else {
                inlineTrailers.onPosterCardUnfocused(cardView)
            }
        }

        val sharedPosterPool = RecyclerView.RecycledViewPool().apply {
            setMaxRecycledViews(0, 24)
        }

        fun configurePosterShelf(rv: RecyclerView, adapter: PosterCatalogAdapter) {
            rv.layoutManager = AlignedTvLinearLayoutManager(this)
            rv.itemAnimator = null
            rv.setRecycledViewPool(sharedPosterPool)
            rv.adapter = adapter
        }

        popularAdapter = PosterCatalogAdapter(
            onClick = { summary -> MediaDetailActivity.launch(this, summary, originSurface = "home_shelf") },
            onLongClick = onPosterLongClick,
            onCardClick = onPosterCardClick,
            onCardFocusChanged = onPosterCardFocus
        )
        configurePosterShelf(popularRecycler, popularAdapter)

        seriesAdapter = PosterCatalogAdapter(
            onClick = { summary -> MediaDetailActivity.launch(this, summary, originSurface = "home_shelf") },
            onLongClick = onPosterLongClick,
            onCardClick = onPosterCardClick,
            onCardFocusChanged = onPosterCardFocus
        )
        configurePosterShelf(seriesRecycler, seriesAdapter)

        recommendedAdapter = PosterCatalogAdapter(
            onClick = { summary -> MediaDetailActivity.launch(this, summary, originSurface = "home_shelf") },
            onLongClick = onPosterLongClick,
            onCardClick = onPosterCardClick,
            onCardFocusChanged = onPosterCardFocus
        )
        configurePosterShelf(recommendedRecycler, recommendedAdapter)

        yearReleasesAdapter = PosterCatalogAdapter(
            showRankBadges = true,
            onClick = { summary -> MediaDetailActivity.launch(this, summary, originSurface = "home_shelf") },
            onLongClick = onPosterLongClick,
            onCardClick = onPosterCardClick,
            onCardFocusChanged = onPosterCardFocus
        )
        configurePosterShelf(yearReleasesRecycler, yearReleasesAdapter)

        upcomingAdapter = PosterCatalogAdapter(
            onClick = { summary -> MediaDetailActivity.launch(this, summary, originSurface = "home_shelf") },
            onLongClick = onPosterLongClick,
            onCardClick = onPosterCardClick,
            onCardFocusChanged = onPosterCardFocus
        )
        configurePosterShelf(upcomingRecycler, upcomingAdapter)

        topRatedAdapter = PosterCatalogAdapter(
            onClick = { summary -> MediaDetailActivity.launch(this, summary, originSurface = "home_shelf") },
            onLongClick = onPosterLongClick,
            onCardClick = onPosterCardClick,
            onCardFocusChanged = onPosterCardFocus
        )
        configurePosterShelf(topRatedRecycler, topRatedAdapter)

        liveNowAdapter = LiveChannelAdapter(
            matchParentWidth = false,
            showAllChannelsTile = true,
            onOpenGuide = { openLiveGuide() },
            onChannelClick = { list, index ->
                if (!BillingManager.ensureStreamingAccess(this)) return@LiveChannelAdapter
                PlayerActivity.launch(this, list, index)
            },
            onChannelLongClick = { entry ->
                uiScope.launch {
                    val nowFav = iptvRepo.toggleFavorite(entry.channel.id)
                    toast(if (nowFav) "★ ${entry.channel.name} favoritado" else "${entry.channel.name} removido dos favoritos")
                    refreshLiveNowRow()
                }
            }
        )
        liveNowRecycler.layoutManager = AlignedTvLinearLayoutManager(this)
        liveNowRecycler.itemAnimator = null
        liveNowRecycler.adapter = liveNowAdapter

        popoverInputsAdapter = InputsAdapter(matchParentWidth = true) { input ->
            closeOpenPopover()
            if (!appRepo.launchInput(input)) {
                toast("Não foi possível abrir ${input.title}")
            }
        }
        popoverInputsRecycler.layoutManager = LinearLayoutManager(this)
        popoverInputsRecycler.adapter = popoverInputsAdapter
    }

    private fun refreshAll() {
        loadJob?.cancel()
        loadJob = uiScope.launch {
            val cfg = withContext(Dispatchers.IO) {
                val (loaded, needsMigration) = configStore.loadWithMigrationCheck()
                if (needsMigration) {
                    configStore.save(loaded)
                }
                loaded
            }
            currentConfig = cfg
            updateAutoLocationLabel()

            // Launch Wallpaper, Apps/Inputs, Continue Watching and Weather in parallel
            // so 1 GB RAM TVs never stack wallpaper decode + acrylic blur ahead of apps/continue!
            launch {
                loadWallpaperIfNeeded(cfg, deferAcrylicBlur = splashActive)
                readyWallpaper = true
                ColdStartTracker.processInstance.markWallpaperReady(SystemClock.elapsedRealtime())
                checkSplashReadiness()
            }

            launch {
                val hiddenSet = cfg.hiddenPackages.toSet()
                val userHiddenSet = cfg.userHiddenApps.toSet()
                val needAppsReload = appsDirty ||
                    lastLoadedHiddenPackages != hiddenSet ||
                    lastLoadedUserHidden != userHiddenSet ||
                    lastLoadedAppOrder != cfg.appOrder

                val (installedAll, inputs, smartDevices) = withContext(Dispatchers.IO) {
                    val installed = if (needAppsReload) {
                        appRepo.loadInstalledApps(hiddenSet, cfg.appOrder)
                    } else {
                        null
                    }
                    val rawInputs = appRepo.loadTvInputs()
                    val orderedInputs = rawInputs.sortedBy {
                        when {
                            it.type == TvInputInfo.TYPE_HDMI -> 0
                            it.isLiveTvApp -> 1
                            else -> 2
                        }
                    }
                    val smart = smartDeviceMonitor.scanActiveDevices(
                        profiles = cfg.hdmiProfiles,
                        knownConsoles = cfg.knownConsoles,
                        wakingConsoleIds = synchronized(wakingConsoleIds) { wakingConsoleIds.toSet() }
                    )
                    Triple(installed, orderedInputs, smart)
                }
                if (installedAll != null) {
                    appsDirty = false
                    lastLoadedHiddenPackages = hiddenSet
                    lastLoadedUserHidden = userHiddenSet
                    lastLoadedAppOrder = cfg.appOrder
                    allLoadedApps = installedAll
                    val (visibleApps, hiddenApps) = installedAll.partition { it.packageName !in userHiddenSet }
                    appsAdapter.submit(visibleApps, emptyList(), hiddenCount = hiddenApps.size)
                }
                applySmartDevicesUi(smartDevices)
                popoverInputsAdapter.submit(inputs)
                // Immediately run zero-config LAN console discovery (Xbox UDP 5050 + PlayStation UDP 987/9302) in background
                triggerSmartDevicesRefresh(withLan = true)

                if (!readyAppsLaidOut) {
                    // Wait until appsRecycler actually measures & draws its cards before releasing splash
                    appsRecycler.doOnPreDraw {
                        readyAppsLaidOut = true
                        ColdStartTracker.processInstance.markAppsReady(SystemClock.elapsedRealtime())
                        checkSplashReadiness()
                    }
                }

                if (!splashActive && (!initialFocusAssigned || currentFocus == null)) {
                    focusFirstAppWhenReady()
                } else if (!splashActive && !isHubPageActive && !hasAnyPopoverVisible()) {
                    appsRecycler.post {
                        if (!splashActive && !isHubPageActive && !hasAnyPopoverVisible() && currentFocus == null) {
                            focusFirstAppWhenReady()
                        }
                    }
                }
            }

            // Weather loads in parallel and is non-blocking for splash dismissal (still measured for cold_start telemetry)
            launch {
                withTimeoutOrNull(2800L) { loadWeather(cfg) }
                readyWeather = true
                ColdStartTracker.processInstance.markWeatherReady(SystemClock.elapsedRealtime())
            }

            val watchVer = WatchProgressDatabase.dataVersion.get()
            if (!readyContinue || watchVer != lastWatchDataVersion) {
                launch {
                    lastWatchDataVersion = watchVer
                    refreshContinueRow()
                    readyContinue = true
                    ColdStartTracker.processInstance.markContinueReady(SystemClock.elapsedRealtime())
                    checkSplashReadiness()
                }
            } else if (watchVer != lastBadgeDataVersion) {
                refreshAllPosterBadges()
            }

            val nowMs = System.currentTimeMillis()
            if (!hasInitialLiveLoaded) {
                hasInitialLiveLoaded = true
                launch { refreshLiveNowRow() }
                scheduleBootIptvSyncIfNeeded()
            } else if (bootIptvSyncCompleted && (nowMs - lastLiveNowSyncCheckMs) >= 60_000L) {
                lastLiveNowSyncCheckMs = nowMs
                launch { syncAndLoadLiveNow() }
            }
        }
    }

    private fun scheduleBootIptvSyncIfNeeded() {
        if (bootIptvSyncStarted || bootIptvSyncCompleted) return
        bootIptvSyncStarted = true
        bootIptvSyncJob?.cancel()
        bootIptvSyncJob = uiScope.launch {
            while (splashActive && !isFinishing && !isDestroyed) {
                delay(150L)
            }
            if (isFinishing || isDestroyed) return@launch
            val anchorMs = if (splashDismissedAtMs > 0L) splashDismissedAtMs else System.currentTimeMillis()
            while (!isFinishing && !isDestroyed) {
                val catalogPhase1Done = readyCatalog && !CatalogCacheManager.isStale()
                val elapsedSinceSplash = System.currentTimeMillis() - anchorMs
                if (catalogPhase1Done || elapsedSinceSplash >= 15_000L) {
                    break
                }
                delay(350L)
            }
            if (isFinishing || isDestroyed) return@launch
            lastLiveNowSyncCheckMs = System.currentTimeMillis()
            syncAndLoadLiveNow()
            bootIptvSyncCompleted = true
        }
    }

    private fun observeWatchProgressChanges() {
        lifecycleScope.launch {
            WatchProgressDatabase.dataVersionFlow.collect { version ->
                if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return@collect
                if (!readyContinue || version != lastWatchDataVersion) {
                    lastWatchDataVersion = version
                    refreshContinueRow()
                    readyContinue = true
                    ColdStartTracker.processInstance.markContinueReady(SystemClock.elapsedRealtime())
                    checkSplashReadiness()
                }
            }
        }
    }

    private suspend fun refreshContinueRow() {
        val nowMs = System.currentTimeMillis()
        val (recent, candidate) = WatchProgressDatabase.withDb {
            watchDb.refreshLibraryMemoryCache(nowMs)
            watchDb.listRecent(10) to watchDb.pickWatchNowCandidate(nowMs)
        }
        continueAdapter.submit(recent)
        val latestLater = candidate?.item
        latestWatchLaterItem = latestLater

        val hasContinue = recent.isNotEmpty()
        val hasWatchNow = candidate != null

        continueBlock.visibility = if (hasContinue) View.VISIBLE else View.GONE
        watchNowBlock.visibility = if (hasWatchNow) View.VISIBLE else View.GONE
        continueWatchNowDivider.visibility = if (hasContinue && hasWatchNow) View.VISIBLE else View.GONE
        continueSection.visibility = if (hasContinue || hasWatchNow) View.VISIBLE else View.GONE
        (continueRecycler as? com.wihub.tv.ui.FadingEdgeRecyclerView)?.enableRightFade = hasWatchNow
        continueRecycler.requestLayout()

        if (candidate != null && latestLater != null) {
            watchNowTitle.text = latestLater.name
            val year = latestLater.releaseInfo.take(9)
            when (candidate.kind) {
                WatchNowKind.JUST_RELEASED -> {
                    watchNowHeaderTitle.text = "Já disponível"
                    watchNowTagText.text = "Estreou!"
                    watchNowSubtitle.text = "${latestLater.typeLabelPt()} · Já disponível para assistir"
                }
                WatchNowKind.WATCH_LATER -> {
                    watchNowHeaderTitle.text = "Assista agora"
                    watchNowTagText.text = "Na sua lista"
                    watchNowSubtitle.text = if (year.isNotBlank()) "${latestLater.typeLabelPt()} · $year" else latestLater.typeLabelPt()
                }
                WatchNowKind.UPCOMING_REMINDER -> {
                    watchNowHeaderTitle.text = "Na sua espera"
                    watchNowTagText.text = latestLater.upcomingBadgeText(nowMs)
                    watchNowSubtitle.text = ReleaseDateUtils.formatDetailCountdown(
                        latestLater.releasedAt,
                        latestLater.releaseInfo,
                        nowMs
                    )
                }
            }
            val primaryHorizontal = ImageUrlOptimizer.optimizeBackdropUrl(latestLater.bestBackdrop())
            val fallbackPoster = ImageUrlOptimizer.optimizePosterUrl(latestLater.fallbackPoster())
            if (primaryHorizontal.isNotBlank()) {
                watchNowThumb.load(primaryHorizontal) {
                    crossfade(false)
                    bitmapConfig(Bitmap.Config.RGB_565)
                    size(480, 270)
                    listener(
                        onError = { _, _ ->
                            if (fallbackPoster.isNotBlank() && fallbackPoster != primaryHorizontal) {
                                watchNowThumb.load(fallbackPoster) {
                                    crossfade(false)
                                    bitmapConfig(Bitmap.Config.RGB_565)
                                    size(480, 270)
                                }
                            }
                        }
                    )
                }
            } else {
                watchNowThumb.dispose()
                watchNowThumb.setImageDrawable(null)
            }
        } else {
            watchNowThumb.dispose()
            watchNowThumb.setImageDrawable(null)
        }
        refreshAllPosterBadges()
    }

    private fun refreshAllPosterBadges() {
        if (!::popularAdapter.isInitialized) return
        lastBadgeDataVersion = WatchProgressDatabase.dataVersion.get()
        popularAdapter.refreshBadgesOnly()
        seriesAdapter.refreshBadgesOnly()
        recommendedAdapter.refreshBadgesOnly()
        yearReleasesAdapter.refreshBadgesOnly()
        upcomingAdapter.refreshBadgesOnly()
        topRatedAdapter.refreshBadgesOnly()
    }

    private fun observeCachedHome() {
        val current = CatalogCacheManager.homeFlow.value
        if (current != null && current.isNotEmpty()) {
            applyHomeSnapshot(current)
        } else {
            showCatalogPlaceholders()
        }
        uiScope.launch {
            CatalogCacheManager.homeFlow.collectLatest { snap ->
                if (snap != null && snap.isNotEmpty()) {
                    applyHomeSnapshot(snap)
                }
            }
        }
    }

    private fun showCatalogPlaceholders() {
        popularAdapter.submit(placeholderMediaItems("pop"))
        popularHeaderRow.visibility = View.VISIBLE
        popularRecycler.visibility = View.VISIBLE

        seriesAdapter.submit(placeholderMediaItems("series"))
        seriesHeaderTitle.visibility = View.VISIBLE
        seriesRecycler.visibility = View.VISIBLE

        recommendedAdapter.submit(placeholderMediaItems("rec"))
        recommendedHeaderTitle.visibility = View.VISIBLE
        recommendedRecycler.visibility = View.VISIBLE

        yearReleasesHeaderTitle.text = "Lançamentos de ${Calendar.getInstance().get(Calendar.YEAR)}"
        yearReleasesAdapter.setShowRankBadges(false)
        yearReleasesAdapter.submit(placeholderMediaItems("year"))
        yearReleasesHeaderTitle.visibility = View.VISIBLE
        yearReleasesRecycler.visibility = View.VISIBLE

        topRatedAdapter.submit(placeholderMediaItems("top"))
        topRatedHeaderTitle.visibility = View.VISIBLE
        topRatedRecycler.visibility = View.VISIBLE

        upcomingHeaderTitle.visibility = View.GONE
        upcomingRecycler.visibility = View.GONE
    }

    private fun placeholderMediaItems(prefix: String, count: Int = 7): List<MediaItemSummary> =
        List(count) { idx ->
            MediaItemSummary(
                id = "$PLACEHOLDER_ID_PREFIX${prefix}_$idx",
                type = "movie",
                name = "",
                posterUrl = "",
                backgroundUrl = "",
                releaseInfo = "",
                imdbRating = "",
                description = ""
            )
        }

    private fun isPlaceholderMedia(item: MediaItemSummary): Boolean =
        item.id.startsWith(PLACEHOLDER_ID_PREFIX)

    private fun applyHomeSnapshot(snap: HomeCatalogSnapshot) {
        snap.hero?.let { bindHero(it) }
        if (snap.isNotEmpty()) {
            readyCatalog = true
            ColdStartTracker.processInstance.markCatalogReady(SystemClock.elapsedRealtime())
            checkSplashReadiness()
        }

        if (snap.popularMovies.isNotEmpty()) {
            popularAdapter.submit(snap.popularMovies)
            popularHeaderRow.visibility = View.VISIBLE
            popularRecycler.visibility = View.VISIBLE
        } else {
            popularAdapter.submit(emptyList())
            popularHeaderRow.visibility = View.GONE
            popularRecycler.visibility = View.GONE
        }
        if (snap.popularSeries.isNotEmpty()) {
            seriesAdapter.submit(snap.popularSeries)
            seriesHeaderTitle.visibility = View.VISIBLE
            seriesRecycler.visibility = View.VISIBLE
        } else {
            seriesAdapter.submit(emptyList())
            seriesHeaderTitle.visibility = View.GONE
            seriesRecycler.visibility = View.GONE
        }
        if (snap.recentMixed.isNotEmpty()) {
            recommendedAdapter.submit(snap.recentMixed)
            recommendedHeaderTitle.visibility = View.VISIBLE
            recommendedRecycler.visibility = View.VISIBLE
        } else {
            recommendedAdapter.submit(emptyList())
            recommendedHeaderTitle.visibility = View.GONE
            recommendedRecycler.visibility = View.GONE
        }
        if (snap.yearReleases.isNotEmpty()) {
            yearReleasesHeaderTitle.text = "Lançamentos de ${snap.yearLabel}"
            yearReleasesAdapter.setShowRankBadges(true)
            yearReleasesAdapter.submit(snap.yearReleases)
            yearReleasesHeaderTitle.visibility = View.VISIBLE
            yearReleasesRecycler.visibility = View.VISIBLE
        } else {
            yearReleasesAdapter.submit(emptyList())
            yearReleasesHeaderTitle.visibility = View.GONE
            yearReleasesRecycler.visibility = View.GONE
        }
        if (snap.upcoming.isNotEmpty()) {
            upcomingAdapter.submit(snap.upcoming)
            upcomingHeaderTitle.visibility = View.VISIBLE
            upcomingRecycler.visibility = View.VISIBLE
        } else {
            upcomingAdapter.submit(emptyList())
            upcomingHeaderTitle.visibility = View.GONE
            upcomingRecycler.visibility = View.GONE
        }
        if (snap.topRated.isNotEmpty()) {
            topRatedAdapter.submit(snap.topRated)
            topRatedHeaderTitle.visibility = View.VISIBLE
            topRatedRecycler.visibility = View.VISIBLE
        } else {
            topRatedAdapter.submit(emptyList())
            topRatedHeaderTitle.visibility = View.GONE
            topRatedRecycler.visibility = View.GONE
        }

        if (isHubPageActive && !splashActive && !hasAnyPopoverVisible() && currentFocus == null) {
            popularRecycler.post {
                if (isHubPageActive && !splashActive && !hasAnyPopoverVisible() && currentFocus == null) {
                    if (popularRecycler.visibility == View.VISIBLE && popularAdapter.itemCount > 0) {
                        focusRow(popularRecycler)
                    } else {
                        btnHeroWatch.requestFocus()
                    }
                }
            }
        }
    }

    private fun bindHero(hero: MediaItemSummary) {
        if (featuredMedia == hero) return
        val heroIdChanged = boundHeroId != hero.id
        featuredMedia = hero
        boundHeroId = hero.id

        heroBannerTitle.text = hero.name
        if (heroIdChanged || hero.logoUrl.isBlank()) {
            boundHeroLogoUrl = ""
            heroBannerLogo.dispose()
            heroBannerLogo.setImageDrawable(null)
            heroBannerTitle.visibility = View.VISIBLE
            heroBannerLogo.visibility = View.GONE
        }

        if (hero.logoUrl.isNotBlank() &&
            (heroIdChanged || boundHeroLogoUrl != hero.logoUrl || heroBannerLogo.drawable == null)
        ) {
            boundHeroLogoUrl = hero.logoUrl
            heroBannerLogo.load(hero.logoUrl) {
                crossfade(false)
                bitmapConfig(Bitmap.Config.ARGB_8888)
                size(420, 120)
                listener(
                    onSuccess = { _, _ ->
                        heroBannerLogo.visibility = View.VISIBLE
                        heroBannerTitle.visibility = View.GONE
                    },
                    onError = { _, _ ->
                        heroBannerLogo.visibility = View.GONE
                        heroBannerTitle.visibility = View.VISIBLE
                    }
                )
            }
        }

        // Single clean metadata line: "Em destaque" / "Em breve" (Lime) • Filme • Ano/Estreia • ★ Nota • PT-BR
        val isUpcomingHero = hero.isUpcoming()
        val sb = SpannableStringBuilder()
        val highlight = if (isUpcomingHero) "Em breve" else "Em destaque"
        sb.append(highlight)
        sb.setSpan(
            ForegroundColorSpan(Color.parseColor("#DDF477")),
            0,
            highlight.length,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        sb.setSpan(
            StyleSpan(Typeface.BOLD),
            0,
            highlight.length,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        val restParts = if (isUpcomingHero) {
            buildList {
                add(hero.typeLabelPt())
                add(hero.upcomingCountdownText())
                if (hero.genres.isNotEmpty()) add(hero.genres.take(2).joinToString(" · "))
            }
        } else {
            buildList {
                add(hero.typeLabelPt())
                hero.releaseInfo.takeIf { it.isNotBlank() }?.let { add(it) }
                hero.imdbRating.takeIf { it.isNotBlank() }?.let { add("★ ${it.replace('.', ',')}") }
                if (hero.genres.isNotEmpty()) add(hero.genres.take(2).joinToString(" · "))
                add("PT-BR")
            }
        }
        sb.append("   •   ")
        sb.append(restParts.joinToString("   •   "))
        heroBannerMeta.text = sb
        btnHeroWatch.text = if (isUpcomingHero) "Ver detalhes" else "Assistir"

        heroBannerDesc.text = hero.description.ifBlank {
            if (isUpcomingHero) {
                "Título ainda não lançado. Veja o trailer ou salve em Assistir depois para ser avisado na estreia."
            } else {
                "Disponível em HD/1080p Dublado e Legendado direto no WiHub."
            }
        }
        val bg = ImageUrlOptimizer.optimizeBackdropUrl(hero.bestBackdrop())
        if (bg.isNotBlank()) {
            if (heroIdChanged || boundHeroBackdropUrl != bg || heroBannerBackdrop.drawable == null) {
                boundHeroBackdropUrl = bg
                heroBannerBackdrop.load(bg) {
                    crossfade(false)
                    bitmapConfig(Bitmap.Config.RGB_565)
                    size(1100, 520)
                }
            }
        } else if (heroIdChanged) {
            boundHeroBackdropUrl = ""
            heroBannerBackdrop.dispose()
            heroBannerBackdrop.setImageDrawable(null)
        }
        heroBannerBackdrop.alpha = 1f
        if (isHubPageActive && currentFocus?.let { isDescendantOf(it, heroBannerSection) } == true) {
            inlineTrailers.scheduleHeroTrailer(hero, heroBannerBackdrop, heroBannerVideoContainer)
        }
    }

    private fun playFeaturedDirectOrDetails() {
        val hero = featuredMedia ?: return
        if (hero.type == "series" || hero.isUpcoming()) {
            MediaDetailActivity.launch(this, hero, originSurface = "home_hero")
            return
        }
        toast("Abrindo ${hero.name} via FenixFlix...")
        uiScope.launch {
            val addons = withContext(Dispatchers.IO) { configStore.load().addons }
            val streams = addonClient.fetchStreamsFromAddons(
                addons = addons,
                type = hero.type,
                mediaId = hero.id,
                preferredSourceManifestUrl = hero.sourceManifestUrl
            )
            val caps = com.wihub.tv.player.DeviceCodecCapabilities.inspect(this@MainActivity)
            val directList = ResolvedStream.prioritizeStreams(
                streams = streams,
                failedServerKeys = PlayerActivity.SessionHolder.failedServersSnapshot(),
                supports4k = caps.supports4kVideo,
                supportsDts = caps.supportsDtsAudio,
                supportsTrueHd = caps.supportsTrueHdAudio
            )
            val direct = directList.firstOrNull()
            if (direct?.directHttpUrl != null) {
                PlayerActivity.launchVod(
                    context = this@MainActivity,
                    contentId = hero.id,
                    mediaType = hero.type,
                    title = hero.name,
                    subtitle = hero.releaseInfo,
                    backdropUrl = hero.bestBackdrop(),
                    streamUrl = direct.directHttpUrl,
                    streamLabel = direct.title,
                    startPositionMs = 0L,
                    logoUrl = hero.logoUrl,
                    candidateStreams = directList,
                    initialStreamIndex = 0,
                    streamsPreloaded = true,
                    httpHeaders = direct.httpHeaders,
                    sourceManifestUrl = hero.sourceManifestUrl,
                    originSurface = "home_hero"
                )
            } else {
                MediaDetailActivity.launch(this@MainActivity, hero, originSurface = "home_hero")
            }
        }
    }

    private fun updateAutoLocationLabel() {
        if (!::optSettingsAutoLocation.isInitialized) return
        optSettingsAutoLocation.text = if (currentConfig.autoLocation) {
            "Localização automática: Ativa (${currentConfig.cityName})"
        } else {
            "Localização automática: Desativada"
        }
    }

    private fun applyAutomaticLocationAndSave() {
        toast("Detectando localização automática...")
        uiScope.launch {
            val detected = weatherRepo.detectAutomaticLocation()
            val updated = if (detected != null) {
                currentConfig.copy(
                    autoLocation = true,
                    cityName = detected.name,
                    latitude = detected.latitude,
                    longitude = detected.longitude
                )
            } else {
                currentConfig.copy(autoLocation = true)
            }
            currentConfig = updated
            autoLocationSyncedThisSession = true
            withContext(Dispatchers.IO) { configStore.save(updated) }
            CloudSyncManager.pushAccountConfigChangeAsync(
                context = this@MainActivity,
                weatherAuto = true
            )
            updateAutoLocationLabel()
            loadWeather(updated, forceRefresh = true)
            if (detected != null) {
                toast("Localização atualizada: ${detected.name}")
            } else {
                toast("Localização automática ativada")
            }
        }
    }

    private suspend fun loadWeather(cfg: WiHubConfig, forceRefresh: Boolean = false) {
        if (cfg.showWeather) {
            weatherBox.visibility = View.VISIBLE
            weatherDivider.visibility = View.VISIBLE
            var effectiveCfg = cfg
            if (cfg.autoLocation && !autoLocationSyncedThisSession) {
                autoLocationSyncedThisSession = true
                val detected = weatherRepo.detectAutomaticLocation()
                if (detected != null && detected.name != cfg.cityName) {
                    effectiveCfg = cfg.copy(
                        cityName = detected.name,
                        latitude = detected.latitude,
                        longitude = detected.longitude
                    )
                    currentConfig = effectiveCfg
                    withContext(Dispatchers.IO) { configStore.save(effectiveCfg) }
                    updateAutoLocationLabel()
                }
            }
            val weather = weatherRepo.getWeather(effectiveCfg, forceRefresh = forceRefresh)
            if (weather != null) {
                weatherTemp.text = "${weather.temperatureC} °C"
                weatherDesc.text = weather.cityName
                weatherIcon.setImageResource(
                    when (weather.icon) {
                        WeatherIconType.SUN -> R.drawable.ic_weather_sun
                        WeatherIconType.CLOUD -> R.drawable.ic_weather_cloud
                        WeatherIconType.RAIN -> R.drawable.ic_weather_rain
                    }
                )
            } else {
                weatherTemp.text = "-- °C"
                weatherDesc.text = effectiveCfg.cityName
            }
        } else {
            weatherBox.visibility = View.GONE
            weatherDivider.visibility = View.GONE
        }
    }

    private suspend fun syncAndLoadLiveNow() {
        val beforeCount = iptvRepo.getChannelCount()
        refreshLiveNowRow(beforeCount)
        val sync = iptvRepo.syncIfStale(force = false)
        if (sync.programCount > 0 || sync.channelCount != beforeCount) {
            refreshLiveNowRow(sync.channelCount)
        }
    }

    private suspend fun refreshLiveNowRow(totalChannels: Int? = null) {
        val list = iptvRepo.getHomeLiveNow(limit = 14)
        val count = totalChannels ?: iptvRepo.getChannelCount()
        liveNowAdapter.submit(list, count)
        liveNowStatus.text = if (list.isNotEmpty()) {
            "Principais canais pré-favoritados · OK para assistir · Segure OK para favoritar"
        } else {
            "Nenhuma playlist carregada · abra Ajustes → Configurar pelo celular (QR)"
        }
    }

    private suspend fun loadWallpaperIfNeeded(cfg: WiHubConfig, deferAcrylicBlur: Boolean = false) {
        val pair = withContext(Dispatchers.IO) {
            val customExists = cfg.wallpaperId == "custom" && configStore.customWallpaperFile.exists()
            val customStamp = if (customExists) configStore.customWallpaperFile.lastModified() else 0L
            val resolvedEntry = if (customExists && customStamp > 0L) {
                null
            } else {
                WallpaperCatalog.resolve(cfg.wallpaperId)
            }
            val key = if (resolvedEntry != null) {
                "asset:${resolvedEntry.id}"
            } else {
                "custom:$customStamp"
            }
            if (key == loadedWallpaperKey) return@withContext null

            val am = applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val memInfo = ActivityManager.MemoryInfo().also { am?.getMemoryInfo(it) }
            val isLowRam = (am?.isLowRamDevice == true) ||
                (memInfo.totalMem in 1L..(1_400L * 1024L * 1024L))
            val reqW = if (isLowRam) 1280 else resources.displayMetrics.widthPixels.coerceIn(1280, 1920)
            val reqH = if (isLowRam) 720 else resources.displayMetrics.heightPixels.coerceIn(720, 1080)

            val raw = runCatching {
                if (resolvedEntry == null && customExists) {
                    decodeSampledWallpaper(reqW, reqH) { o ->
                        BitmapFactory.decodeFile(configStore.customWallpaperFile.absolutePath, o)
                    }
                } else {
                    val assetPath = resolvedEntry?.assetPath ?: WallpaperCatalog.resolve("auto").assetPath
                    decodeSampledWallpaper(reqW, reqH) { o ->
                        assets.open(assetPath).use { BitmapFactory.decodeStream(it, null, o) }
                    }
                }
            }.getOrNull() ?: return@withContext null

            val cachedAcrylic = AcrylicBackdrop.cachedAcrylicBitmap?.takeIf { !it.isRecycled && key == loadedWallpaperKey }
            val acrylic = if (cachedAcrylic != null) {
                cachedAcrylic
            } else if (deferAcrylicBlur) {
                // Defer CPU-intensive 3-pass acrylic blur until after cold-start splash exits (1 GB RAM optimization)
                null
            } else {
                AcrylicBackdrop.createAcrylicBitmap(raw)
            }
            Triple(key, raw, acrylic)
        }

        if (pair != null) {
            val (key, rawBmp, acrylicBmp) = pair
            val hadPrevious = loadedWallpaperKey != null
            val anyPopoverOpen = settingsPopover.visibility == View.VISIBLE ||
                inputsPopover.visibility == View.VISIBLE ||
                appActionsPopover.visibility == View.VISIBLE

            if (hadPrevious && !anyPopoverOpen) {
                wallpaperView.alpha = 0.25f
                wallpaperView.setImageBitmap(rawBmp)
                wallpaperView.animate()
                    .alpha(1f)
                    .setDuration(360L)
                    .withEndAction { refreshLivePopoverBlur() }
                    .start()
            } else {
                wallpaperView.animate().cancel()
                wallpaperView.alpha = 1f
                wallpaperView.setImageBitmap(rawBmp)
                if (anyPopoverOpen) {
                    // Refresh live acrylic blur behind open popover IMMEDIATELY so it reflects the new wallpaper!
                    wallpaperView.post { refreshLivePopoverBlur() }
                }
            }
            if (acrylicBmp != null) {
                acrylicBlurWallpaperView.setImageBitmap(acrylicBmp)
                pendingAcrylicSourceBitmap = null
                pendingAcrylicSourceKey = null
            } else {
                pendingAcrylicSourceBitmap = rawBmp
                pendingAcrylicSourceKey = key
                if (!splashActive) {
                    scheduleDeferredAcrylicBlur()
                }
            }
            loadedWallpaperKey = key
        }
    }

    private fun scheduleDeferredAcrylicBlur(delayMs: Long = 450L) {
        val src = pendingAcrylicSourceBitmap ?: return
        val key = pendingAcrylicSourceKey ?: return
        if (src.isRecycled) {
            pendingAcrylicSourceBitmap = null
            return
        }
        deferredAcrylicBlurJob?.cancel()
        deferredAcrylicBlurJob = uiScope.launch {
            if (delayMs > 0L) delay(delayMs)
            if (isFinishing || isDestroyed || loadedWallpaperKey != key || src.isRecycled) return@launch
            val blurred = withContext(Dispatchers.Default) {
                runCatching { AcrylicBackdrop.createAcrylicBitmap(src) }.getOrNull()
            }
            if (blurred != null && !isFinishing && !isDestroyed && loadedWallpaperKey == key) {
                acrylicBlurWallpaperView.setImageBitmap(blurred)
                pendingAcrylicSourceBitmap = null
                pendingAcrylicSourceKey = null
            }
        }
    }

    private fun refreshLivePopoverBlur() {
        AcrylicBackdrop.captureWindowBlurOffMain(
            rootView = window.decorView,
            excludeViews = listOf(popoverScrim, settingsPopover, inputsPopover, appActionsPopover, reorderHintBanner)
        ) {
            if (!isFinishing && !isDestroyed) {
                settingsPopover.invalidate()
                inputsPopover.invalidate()
                appActionsPopover.invalidate()
            }
        }
    }

    /**
     * Decodes wallpapers cleanly in RGB_565 while computing a safe power-of-two inSampleSize
     * capped to 1280x720 (low-RAM TVs) or 1920x1080 to keep wallpaper footprint ~1.8-4 MB instead of 33 MB.
     */
    private fun decodeSampledWallpaper(
        reqW: Int,
        reqH: Int,
        decode: (BitmapFactory.Options) -> Bitmap?
    ): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        decode(bounds)
        var sample = 1
        if (bounds.outWidth > 0 && bounds.outHeight > 0) {
            while ((bounds.outWidth / (sample * 2)) >= reqW && (bounds.outHeight / (sample * 2)) >= reqH) {
                sample *= 2
            }
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        return decode(opts)
    }

    // =========================================================================
    // Cold-Start Animated Splash Screen (#0C2B28 + elastic "slime" WiHub logo)
    // =========================================================================
    private fun startColdLaunchSplashIfNeeded() {
        if (hasPlayedColdSplash) {
            launchSplashOverlay.visibility = View.GONE
            splashActive = false
            splashDismissedAtMs = System.currentTimeMillis()
            applyPageFocusIsolation(isHubPageActive)
            return
        }
        hasPlayedColdSplash = true
        splashActive = true
        splashMinCycleDone = false
        readyWallpaper = false
        readyAppsLaidOut = false
        readyContinue = false
        readyWeather = false
        readyCatalog = CatalogCacheManager.homeFlow.value?.isNotEmpty() == true
        if (readyCatalog) {
            ColdStartTracker.processInstance.markCatalogReady(SystemClock.elapsedRealtime())
        }

        launchSplashOverlay.visibility = View.VISIBLE
        launchSplashOverlay.alpha = 1f
        splashExitBlurLayer.alpha = 0f
        splashLogoContainer.alpha = 1f
        splashLogoContainer.scaleX = 1f
        splashLogoContainer.scaleY = 1f

        // Block focus underneath while splash is active so Android never auto-focuses Page 2
        homeScroll.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        applyPageFocusIsolation(false)
        homeScroll.scrollTo(0, 0)

        // Match splash_window_bg (413dp x 96dp drawn at unscaled system density) down to the exact pixel
        // so uiScalePercent never makes the animated logo jump larger than the initial boot logo!
        val sysDensity = applicationContext.resources.displayMetrics.density
        val exactLogoHeightPx = (96f * sysDensity).toInt().coerceAtLeast(1)
        val exactMarkGapPx = ((15f / 220f) * exactLogoHeightPx).toInt()
        val rawPieceWidths = intArrayOf(370, 185, 42, 120, 100, 115)
        splashLogoPieces.forEachIndexed { idx, piece ->
            val lp = piece.layoutParams as? ViewGroup.MarginLayoutParams
            if (lp != null) {
                lp.height = exactLogoHeightPx
                val rawW = rawPieceWidths.getOrNull(idx) ?: 100
                lp.width = ((rawW / 220f) * exactLogoHeightPx).toInt().coerceAtLeast(1)
                if (idx == 0) lp.marginEnd = exactMarkGapPx
                piece.layoutParams = lp
            }
            piece.alpha = 1f
            piece.translationY = 0f
            piece.scaleX = 1f
            piece.scaleY = 1f
        }

        val liftPx = -15f * sysDensity
        val squashDropPx = 4f * sysDensity
        val stretchEase = PathInterpolator(0.22f, 1f, 0.36f, 1f)

        splashAnimJob?.cancel()
        splashAnimJob = uiScope.launch {
            // Hard safety cap (6s): guarantees TV never hangs even completely offline
            launch {
                delay(6000L)
                if (splashActive) {
                    splashMinCycleDone = true
                    dismissLaunchSplashWithBlur(hitSafetyCap = true)
                }
            }

            // Calm initial settle, then 1st complete elastic "slime" wave across W + WiHub (~1.8s)
            delay(300L)
            runSplashSlimeWave(liftPx, squashDropPx, stretchEase)
            delay(1550L)

            splashMinCycleDone = true
            if (areAllHomeResourcesReady()) {
                dismissLaunchSplashWithBlur()
                return@launch
            }

            // Keep masking smoothly while launcher resources load, pausing 1.6s (<= 2s) between waves
            while (splashActive && !areAllHomeResourcesReady()) {
                delay(1600L)
                if (!splashActive || areAllHomeResourcesReady()) break
                runSplashSlimeWave(liftPx, squashDropPx, stretchEase)
                delay(1550L)
            }
            if (splashActive) {
                dismissLaunchSplashWithBlur()
            }
        }
    }

    /**
     * Elastic "slime" squash-and-stretch wave across W mark and each WiHub letter:
     * 1. Gentle anticipation squash at the base (scaleX 1.13, scaleY 0.85)
     * 2. Elastic stretch jump upward (scaleX 0.89, scaleY 1.17, translateY -15dp)
     * 3. Playful low-damping SpringAnimation landing back to rest
     */
    private fun runSplashSlimeWave(liftPx: Float, squashDropPx: Float, ease: PathInterpolator) {
        splashLogoPieces.forEachIndexed { idx, piece ->
            val startDelay = idx * 110L
            val isMark = idx == 0
            val squashX = if (isMark) 1.09f else 1.13f
            val squashY = if (isMark) 0.90f else 0.85f
            val stretchX = if (isMark) 0.93f else 0.89f
            val stretchY = if (isMark) 1.11f else 1.17f
            val jumpY = if (isMark) liftPx * 0.65f else liftPx

            piece.postDelayed({
                if (!splashActive) return@postDelayed
                piece.pivotX = piece.width / 2f
                piece.pivotY = piece.height.toFloat()
                piece.animate().cancel()

                // Phase 1: Slime squash anticipation
                piece.animate()
                    .scaleX(squashX)
                    .scaleY(squashY)
                    .translationY(squashDropPx)
                    .setDuration(160L)
                    .setInterpolator(ease)
                    .withEndAction {
                        if (splashActive) {
                            // Phase 2: Elastic stretch upward
                            piece.animate()
                                .scaleX(stretchX)
                                .scaleY(stretchY)
                                .translationY(jumpY)
                                .setDuration(280L)
                                .setInterpolator(ease)
                                .withEndAction {
                                    if (splashActive) {
                                        // Phase 3: Bouncy slime spring settle
                                        SpringAnimation(piece, DynamicAnimation.SCALE_X, 1f).apply {
                                            spring = SpringForce(1f).apply {
                                                stiffness = 220f
                                                dampingRatio = 0.42f
                                            }
                                            start()
                                        }
                                        SpringAnimation(piece, DynamicAnimation.SCALE_Y, 1f).apply {
                                            spring = SpringForce(1f).apply {
                                                stiffness = 220f
                                                dampingRatio = 0.42f
                                            }
                                            start()
                                        }
                                        SpringAnimation(piece, DynamicAnimation.TRANSLATION_Y, 0f).apply {
                                            spring = SpringForce(0f).apply {
                                                stiffness = 210f
                                                dampingRatio = 0.44f
                                            }
                                            start()
                                        }
                                    }
                                }
                                .start()
                        }
                    }
                    .start()
            }, startDelay)
        }
    }

    private fun areAllHomeResourcesReady(): Boolean =
        readyWallpaper && readyAppsLaidOut && readyContinue && readyCatalog

    private fun checkSplashReadiness() {
        if (splashActive && splashMinCycleDone && areAllHomeResourcesReady()) {
            dismissLaunchSplashWithBlur()
        }
    }

    private fun isCurrentDefaultHomeLauncher(): Boolean {
        return runCatching {
            val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            val resolved = packageManager.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
            resolved?.activityInfo?.packageName == packageName
        }.getOrDefault(false)
    }

    private fun dismissLaunchSplashWithBlur(hitSafetyCap: Boolean = false) {
        if (!splashActive) return
        splashActive = false
        splashDismissedAtMs = System.currentTimeMillis()
        splashAnimJob?.cancel()
        ColdStartTracker.processInstance.completeOnce(
            elapsedRealtimeMs = SystemClock.elapsedRealtime(),
            hitSafetyCap = hitSafetyCap,
            isDefaultHomeLauncher = isCurrentDefaultHomeLauncher(),
            lanConsolesCount = currentConfig.knownConsoles.size
        )

        // Cross-dissolve through our blurred fundo acrílico bitmap + gentle expand-fade
        AcrylicBackdrop.cachedAcrylicBitmap?.let { bmp ->
            splashExitBlurLayer.setImageBitmap(bmp)
            splashExitBlurLayer.alpha = 0f
            splashExitBlurLayer.animate()
                .alpha(0.55f)
                .setDuration(220L)
                .start()
        }

        val exitEase = PathInterpolator(0.22f, 1f, 0.36f, 1f)
        splashLogoContainer.animate().cancel()
        splashLogoContainer.animate()
            .alpha(0f)
            .scaleX(1.07f)
            .scaleY(1.07f)
            .setDuration(360L)
            .setInterpolator(exitEase)
            .start()

        launchSplashOverlay.animate().cancel()
        launchSplashOverlay.animate()
            .alpha(0f)
            .setStartDelay(90L)
            .setDuration(380L)
            .setInterpolator(exitEase)
            .withEndAction {
                launchSplashOverlay.visibility = View.GONE
                launchSplashOverlay.alpha = 1f
                splashExitBlurLayer.alpha = 0f
                homeScroll.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
                applyPageFocusIsolation(false)
                setHubPageActive(false)
                homeScroll.scrollTo(0, 0)
                focusFirstAppWhenReady()
                updateScrollHintAnimationState(restartPulse = true)
                scheduleDeferredAcrylicBlur(delayMs = 350L)
                launchOnboardingIfNeeded()
            }
            .start()
    }

    companion object {
        private const val PLACEHOLDER_ID_PREFIX = "__placeholder__"

        @Volatile
        private var hasPlayedColdSplash: Boolean = false
    }

    private fun resumeWatchItem(item: WatchProgressItem) {
        if (!BillingManager.ensureStreamingAccess(this)) return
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
            sourceManifestUrl = item.sourceManifestUrl,
            originSurface = "continue_watching"
        )
    }

    private fun focusFirstAppWhenReady() {
        val first = appsRecycler.findViewHolderForAdapterPosition(0)?.itemView
            ?: appsRecycler.getChildAt(0)
        if (first != null) {
            TvFocusRows.setContainerFocusEnabled(topBar, true)
            TvFocusRows.setContainerFocusEnabled(firstFoldContainer, true)
            homeScroll.scrollTo(0, 0)
            if (!first.requestFocus()) {
                btnQuickLiveTv.requestFocus()
            }
            setHubPageActive(false)
            initialFocusAssigned = true
            return
        }
        firstAppLayoutListener?.let {
            appsRecycler.viewTreeObserver.removeOnGlobalLayoutListener(it)
        }
        val listener = object : ViewTreeObserver.OnGlobalLayoutListener {
            override fun onGlobalLayout() {
                if (appsRecycler.childCount > 0) {
                    appsRecycler.viewTreeObserver.removeOnGlobalLayoutListener(this)
                    if (firstAppLayoutListener === this) firstAppLayoutListener = null
                    TvFocusRows.setContainerFocusEnabled(topBar, true)
                    TvFocusRows.setContainerFocusEnabled(firstFoldContainer, true)
                    homeScroll.scrollTo(0, 0)
                    val target = appsRecycler.findViewHolderForAdapterPosition(0)?.itemView
                        ?: appsRecycler.getChildAt(0)
                    if (target?.requestFocus() != true) {
                        btnQuickLiveTv.requestFocus()
                    }
                    setHubPageActive(false)
                    initialFocusAssigned = true
                }
            }
        }
        firstAppLayoutListener = listener
        appsRecycler.viewTreeObserver.addOnGlobalLayoutListener(listener)
    }

    private fun triggerSmartDevicesRefresh(withLan: Boolean) {
        smartScanJob?.cancel()
        smartScanJob = uiScope.launch {
            refreshSmartDevices(withLan = withLan)
        }
    }

    private suspend fun refreshSmartDevices(withLan: Boolean = true) {
        val cfg = currentConfig
        val waking = synchronized(wakingConsoleIds) { wakingConsoleIds.toSet() }
        if (!withLan) {
            val quick = withContext(Dispatchers.IO) {
                smartDeviceMonitor.scanActiveDevices(cfg.hdmiProfiles, cfg.knownConsoles, waking)
            }
            applySmartDevicesUi(quick)
            return
        }
        val scan = withContext(Dispatchers.IO) {
            smartDeviceMonitor.scanAllDevices(
                profiles = cfg.hdmiProfiles,
                knownConsoles = cfg.knownConsoles,
                wakingConsoleIds = waking
            )
        }
        if (scan.consolesChanged) {
            val updated = currentConfig.copy(knownConsoles = scan.updatedKnownConsoles)
            currentConfig = updated
            withContext(Dispatchers.IO) { configStore.save(updated) }
        }
        applySmartDevicesUi(scan.items)
    }

    private fun applySmartDevicesUi(smart: List<SmartDockItem>) {
        smartDevicesAdapter.submit(smart)
        val hasActive = smart.isNotEmpty()
        smartDevicesRecycler.visibility = if (hasActive) View.VISIBLE else View.GONE
        btnQuickInputsLabel.visibility = if (hasActive) View.GONE else View.VISIBLE

        val density = resources.displayMetrics.density
        val targetWidth = ((if (hasActive) 64f else 132f) * density).toInt()
        val lp = btnQuickInputs.layoutParams
        if (lp.width != targetWidth) {
            lp.width = targetWidth
            btnQuickInputs.layoutParams = lp
        }
    }

    private fun handleSmartDeviceClick(item: SmartDockItem) {
        when {
            item.kind == SmartDeviceKind.USB_DRIVE -> {
                if (!SmartDeviceMonitor.openUsbMediaApp(this)) {
                    toast("Pen Drive conectado: ${item.title}")
                }
            }
            item.isStandby && item.lanConsole != null -> {
                val console = item.lanConsole
                if (wakingConsoleIds.contains(console.consoleId)) {
                    toast("Ligando ${console.name}...")
                    return
                }
                if (item.kind == SmartDeviceKind.XBOX && console.liveId.isNotBlank()) {
                    wakingConsoleIds.add(console.consoleId)
                    toast("Ligando ${console.name}...")
                    triggerSmartDevicesRefresh(withLan = false)
                    uiScope.launch {
                        val readySource = withContext(Dispatchers.IO) {
                            smartDeviceMonitor.wakeConsoleAndAwaitSignal(console, maxWaitMs = 15_000L)
                        }
                        wakingConsoleIds.remove(console.consoleId)
                        triggerSmartDevicesRefresh(withLan = true)
                        if (readySource != null) {
                            if (!appRepo.launchInput(readySource)) {
                                toast("${console.name} ligado! Abra ${readySource.subtitle} em Entradas.")
                            }
                        } else {
                            toast("${console.name} não respondeu na rede. Ative 'Modo de espera' e 'Recursos remotos' no console.")
                        }
                    }
                } else {
                    val src = item.tvInputSource
                    if (src != null && appRepo.launchInput(src)) {
                        return
                    }
                    toast("${console.name} está em repouso. Ligue o console pelo controle.")
                }
            }
            else -> {
                val src = item.tvInputSource
                if (src == null || !appRepo.launchInput(src)) {
                    toast("Não foi possível abrir ${item.title}")
                }
            }
        }
    }

    private fun handleSmartDeviceLongClick(item: SmartDockItem, anchor: View) {
        val console = item.lanConsole ?: return
        uiScope.launch {
            val physicalPorts = withContext(Dispatchers.IO) {
                smartDeviceMonitor.listPhysicalHdmiPorts()
            }
            if (isFinishing || isDestroyed) return@launch
            val currentPortLabel = physicalPorts.firstOrNull {
                it.portKey.equals(item.portKey.ifBlank { console.boundPortKey }, ignoreCase = true)
            }?.baseLabel ?: item.portKey.ifBlank { "Auto" }

            mediaActions.showForSmartConsole(
                title = console.name,
                currentPortLabel = currentPortLabel,
                canCyclePort = physicalPorts.size > 1,
                canOpenInput = item.tvInputSource != null,
                anchor = anchor,
                onCyclePort = {
                    if (physicalPorts.isEmpty()) return@showForSmartConsole
                    val curKey = console.boundPortKey.ifBlank { item.portKey }
                    val curIdx = physicalPorts.indexOfFirst { it.portKey.equals(curKey, ignoreCase = true) }
                    val nextPort = physicalPorts[(curIdx + 1) % physicalPorts.size]
                    val updatedList = currentConfig.knownConsoles.map { kc ->
                        if (kc.consoleId.equals(console.consoleId, ignoreCase = true)) {
                            kc.copy(boundPortKey = nextPort.portKey)
                        } else kc
                    }
                    val updatedCfg = currentConfig.copy(knownConsoles = updatedList)
                    currentConfig = updatedCfg
                    uiScope.launch {
                        withContext(Dispatchers.IO) { configStore.save(updatedCfg) }
                        toast("${console.name} vinculado a ${nextPort.baseLabel}")
                        refreshSmartDevices(withLan = false)
                    }
                },
                onOpenInputNow = {
                    item.tvInputSource?.let { src ->
                        if (!appRepo.launchInput(src)) {
                            toast("Não foi possível abrir ${src.subtitle}")
                        }
                    }
                },
                onForget = {
                    val updatedList = currentConfig.knownConsoles.filterNot {
                        it.consoleId.equals(console.consoleId, ignoreCase = true)
                    }
                    val updatedCfg = currentConfig.copy(knownConsoles = updatedList)
                    currentConfig = updatedCfg
                    uiScope.launch {
                        withContext(Dispatchers.IO) { configStore.save(updatedCfg) }
                        toast("${console.name} esquecido")
                        refreshSmartDevices(withLan = false)
                    }
                }
            )
        }
    }

    private fun openLiveGuide() {
        if (!BillingManager.ensureStreamingAccess(this)) return
        bootIptvSyncJob?.cancel()
        bootIptvSyncCompleted = true
        lastLiveNowSyncCheckMs = System.currentTimeMillis()
        startActivity(Intent(this, LiveGuideActivity::class.java))
    }

    private fun openCatalog() {
        startActivity(Intent(this, CatalogActivity::class.java))
    }

    private fun openSearch() {
        startActivity(Intent(this, SearchActivity::class.java))
    }

    private fun openSetupQr() {
        SettingsActivity.launch(this, SettingsActivity.TAB_ACCOUNT_WEB)
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
