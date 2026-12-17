package com.wihub.tv.catalog

import com.wihub.tv.data.AddonConfig
import com.wihub.tv.network.NetworkModule
import com.wihub.tv.network.NetworkModule.awaitString
import com.wihub.tv.telemetry.TelemetryReporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder

/**
 * Lightweight client for WiHub's HTTP catalog & add-on endpoints:
 * /manifest.json, /catalog/{type}/{id}.json, /meta/{type}/{id}.json, /stream/{type}/{id}.json
 */
class AddonCatalogClient {

    data class GenreSpec(
        val labelPt: String,
        val apiGenre: String
    )

    private val client: OkHttpClient
        get() = NetworkModule.catalogClient

    private val streamClient: OkHttpClient
        get() = NetworkModule.streamClient

    suspend fun fetchPopularCatalog(
        type: String, // "movie" or "series"
        manifestUrl: String = CINEMETA_MANIFEST,
        limit: Int = 18
    ): List<MediaItemSummary> = fetchCatalog(
        type = type,
        catalogId = "top",
        manifestUrl = manifestUrl,
        limit = limit
    )

    suspend fun fetchCatalog(
        type: String, // "movie" or "series"
        catalogId: String = "top", // "top", "imdbRating", "year", etc.
        manifestUrl: String = CINEMETA_MANIFEST,
        limit: Int = 18
    ): List<MediaItemSummary> = withContext(Dispatchers.IO) {
        val url = endpointUrl(manifestUrl, "catalog/$type/$catalogId.json")
        val isCustom = TelemetryReporter.isCustomAddonUrl(manifestUrl)
        val t0 = System.currentTimeMillis()
        val body = getJson(url)
        val latency = (System.currentTimeMillis() - t0).toInt().coerceAtLeast(0)
        if (body == null) {
            TelemetryReporter.recordSourceHealth(
                kind = "addon_catalog",
                rawTargetHost = manifestUrl,
                ok = false,
                latencyMs = latency,
                errorKind = if (latency >= 6_500) "timeout" else "http_or_io",
                itemsCount = 0,
                isUserCustomHost = isCustom
            )
            return@withContext emptyList()
        }
        val items = CatalogAggregator.deduplicate(parseCatalogJson(body, type, manifestUrl)).take(limit)
        TelemetryReporter.recordSourceHealth(
            kind = "addon_catalog",
            rawTargetHost = manifestUrl,
            ok = true,
            latencyMs = latency,
            itemsCount = items.size,
            isUserCustomHost = isCustom
        )
        items
    }

    suspend fun fetchGenreCatalog(
        type: String,
        genre: String,
        manifestUrl: String = CINEMETA_MANIFEST,
        limit: Int = 18
    ): List<MediaItemSummary> = fetchGenreCatalogPage(
        type = type,
        catalogId = "top",
        genre = genre,
        skip = 0,
        manifestUrl = manifestUrl,
        limit = limit
    )

    suspend fun fetchGenreCatalogPage(
        type: String,
        catalogId: String = "top", // "top" or "imdbRating"
        genre: String,
        skip: Int = 0,
        manifestUrl: String = CINEMETA_MANIFEST,
        limit: Int = 50
    ): List<MediaItemSummary> = withContext(Dispatchers.IO) {
        val encoded = URLEncoder.encode(genre.trim(), "UTF-8").replace("+", "%20")
        val extra = if (skip > 0) "genre=$encoded&skip=$skip" else "genre=$encoded"
        val url = endpointUrl(manifestUrl, "catalog/$type/$catalogId/$extra.json")
        val body = getJson(url) ?: return@withContext emptyList()
        CatalogAggregator.deduplicate(parseCatalogJson(body, type, manifestUrl)).take(limit)
    }

    /**
     * Fetches Portuguese metadata index from FenixFlix so IMDb catalogs can display
     * Portuguese titles, posters, and synopses whenever available.
     */
    suspend fun buildPortugueseIndex(type: String): Map<String, MediaItemSummary> = coroutineScope {
        val popDef = async {
            withTimeoutOrNull(SOURCE_TIMEOUT_MS) {
                fetchCatalog(type, "populares_fenix", FENIXFLIX_MANIFEST, limit = 40)
            }.orEmpty()
        }
        val recDef = async {
            withTimeoutOrNull(SOURCE_TIMEOUT_MS) {
                fetchCatalog(type, "recentes_servidor", FENIXFLIX_MANIFEST, limit = 40)
            }.orEmpty()
        }
        val map = HashMap<String, MediaItemSummary>()
        (popDef.await() + recDef.await()).forEach { item ->
            val key = item.id.trim().lowercase()
            if (key.isNotEmpty() && !map.containsKey(key)) {
                map[key] = item
            }
        }
        map
    }

