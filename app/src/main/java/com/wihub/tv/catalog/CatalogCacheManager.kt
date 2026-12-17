package com.wihub.tv.catalog

import android.content.Context
import com.wihub.tv.data.WiHubConfigStore
import com.wihub.tv.telemetry.TelemetryReporter
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Calendar
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

data class CachedShelf(
    val title: String,
    val items: List<MediaItemSummary>,
    val showRankBadges: Boolean = false
)

data class HomeCatalogSnapshot(
    val hero: MediaItemSummary?,
    val popularMovies: List<MediaItemSummary>,
    val popularSeries: List<MediaItemSummary>,
    val recentMixed: List<MediaItemSummary>,
    val yearReleases: List<MediaItemSummary>,
    val topRated: List<MediaItemSummary>,
    val yearLabel: Int,
    val updatedAtMs: Long,
    val upcoming: List<MediaItemSummary> = emptyList()
) {
    fun isNotEmpty(): Boolean =
        popularMovies.isNotEmpty() || popularSeries.isNotEmpty() || recentMixed.isNotEmpty() || upcoming.isNotEmpty()
}

data class MediaCatalogSnapshot(
    val mediaType: String,
    val shelves: List<CachedShelf>,
    val updatedAtMs: Long
) {
    fun isNotEmpty(): Boolean = shelves.isNotEmpty()
}

/**
 * Process-wide + disk-backed catalog cache & background preloader.
 *
 * - Loads disk cache on cold start in ~20ms so Home, Movies, and Series open INSTANTLY (0ms).
 * - Decouples Home from the 13 genre catalogs so Home publishes immediately after its own sources.
 * - Uses per-source 7s timeouts, anti-degradation shelf merging, and item-identity stabilization
 *   so background refreshes never shrink shelves or flicker already-displayed posters.
 * - Caps Home updates to at most 2 emissions per boot (disk snapshot + 1 consolidated refresh).
 * - Cache TTL: 60 min for Home, 6 hours for genre shelves.
 */
object CatalogCacheManager {

    const val HOME_STALE_AFTER_MS = 60 * 60 * 1000L
    const val GENRES_STALE_AFTER_MS = 6 * 60 * 60 * 1000L
    const val STALE_AFTER_MS = HOME_STALE_AFTER_MS

    private const val SOURCE_TIMEOUT_MS = 7_000L
    private const val TRANSLATE_BUDGET_MS = 3_000L
    private const val PT_NEGATIVE_TTL_MS = 30 * 60 * 1000L
    private const val MAX_PT_META_CACHE = 500
    private const val CACHE_FILE_NAME = "wihub_catalog_cache_v1.json"

    private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val addonClient = AddonCatalogClient()
    private val refreshMutex = Mutex()
    private val genresMutex = Mutex()
    private val metaSemaphore = Semaphore(6)

    private val _homeFlow = MutableStateFlow<HomeCatalogSnapshot?>(null)
    val homeFlow: StateFlow<HomeCatalogSnapshot?> = _homeFlow.asStateFlow()

    private val _moviesFlow = MutableStateFlow<MediaCatalogSnapshot?>(null)
    val moviesFlow: StateFlow<MediaCatalogSnapshot?> = _moviesFlow.asStateFlow()

    private val _seriesFlow = MutableStateFlow<MediaCatalogSnapshot?>(null)
    val seriesFlow: StateFlow<MediaCatalogSnapshot?> = _seriesFlow.asStateFlow()

