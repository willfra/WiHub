package com.wihub.tv.catalog

import android.content.Context
import com.wihub.tv.data.AddonConfig
import com.wihub.tv.data.WiHubConfigStore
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
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Calendar
import java.util.concurrent.ConcurrentHashMap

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
 * - Preloads Home + Movies + Series + Portuguese (PT-BR) metadata translations in background.
 * - Automatically refreshes on app launch, TV wake from suspend (SCREEN_ON), or after 20 min inactivity.
 */
object CatalogCacheManager {

    const val STALE_AFTER_MS = 20 * 60 * 1000L
    private const val PT_NEGATIVE_TTL_MS = 30 * 60 * 1000L
    private const val MAX_PT_META_CACHE = 500
    private const val CACHE_FILE_NAME = "wihub_catalog_cache_v1.json"

    private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val addonClient = StremioAddonClient()
    private val refreshMutex = Mutex()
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

    @Volatile
    private var diskLoaded = false

    @Volatile
    private var lastFullRefreshMs = 0L

    private fun metaKey(type: String, id: String): String =
        "${type.lowercase()}:${id.trim().lowercase()}"

    fun getCachedMeta(type: String, id: String): MediaItemSummary? {
        val key = metaKey(type, id)
        synchronized(ptCacheLock) {
            return ptMetaCache[key]
        }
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

    fun markNegativeMeta(type: String, id: String, nowMs: Long = System.currentTimeMillis()) {
        val key = metaKey(type, id)
        synchronized(ptCacheLock) {
            ptNegativeCache[key] = nowMs + PT_NEGATIVE_TTL_MS
        }
    }

    fun trimMemory() {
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
        return lastFullRefreshMs == 0L || (nowMs - lastFullRefreshMs) >= STALE_AFTER_MS
    }

    /**
     * Loads persisted JSON cache from disk into RAM on [Dispatchers.IO] without blocking Main Thread.
     */
    fun ensureDiskCacheLoadedAsync(context: Context) {
        if (diskLoaded) return
        val appCtx = context.applicationContext
        bgScope.launch {
            ensureDiskCacheLoaded(appCtx)
        }
    }

    /**
     * Loads persisted JSON cache from disk into RAM immediately if not yet loaded.
     */
    fun ensureDiskCacheLoaded(context: Context) {
        if (diskLoaded) return
        synchronized(this) {
            if (diskLoaded) return
            diskLoaded = true
            val file = File(context.applicationContext.filesDir, CACHE_FILE_NAME)
            if (!file.exists()) return
            runCatching {
                val raw = file.readText(Charsets.UTF_8)
                parseDiskCacheJson(raw)
            }
        }
    }

    /**
     * Triggers an asynchronous background refresh of Home + Movies + Series + PT-BR translations.
     * Safe to call repeatedly; coalesces concurrent calls via [refreshMutex].
     */
    fun triggerBackgroundRefresh(context: Context, force: Boolean = false) {
        val appCtx = context.applicationContext
        if (!force && diskLoaded && !isStale() &&
            _homeFlow.value != null && _moviesFlow.value != null && _seriesFlow.value != null
        ) {
            return
        }
        bgScope.launch {
            ensureDiskCacheLoaded(appCtx)
            if (!force && !isStale() &&
                _homeFlow.value != null && _moviesFlow.value != null && _seriesFlow.value != null
            ) {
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
        try {
            if (!force && !isStale() && _homeFlow.value != null && _moviesFlow.value != null && _seriesFlow.value != null) {
                return
            }
            val addons = WiHubConfigStore(appCtx).load().addons

            // 1. Build Portuguese metadata indices first (fast: 4 requests in parallel)
            val (ptMoviesBase, ptSeriesBase) = coroutineScope {
                val mDef = async { addonClient.buildPortugueseIndex("movie") }
                val sDef = async { addonClient.buildPortugueseIndex("series") }
                mDef.await() to sDef.await()
            }
            ptMoviesBase.values.forEach { putCachedMeta(it) }
            ptSeriesBase.values.forEach { putCachedMeta(it) }

            // 2. PHASE 1 (FAST < 2s): Fetch the shared base catalogs ONCE (including IMDb Coming Soon)
            //    and partition unreleased titles into the dedicated "Em breve" shelf
            val (homeFast, moviesFast, seriesFast) = coroutineScope {
                val popMDef = async { addonClient.fetchImdbPopular("movie", ptMoviesBase, limit = 22) }
                val popSDef = async { addonClient.fetchImdbPopular("series", ptSeriesBase, limit = 22) }
                val recMDef = async { addonClient.fetchRecentMerged(addons, "movie", limit = 22) }
                val recSDef = async { addonClient.fetchRecentMerged(addons, "series", limit = 22) }
                val yrMDef = async { addonClient.fetchImdbYearReleases("movie", ptMoviesBase, limit = 18) }
                val yrSDef = async { addonClient.fetchImdbYearReleases("series", ptSeriesBase, limit = 18) }
                val topMDef = async { addonClient.fetchImdbTopRated("movie", ptMoviesBase, limit = 18) }
                val topSDef = async { addonClient.fetchImdbTopRated("series", ptSeriesBase, limit = 18) }
                val upMDef = async { UpcomingCatalogClient.fetchUpcoming("movie", limit = 20) }
                val upSDef = async { UpcomingCatalogClient.fetchUpcoming("series", limit = 20) }

                val mGenresJob = async { fetchGenreShelves("movie", ptMoviesBase) }
                val sGenresJob = async { fetchGenreShelves("series", ptSeriesBase) }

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

                val base = SharedBaseCatalogs(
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
                val h = buildHomeSnapshotFast(base)
                val m = buildCatalogSnapshotFast("movie", base, mGenresJob.await())
                val s = buildCatalogSnapshotFast("series", base, sGenresJob.await())
                Triple(h, m, s)
            }
            if (homeFast != null) _homeFlow.value = homeFast
            if (moviesFast != null) _moviesFlow.value = moviesFast
            if (seriesFast != null) _seriesFlow.value = seriesFast

            lastFullRefreshMs = System.currentTimeMillis()
            val cacheFile = File(appCtx.filesDir, CACHE_FILE_NAME)
            if (!cacheFile.exists()) {
                saveDiskCache(appCtx)
            }

            // 3. PHASE 2 (SILENT BACKGROUND): Translate English IMDb items to official PT-BR via FenixFlix /meta
            // Emit updates ONLY if translations actually changed content (zero unnecessary UI flicker!)
            if (homeFast != null) {
                val homePt = translateHomeSnapshot(homeFast)
                if (homePt.copy(updatedAtMs = 0L) != homeFast.copy(updatedAtMs = 0L)) {
                    _homeFlow.value = homePt
                }
            }
            if (moviesFast != null) {
                val moviesPt = translateCatalogSnapshot(moviesFast)
                if (moviesPt.copy(updatedAtMs = 0L) != moviesFast.copy(updatedAtMs = 0L)) {
                    _moviesFlow.value = moviesPt
                }
            }
            if (seriesFast != null) {
                val seriesPt = translateCatalogSnapshot(seriesFast)
                if (seriesPt.copy(updatedAtMs = 0L) != seriesFast.copy(updatedAtMs = 0L)) {
                    _seriesFlow.value = seriesPt
                }
            }
            saveDiskCache(appCtx)
        } finally {
            refreshMutex.unlock()
        }
    }

    private suspend fun buildHomeSnapshotFast(base: SharedBaseCatalogs): HomeCatalogSnapshot? {
        val yearNow = CatalogAggregator.currentYear()

        val popMovies = applyCachedPtOnly(CatalogAggregator.deduplicate(base.popMovies).take(16))
        val popSeries = applyCachedPtOnly(CatalogAggregator.deduplicate(base.popSeries).take(16))
        val recMixed = applyCachedPtOnly(
            CatalogAggregator.interleaveRoundRobin(
                listOf(base.recMovies.take(14), base.recSeries.take(14)),
                limit = 18
            )
        )
        val yearReleases = applyCachedPtOnly(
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
        val topRated = applyCachedPtOnly(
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

        val upcoming = applyCachedPtOnly(
            CatalogAggregator.interleaveRoundRobin(
                listOf(base.upcomingMovies.take(14), base.upcomingSeries.take(10)),
                limit = 18
            )
        )

        if (popMovies.isEmpty() && popSeries.isEmpty() && upcoming.isEmpty()) return null

        val heroCandidates = popMovies
            .filter { it.id.startsWith("tt", ignoreCase = true) && !it.isUpcoming() }
            .take(8)
        val hourSlot = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val heroRaw = if (heroCandidates.isNotEmpty()) {
            heroCandidates[hourSlot % heroCandidates.size]
        } else {
            (popMovies + popSeries).firstOrNull { !it.isUpcoming() } ?: (popMovies + popSeries).firstOrNull()
        }
        val hero = heroRaw?.let { enrichSingleItemPortuguese(it) }

        return HomeCatalogSnapshot(
            hero = hero,
            popularMovies = popMovies,
            popularSeries = popSeries,
            recentMixed = recMixed,
            yearReleases = yearReleases,
            topRated = topRated,
            yearLabel = yearNow,
            updatedAtMs = System.currentTimeMillis(),
            upcoming = upcoming
        )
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
                val raw = addonClient.fetchGenreCatalog(type, apiGenre, limit = 20)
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

    private fun buildCatalogSnapshotFast(
        type: String,
        base: SharedBaseCatalogs,
        genreShelves: List<CachedShelf>
    ): MediaCatalogSnapshot? {
        val isSeries = type == "series"
        val yearNow = CatalogAggregator.currentYear()

        val shelves = mutableListOf<CachedShelf>()
        val pop = applyCachedPtOnly(if (isSeries) base.popSeries else base.popMovies)
        if (pop.isNotEmpty()) shelves.add(CachedShelf("Populares no IMDb", pop))

        val yearList = applyCachedPtOnly(if (isSeries) base.yearSeries else base.yearMovies)
        if (yearList.isNotEmpty()) shelves.add(CachedShelf("Lançamentos de $yearNow", yearList, showRankBadges = true))

        val rec = applyCachedPtOnly(if (isSeries) base.recSeries else base.recMovies)
        if (rec.isNotEmpty()) shelves.add(CachedShelf("Recém-adicionados", rec))

        val upcoming = applyCachedPtOnly(if (isSeries) base.upcomingSeries else base.upcomingMovies)
        if (upcoming.isNotEmpty()) shelves.add(CachedShelf("Em breve", upcoming))

        val top = applyCachedPtOnly(if (isSeries) base.topSeries else base.topMovies)
        if (top.isNotEmpty()) shelves.add(CachedShelf("Mais bem avaliados (IMDb)", top))

        shelves.addAll(genreShelves)

        if (shelves.isEmpty()) return null
        return MediaCatalogSnapshot(
            mediaType = type,
            shelves = shelves,
            updatedAtMs = System.currentTimeMillis()
        )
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

    private suspend fun translateHomeSnapshot(snap: HomeCatalogSnapshot): HomeCatalogSnapshot = coroutineScope {
        val popM = async { translateListToPortuguese(snap.popularMovies) }
        val popS = async { translateListToPortuguese(snap.popularSeries) }
        val rec = async { translateListToPortuguese(snap.recentMixed) }
        val yr = async { translateListToPortuguese(snap.yearReleases) }
        val up = async { translateListToPortuguese(snap.upcoming) }
        val top = async { translateListToPortuguese(snap.topRated) }
        snap.copy(
            popularMovies = popM.await(),
            popularSeries = popS.await(),
            recentMixed = rec.await(),
            yearReleases = yr.await(),
            upcoming = up.await(),
            topRated = top.await(),
            updatedAtMs = System.currentTimeMillis()
        )
    }

    private suspend fun translateCatalogSnapshot(snap: MediaCatalogSnapshot): MediaCatalogSnapshot {
        // Prioritize translating the first 5 primary shelves (Populares, Lançamentos, Recentes, Em breve, Top IMDb)
        // plus top 10 items of each genre shelf to keep total network traffic lean on TV
        val updatedShelves = snap.shelves.mapIndexed { idx, shelf ->
            val limitTranslate = if (idx < 5) shelf.items.size else 10
            val head = translateListToPortuguese(shelf.items.take(limitTranslate))
            val tail = applyCachedPtOnly(shelf.items.drop(limitTranslate))
            shelf.copy(items = head + tail)
        }
        return snap.copy(shelves = updatedShelves, updatedAtMs = System.currentTimeMillis())
    }

    /**
     * Translates a list of IMDb items to PT-BR in parallel using FenixFlix /meta (bounded by Semaphore),
     * caching every resolved item so subsequent loads are instantaneous.
     */
    suspend fun translateListToPortuguese(items: List<MediaItemSummary>): List<MediaItemSummary> = coroutineScope {
        if (items.isEmpty()) return@coroutineScope emptyList()
        items.map { item ->
            async {
                if (!item.id.startsWith("tt", ignoreCase = true)) return@async item
                // Already from FenixFlix with PT-BR title & synopsis? Cache and keep!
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
                    val details = addonClient.fetchMeta(item.type, item.id, StremioAddonClient.FENIXFLIX_MANIFEST)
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
                StremioAddonClient.FENIXFLIX_MANIFEST
            }
            val details = addonClient.fetchMeta(item.type, item.id, manifest)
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
        lastFullRefreshMs = root.optLong("lastFullRefreshMs", 0L)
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
                    .forEach { putCachedMeta(it) }
                snap.hero?.let { putCachedMeta(it) }
            }
        }
        root.optJSONObject("movies")?.let { m ->
            val snap = catalogFromJson(m, "movie")
            if (snap.isNotEmpty()) {
                _moviesFlow.value = snap
                snap.shelves.forEach { s -> s.items.forEach { putCachedMeta(it) } }
            }
        }
        root.optJSONObject("series")?.let { s ->
            val snap = catalogFromJson(s, "series")
            if (snap.isNotEmpty()) {
                _seriesFlow.value = snap
                snap.shelves.forEach { sh -> sh.items.forEach { putCachedMeta(it) } }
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