    /**
     * IMDb Popular catalog enriched with PT-BR metadata and deduplicated.
     */
    suspend fun fetchImdbPopular(
        type: String,
        ptIndex: Map<String, MediaItemSummary> = emptyMap(),
        limit: Int = 20
    ): List<MediaItemSummary> {
        val raw = fetchCatalog(type, "top", CINEMETA_MANIFEST, limit = limit + 10)
        return CatalogAggregator.enrichWithPortuguese(raw, ptIndex).take(limit)
    }

    /**
     * IMDb Top Rated catalog enriched with PT-BR metadata, strictly sorted by numeric IMDb score.
     */
    suspend fun fetchImdbTopRated(
        type: String,
        ptIndex: Map<String, MediaItemSummary> = emptyMap(),
        limit: Int = 20
    ): List<MediaItemSummary> {
        val raw = fetchCatalog(type, "imdbRating", CINEMETA_MANIFEST, limit = limit + 12)
        val enriched = CatalogAggregator.enrichWithPortuguese(raw, ptIndex)
        return CatalogAggregator.sortItems(enriched, MediaSortMode.IMDB_RATING).take(limit)
    }

    /**
     * Ranked current-year releases from IMDb (Cinemeta year + IMDb Catalogs), enriched with PT-BR.
     */
    suspend fun fetchImdbYearReleases(
        type: String,
        ptIndex: Map<String, MediaItemSummary> = emptyMap(),
        limit: Int = 20
    ): List<MediaItemSummary> = coroutineScope {
        val yearDef = async {
            withTimeoutOrNull(SOURCE_TIMEOUT_MS) {
                fetchCatalog(type, "year", CINEMETA_MANIFEST, limit = 36)
            }.orEmpty()
        }
        val imdbCatId = if (type == "series") "imdb-series-catalog" else "imdb-movie-catalog"
        val extraDef = async {
            withTimeoutOrNull(SOURCE_TIMEOUT_MS) {
                fetchCatalog(type, imdbCatId, IMDB_CATALOGS_MANIFEST, limit = 24)
            }.orEmpty()
        }
        CatalogAggregator.buildYearReleases(
            imdbYearItems = yearDef.await(),
            imdbExtraItems = extraDef.await(),
            ptIndex = ptIndex,
            limit = limit
        )
    }

    /**
     * Fetches "Recém-adicionados" across ALL enabled streaming add-ons (FenixFlix, Iracemaflix,
     * Mico-Leão, and any custom user add-ons) and merges them 1-by-1 (round-robin) without duplicates.
     */
    suspend fun fetchRecentMerged(
        addons: List<AddonConfig>,
        type: String,
        limit: Int = 24
    ): List<MediaItemSummary> = coroutineScope {
        val streamAddons = addons.filter { a ->
            a.enabled && a.manifestUrl.isNotBlank() &&
                !isPureCatalogAddon(a.manifestUrl)
        }
        val jobs = streamAddons.map { addon ->
            async {
                withTimeoutOrNull(SOURCE_TIMEOUT_MS) {
                    val url = addon.manifestUrl
                    when {
                        url.contains("fenixflix", ignoreCase = true) -> {
                            fetchCatalog(type, "recentes_servidor", url, limit = 20)
                        }
                        url.contains("iracemaflix", ignoreCase = true) -> {
                            val catId = if (type == "series") "m3u-series" else "m3u-movies"
                            fetchCatalog(type, catId, url, limit = 20)
                        }
                        url.contains("stremio-brazilian-addon", ignoreCase = true) -> {
                            if (type == "movie") fetchCatalog("movie", "BrazilianCatalog", url, limit = 20)
                            else emptyList()
                        }
                        else -> {
                            // Discover first matching catalog from custom user add-on manifest
                            val discovered = discoverCatalogId(url, type)
                            if (discovered != null) fetchCatalog(type, discovered, url, limit = 20) else emptyList()
                        }
                    }
                }.orEmpty()
            }
        }
        val perSource = jobs.awaitAll()
        CatalogAggregator.interleaveRoundRobin(perSource, limit = limit)
    }

    private suspend fun discoverCatalogId(manifestUrl: String, type: String): String? = withContext(Dispatchers.IO) {
        val body = getJson(manifestUrl) ?: return@withContext null
        val catalogs = runCatching { JSONObject(body).optJSONArray("catalogs") }.getOrNull() ?: return@withContext null
        var firstMatch: String? = null
        for (i in 0 until catalogs.length()) {
            val c = catalogs.optJSONObject(i) ?: continue
            if (!c.optString("type").equals(type, ignoreCase = true)) continue
            val id = c.optString("id").trim()
            if (id.isEmpty()) continue
            if (firstMatch == null) firstMatch = id
            val name = c.optString("name").lowercase()
            if (id.contains("recent", true) || name.contains("recent", true) || name.contains("novo", true) || name.contains("lanç", true)) {
                return@withContext id
            }
        }
        firstMatch
    }