    private val ptCacheLock = Any()
    private val ptMetaCache = object : LinkedHashMap<String, MediaItemSummary>(MAX_PT_META_CACHE, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MediaItemSummary>?): Boolean {
            return size > MAX_PT_META_CACHE
        }
    }
    private val ptNegativeCache = object : LinkedHashMap<String, Long>(MAX_PT_META_CACHE, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?): Boolean {
            return size > MAX_PT_META_CACHE
        }
    }
    private val inFlightEnrich = ConcurrentHashMap<String, Deferred<MediaItemSummary>>()
    private val categoryHubCache = ConcurrentHashMap<String, List<CachedShelf>>()

    private val diskLoadLock = Any()

    @Volatile
    private var diskLoaded = false

    @Volatile
    private var diskLoadedDeferred: CompletableDeferred<Unit> = CompletableDeferred()

    @Volatile
    private var lastFullRefreshMs = 0L

    @Volatile
    private var lastHomeRefreshMs = 0L

    @Volatile
    private var lastGenresRefreshMs = 0L

    private fun metaKey(type: String, id: String): String =
        "${type.lowercase()}:${id.trim().lowercase()}"

    fun getCachedMeta(type: String, id: String): MediaItemSummary? {
        val key = metaKey(type, id)
        synchronized(ptCacheLock) {
            return ptMetaCache[key]
        }
    }

    /**
     * Fast 0ms in-memory title lookup across loaded Home, Movies, Series, and PT-BR caches
     * so Search autocomplete suggestions appear on the very first keystroke.
     */
    fun getLocalTitleSuggestions(query: String, limit: Int = 12): List<String> {
        val clean = query.trim()
        if (clean.isEmpty()) return emptyList()
        val titles = LinkedHashSet<String>()
        _homeFlow.value?.let { h ->
            h.hero?.name?.let { titles.add(it) }
            h.popularMovies.forEach { titles.add(it.name) }
            h.popularSeries.forEach { titles.add(it.name) }
            h.recentMixed.forEach { titles.add(it.name) }
            h.yearReleases.forEach { titles.add(it.name) }
            h.topRated.forEach { titles.add(it.name) }
            h.upcoming.forEach { titles.add(it.name) }
        }
        _moviesFlow.value?.shelves?.forEach { sh -> sh.items.forEach { titles.add(it.name) } }
        _seriesFlow.value?.shelves?.forEach { sh -> sh.items.forEach { titles.add(it.name) } }
        synchronized(ptCacheLock) {
            ptMetaCache.values.forEach { titles.add(it.name) }
        }
        return SearchResultRanker.buildAutocompleteSuggestions(
            query = clean,
            localTitles = titles.toList(),
            limit = limit
        )
    }

    fun putCachedMeta(item: MediaItemSummary) {
        val key = metaKey(item.type, item.id)
        synchronized(ptCacheLock) {
            ptMetaCache[key] = item
            ptNegativeCache.remove(key)
        }
    }

    fun isNegativelyCached(type: String, id: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        val key = metaKey(type, id)
        synchronized(ptCacheLock) {
            val exp = ptNegativeCache[key] ?: return false
            if (nowMs < exp) return true
            ptNegativeCache.remove(key)
            return false
        }
    }

    private val ptNegativeInsertedSinceRefresh = AtomicInteger(0)
    private val degradedShelvesSavedSinceRefresh = AtomicInteger(0)

    fun markNegativeMeta(type: String, id: String, nowMs: Long = System.currentTimeMillis()) {
        val key = metaKey(type, id)
        synchronized(ptCacheLock) {
            val prev = ptNegativeCache.put(key, nowMs + PT_NEGATIVE_TTL_MS)
            if (prev == null || nowMs >= prev) {
                ptNegativeInsertedSinceRefresh.incrementAndGet()
            }
        }
    }

    /**
     * Trims the in-memory PT-BR translation cache.
     * Should only be invoked at TRIM_MEMORY_BACKGROUND or above (or onLowMemory).
     */
    fun trimMemory() {
        categoryHubCache.clear()
        synchronized(ptCacheLock) {
            ptNegativeCache.clear()
            while (ptMetaCache.size > 150) {
                val it = ptMetaCache.entries.iterator()
                if (it.hasNext()) {
                    it.next()
                    it.remove()
                } else {
                    break
                }
            }
        }
    }

    fun isStale(nowMs: Long = System.currentTimeMillis()): Boolean {
        val ref = maxOf(lastHomeRefreshMs, lastFullRefreshMs)
        return ref == 0L || (nowMs - ref) >= HOME_STALE_AFTER_MS
    }

    fun areGenresStale(nowMs: Long = System.currentTimeMillis()): Boolean {
        val ref = maxOf(lastGenresRefreshMs, lastFullRefreshMs)
        return ref == 0L || (nowMs - ref) >= GENRES_STALE_AFTER_MS
    }

    /**
     * Anti-degradation shelf merge: if [incoming] is empty or shrank below 60% of [previous]
     * (when [previous] has at least 5 items), preserves [previous] so transient source failures
     * never shrink shelves or degrade the persisted disk cache.
     */
    fun mergeShelfStable(
        previous: List<MediaItemSummary>,
        incoming: List<MediaItemSummary>
    ): List<MediaItemSummary> {
        if (incoming.isEmpty()) {
            if (previous.isNotEmpty()) {
                degradedShelvesSavedSinceRefresh.incrementAndGet()
            }
            return previous
        }
        if (previous.size >= 5 && incoming.size * 100 < previous.size * 60) {
            degradedShelvesSavedSinceRefresh.incrementAndGet()
            return previous
        }
        return incoming
    }

    /**
     * Preserves already-displayed item identity fields (`name`, `description`, `posterUrl`, `logoUrl`)
     * keyed by `type:id` so refreshes never swap Cinemeta <-> TMDB artwork/titles on cards already on
     * screen, while allowing ratings and release dates to stay fresh.
     */
    fun stabilizeItems(
        previous: List<MediaItemSummary>,
        incoming: List<MediaItemSummary>
    ): List<MediaItemSummary> {
        if (previous.isEmpty() || incoming.isEmpty()) return incoming
        val prevByKey = HashMap<String, MediaItemSummary>(previous.size * 2)
        for (item in previous) {
            val key = metaKey(item.type, item.id)
            if (!prevByKey.containsKey(key)) {
                prevByKey[key] = item
            }
        }
        return incoming.map { item ->
            val prev = prevByKey[metaKey(item.type, item.id)] ?: return@map item
            item.copy(
                name = prev.name.ifBlank { item.name },
                description = prev.description.ifBlank { item.description },
                posterUrl = prev.posterUrl.ifBlank { item.posterUrl },
                logoUrl = prev.logoUrl.ifBlank { item.logoUrl },
                backgroundUrl = item.backgroundUrl.ifBlank { prev.backgroundUrl },
                imdbRating = item.imdbRating.ifBlank { prev.imdbRating },
                releaseInfo = item.releaseInfo.ifBlank { prev.releaseInfo },
                genres = item.genres.ifEmpty { prev.genres },
                sourceManifestUrl = prev.sourceManifestUrl.ifBlank { item.sourceManifestUrl },
                releasedAt = ReleaseDateUtils.preferRicherDate(prev.releasedAt, item.releasedAt)
            )
        }
    }

    /**
     * Loads persisted JSON cache from disk into RAM on [Dispatchers.IO] without blocking Main Thread.
     */
    fun ensureDiskCacheLoadedAsync(context: Context) {
        if (diskLoadedDeferred.isCompleted) return
        val appCtx = context.applicationContext
        bgScope.launch {
            ensureDiskCacheLoaded(appCtx)
        }
    }

    /**
     * Loads persisted JSON cache from disk into RAM immediately if not yet loaded.
     * Completes [diskLoadedDeferred] only AFTER JSON parsing finishes so concurrent callers
     * never observe `isStale() == true` while disk cache is still being parsed.
     */
    fun ensureDiskCacheLoaded(context: Context) {
        if (diskLoadedDeferred.isCompleted) return
        synchronized(diskLoadLock) {
            if (diskLoadedDeferred.isCompleted) return
            try {
                val file = File(context.applicationContext.filesDir, CACHE_FILE_NAME)
                if (file.exists()) {
                    runCatching {
                        val raw = file.readText(Charsets.UTF_8)
                        parseDiskCacheJson(raw)
                    }
                }
            } finally {
                diskLoaded = true
                diskLoadedDeferred.complete(Unit)
            }
        }
    }

    /**
     * Suspends until the initial disk cache load and JSON parse have fully completed.
     */
    suspend fun awaitDiskCacheLoaded(context: Context) {
        if (diskLoadedDeferred.isCompleted) return
        ensureDiskCacheLoadedAsync(context)
        diskLoadedDeferred.await()
    }

    internal fun resetDiskLoadBarrierForTest() {
        synchronized(diskLoadLock) {
            diskLoaded = false
            diskLoadedDeferred = CompletableDeferred()
            lastFullRefreshMs = 0L
            lastHomeRefreshMs = 0L
            lastGenresRefreshMs = 0L
        }
    }

    internal fun loadDiskFromRawForTest(raw: String) {
        synchronized(diskLoadLock) {
            try {
                parseDiskCacheJson(raw)
            } finally {
                diskLoaded = true
                diskLoadedDeferred.complete(Unit)
            }
        }
    }

    internal suspend fun awaitDiskLoadedBarrierForTest() {
        diskLoadedDeferred.await()
    }

    /**
     * Triggers an asynchronous background refresh of Home (fast, decoupled from genres)
     * and Movies/Series + genres (in parallel/separate job).
     * Always awaits disk cache parse before checking staleness.
     */
    fun triggerBackgroundRefresh(context: Context, force: Boolean = false) {
        val appCtx = context.applicationContext
        if (!force && diskLoadedDeferred.isCompleted &&
            !isStale() && !areGenresStale() &&
            _homeFlow.value != null && _moviesFlow.value != null && _seriesFlow.value != null
        ) {
            return
        }
        bgScope.launch {
            awaitDiskCacheLoaded(appCtx)
            val needHome = force || isStale() || _homeFlow.value == null
            val needGenres = force || areGenresStale() || _moviesFlow.value == null || _seriesFlow.value == null
            if (!needHome && !needGenres) {
                return@launch
            }
            refreshAllInternal(appCtx, force)
        }
    }

    private data class SharedBaseCatalogs(
        val popMovies: List<MediaItemSummary>,
        val popSeries: List<MediaItemSummary>,
        val recMovies: List<MediaItemSummary>,
        val recSeries: List<MediaItemSummary>,
        val yearMovies: List<MediaItemSummary>,
        val yearSeries: List<MediaItemSummary>,
        val topMovies: List<MediaItemSummary>,
        val topSeries: List<MediaItemSummary>,
        val upcomingMovies: List<MediaItemSummary>,
        val upcomingSeries: List<MediaItemSummary>
    )

    private suspend fun refreshAllInternal(appCtx: Context, force: Boolean) {
        if (!refreshMutex.tryLock()) return
        val startedAtMs = System.currentTimeMillis()
        val hadDiskCacheHit = _homeFlow.value?.isNotEmpty() == true
        ptNegativeInsertedSinceRefresh.set(0)
        degradedShelvesSavedSinceRefresh.set(0)
        try {
            val needHome = force || isStale() || _homeFlow.value == null
            val needGenres = force || areGenresStale() || _moviesFlow.value == null || _seriesFlow.value == null
            if (!needHome && !needGenres) {
                return
            }
            val addons = WiHubConfigStore(appCtx).load().addons

            // 1. Build Portuguese metadata indices first (bounded by individual 7s timeouts)
            val (ptMoviesBase, ptSeriesBase) = coroutineScope {
                val mDef = async {
                    withTimeoutOrNull(SOURCE_TIMEOUT_MS) {
                        addonClient.buildPortugueseIndex("movie")
                    }.orEmpty()
                }
                val sDef = async {
                    withTimeoutOrNull(SOURCE_TIMEOUT_MS) {
                        addonClient.buildPortugueseIndex("series")
                    }.orEmpty()
                }
                mDef.await() to sDef.await()
            }
            ptMoviesBase.values.forEach { putCachedMeta(it) }
            ptSeriesBase.values.forEach { putCachedMeta(it) }

            // 2. Fetch Home base catalogs in parallel with individual 7s per-source timeouts
            //    (completely decoupled from the 13 genre catalogs!)
            val base = coroutineScope {
                val popMDef = async {
                    withTimeoutOrNull(SOURCE_TIMEOUT_MS) {
                        addonClient.fetchImdbPopular("movie", ptMoviesBase, limit = 22)
                    }.orEmpty()
                }
                val popSDef = async {
                    withTimeoutOrNull(SOURCE_TIMEOUT_MS) {
                        addonClient.fetchImdbPopular("series", ptSeriesBase, limit = 22)
                    }.orEmpty()
                }
                val recMDef = async {
                    withTimeoutOrNull(SOURCE_TIMEOUT_MS) {
                        addonClient.fetchRecentMerged(addons, "movie", limit = 22)
                    }.orEmpty()
                }
                val recSDef = async {
                    withTimeoutOrNull(SOURCE_TIMEOUT_MS) {
                        addonClient.fetchRecentMerged(addons, "series", limit = 22)
                    }.orEmpty()
                }
                val yrMDef = async {
                    withTimeoutOrNull(SOURCE_TIMEOUT_MS) {
                        addonClient.fetchImdbYearReleases("movie", ptMoviesBase, limit = 18)
                    }.orEmpty()
                }
                val yrSDef = async {
                    withTimeoutOrNull(SOURCE_TIMEOUT_MS) {
                        addonClient.fetchImdbYearReleases("series", ptSeriesBase, limit = 18)
                    }.orEmpty()
                }
                val topMDef = async {
                    withTimeoutOrNull(SOURCE_TIMEOUT_MS) {
                        addonClient.fetchImdbTopRated("movie", ptMoviesBase, limit = 18)
                    }.orEmpty()
                }
                val topSDef = async {
                    withTimeoutOrNull(SOURCE_TIMEOUT_MS) {
                        addonClient.fetchImdbTopRated("series", ptSeriesBase, limit = 18)
                    }.orEmpty()
                }
                val upMDef = async {
                    withTimeoutOrNull(SOURCE_TIMEOUT_MS) {
                        UpcomingCatalogClient.fetchUpcoming("movie", limit = 20)
                    }.orEmpty()
                }
                val upSDef = async {
                    withTimeoutOrNull(SOURCE_TIMEOUT_MS) {
                        UpcomingCatalogClient.fetchUpcoming("series", limit = 20)
                    }.orEmpty()
                }

                val nowMs = System.currentTimeMillis()
                val (popMRel, popMUp) = CatalogAggregator.partitionByRelease(popMDef.await(), nowMs)
                val (popSRel, popSUp) = CatalogAggregator.partitionByRelease(popSDef.await(), nowMs)
                val (yrMRel, yrMUp) = CatalogAggregator.partitionByRelease(yrMDef.await(), nowMs)
                val (yrSRel, yrSUp) = CatalogAggregator.partitionByRelease(yrSDef.await(), nowMs)
                val (topMRel, topMUp) = CatalogAggregator.partitionByRelease(topMDef.await(), nowMs)
                val (topSRel, topSUp) = CatalogAggregator.partitionByRelease(topSDef.await(), nowMs)

                val mergedUpMovies = CatalogAggregator.enrichWithPortuguese(
                    CatalogAggregator.deduplicate(upMDef.await() + popMUp + yrMUp + topMUp),
                    ptMoviesBase
                ).take(20)
                val mergedUpSeries = CatalogAggregator.enrichWithPortuguese(
                    CatalogAggregator.deduplicate(upSDef.await() + popSUp + yrSUp + topSUp),
                    ptSeriesBase
                ).take(20)

                SharedBaseCatalogs(
                    popMovies = popMRel.take(18),
                    popSeries = popSRel.take(18),
                    recMovies = recMDef.await(),
                    recSeries = recSDef.await(),
                    yearMovies = yrMRel.take(18),
                    yearSeries = yrSRel.take(18),
                    topMovies = topMRel.take(18),
                    topSeries = topSRel.take(18),
                    upcomingMovies = mergedUpMovies,
                    upcomingSeries = mergedUpSeries
                )
            }

            // 3. Kick off genre / Movies & Series shelves in an independent job so Home NEVER waits for genres!
            bgScope.launch {
                refreshCatalogShelvesInternal(
                    appCtx = appCtx,
                    base = base,
                    ptMoviesBase = ptMoviesBase,
                    ptSeriesBase = ptSeriesBase,
                    fetchGenres = needGenres
                )
            }

            // 4. Build and publish ONE consolidated Home snapshot (max 2 emissions per boot: disk + 1 consolidated)
            if (needHome) {
                val prevHome = _homeFlow.value
                val (homeConsolidated, anyFreshHomeShelf) = buildConsolidatedHomeSnapshot(base, prevHome)
                if (homeConsolidated != null) {
                    val changed = prevHome == null ||
                        homeConsolidated.copy(updatedAtMs = 0L) != prevHome.copy(updatedAtMs = 0L)
                    if (changed) {
                        _homeFlow.value = homeConsolidated
                    }
                    if (anyFreshHomeShelf) {
                        lastHomeRefreshMs = System.currentTimeMillis()
                        saveDiskCache(appCtx)
                    }
                }
            }

            val elapsedMs = (System.currentTimeMillis() - startedAtMs).coerceIn(0L, 120_000L).toInt()
            val ptNegCount = ptNegativeInsertedSinceRefresh.getAndSet(0)
            val degradedCount = degradedShelvesSavedSinceRefresh.getAndSet(0)
            TelemetryReporter.recordEvent(
                "catalog_refresh",
                JSONObject().apply {
                    put("cacheHit", hadDiskCacheHit)
                    put("ptNegativeInserted", ptNegCount)
                    put("degradedShelvesSaved", degradedCount)
                    put("durationMs", elapsedMs)
                }
            )
        } finally {
            refreshMutex.unlock()
        }
    }

    private suspend fun buildConsolidatedHomeSnapshot(
        base: SharedBaseCatalogs,
        prevHome: HomeCatalogSnapshot?
    ): Pair<HomeCatalogSnapshot?, Boolean> {
        val yearNow = CatalogAggregator.currentYear()
        val prevItems = collectHomeItems(prevHome)
        val prevKeys = prevItems.map { metaKey(it.type, it.id) }.toHashSet()

        val rawPopMovies = applyCachedPtOnly(CatalogAggregator.deduplicate(base.popMovies).take(16))
        val rawPopSeries = applyCachedPtOnly(CatalogAggregator.deduplicate(base.popSeries).take(16))
        val rawRecMixed = applyCachedPtOnly(
            CatalogAggregator.interleaveRoundRobin(
                listOf(base.recMovies.take(14), base.recSeries.take(14)),
                limit = 18
            )
        )
        val rawYearReleases = applyCachedPtOnly(
            CatalogAggregator.sortItems(
                CatalogAggregator.deduplicate(
                    CatalogAggregator.interleaveRoundRobin(
                        listOf(base.yearMovies.take(12), base.yearSeries.take(10)),
                        limit = 18
                    )
                ),
                MediaSortMode.IMDB_RATING
            ).take(16)
        )
        val rawTopRated = applyCachedPtOnly(
            CatalogAggregator.sortItems(
                CatalogAggregator.deduplicate(
                    CatalogAggregator.interleaveRoundRobin(
                        listOf(base.topMovies.take(12), base.topSeries.take(10)),
                        limit = 18
                    )
                ),
                MediaSortMode.IMDB_RATING
            ).take(16)
        )
        val rawUpcoming = applyCachedPtOnly(
            CatalogAggregator.interleaveRoundRobin(
                listOf(base.upcomingMovies.take(14), base.upcomingSeries.take(10)),
                limit = 18
            )
        )

        val mergedPopMovies = mergeShelfStable(prevHome?.popularMovies.orEmpty(), rawPopMovies)
        val mergedPopSeries = mergeShelfStable(prevHome?.popularSeries.orEmpty(), rawPopSeries)
        val mergedRecMixed = mergeShelfStable(prevHome?.recentMixed.orEmpty(), rawRecMixed)
        val mergedYearReleases = mergeShelfStable(prevHome?.yearReleases.orEmpty(), rawYearReleases)
        val mergedTopRated = mergeShelfStable(prevHome?.topRated.orEmpty(), rawTopRated)
        val mergedUpcoming = mergeShelfStable(prevHome?.upcoming.orEmpty(), rawUpcoming)

        val anyFreshShelf = rawPopMovies.isNotEmpty() || rawPopSeries.isNotEmpty() ||
            rawRecMixed.isNotEmpty() || rawYearReleases.isNotEmpty() ||
            rawTopRated.isNotEmpty() || rawUpcoming.isNotEmpty()

        val stabPopMovies = stabilizeItems(prevItems, mergedPopMovies)
        val stabPopSeries = stabilizeItems(prevItems, mergedPopSeries)
        val stabRecMixed = stabilizeItems(prevItems, mergedRecMixed)
        val stabYearReleases = stabilizeItems(prevItems, mergedYearReleases)
        val stabTopRated = stabilizeItems(prevItems, mergedTopRated)
        val stabUpcoming = stabilizeItems(prevItems, mergedUpcoming)

        if (stabPopMovies.isEmpty() && stabPopSeries.isEmpty() && stabUpcoming.isEmpty() && stabRecMixed.isEmpty()) {
            return null to false
        }

        // Choose hero synchronously without blocking shelf assembly
        val heroCandidates = stabPopMovies
            .filter { it.id.startsWith("tt", ignoreCase = true) && !it.isUpcoming() }
            .take(8)
        val hourSlot = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val heroRaw = if (heroCandidates.isNotEmpty()) {
            heroCandidates[hourSlot % heroCandidates.size]
        } else {
            (stabPopMovies + stabPopSeries).firstOrNull { !it.isUpcoming() }
                ?: (stabPopMovies + stabPopSeries).firstOrNull()
        }
        val heroStabilized = heroRaw?.let { candidate ->
            val prevHero = prevHome?.hero
            if (prevHero != null && metaKey(prevHero.type, prevHero.id) == metaKey(candidate.type, candidate.id)) {
                stabilizeItems(listOf(prevHero), listOf(candidate)).first()
            } else {
                candidate
            }
        }

        // Collect ONLY brand-new items (not already displayed) needing PT-BR translation
        val newItemsToTranslate = LinkedHashMap<String, MediaItemSummary>()
        val allNewCandidates = stabPopMovies + stabPopSeries + stabRecMixed + stabYearReleases + stabUpcoming + stabTopRated
        for (item in allNewCandidates) {
            val key = metaKey(item.type, item.id)
            if (key in prevKeys) continue
            if (!needsPortugueseNetworkFetch(item)) continue
            if (!newItemsToTranslate.containsKey(key)) {
                newItemsToTranslate[key] = item
            }
        }
        val heroNeedsFetch = heroStabilized != null &&
            metaKey(heroStabilized.type, heroStabilized.id) !in prevKeys &&
            needsPortugueseNetworkFetch(heroStabilized)

        // Translate ONLY new items (and new hero if needed) within a strict ~3s budget before emitting.
        // Never blocks Home publication beyond TRANSLATE_BUDGET_MS!
        var resolvedHero = heroStabilized
        if (newItemsToTranslate.isNotEmpty() || heroNeedsFetch) {
            withTimeoutOrNull(TRANSLATE_BUDGET_MS) {
                coroutineScope {
                    val heroJob = if (heroNeedsFetch && heroStabilized != null) {
                        async { enrichSingleItemPortuguese(heroStabilized) }
                    } else {
                        null
                    }
                    val listJob = if (newItemsToTranslate.isNotEmpty()) {
                        async { translateListToPortuguese(newItemsToTranslate.values.toList()) }
                    } else {
                        null
                    }
                    heroJob?.await()?.let { resolvedHero = it }
                    listJob?.await()
                }
            }
        }

        // Apply any translations that completed within budget to NEW items while strictly preserving displayed items
        fun finalizeShelf(items: List<MediaItemSummary>): List<MediaItemSummary> {
            return items.map { item ->
                val key = metaKey(item.type, item.id)
                if (key in prevKeys) {
                    item
                } else {
                    val cached = getCachedMeta(item.type, item.id)
                    if (cached != null && cached.sourceManifestUrl.contains("fenixflix", ignoreCase = true)) {
                        mergePreferPortuguese(item, cached)
                    } else {
                        item
                    }
                }
            }
        }

        val finalHero = resolvedHero?.let { h ->
            if (metaKey(h.type, h.id) in prevKeys) {
                h
            } else {
                val cached = getCachedMeta(h.type, h.id)
                if (cached != null && cached.sourceManifestUrl.contains("fenixflix", ignoreCase = true)) {
                    mergePreferPortuguese(h, cached)
                } else {
                    h
                }
            }
        }

        val snapshot = HomeCatalogSnapshot(
            hero = finalHero,
            popularMovies = finalizeShelf(stabPopMovies),
            popularSeries = finalizeShelf(stabPopSeries),
            recentMixed = finalizeShelf(stabRecMixed),
            yearReleases = finalizeShelf(stabYearReleases),
            topRated = finalizeShelf(stabTopRated),
            yearLabel = yearNow,
            updatedAtMs = System.currentTimeMillis(),
            upcoming = finalizeShelf(stabUpcoming)
        )
        return snapshot to anyFreshShelf
    }

    private suspend fun refreshCatalogShelvesInternal(
        appCtx: Context,
        base: SharedBaseCatalogs,
        ptMoviesBase: Map<String, MediaItemSummary>,
        ptSeriesBase: Map<String, MediaItemSummary>,
        fetchGenres: Boolean
    ) {
        if (!genresMutex.tryLock()) return
        try {
            val prevMovies = _moviesFlow.value
            val prevSeries = _seriesFlow.value

            val (movieGenres, seriesGenres) = if (fetchGenres) {
                coroutineScope {
                    val mJob = async { fetchGenreShelves("movie", ptMoviesBase) }
                    val sJob = async { fetchGenreShelves("series", ptSeriesBase) }
                    mJob.await() to sJob.await()
                }
            } else {
                extractExistingGenreShelves(prevMovies) to extractExistingGenreShelves(prevSeries)
            }

            val moviesSnap = buildConsolidatedCatalogSnapshot("movie", base, movieGenres, prevMovies)
            val seriesSnap = buildConsolidatedCatalogSnapshot("series", base, seriesGenres, prevSeries)

            var updated = false
            if (moviesSnap != null) {
                val changed = prevMovies == null ||
                    moviesSnap.copy(updatedAtMs = 0L) != prevMovies.copy(updatedAtMs = 0L)
                if (changed) {
                    _moviesFlow.value = moviesSnap
                    updated = true
                }
            }
            if (seriesSnap != null) {
                val changed = prevSeries == null ||
                    seriesSnap.copy(updatedAtMs = 0L) != prevSeries.copy(updatedAtMs = 0L)
                if (changed) {
                    _seriesFlow.value = seriesSnap
                    updated = true
                }
            }

            val now = System.currentTimeMillis()
            if (fetchGenres && (movieGenres.isNotEmpty() || seriesGenres.isNotEmpty())) {
                lastGenresRefreshMs = now
            }
            lastFullRefreshMs = now
            if (updated || !File(appCtx.filesDir, CACHE_FILE_NAME).exists()) {
                saveDiskCache(appCtx)
            }
        } finally {
            genresMutex.unlock()
        }
    }

    /**
     * Pure, JVM-testable builder that turns multi-page genre catalogs + cached year/recent matches
     * into a rich multi-row Category Hub (Populares, Lançamentos, Mais bem avaliados, Explorar,
     * Mais títulos, Acervo) so picking a genre like "Drama" reveals the full catalog for that genre.
     */
    fun buildCategoryHubShelves(
        labelPt: String,
        popularPage1: List<MediaItemSummary>,
        popularPage2: List<MediaItemSummary> = emptyList(),
        topRatedPage: List<MediaItemSummary> = emptyList(),
        cachedGenreMatches: List<MediaItemSummary> = emptyList(),
        targetYear: Int = CatalogAggregator.currentYear(),
        nowMs: Long = System.currentTimeMillis()
    ): List<CachedShelf> {
        fun cleanReleased(list: List<MediaItemSummary>): List<MediaItemSummary> =
            CatalogAggregator.deduplicate(list).filter {
                !it.isUpcoming(nowMs) && (it.posterUrl.isNotBlank() || it.backgroundUrl.isNotBlank())
            }

        val pop1 = cleanReleased(popularPage1)
        val pop2 = cleanReleased(popularPage2)
        val topRated = cleanReleased(topRatedPage)
        val cachedMatches = cleanReleased(cachedGenreMatches)

        val fullPool = CatalogAggregator.deduplicate(pop1 + pop2 + topRated + cachedMatches)
        if (fullPool.isEmpty()) return emptyList()

        val shelves = mutableListOf<CachedShelf>()
        val usedInPrimaryAndExplore = HashSet<String>()

        fun keyOf(item: MediaItemSummary): String = item.id.trim().lowercase().ifEmpty {
            CatalogAggregator.normalizeTitleKey(item.name, item.type)
        }

        // 1. Populares na categoria
        val popularRow = CatalogAggregator.deduplicate(pop1 + pop2 + cachedMatches).take(18)
        if (popularRow.isNotEmpty()) {
            shelves.add(CachedShelf("Populares em $labelPt", popularRow))
            popularRow.forEach { usedInPrimaryAndExplore.add(keyOf(it)) }
        }

        // 2. Lançamentos na categoria (ano atual; complementa com ano anterior se escasso)
        val releasePool = CatalogAggregator.deduplicate(cachedMatches + pop1 + pop2 + topRated)
        val exactYear = releasePool.filter { it.releaseYearInt() == targetYear }
        val recentCandidates = if (exactYear.size >= 8) {
            exactYear
        } else {
            releasePool.filter { it.releaseYearInt() >= targetYear - 1 }
        }
        val releasesRow = recentCandidates
            .sortedWith(
                compareByDescending<MediaItemSummary> { it.releaseYearInt() == targetYear }
                    .thenByDescending { it.releaseYearInt() }
                    .thenByDescending { it.numericImdbRating() }
            )
            .take(18)
        if (releasesRow.isNotEmpty()) {
            shelves.add(CachedShelf("Lançamentos em $labelPt", releasesRow, showRankBadges = true))
            releasesRow.forEach { usedInPrimaryAndExplore.add(keyOf(it)) }
        }

        // 3. Mais bem avaliados na categoria
        val ratedRow = CatalogAggregator.deduplicate(topRated + pop1 + pop2 + cachedMatches)
            .filter { it.numericImdbRating() > 0.0 }
            .sortedWith(
                compareByDescending<MediaItemSummary> { it.numericImdbRating() }
                    .thenByDescending { it.releaseYearInt() }
            )
            .take(18)
        if (ratedRow.isNotEmpty()) {
            shelves.add(CachedShelf("Mais bem avaliados em $labelPt", ratedRow))
        }

        // 4+. Fileiras adicionais para explorar todo o acervo da categoria sem repetir Populares/Lançamentos
        val remaining = fullPool.filter { keyOf(it) !in usedInPrimaryAndExplore }
        val exploreTitles = listOf(
            "Explorar $labelPt",
            "Mais títulos em $labelPt",
            "Acervo de $labelPt"
        )
        var offset = 0
        for (rowTitle in exploreTitles) {
            if (offset >= remaining.size) break
            val chunk = remaining.subList(offset, (offset + 18).coerceAtMost(remaining.size))
            if (chunk.size >= 6 || (shelves.size < 3 && chunk.isNotEmpty())) {
                shelves.add(CachedShelf(rowTitle, chunk))
            }
            offset += 18
        }

        return shelves
    }

    /**
     * Instant 0ms preview shelves for a selected genre derived purely from already-loaded shelves.
     */
    fun buildInstantCategoryPreviewShelves(
        spec: AddonCatalogClient.GenreSpec,
        allShelves: List<CachedShelf>
    ): List<CachedShelf> {
        val matchingDirectShelf = allShelves.firstOrNull {
            it.title.equals(spec.labelPt, ignoreCase = true) ||
                it.title.contains(spec.labelPt, ignoreCase = true)
        }?.items.orEmpty()
        val matchingAcrossShelves = allShelves.flatMap { shelf ->
            shelf.items.filter { item ->
                item.genres.any { g ->
                    g.equals(spec.labelPt, ignoreCase = true) || g.equals(spec.apiGenre, ignoreCase = true)
                }
            }
        }
        return buildCategoryHubShelves(
            labelPt = spec.labelPt,
            popularPage1 = matchingDirectShelf,
            cachedGenreMatches = matchingAcrossShelves
        )
    }

    /**
     * Returns cached or freshly fetched multi-row Category Hub shelves for [spec] (e.g. Drama),
     * combining Cinemeta `top` (page 1 & page 2), `imdbRating`, and locally cached genre items.
     */
    suspend fun getOrFetchCategoryHubShelves(
        type: String,
        spec: AddonCatalogClient.GenreSpec,
        localShelves: List<CachedShelf> = emptyList()
    ): List<CachedShelf> {
        val cacheKey = "${type.lowercase()}:${spec.apiGenre.lowercase()}"
        categoryHubCache[cacheKey]?.takeIf { it.isNotEmpty() }?.let { return it }

        val (pop1, pop2, topRated) = coroutineScope {
            val p1Def = async {
                withTimeoutOrNull(SOURCE_TIMEOUT_MS) {
                    addonClient.fetchGenreCatalogPage(type, "top", spec.apiGenre, skip = 0, limit = 50)
                }.orEmpty()
            }
            val p2Def = async {
                withTimeoutOrNull(SOURCE_TIMEOUT_MS) {
                    addonClient.fetchGenreCatalogPage(type, "top", spec.apiGenre, skip = 50, limit = 50)
                }.orEmpty()
            }
            val ratedDef = async {
                withTimeoutOrNull(SOURCE_TIMEOUT_MS) {
                    addonClient.fetchGenreCatalogPage(type, "imdbRating", spec.apiGenre, skip = 0, limit = 50)
                }.orEmpty()
            }
            Triple(p1Def.await(), p2Def.await(), ratedDef.await())
        }

        val localMatches = localShelves.flatMap { shelf ->
            if (shelf.title.equals(spec.labelPt, ignoreCase = true)) {
                shelf.items
            } else {
                shelf.items.filter { item ->
                    item.genres.any { g ->
                        g.equals(spec.labelPt, ignoreCase = true) || g.equals(spec.apiGenre, ignoreCase = true)
                    }
                }
            }
        }

        val initialShelves = buildCategoryHubShelves(
            labelPt = spec.labelPt,
            popularPage1 = applyCachedPtOnly(pop1),
            popularPage2 = applyCachedPtOnly(pop2),
            topRatedPage = applyCachedPtOnly(topRated),
            cachedGenreMatches = applyCachedPtOnly(localMatches)
        )
        if (initialShelves.isEmpty()) return emptyList()

        // Translate the first visible items within a tight 1.8s budget so top rows show PT-BR metadata
        val toTranslate = initialShelves.take(3)
            .flatMap { it.items.take(8) }
            .distinctBy { metaKey(it.type, it.id) }
            .filter { needsPortugueseNetworkFetch(it) }
            .take(18)
        if (toTranslate.isNotEmpty()) {
            withTimeoutOrNull(1_800L) {
                translateListToPortuguese(toTranslate)
            }
        }

        val finalShelves = initialShelves.map { shelf ->
            shelf.copy(items = applyCachedPtOnly(shelf.items))
        }
        categoryHubCache[cacheKey] = finalShelves
        return finalShelves
    }

    private fun extractExistingGenreShelves(snap: MediaCatalogSnapshot?): List<CachedShelf> {
        if (snap == null) return emptyList()
        return snap.shelves.filter { shelf ->
            shelf.title != "Populares no IMDb" &&
                !shelf.title.startsWith("Lançamentos de ") &&
                shelf.title != "Recém-adicionados" &&
                shelf.title != "Em breve" &&
                shelf.title != "Mais bem avaliados (IMDb)"
        }
    }

    private suspend fun fetchGenreShelves(
        type: String,
        ptBase: Map<String, MediaItemSummary>
    ): List<CachedShelf> = coroutineScope {
        val isSeries = type == "series"
        val genreSpecs = if (isSeries) {
            listOf(
                "Drama" to "Drama",
                "Comédia" to "Comedy",
                "Ação e Aventura" to "Action",
                "Ficção Científica" to "Sci-Fi",
                "Animação" to "Animation",
                "Crime e Mistério" to "Crime"
            )
        } else {
            listOf(
                "Ação" to "Action",
                "Comédia" to "Comedy",
                "Terror" to "Horror",
                "Suspense" to "Thriller",
                "Ficção Científica" to "Sci-Fi",
                "Animação" to "Animation",
                "Romance" to "Romance"
            )
        }
        val genreDefs = genreSpecs.map { (labelPt, apiGenre) ->
            labelPt to async {
                val raw = withTimeoutOrNull(SOURCE_TIMEOUT_MS) {
                    addonClient.fetchGenreCatalog(type, apiGenre, limit = 20)
                }.orEmpty()
                val releasedOnly = raw.filter { !it.isUpcoming() }.take(18)
                CatalogAggregator.enrichWithPortuguese(releasedOnly, ptBase)
            }
        }
        val shelves = mutableListOf<CachedShelf>()
        genreDefs.forEach { (labelPt, def) ->
            val list = applyCachedPtOnly(def.await())
            if (list.isNotEmpty()) shelves.add(CachedShelf(labelPt, list))
        }
        shelves
    }

    private suspend fun buildConsolidatedCatalogSnapshot(
        type: String,
        base: SharedBaseCatalogs,
        genreShelves: List<CachedShelf>,
        prevSnap: MediaCatalogSnapshot?
    ): MediaCatalogSnapshot? {
        val isSeries = type == "series"
        val yearNow = CatalogAggregator.currentYear()
        val prevShelfByTitle = prevSnap?.shelves?.associateBy { it.title }.orEmpty()
        val prevAllItems = prevSnap?.shelves?.flatMap { it.items }.orEmpty()
        val prevKeys = prevAllItems.map { metaKey(it.type, it.id) }.toHashSet()

        val assembled = mutableListOf<CachedShelf>()

        fun addStableShelf(title: String, raw: List<MediaItemSummary>, showRankBadges: Boolean = false) {
            val prevItems = prevShelfByTitle[title]?.items.orEmpty()
            val merged = mergeShelfStable(prevItems, applyCachedPtOnly(raw))
            val stabilized = stabilizeItems(prevAllItems, merged)
            if (stabilized.isNotEmpty()) {
                assembled.add(CachedShelf(title, stabilized, showRankBadges))
            }
        }

        addStableShelf("Populares no IMDb", if (isSeries) base.popSeries else base.popMovies)
        addStableShelf("Lançamentos de $yearNow", if (isSeries) base.yearSeries else base.yearMovies, showRankBadges = true)
        addStableShelf("Recém-adicionados", if (isSeries) base.recSeries else base.recMovies)
        addStableShelf("Em breve", if (isSeries) base.upcomingSeries else base.upcomingMovies)
        addStableShelf("Mais bem avaliados (IMDb)", if (isSeries) base.topSeries else base.topMovies)

        val addedTitles = assembled.map { it.title }.toHashSet()
        genreShelves.forEach { g ->
            addStableShelf(g.title, g.items, g.showRankBadges)
            addedTitles.add(g.title)
        }
        // Preserve previously cached genre shelves if a genre source timed out completely
        prevSnap?.shelves?.forEach { old ->
            if (old.title !in addedTitles && old.items.isNotEmpty()) {
                assembled.add(old)
            }
        }

        if (assembled.isEmpty()) return null

        // Translate only brand-new items from the first 2 primary shelves within a bounded budget
        val newItemsToTranslate = LinkedHashMap<String, MediaItemSummary>()
        assembled.take(2).forEach { shelf ->
            shelf.items.forEach { item ->
                val key = metaKey(item.type, item.id)
                if (key !in prevKeys && needsPortugueseNetworkFetch(item) && !newItemsToTranslate.containsKey(key)) {
                    newItemsToTranslate[key] = item
                }
            }
        }
        if (newItemsToTranslate.isNotEmpty()) {
            withTimeoutOrNull(TRANSLATE_BUDGET_MS) {
                translateListToPortuguese(newItemsToTranslate.values.toList())
            }
        }

        val finalizedShelves = assembled.map { shelf ->
            shelf.copy(
                items = shelf.items.map { item ->
                    val key = metaKey(item.type, item.id)
                    if (key in prevKeys) {
                        item
                    } else {
                        val cached = getCachedMeta(item.type, item.id)
                        if (cached != null && cached.sourceManifestUrl.contains("fenixflix", ignoreCase = true)) {
                            mergePreferPortuguese(item, cached)
                        } else {
                            item
                        }
                    }
                }
            )
        }

        return MediaCatalogSnapshot(
            mediaType = type,
            shelves = finalizedShelves,
            updatedAtMs = System.currentTimeMillis()
        )
    }

    private fun collectHomeItems(snap: HomeCatalogSnapshot?): List<MediaItemSummary> {
        if (snap == null) return emptyList()
        val list = ArrayList<MediaItemSummary>()
        snap.hero?.let { list.add(it) }
        list.addAll(snap.popularMovies)
        list.addAll(snap.popularSeries)
        list.addAll(snap.recentMixed)
        list.addAll(snap.yearReleases)
        list.addAll(snap.upcoming)
        list.addAll(snap.topRated)
        return list
    }

    private fun needsPortugueseNetworkFetch(item: MediaItemSummary): Boolean {
        if (!item.id.startsWith("tt", ignoreCase = true)) return false
        if (item.sourceManifestUrl.contains("fenixflix", ignoreCase = true) && item.description.isNotBlank()) {
            return false
        }
        val cached = getCachedMeta(item.type, item.id)
        if (cached != null && cached.sourceManifestUrl.contains("fenixflix", ignoreCase = true)) {
            return false
        }
        return !isNegativelyCached(item.type, item.id)
    }

    private fun applyCachedPtOnly(items: List<MediaItemSummary>): List<MediaItemSummary> {
        return items.map { item ->
            val cached = getCachedMeta(item.type, item.id)
            if (cached != null && cached.sourceManifestUrl.contains("fenixflix", ignoreCase = true)) {
                mergePreferPortuguese(item, cached)
            } else {
                item
            }
        }
    }

    /**
     * Translates a list of IMDb items to PT-BR in parallel using FenixFlix /meta (bounded by Semaphore),
     * skipping unnecessary Cinemeta episode fallbacks, and caching every resolved item.
     */
    suspend fun translateListToPortuguese(items: List<MediaItemSummary>): List<MediaItemSummary> = coroutineScope {
        if (items.isEmpty()) return@coroutineScope emptyList()
        items.map { item ->
            async {
                if (!item.id.startsWith("tt", ignoreCase = true)) return@async item
                if (item.sourceManifestUrl.contains("fenixflix", ignoreCase = true) && item.description.isNotBlank()) {
                    putCachedMeta(item)
                    return@async item
                }
                val cached = getCachedMeta(item.type, item.id)
                if (cached != null && cached.sourceManifestUrl.contains("fenixflix", ignoreCase = true)) {
                    return@async mergePreferPortuguese(item, cached)
                }
                if (isNegativelyCached(item.type, item.id)) {
                    return@async item
                }
                metaSemaphore.withPermit {
                    if (isNegativelyCached(item.type, item.id)) return@withPermit item
                    val details = addonClient.fetchMeta(
                        type = item.type,
                        mediaId = item.id,
                        manifestUrl = AddonCatalogClient.FENIXFLIX_MANIFEST,
                        skipCinemetaEpisodeFallback = true
                    )
                    val ptSummary = details?.summary
                    if (ptSummary != null && ptSummary.sourceManifestUrl.contains("fenixflix", ignoreCase = true)) {
                        val merged = mergePreferPortuguese(item, ptSummary)
                        putCachedMeta(merged)
                        merged
                    } else {
                        markNegativeMeta(item.type, item.id)
                        item
                    }
                }
            }
        }.awaitAll()
    }

    suspend fun enrichSingleItemPortuguese(item: MediaItemSummary): MediaItemSummary {
        val cached = getCachedMeta(item.type, item.id)
        if (cached != null && cached.sourceManifestUrl.contains("fenixflix", ignoreCase = true) && cached.description.isNotBlank()) {
            return mergePreferPortuguese(item, cached)
        }
        val useFenixDefault = item.id.startsWith("tt", ignoreCase = true) || item.sourceManifestUrl.isBlank()
        if (useFenixDefault && isNegativelyCached(item.type, item.id)) {
            return item
        }
        val key = metaKey(item.type, item.id)
        inFlightEnrich[key]?.let { existing ->
            return existing.await()
        }
        val created = bgScope.async {
            val manifest = if (!item.id.startsWith("tt", ignoreCase = true) && item.sourceManifestUrl.isNotBlank()) {
                item.sourceManifestUrl
            } else {
                AddonCatalogClient.FENIXFLIX_MANIFEST
            }
            val details = addonClient.fetchMeta(
                type = item.type,
                mediaId = item.id,
                manifestUrl = manifest,
                skipCinemetaEpisodeFallback = true
            )
            val fetched = details?.summary
            if (fetched == null) {
                if (useFenixDefault) markNegativeMeta(item.type, item.id)
                return@async item
            }
            val merged = if (fetched.sourceManifestUrl.contains("fenixflix", ignoreCase = true)) {
                mergePreferPortuguese(item, fetched)
            } else {
                if (useFenixDefault) markNegativeMeta(item.type, item.id)
                fetched.copy(
                    name = item.name.ifBlank { fetched.name },
                    description = item.description.ifBlank { fetched.description },
                    posterUrl = item.posterUrl.ifBlank { fetched.posterUrl },
                    imdbRating = item.imdbRating.ifBlank { fetched.imdbRating },
                    sourceManifestUrl = item.sourceManifestUrl.ifBlank { fetched.sourceManifestUrl },
                    releasedAt = ReleaseDateUtils.preferRicherDate(item.releasedAt, fetched.releasedAt)
                )
            }
            if (merged.sourceManifestUrl.contains("fenixflix", ignoreCase = true)) {
                putCachedMeta(merged)
            }
            merged
        }
        val raced = inFlightEnrich.putIfAbsent(key, created)
        if (raced != null) {
            created.cancel()
            return raced.await()
        }
        return try {
            created.await()
        } finally {
            inFlightEnrich.remove(key, created)
        }
    }

    /**
     * Merges an IMDb item with a FenixFlix PT-BR metadata record:
     * ALWAYS prefers FenixFlix PT-BR title and synopsis over English Cinemeta text,
     * while preserving IMDb numeric rating and best available artwork/logo.
     */
    fun mergePreferPortuguese(base: MediaItemSummary, pt: MediaItemSummary): MediaItemSummary {
        return base.copy(
            name = pt.name.ifBlank { base.name },
            description = pt.description.ifBlank { base.description },
            posterUrl = pt.posterUrl.ifBlank { base.posterUrl },
            backgroundUrl = pt.backgroundUrl.ifBlank { base.backgroundUrl },
            imdbRating = base.imdbRating.ifBlank { pt.imdbRating },
            releaseInfo = base.releaseInfo.ifBlank { pt.releaseInfo },
            genres = if (pt.genres.isNotEmpty()) pt.genres else base.genres,
            logoUrl = pt.logoUrl.ifBlank { base.logoUrl },
            sourceManifestUrl = pt.sourceManifestUrl.ifBlank { base.sourceManifestUrl },
            releasedAt = ReleaseDateUtils.preferRicherDate(base.releasedAt, pt.releasedAt)
        )
    }

    // -----------------------------------------------------------------------
    // Disk Cache Serialization (JSON — fast, zero external deps, unit-tested)
    // -----------------------------------------------------------------------
    private suspend fun saveDiskCache(context: Context) = withContext(Dispatchers.IO) {
        runCatching {
            val json = serializeDiskCacheJson()
            val dir = context.filesDir
            val tmp = File(dir, "$CACHE_FILE_NAME.tmp")
            val dst = File(dir, CACHE_FILE_NAME)
            tmp.writeText(json, Charsets.UTF_8)
            tmp.renameTo(dst)
        }
    }

    internal fun serializeDiskCacheJson(): String {
        val root = JSONObject()
        root.put("lastFullRefreshMs", lastFullRefreshMs)
        root.put("lastHomeRefreshMs", lastHomeRefreshMs)
        root.put("lastGenresRefreshMs", lastGenresRefreshMs)
        _homeFlow.value?.let { h ->
            root.put("home", JSONObject().apply {
                h.hero?.let { put("hero", itemToJson(it)) }
                put("popularMovies", listToJson(h.popularMovies))
                put("popularSeries", listToJson(h.popularSeries))
                put("recentMixed", listToJson(h.recentMixed))
                put("yearReleases", listToJson(h.yearReleases))
                put("upcoming", listToJson(h.upcoming))
                put("topRated", listToJson(h.topRated))
                put("yearLabel", h.yearLabel)
                put("updatedAtMs", h.updatedAtMs)
            })
        }
        _moviesFlow.value?.let { root.put("movies", catalogToJson(it)) }
        _seriesFlow.value?.let { root.put("series", catalogToJson(it)) }
        return root.toString()
    }

    internal fun parseDiskCacheJson(raw: String) {
        val root = JSONObject(raw)
        val fullTs = root.optLong("lastFullRefreshMs", 0L)
        lastFullRefreshMs = fullTs
        lastHomeRefreshMs = root.optLong("lastHomeRefreshMs", fullTs)
        lastGenresRefreshMs = root.optLong("lastGenresRefreshMs", fullTs)

        fun cacheIfPt(item: MediaItemSummary) {
            if (item.sourceManifestUrl.contains("fenixflix", ignoreCase = true)) {
                putCachedMeta(item)
            }
        }

        root.optJSONObject("home")?.let { h ->
            val snap = HomeCatalogSnapshot(
                hero = h.optJSONObject("hero")?.let { itemFromJson(it) },
                popularMovies = listFromJson(h.optJSONArray("popularMovies")),
                popularSeries = listFromJson(h.optJSONArray("popularSeries")),
                recentMixed = listFromJson(h.optJSONArray("recentMixed")),
                yearReleases = listFromJson(h.optJSONArray("yearReleases")),
                topRated = listFromJson(h.optJSONArray("topRated")),
                yearLabel = h.optInt("yearLabel", CatalogAggregator.currentYear()),
                updatedAtMs = h.optLong("updatedAtMs", 0L),
                upcoming = listFromJson(h.optJSONArray("upcoming"))
            )
            if (snap.isNotEmpty()) {
                _homeFlow.value = snap
                (snap.popularMovies + snap.popularSeries + snap.recentMixed + snap.yearReleases + snap.upcoming + snap.topRated)
                    .forEach(::cacheIfPt)
                snap.hero?.let(::cacheIfPt)
            }
        }
        root.optJSONObject("movies")?.let { m ->
            val snap = catalogFromJson(m, "movie")
            if (snap.isNotEmpty()) {
                _moviesFlow.value = snap
                snap.shelves.forEach { s -> s.items.forEach(::cacheIfPt) }
            }
        }
        root.optJSONObject("series")?.let { s ->
            val snap = catalogFromJson(s, "series")
            if (snap.isNotEmpty()) {
                _seriesFlow.value = snap
                snap.shelves.forEach { sh -> sh.items.forEach(::cacheIfPt) }
            }
        }
    }

    private fun catalogToJson(cat: MediaCatalogSnapshot): JSONObject = JSONObject().apply {
        put("mediaType", cat.mediaType)
        put("updatedAtMs", cat.updatedAtMs)
        val arr = JSONArray()
        cat.shelves.forEach { sh ->
            arr.put(JSONObject().apply {
                put("title", sh.title)
                put("showRankBadges", sh.showRankBadges)
                put("items", listToJson(sh.items))
            })
        }
        put("shelves", arr)
    }

    private fun catalogFromJson(obj: JSONObject, fallbackType: String): MediaCatalogSnapshot {
        val shelves = mutableListOf<CachedShelf>()
        obj.optJSONArray("shelves")?.let { arr ->
            for (i in 0 until arr.length()) {
                val s = arr.optJSONObject(i) ?: continue
                val items = listFromJson(s.optJSONArray("items"))
                if (items.isNotEmpty()) {
                    shelves.add(
                        CachedShelf(
                            title = s.optString("title", ""),
                            items = items,
                            showRankBadges = s.optBoolean("showRankBadges", false)
                        )
                    )
                }
            }
        }
        return MediaCatalogSnapshot(
            mediaType = obj.optString("mediaType", fallbackType),
            shelves = shelves,
            updatedAtMs = obj.optLong("updatedAtMs", 0L)
        )
    }

    private fun listToJson(items: List<MediaItemSummary>): JSONArray = JSONArray().apply {
        items.forEach { put(itemToJson(it)) }
    }

    private fun listFromJson(arr: JSONArray?): List<MediaItemSummary> {
        if (arr == null) return emptyList()
        val list = ArrayList<MediaItemSummary>(arr.length())
        for (i in 0 until arr.length()) {
            arr.optJSONObject(i)?.let { list.add(itemFromJson(it)) }
        }
        return list
    }

    private fun itemToJson(item: MediaItemSummary): JSONObject = JSONObject().apply {
        put("id", item.id)
        put("type", item.type)
        put("name", item.name)
        put("posterUrl", item.posterUrl)
        put("backgroundUrl", item.backgroundUrl)
        put("releaseInfo", item.releaseInfo)
        put("imdbRating", item.imdbRating)
        put("description", item.description)
        put("genres", JSONArray(item.genres))
        put("logoUrl", item.logoUrl)
        put("sourceManifestUrl", item.sourceManifestUrl)
        if (item.releasedAt.isNotBlank()) put("releasedAt", item.releasedAt)
    }

    private fun itemFromJson(o: JSONObject): MediaItemSummary {
        val genres = mutableListOf<String>()
        o.optJSONArray("genres")?.let { g ->
            for (i in 0 until g.length()) {
                g.optString(i).takeIf { it.isNotBlank() }?.let { genres.add(it) }
            }
        }
        return MediaItemSummary(
            id = o.optString("id", ""),
            type = o.optString("type", "movie"),
            name = o.optString("name", ""),
            posterUrl = o.optString("posterUrl", ""),
            backgroundUrl = o.optString("backgroundUrl", ""),
            releaseInfo = o.optString("releaseInfo", ""),
            imdbRating = o.optString("imdbRating", ""),
            description = o.optString("description", ""),
            genres = genres,
            logoUrl = o.optString("logoUrl", ""),
            sourceManifestUrl = o.optString("sourceManifestUrl", ""),
            releasedAt = o.optString("releasedAt", "")
        )
    }
}