    suspend fun searchCatalog(
        type: String,
        query: String,
        manifestUrl: String = CINEMETA_MANIFEST,
        limit: Int = 12
    ): List<MediaItemSummary> = withContext(Dispatchers.IO) {
        val clean = query.trim()
        if (clean.length < 2) return@withContext emptyList()
        val encoded = URLEncoder.encode(clean, "UTF-8").replace("+", "%20")
        val url = endpointUrl(manifestUrl, "catalog/$type/top/search=$encoded.json")
        val body = getJson(url) ?: return@withContext emptyList()
        CatalogAggregator.deduplicate(parseCatalogJson(body, type, manifestUrl)).take(limit)
    }

    suspend fun searchFenixCatalog(
        type: String,
        query: String,
        manifestUrl: String = FENIXFLIX_MANIFEST,
        limit: Int = 16
    ): List<MediaItemSummary> = withContext(Dispatchers.IO) {
        val clean = query.trim()
        if (clean.length < 2) return@withContext emptyList()
        val encoded = URLEncoder.encode(clean, "UTF-8").replace("+", "%20")
        val url = endpointUrl(manifestUrl, "catalog/$type/busca_fenix/search=$encoded.json")
        val body = getJson(url) ?: return@withContext emptyList()
        CatalogAggregator.deduplicate(parseCatalogJson(body, type, manifestUrl)).take(limit)
    }

    /**
     * Multi-source search combining FenixFlix `busca_fenix` (guaranteed playable sources +
     * PT-BR titles + TMDB artwork) with Cinemeta (strictly filtered for valid artwork and IMDb rating).
     */
    suspend fun searchAllSources(
        query: String,
        addons: List<AddonConfig> = emptyList(),
        limit: Int = 24
    ): List<MediaItemSummary> = coroutineScope {
        val clean = query.trim()
        if (clean.length < 2) return@coroutineScope emptyList()

        val fenixManifest = addons.firstOrNull {
            it.enabled && it.manifestUrl.contains("fenixflix", ignoreCase = true)
        }?.manifestUrl ?: FENIXFLIX_MANIFEST

        val fenixMoviesDef = async {
            withTimeoutOrNull(SOURCE_TIMEOUT_MS) {
                searchFenixCatalog("movie", clean, fenixManifest, limit = 16)
            }.orEmpty()
        }
        val fenixSeriesDef = async {
            withTimeoutOrNull(SOURCE_TIMEOUT_MS) {
                searchFenixCatalog("series", clean, fenixManifest, limit = 16)
            }.orEmpty()
        }
        val cinemetaMoviesDef = async {
            withTimeoutOrNull(SOURCE_TIMEOUT_MS) {
                searchCatalog("movie", clean, CINEMETA_MANIFEST, limit = 20)
            }.orEmpty()
        }
        val cinemetaSeriesDef = async {
            withTimeoutOrNull(SOURCE_TIMEOUT_MS) {
                searchCatalog("series", clean, CINEMETA_MANIFEST, limit = 20)
            }.orEmpty()
        }

        val fenixHits = fenixMoviesDef.await() + fenixSeriesDef.await()
        val rawCinemetaHits = cinemetaMoviesDef.await() + cinemetaSeriesDef.await()

        val verified = ArrayList<MediaItemSummary>(fenixHits.size + 4)
        verified.addAll(fenixHits)

        val catalogOnly = ArrayList<MediaItemSummary>(rawCinemetaHits.size)
        rawCinemetaHits.forEach { item ->
            val cachedPt = CatalogCacheManager.getCachedMeta(item.type, item.id)
            if (cachedPt != null && cachedPt.sourceManifestUrl.contains("fenixflix", ignoreCase = true)) {
                verified.add(CatalogCacheManager.mergePreferPortuguese(item, cachedPt))
            } else {
                catalogOnly.add(item)
            }
        }

        SearchResultRanker.rankAndFilter(
            query = clean,
            verifiedSourceHits = verified,
            catalogHits = catalogOnly,
            limit = limit
        )
    }

    suspend fun fetchMeta(
        type: String,
        mediaId: String,
        manifestUrl: String = FENIXFLIX_MANIFEST,
        skipCinemetaEpisodeFallback: Boolean = false
    ): MediaDetails? = withContext(Dispatchers.IO) {
        val targetManifest = manifestUrl.ifBlank { FENIXFLIX_MANIFEST }
        val primaryUrl = endpointUrl(targetManifest, "meta/$type/$mediaId.json")
        val primary = getJson(primaryUrl)?.let { parseMetaJson(it, type, targetManifest) }

        // Proprietary IDs (e.g., Iracemaflix xtream-movie-source-...) only exist in their own add-on
        if (!mediaId.startsWith("tt", ignoreCase = true)) {
            return@withContext primary
        }

        if (skipCinemetaEpisodeFallback) {
            return@withContext primary
        }

        if (primary != null && (type != "series" || primary.episodes.isNotEmpty())) {
            return@withContext primary
        }
        val fallbackUrl = endpointUrl(CINEMETA_MANIFEST, "meta/$type/$mediaId.json")
        val fallback = getJson(fallbackUrl)?.let { parseMetaJson(it, type, CINEMETA_MANIFEST) }
        if (primary != null && fallback != null) {
            primary.copy(
                summary = primary.summary.copy(
                    backgroundUrl = primary.summary.backgroundUrl.ifBlank { fallback.summary.backgroundUrl },
                    posterUrl = primary.summary.posterUrl.ifBlank { fallback.summary.posterUrl },
                    description = primary.summary.description.ifBlank { fallback.summary.description },
                    imdbRating = primary.summary.imdbRating.ifBlank { fallback.summary.imdbRating },
                    logoUrl = primary.summary.logoUrl.ifBlank { fallback.summary.logoUrl },
                    releasedAt = ReleaseDateUtils.preferRicherDate(
                        primary.summary.releasedAt,
                        fallback.summary.releasedAt
                    )
                ),
                episodes = primary.episodes.ifEmpty { fallback.episodes }
            )
        } else {
            primary ?: fallback
        }
    }

    data class StreamFetchDiagnostics(
        val streams: List<ResolvedStream>,
        val addonsTried: List<String> = emptyList(),
        val rawTotalCount: Int = 0,
        val httpCount: Int = 0,
        val torrentOnlyCount: Int = 0,
        val hadTimeout: Boolean = false,
        val resolveDurationMs: Long = 0L
    )

    suspend fun fetchStreamsFromAddons(
        addons: List<AddonConfig>,
        type: String,
        mediaId: String,
        preferredSourceManifestUrl: String = ""
    ): List<ResolvedStream> = fetchStreamsFromAddonsWithDiagnostics(
        addons = addons,
        type = type,
        mediaId = mediaId,
        preferredSourceManifestUrl = preferredSourceManifestUrl
    ).streams

    suspend fun fetchStreamsFromAddonsWithDiagnostics(
        addons: List<AddonConfig>,
        type: String,
        mediaId: String,
        preferredSourceManifestUrl: String = ""
    ): StreamFetchDiagnostics = coroutineScope {
        val totalStartMs = System.currentTimeMillis()
        // Proprietary non-IMDb ID (e.g. Iracemaflix xtream-movie-source-...) queries its own origin add-on directly
        val isProprietaryIracemaId = !mediaId.startsWith("tt", ignoreCase = true) &&
            (mediaId.contains("xtream", ignoreCase = true) || mediaId.contains("iracema", ignoreCase = true))

        if (isProprietaryIracemaId) {
            val targetManifest = preferredSourceManifestUrl.ifBlank { IRACEMAFLIX_MANIFEST }
            val isCustom = TelemetryReporter.isCustomAddonUrl(targetManifest)
            val safeHost = TelemetryReporter.sanitizeHost(targetManifest, isUserCustom = isCustom)
            val base = baseUrl(targetManifest)
            val url = endpointUrl(targetManifest, "stream/$type/$mediaId.json")
            val t0 = System.currentTimeMillis()
            var timedOut = false
            val body = withContext(Dispatchers.IO) {
                val r = withTimeoutOrNull(18_000L) { getJson(url, forceNetwork = true) }
                if (r == null && System.currentTimeMillis() - t0 >= 17_500L) timedOut = true
                r
            }
            val latency = (System.currentTimeMillis() - t0).toInt().coerceAtLeast(0)
            if (body != null) {
                val addonName = addons.firstOrNull {
                    baseUrl(it.manifestUrl) == base
                }?.name ?: if (targetManifest.contains("iracema", ignoreCase = true)) {
                    "Iracemaflix"
                } else {
                    base.substringAfter("://").substringBefore("/")
                }
                val parsed = parseStreamsJson(body, addonName)
                val httpCnt = parsed.count { it.isDirectHttp }
                val torrentCnt = parsed.count { !it.isDirectHttp && !it.infoHash.isNullOrBlank() }
                TelemetryReporter.recordSourceHealth(
                    kind = "addon_stream",
                    rawTargetHost = targetManifest,
                    ok = true,
                    latencyMs = latency,
                    itemsCount = httpCnt,
                    isUserCustomHost = isCustom
                )
                return@coroutineScope StreamFetchDiagnostics(
                    streams = parsed,
                    addonsTried = listOf(safeHost).filter { it.isNotEmpty() },
                    rawTotalCount = parsed.size,
                    httpCount = httpCnt,
                    torrentOnlyCount = torrentCnt,
                    hadTimeout = false,
                    resolveDurationMs = System.currentTimeMillis() - totalStartMs
                )
            }
            TelemetryReporter.recordSourceHealth(
                kind = "addon_stream",
                rawTargetHost = targetManifest,
                ok = false,
                latencyMs = latency,
                errorKind = if (timedOut) "timeout" else "http_or_io",
                itemsCount = 0,
                isUserCustomHost = isCustom
            )
            return@coroutineScope StreamFetchDiagnostics(
                streams = emptyList(),
                addonsTried = listOf(safeHost).filter { it.isNotEmpty() },
                hadTimeout = timedOut,
                resolveDurationMs = System.currentTimeMillis() - totalStartMs
            )
        }

        val preferredBase = preferredSourceManifestUrl.takeIf { it.isNotBlank() }?.let { baseUrl(it) }
        val filtered = addons.filter { addon ->
            addon.enabled && addon.manifestUrl.isNotBlank() &&
                !isPureCatalogAddon(addon.manifestUrl) &&
                // Iracemaflix only resolves its own xtream IDs reliably; querying tt... times out
                !(mediaId.startsWith("tt", ignoreCase = true) && addon.manifestUrl.contains("iracemaflix", ignoreCase = true))
        }
        val candidates = if (!preferredBase.isNullOrBlank()) {
            val (pref, rest) = filtered.partition { baseUrl(it.manifestUrl) == preferredBase }
            pref + rest
        } else {
            filtered
        }

        data class AddonStreamResult(
            val safeHost: String,
            val streams: List<ResolvedStream>,
            val timedOut: Boolean
        )

        val deferreds = candidates.map { addon ->
            async(Dispatchers.IO) {
                val isCustom = TelemetryReporter.isCustomAddonUrl(addon.manifestUrl)
                val safeHost = TelemetryReporter.sanitizeHost(addon.manifestUrl, isUserCustom = isCustom)
                val url = endpointUrl(addon.manifestUrl, "stream/$type/$mediaId.json")
                val t0 = System.currentTimeMillis()
                val body = withTimeoutOrNull(18_000L) {
                    getJson(url, forceNetwork = true)
                }
                val latency = (System.currentTimeMillis() - t0).toInt().coerceAtLeast(0)
                if (body == null) {
                    val timedOut = latency >= 17_500
                    TelemetryReporter.recordSourceHealth(
                        kind = "addon_stream",
                        rawTargetHost = addon.manifestUrl,
                        ok = false,
                        latencyMs = latency,
                        errorKind = if (timedOut) "timeout" else "http_or_io",
                        itemsCount = 0,
                        isUserCustomHost = isCustom
                    )
                    return@async AddonStreamResult(safeHost, emptyList(), timedOut)
                }
                val parsed = parseStreamsJson(body, addon.name)
                val isInvalidJson = parsed.isEmpty() && !body.trimStart().startsWith("{")
                TelemetryReporter.recordSourceHealth(
                    kind = "addon_stream",
                    rawTargetHost = addon.manifestUrl,
                    ok = !isInvalidJson,
                    latencyMs = latency,
                    errorKind = if (isInvalidJson) "non_json_payload" else null,
                    itemsCount = parsed.count { it.isDirectHttp },
                    isUserCustomHost = isCustom
                )
                AddonStreamResult(safeHost, parsed, timedOut = false)
            }
        }

        val perAddon = deferreds.awaitAll()
        val all = perAddon.flatMap { it.streams }
        val dedup = LinkedHashMap<String, ResolvedStream>()
        all.forEach { s ->
            val key = s.directHttpUrl ?: s.infoHash ?: s.title
            val existing = dedup[key]
            if (existing == null || (existing.httpHeaders.isEmpty() && s.httpHeaders.isNotEmpty())) {
                dedup[key] = s
            }
        }
        val sorted = dedup.values.sortedWith(
            compareByDescending<ResolvedStream> { it.isDirectHttp }
                .thenBy { it.isCam }
                .thenByDescending { it.title.contains("dublado", ignoreCase = true) }
        )
        StreamFetchDiagnostics(
            streams = sorted,
            addonsTried = perAddon.map { it.safeHost }.filter { it.isNotEmpty() }.distinct(),
            rawTotalCount = sorted.size,
            httpCount = sorted.count { it.isDirectHttp },
            torrentOnlyCount = sorted.count { !it.isDirectHttp && !it.infoHash.isNullOrBlank() },
            hadTimeout = perAddon.any { it.timedOut },
            resolveDurationMs = System.currentTimeMillis() - totalStartMs
        )
    }

    suspend fun fetchExternalSubtitles(
        type: String,
        mediaId: String
    ): List<ExternalSubtitle> = withContext(Dispatchers.IO) {
        val cleanId = mediaId.trim()
        if (cleanId.isEmpty() || !cleanId.startsWith("tt", ignoreCase = true)) return@withContext emptyList()
        val url = "$OPENSUBTITLES_BASE/subtitles/$type/$cleanId.json"
        val t0 = System.currentTimeMillis()
        val body = getJson(url)
        val latency = (System.currentTimeMillis() - t0).toInt().coerceAtLeast(0)
        if (body == null) {
            TelemetryReporter.recordSourceHealth(
                kind = "subtitles",
                rawTargetHost = OPENSUBTITLES_BASE,
                ok = false,
                latencyMs = latency,
                errorKind = "http_or_io",
                itemsCount = 0
            )
            return@withContext emptyList()
        }
        val parsed = parseSubtitlesJson(body)
        TelemetryReporter.recordSourceHealth(
            kind = "subtitles",
            rawTargetHost = OPENSUBTITLES_BASE,
            ok = true,
            latencyMs = latency,
            itemsCount = parsed.size
        )
        parsed
    }

    private suspend fun getJson(url: String, forceNetwork: Boolean = false): String? {
        val builder = Request.Builder().url(url).header("User-Agent", "WiHub/1.7")
        if (forceNetwork) builder.cacheControl(CacheControl.FORCE_NETWORK)
        val target = if (forceNetwork) streamClient else client
        return target.awaitString(builder.build(), logTag = "WiHubAddon")
    }

    companion object {
        private const val SOURCE_TIMEOUT_MS = 7_000L
        const val CINEMETA_MANIFEST = "https://v3-cinemeta.strem.io/manifest.json"
        const val FENIXFLIX_MANIFEST =
            "https://fenixflix.fenixhub.online/qualities=1080p,720p,480p,4k%7Caudio=dub,leg,dual%7Ccatalogs=populares_fenix,recentes_servidor%7Cfallback=1/manifest.json"
        const val IRACEMAFLIX_MANIFEST = "https://iracemaflix-addon.eu.cc/manifest.json"
        const val MICO_LEAO_MANIFEST = "https://27a5b2bfe3c0-stremio-brazilian-addon.baby-beamup.club/manifest.json"
        const val IMDB_CATALOGS_MANIFEST = "https://1fe84bc728af-imdb-catalogs.baby-beamup.club/manifest.json"
        const val OPENSUBTITLES_BASE = "https://opensubtitles-v3.strem.io"

        fun isPureCatalogAddon(manifestUrl: String): Boolean {
            val low = manifestUrl.lowercase()
            return low.contains("cinemeta.strem.io") ||
                low.contains("imdb-catalogs") ||
                low.contains("tmdb-addon")
        }

        private val GENRE_PT = mapOf(
            "action" to "Ação",
            "adventure" to "Aventura",
            "animation" to "Animação",
            "biography" to "Biografia",
            "comedy" to "Comédia",
            "crime" to "Crime",
            "documentary" to "Documentário",
            "drama" to "Drama",
            "family" to "Família",
            "fantasy" to "Fantasia",
            "history" to "História",
            "horror" to "Terror",
            "music" to "Música",
            "mystery" to "Mistério",
            "romance" to "Romance",
            "sci-fi" to "Ficção Científica",
            "science fiction" to "Ficção Científica",
            "sport" to "Esporte",
            "thriller" to "Suspense",
            "war" to "Guerra",
            "western" to "Faroeste"
        )

        val CANONICAL_GENRES: List<GenreSpec> = listOf(
            GenreSpec("Ação", "Action"),
            GenreSpec("Aventura", "Adventure"),
            GenreSpec("Animação", "Animation"),
            GenreSpec("Comédia", "Comedy"),
            GenreSpec("Crime", "Crime"),
            GenreSpec("Documentário", "Documentary"),
            GenreSpec("Drama", "Drama"),
            GenreSpec("Família", "Family"),
            GenreSpec("Fantasia", "Fantasy"),
            GenreSpec("Ficção Científica", "Sci-Fi"),
            GenreSpec("Guerra", "War"),
            GenreSpec("História", "History"),
            GenreSpec("Mistério", "Mystery"),
            GenreSpec("Romance", "Romance"),
            GenreSpec("Suspense", "Thriller"),
            GenreSpec("Terror", "Horror"),
            GenreSpec("Faroeste", "Western")
        )

        fun findGenreSpecByLabel(labelPt: String): GenreSpec? =
            CANONICAL_GENRES.firstOrNull { it.labelPt.equals(labelPt.trim(), ignoreCase = true) }

        fun translateGenrePt(genre: String): String {
            return GENRE_PT[genre.trim().lowercase()] ?: genre.trim()
        }

        private val MANIFEST_SUFFIX_REGEX = Regex("/manifest\\.json$", RegexOption.IGNORE_CASE)

        fun baseUrl(manifestUrl: String): String {
            val trimmed = manifestUrl.trim()
            val effective = if (
                trimmed.equals("https://fenixflix.fenixhub.online/manifest.json", ignoreCase = true) ||
                trimmed.equals("http://fenixflix.fenixhub.online/manifest.json", ignoreCase = true)
            ) {
                FENIXFLIX_MANIFEST
            } else {
                trimmed
            }
            val pathOnly = effective.substringBefore('?').substringBefore('#')
            return pathOnly.replace(MANIFEST_SUFFIX_REGEX, "").removeSuffix("/")
        }

        fun endpointUrl(manifestUrl: String, relativePath: String): String {
            val base = baseUrl(manifestUrl)
            val cleanPath = relativePath.trimStart('/')
            val query = manifestUrl.trim().substringAfter('?', "").substringBefore('#').trim()
            return if (query.isNotEmpty()) "$base/$cleanPath?$query" else "$base/$cleanPath"
        }

        fun parseCatalogJson(
            raw: String,
            fallbackType: String,
            sourceManifestUrl: String = ""
        ): List<MediaItemSummary> {
            val list = mutableListOf<MediaItemSummary>()
            val metas = runCatching { JSONObject(raw).optJSONArray("metas") }.getOrNull() ?: return list
            for (i in 0 until metas.length()) {
                val m = metas.optJSONObject(i) ?: continue
                val id = m.optString("id").trim()
                val name = m.optString("name").trim()
                if (id.isEmpty() || name.isEmpty()) continue
                val genres = mutableListOf<String>()
                m.optJSONArray("genres")?.let { arr ->
                    for (g in 0 until arr.length()) {
                        arr.optString(g).takeIf { it.isNotBlank() }?.let { genres.add(translateGenrePt(it)) }
                    }
                }
                val rawRating = m.opt("imdbRating")?.toString()?.trim().orEmpty()
                    .takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
                    .orEmpty()
                list.add(
                    MediaItemSummary(
                        id = id,
                        type = m.optString("type", fallbackType).ifBlank { fallbackType },
                        name = name,
                        posterUrl = m.optString("poster", ""),
                        backgroundUrl = m.optString("background", ""),
                        releaseInfo = m.optString("releaseInfo", m.optString("year", "")),
                        imdbRating = rawRating,
                        description = m.optString("description", ""),
                        genres = genres,
                        logoUrl = m.optString("logo", ""),
                        sourceManifestUrl = sourceManifestUrl,
                        releasedAt = m.optString("released", "").trim()
                    )
                )
            }
            return list
        }

        fun parseMetaJson(
            raw: String,
            fallbackType: String,
            sourceManifestUrl: String = ""
        ): MediaDetails? {
            val m = runCatching { JSONObject(raw).optJSONObject("meta") }.getOrNull() ?: return null
            val id = m.optString("id").trim()
            val name = m.optString("name").trim()
            if (id.isEmpty() || name.isEmpty()) return null

            val genres = mutableListOf<String>()
            m.optJSONArray("genres")?.let { arr ->
                for (g in 0 until arr.length()) {
                    arr.optString(g).takeIf { it.isNotBlank() }?.let { genres.add(translateGenrePt(it)) }
                }
            }
            val rawRating = m.opt("imdbRating")?.toString()?.trim().orEmpty()
                .takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
                .orEmpty()
            val summary = MediaItemSummary(
                id = id,
                type = m.optString("type", fallbackType).ifBlank { fallbackType },
                name = name,
                posterUrl = m.optString("poster", ""),
                backgroundUrl = m.optString("background", ""),
                releaseInfo = m.optString("releaseInfo", m.optString("year", "")),
                imdbRating = rawRating,
                description = m.optString("description", ""),
                genres = genres,
                logoUrl = m.optString("logo", ""),
                sourceManifestUrl = sourceManifestUrl,
                releasedAt = m.optString("released", "").trim()
            )

            val episodes = mutableListOf<EpisodeItem>()
            m.optJSONArray("videos")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val v = arr.optJSONObject(i) ?: continue
                    val vid = v.optString("id").trim()
                    val season = v.optInt("season", 0)
                    val ep = v.optInt("episode", v.optInt("number", 0))
                    if (vid.isEmpty() || season <= 0 || ep <= 0) continue
                    episodes.add(
                        EpisodeItem(
                            id = vid,
                            season = season,
                            episode = ep,
                            title = v.optString("name", v.optString("title", "Episódio $ep")).trim(),
                            thumbnailUrl = v.optString("thumbnail", ""),
                            overview = v.optString("overview", ""),
                            releasedAt = v.optString("released", "").trim()
                        )
                    )
                }
            }

            return MediaDetails(
                summary = summary,
                episodes = episodes.sortedWith(compareBy<EpisodeItem> { it.season }.thenBy { it.episode })
            )
        }

        private fun parseProxyRequestHeaders(hints: JSONObject?): Map<String, String> {
            val reqHeaders = hints?.optJSONObject("proxyHeaders")?.optJSONObject("request") ?: return emptyMap()
            val map = LinkedHashMap<String, String>()
            val keys = reqHeaders.keys()
            while (keys.hasNext()) {
                val k = keys.next().trim()
                val v = reqHeaders.optString(k, "").trim()
                if (k.isNotEmpty() && v.isNotEmpty() && !v.equals("null", ignoreCase = true)) {
                    map[k] = v
                }
            }
            return if (map.isEmpty()) emptyMap() else map
        }

        fun parseStreamsJson(raw: String, addonName: String): List<ResolvedStream> {
            val list = mutableListOf<ResolvedStream>()
            val streams = runCatching { JSONObject(raw).optJSONArray("streams") }.getOrNull() ?: return list
            for (i in 0 until streams.length()) {
                val s = streams.optJSONObject(i) ?: continue
                val url = s.optString("url", "").trim().takeIf { it.isNotEmpty() }
                val hash = s.optString("infoHash", "").trim().takeIf { it.isNotEmpty() }
                if (url == null && hash == null) continue
                val rawName = s.optString("name", "").trim().replace("\n", " · ")
                val rawDetail = listOf(
                    s.optString("title", "").trim(),
                    s.optString("description", "").trim()
                ).firstOrNull { it.isNotEmpty() }?.replace("\n", " · ").orEmpty()
                val label = when {
                    rawName.isNotEmpty() && rawDetail.isNotEmpty() -> "$rawName · $rawDetail"
                    rawDetail.isNotEmpty() -> rawDetail
                    rawName.isNotEmpty() -> rawName
                    else -> addonName
                }
                val proxyHeaders = parseProxyRequestHeaders(s.optJSONObject("behaviorHints"))
                list.add(
                    ResolvedStream(
                        addonName = addonName,
                        title = label.take(110),
                        directHttpUrl = url,
                        infoHash = hash,
                        httpHeaders = proxyHeaders
                    )
                )
            }
            return list.sortedWith(
                compareByDescending<ResolvedStream> { it.isDirectHttp }
                    .thenBy { it.isCam }
                    .thenByDescending { it.title.contains("dublado", ignoreCase = true) }
            )
        }

        fun parseSubtitlesJson(raw: String): List<ExternalSubtitle> {
            val subs = runCatching { JSONObject(raw).optJSONArray("subtitles") }.getOrNull() ?: return emptyList()
            val all = mutableListOf<ExternalSubtitle>()
            for (i in 0 until subs.length()) {
                val s = subs.optJSONObject(i) ?: continue
                val url = s.optString("url", "").trim()
                val lang = s.optString("lang", "").trim().lowercase()
                if (url.isEmpty() || lang.isEmpty()) continue
                val rank = when (lang) {
                    "pob", "pt-br", "pt" -> 0
                    "por" -> 1
                    "eng", "en" -> 2
                    "spa", "es" -> 3
                    else -> 9
                }
                if (rank > 3) continue
                val langLabel = when (lang) {
                    "pob", "pt-br", "pt" -> "Português (BR)"
                    "por" -> "Português"
                    "eng", "en" -> "Inglês"
                    "spa", "es" -> "Espanhol"
                    else -> lang.uppercase()
                }
                val fmt = s.optString("releaseFormat", "").trim()
                val label = if (fmt.isNotBlank()) "$langLabel · $fmt" else langLabel
                all.add(ExternalSubtitle(s.optString("id", "$lang-$i"), lang, label, url))
            }
            return all.sortedWith(
                compareBy<ExternalSubtitle> {
                    when (it.lang) {
                        "pob", "pt-br", "pt" -> 0
                        "por" -> 1
                        "eng", "en" -> 2
                        else -> 3
                    }
                }
            ).distinctBy { it.url }.take(8)
        }
    }
}
