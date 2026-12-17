package com.wihub.tv.catalog

import com.wihub.tv.network.NetworkModule
import com.wihub.tv.network.NetworkModule.awaitCall
import com.wihub.tv.telemetry.TelemetryReporter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.URLEncoder
import java.text.Normalizer
import java.util.concurrent.ConcurrentHashMap

data class ResolvedTrailer(
    val imdbId: String,
    val title: String,
    val previewUrl: String,   // Prefer PT-BR dubbed HLS or 720p MP4 (fast start & low RAM on TV)
    val fullUrl: String,      // Prefer PT-BR dubbed HLS or 1080p MP4 for fullscreen player
    val durationSec: Int = 0,
    val expiresAtMs: Long = 0L,
    val httpHeaders: Map<String, String> = emptyMap(),
    val isDubbedPtBr: Boolean = false
) {
    fun isExpired(nowMs: Long = System.currentTimeMillis()): Boolean {
        return expiresAtMs > 0L && nowMs >= expiresAtMs
    }
}

/**
 * Resolves official direct trailer streams for any movie or series:
 * 1. Tries PT-BR Dublado first via Dailymotion official public API + HLS metadata cookies (strict title match).
 * 2. Runs IMDb GraphQL (CloudFront MP4 720p/1080p) in parallel as instant studio-quality fallback.
 * Includes in-memory LRU cache (with negative TTL) so repeated focus is 0ms.
 */
object TrailerRepository {

    private const val IMDB_GRAPHQL_URL = "https://api.graphql.imdb.com/"
    private const val DAILYMOTION_SEARCH_URL = "https://api.dailymotion.com/videos"
    private const val DAILYMOTION_META_URL = "https://www.dailymotion.com/player/metadata/video/"
    private const val BROWSER_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    private const val NEGATIVE_TTL_MS = 15 * 60_000L
    private const val DEFAULT_TTL_MS = 45 * 60_000L
    private const val DAILYMOTION_TTL_MS = 12 * 60_000L
    private const val MAX_CACHE_ENTRIES = 64
    private const val MAX_IMDB_TITLE_CACHE = 128

    private val PRIMARY_VIDEOS_QUERY = """
        query(${'$'}id: ID!) {
          title(id: ${'$'}id) {
            primaryVideos(first: 6) {
              edges {
                node {
                  id
                  name { value }
                  contentType { id displayName { value } }
                  runtime { value }
                  playbackURLs {
                    displayName { value }
                    url
                    videoMimeType
                    videoDefinition
                  }
                }
              }
            }
          }
        }
    """.trimIndent()

    private val client: OkHttpClient
        get() = NetworkModule.trailerClient

    private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val addonClient by lazy { AddonCatalogClient() }
    private val inFlightResolutions = ConcurrentHashMap<String, Deferred<ResolvedTrailer?>>()

    private data class CacheEntry(
        val trailer: ResolvedTrailer?,
        val negativeUntilMs: Long = 0L
    )

    private val cacheLock = Any()
    private val cache = object : LinkedHashMap<String, CacheEntry>(MAX_CACHE_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CacheEntry>?): Boolean {
            return size > MAX_CACHE_ENTRIES
        }
    }

    private val titleCacheLock = Any()
    private val titleToImdbCache = object : LinkedHashMap<String, String>(MAX_IMDB_TITLE_CACHE, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean {
            return size > MAX_IMDB_TITLE_CACHE
        }
    }

    fun getCached(itemId: String): ResolvedTrailer? {
        val key = normalizeCacheKey(itemId)
        val now = System.currentTimeMillis()
        synchronized(cacheLock) {
            val entry = cache[key] ?: return null
            val t = entry.trailer ?: return null
            return if (!t.isExpired(now)) t else null
        }
    }

    fun invalidate(itemId: String) {
        val key = normalizeCacheKey(itemId)
        if (key.isEmpty()) return
        synchronized(cacheLock) {
            cache.remove(key)
        }
    }

    suspend fun resolveTrailer(item: MediaItemSummary): ResolvedTrailer? {
        val cacheKey = normalizeCacheKey(item.id)
        val now = System.currentTimeMillis()

        synchronized(cacheLock) {
            cache[cacheKey]?.let { entry ->
                val t = entry.trailer
                if (t != null && !t.isExpired(now)) return t
                if (t == null && now < entry.negativeUntilMs) return null
            }
        }

        inFlightResolutions[cacheKey]?.let { existing ->
            return existing.await()
        }

        val created = bgScope.async {
            val startedMs = System.currentTimeMillis()
            val resolvedPair = resolveTrailerRace(
                dubLookup = { withTimeoutOrNull(3_800L) { fetchDubbedPtBrTrailer(item, now) } },
                imdbLookup = {
                    val imdbId = resolveImdbId(item)
                    if (imdbId.isBlank()) null else imdbId to fetchImdbTrailer(imdbId, now)
                }
            )
            val resolvedImdbId = resolvedPair.first
            val chosen = resolvedPair.second
            val elapsedMs = (System.currentTimeMillis() - startedMs).coerceIn(0L, 60_000L).toInt()

            when {
                chosen != null && chosen.isDubbedPtBr -> {
                    TelemetryReporter.recordSourceHealth(
                        kind = "trailer",
                        rawTargetHost = "api.dailymotion.com",
                        ok = true,
                        latencyMs = elapsedMs
                    )
                }
                chosen != null -> {
                    TelemetryReporter.recordSourceHealth(
                        kind = "trailer",
                        rawTargetHost = "api.graphql.imdb.com",
                        ok = true,
                        latencyMs = elapsedMs
                    )
                }
                else -> {
                    TelemetryReporter.recordSourceHealth(
                        kind = "trailer",
                        rawTargetHost = "api.graphql.imdb.com",
                        ok = false,
                        latencyMs = elapsedMs,
                        errorKind = "trailer_not_found"
                    )
                }
            }

            synchronized(cacheLock) {
                val entry = if (chosen != null) {
                    CacheEntry(chosen)
                } else {
                    CacheEntry(null, negativeUntilMs = now + NEGATIVE_TTL_MS)
                }
                cache[cacheKey] = entry
                if (resolvedImdbId.isNotBlank()) {
                    cache[normalizeCacheKey(resolvedImdbId)] = entry
                }
            }
            chosen
        }

        val raced = inFlightResolutions.putIfAbsent(cacheKey, created)
        if (raced != null) {
            created.cancel()
            return raced.await()
        }
        return try {
            created.await()
        } finally {
            inFlightResolutions.remove(cacheKey, created)
        }
    }

    /**
     * Runs PT-BR dubbed lookup and IMDb studio lookup in parallel:
     * - If dubbed succeeds, cancels IMDb immediately without waiting for it.
     * - If dubbed returns null early, waits only for IMDb without burning extra timeout.
     */
    internal suspend fun resolveTrailerRace(
        dubLookup: suspend () -> ResolvedTrailer?,
        imdbLookup: suspend () -> Pair<String, ResolvedTrailer?>?
    ): Pair<String, ResolvedTrailer?> = coroutineScope {
        val dubJob = async { dubLookup() }
        val imdbJob = async { imdbLookup() }
        val dubbed = dubJob.await()
        if (dubbed != null) {
            val directImdb = dubbed.imdbId.takeIf {
                it.startsWith("tt", ignoreCase = true) && it.length >= 7
            }.orEmpty()
            imdbJob.cancel()
            return@coroutineScope directImdb to dubbed
        }
        val imdbPair = imdbJob.await()
        val resolvedImdbId = imdbPair?.first.orEmpty()
        resolvedImdbId to imdbPair?.second
    }

    private suspend fun resolveImdbId(item: MediaItemSummary): String {
        val direct = item.id.substringBefore(":").trim()
        if (direct.startsWith("tt", ignoreCase = true) && direct.length >= 7) {
            return direct
        }
        val cleanName = cleanMediaTitle(item.name)
        if (cleanName.length < 2) return ""
        val titleKey = "${item.type}:${cleanName.lowercase()}:${item.releaseYearInt()}"
        synchronized(titleCacheLock) {
            titleToImdbCache[titleKey]?.let { return it }
        }
        val hits = try {
            addonClient.searchCatalog(
                type = if (item.type == "series") "series" else "movie",
                query = cleanName,
                manifestUrl = AddonCatalogClient.CINEMETA_MANIFEST,
                limit = 5
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            emptyList()
        }
        val targetYear = item.releaseYearInt()
        val best = hits.firstOrNull { targetYear > 0 && it.releaseYearInt() == targetYear }
            ?: hits.firstOrNull()
        val found = best?.id?.substringBefore(":")?.trim().orEmpty()
        return if (found.startsWith("tt", ignoreCase = true) && found.length >= 7) {
            synchronized(titleCacheLock) { titleToImdbCache[titleKey] = found }
            found
        } else {
            ""
        }
    }

    private suspend fun fetchDubbedPtBrTrailer(item: MediaItemSummary, nowMs: Long): ResolvedTrailer? {
        val cleanTitle = cleanMediaTitle(item.name)
        if (cleanTitle.length < 2) return null
        return try {
            val query = URLEncoder.encode("$cleanTitle trailer dublado", "UTF-8")
            val searchUrl = "$DAILYMOTION_SEARCH_URL?search=$query&language=pt&limit=6&fields=id,title,duration"
            val req = Request.Builder()
                .url(searchUrl)
                .header("User-Agent", BROWSER_USER_AGENT)
                .build()
            val body = client.awaitCall(req).use { resp ->
                if (!resp.isSuccessful) return null
                withContext(Dispatchers.IO) { resp.body?.string() }
            } ?: return null

            val list = JSONObject(body).optJSONArray("list") ?: return null
            val releaseYear = item.releaseYearInt()
            var bestId = ""
            var bestTitle = ""
            var bestDuration = 0
            var bestScore = -1

            for (i in 0 until list.length()) {
                val obj = list.optJSONObject(i) ?: continue
                val vid = obj.optString("id").trim()
                val vTitle = obj.optString("title").trim()
                val dur = obj.optInt("duration", 0)
                if (vid.isEmpty()) continue
                val score = scoreDubbedTrailerCandidate(cleanTitle, releaseYear, vTitle, dur)
                if (score > bestScore) {
                    bestScore = score
                    bestId = vid
                    bestTitle = vTitle
                    bestDuration = dur
                }
            }
            if (bestId.isEmpty() || bestScore <= 0) return null

            val metaReq = Request.Builder()
                .url("$DAILYMOTION_META_URL$bestId")
                .header("User-Agent", BROWSER_USER_AGENT)
                .header("Referer", "https://www.dailymotion.com/")
                .build()
            val (masterM3u8Url, cookies) = client.awaitCall(metaReq).use { resp ->
                if (!resp.isSuccessful) return null
                val metaText = withContext(Dispatchers.IO) { resp.body?.string() } ?: return null
                val ck = resp.headers("Set-Cookie")
                    .mapNotNull { it.substringBefore(';').trim().takeIf { c -> c.contains('=') } }
                    .joinToString("; ")
                val metaJson = JSONObject(metaText)
                val autoArr = metaJson.optJSONObject("qualities")?.optJSONArray("auto")
                val url = autoArr?.optJSONObject(0)?.optString("url")?.trim().orEmpty()
                url to ck
            }
            if (!masterM3u8Url.startsWith("http", ignoreCase = true) || cookies.isEmpty()) {
                return null
            }

            // Resolve Dailymotion Cloudflare master manifest via OkHttp to extract direct CloudFront .m3u8 URLs
            // (avoids Cloudflare 403 on ExoPlayer DefaultHttpDataSource while cleanly falling back to IMDb on failure)
            val masterReq = Request.Builder()
                .url(masterM3u8Url)
                .header("User-Agent", BROWSER_USER_AGENT)
                .header("Origin", "https://www.dailymotion.com")
                .header("Referer", "https://www.dailymotion.com/")
                .header("Cookie", cookies)
                .build()
            val masterText = client.awaitCall(masterReq).use { masterResp ->
                if (!masterResp.isSuccessful) return null
                withContext(Dispatchers.IO) { masterResp.body?.string() }
            } ?: return null

            val (directPreviewUrl, directFullUrl) = parseDailymotionMasterPlaylist(masterText) ?: return null
            val headers = mapOf(
                "User-Agent" to BROWSER_USER_AGENT,
                "Referer" to "https://www.dailymotion.com/",
                "Cookie" to cookies
            )
            ResolvedTrailer(
                imdbId = item.id.substringBefore(":"),
                title = bestTitle.ifBlank { "Trailer Dublado" },
                previewUrl = directPreviewUrl,
                fullUrl = directFullUrl,
                durationSec = bestDuration,
                expiresAtMs = nowMs + DAILYMOTION_TTL_MS,
                httpHeaders = headers,
                isDubbedPtBr = true
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
    }

    private suspend fun fetchImdbTrailer(imdbId: String, nowMs: Long): ResolvedTrailer? {
        return try {
            val payload = JSONObject().apply {
                put("query", PRIMARY_VIDEOS_QUERY)
                put("variables", JSONObject().put("id", imdbId))
            }.toString()
            val req = Request.Builder()
                .url(IMDB_GRAPHQL_URL)
                .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .header("User-Agent", BROWSER_USER_AGENT)
                .header("Origin", "https://www.imdb.com")
                .header("Referer", "https://www.imdb.com/")
                .header("x-imdb-client-name", "imdb-web-next")
                .build()
            client.awaitCall(req).use { resp ->
                if (!resp.isSuccessful) return null
                val body = withContext(Dispatchers.IO) { resp.body?.string() } ?: return null
                parseImdbPrimaryVideosJson(body, imdbId, nowMs)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
    }

    private fun normalizeCacheKey(id: String): String = id.substringBefore(":").trim().lowercase()

    private fun cleanMediaTitle(raw: String): String {
        return raw.replace(Regex("""\s*[\[(].*?[\])]\s*"""), " ").trim()
    }

    // -------------------------------------------------------------------------
    // Pure Kotlin parsers & strict matchers (100% JVM unit-testable)
    // -------------------------------------------------------------------------

    /**
     * Strictly validates that a Dailymotion PT-BR search hit is genuinely a dubbed trailer
     * for [mediaTitle] (preventing wrong-movie matches like "Ressurreição" for "Dexter: Ressurreição").
     * Returns > 0 if valid (higher = better), or -1 if rejected.
     */
    fun scoreDubbedTrailerCandidate(
        mediaTitle: String,
        releaseYear: Int,
        videoTitle: String,
        durationSec: Int
    ): Int {
        if (durationSec !in 30..240) return -1
        val normVideo = normalizeAscii(videoTitle)
        if (!normVideo.contains("trailer")) return -1
        val hasDub = normVideo.contains("dublado") ||
            Regex("""\bdub\b""").containsMatchIn(normVideo) ||
            normVideo.contains("portugues")
        if (!hasDub) return -1
        // Reject reaction/analysis/gameplay videos
        if (normVideo.contains("react") || normVideo.contains("analise") ||
            normVideo.contains("review") || normVideo.contains("gameplay")
        ) {
            return -1
        }

        val stopWords = setOf("o", "a", "os", "as", "de", "da", "do", "das", "dos", "e", "em", "para", "com", "the", "of", "in", "and", "to", "part", "parte")
        val mediaTokens = normalizeAscii(mediaTitle)
            .split(Regex("""\s+"""))
            .filter { it.length >= 2 && it !in stopWords }
        if (mediaTokens.isEmpty()) return -1

        val videoTokens = normVideo.split(Regex("""\s+""")).toSet()

        // If the title has a franchise/main prefix before ":" (e.g. "Dexter" in "Dexter: Ressurreição"),
        // that main token MUST be present in the video title!
        if (mediaTitle.contains(':')) {
            val prefixTokens = normalizeAscii(mediaTitle.substringBefore(':'))
                .split(Regex("""\s+"""))
                .filter { it.length >= 2 && it !in stopWords }
            if (prefixTokens.isNotEmpty() && prefixTokens.none { it in videoTokens }) {
                return -1
            }
        }

        val matchedCount = mediaTokens.count { tok -> tok in videoTokens || normVideo.contains(tok) }
        val ratio = matchedCount.toDouble() / mediaTokens.size.toDouble()
        if (mediaTokens.size <= 2 && matchedCount < mediaTokens.size) return -1
        if (ratio < 0.75) return -1

        // Reject explicit mismatched years (e.g. 2014 trailer for a 2026 movie)
        if (releaseYear >= 1980) {
            val yearsInVideo = Regex("""\b(19\d{2}|20\d{2})\b""").findAll(normVideo)
                .mapNotNull { it.value.toIntOrNull() }
                .toList()
            if (yearsInVideo.isNotEmpty() && yearsInVideo.none { kotlin.math.abs(it - releaseYear) <= 2 }) {
                return -1
            }
        }

        var score = 100
        if (normVideo.contains("oficial") || normVideo.contains("official")) score += 20
        if (normVideo.contains("dublado")) score += 15
        if (durationSec in 60..190) score += 10
        return score
    }

    private fun normalizeAscii(raw: String): String {
        val decomposed = Normalizer.normalize(raw.lowercase(), Normalizer.Form.NFD)
        return decomposed
            .replace(Regex("""\p{InCombiningDiacriticalMarks}+"""), "")
            .replace(Regex("""[^a-z0-9\s]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }

    fun parseImdbPrimaryVideosJson(
        jsonText: String,
        imdbId: String,
        nowMs: Long = System.currentTimeMillis()
    ): ResolvedTrailer? {
        val root = runCatching { JSONObject(jsonText) }.getOrNull() ?: return null
        val edges = root.optJSONObject("data")
            ?.optJSONObject("title")
            ?.optJSONObject("primaryVideos")
            ?.optJSONArray("edges") ?: return null

        data class VideoCandidate(
            val title: String,
            val isTrailer: Boolean,
            val isTeaser: Boolean,
            val durationSec: Int,
            val previewUrl: String,
            val fullUrl: String,
            val expiresAtMs: Long
        )

        val candidates = mutableListOf<VideoCandidate>()
        for (i in 0 until edges.length()) {
            val node = edges.optJSONObject(i)?.optJSONObject("node") ?: continue
            val urlsArr = node.optJSONArray("playbackURLs") ?: continue
            if (urlsArr.length() == 0) continue

            var mp4720 = ""
            var mp41080 = ""
            var mp4Sd = ""
            var mp4Any = ""
            var hlsUrl = ""

            for (uIdx in 0 until urlsArr.length()) {
                val uObj = urlsArr.optJSONObject(uIdx) ?: continue
                val url = uObj.optString("url").trim()
                if (!url.startsWith("http", ignoreCase = true)) continue
                val mime = uObj.optString("videoMimeType").uppercase()
                val def = uObj.optString("videoDefinition").uppercase()
                when {
                    mime == "MP4" || url.contains(".mp4", ignoreCase = true) -> {
                        if (mp4Any.isEmpty()) mp4Any = url
                        when {
                            def.contains("720") && mp4720.isEmpty() -> mp4720 = url
                            def.contains("1080") && mp41080.isEmpty() -> mp41080 = url
                            (def.contains("SD") || def.contains("480")) && mp4Sd.isEmpty() -> mp4Sd = url
                        }
                    }
                    mime == "M3U8" || url.contains(".m3u8", ignoreCase = true) -> {
                        if (hlsUrl.isEmpty()) hlsUrl = url
                    }
                }
            }

            val preview = mp4720.ifEmpty { mp4Sd.ifEmpty { mp4Any.ifEmpty { hlsUrl.ifEmpty { mp41080 } } } }
            val full = mp41080.ifEmpty { mp4720.ifEmpty { hlsUrl.ifEmpty { mp4Any.ifEmpty { mp4Sd } } } }
            if (preview.isEmpty() || full.isEmpty()) continue

            val title = node.optJSONObject("name")?.optString("value")?.trim().orEmpty().ifEmpty { "Trailer" }
            val contentTypeLabel = node.optJSONObject("contentType")
                ?.optJSONObject("displayName")
                ?.optString("value")
                .orEmpty()
                .lowercase()
            val contentTypeId = node.optJSONObject("contentType")?.optString("id").orEmpty().lowercase()
            val titleLower = title.lowercase()
            val isTrailer = contentTypeLabel.contains("trailer") ||
                contentTypeId.contains("trailer") ||
                titleLower.contains("trailer")
            val isTeaser = contentTypeLabel.contains("teaser") || titleLower.contains("teaser")
            val durationSec = node.optJSONObject("runtime")?.optInt("value", 0) ?: 0

            val expiresAt = parseUrlExpiryMs(preview, nowMs)
            candidates.add(
                VideoCandidate(
                    title = title,
                    isTrailer = isTrailer,
                    isTeaser = isTeaser,
                    durationSec = durationSec,
                    previewUrl = preview,
                    fullUrl = full,
                    expiresAtMs = expiresAt
                )
            )
        }

        if (candidates.isEmpty()) return null
        val chosen = candidates.sortedWith(
            compareByDescending<VideoCandidate> { it.isTrailer }
                .thenByDescending { it.isTeaser }
                .thenByDescending { it.durationSec >= 55 }
                .thenByDescending { it.durationSec in 55..210 }
        ).first()

        return ResolvedTrailer(
            imdbId = imdbId,
            title = chosen.title,
            previewUrl = chosen.previewUrl,
            fullUrl = chosen.fullUrl,
            durationSec = chosen.durationSec,
            expiresAtMs = chosen.expiresAtMs,
            isDubbedPtBr = false
        )
    }

    private val DM_STREAM_NAME_REGEX = Regex("""NAME="(\d+)"""")
    private val DM_STREAM_RES_REGEX = Regex("""RESOLUTION=\d+x(\d+)""")
    private val DM_STREAM_BW_REGEX = Regex("""BANDWIDTH=(\d+)""")

    /**
     * Parses a Dailymotion master `.m3u8` manifest into direct CloudFront media playlist URLs
     * `(previewUrl <= 480, fullUrl <= 720)`, stripping `#cell=...` fragments.
     */
    internal fun parseDailymotionMasterPlaylist(m3u8Text: String): Pair<String, String>? {
        if (m3u8Text.isBlank()) return null
        data class Variant(val qualityRank: Int, val bandwidth: Long, val url: String)

        val variants = mutableListOf<Variant>()
        var pendingRank = 0
        var pendingBw = 0L
        var expectingUrl = false

        m3u8Text.lineSequence().forEach { rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty()) return@forEach
            if (line.startsWith("#EXT-X-STREAM-INF", ignoreCase = true)) {
                pendingRank = DM_STREAM_NAME_REGEX.find(line)?.groupValues?.getOrNull(1)?.toIntOrNull()
                    ?: DM_STREAM_RES_REGEX.find(line)?.groupValues?.getOrNull(1)?.toIntOrNull()
                    ?: 0
                pendingBw = DM_STREAM_BW_REGEX.find(line)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
                expectingUrl = true
            } else if (line.startsWith("#")) {
                // Skip other directives
            } else if (expectingUrl) {
                val cleanUrl = line.substringBefore('#').trim()
                if (cleanUrl.startsWith("http://", ignoreCase = true) ||
                    cleanUrl.startsWith("https://", ignoreCase = true)
                ) {
                    variants.add(Variant(pendingRank, pendingBw, cleanUrl))
                }
                expectingUrl = false
            }
        }
        if (variants.isEmpty()) return null

        val preview = variants
            .filter { it.qualityRank in 1..480 }
            .maxByOrNull { it.qualityRank.toLong() * 100_000_000L + it.bandwidth }
            ?: variants.minByOrNull { it.bandwidth }
            ?: variants.first()

        val full = variants
            .filter { it.qualityRank in 1..720 }
            .maxByOrNull { it.qualityRank.toLong() * 100_000_000L + it.bandwidth }
            ?: variants.filter { it.qualityRank in 1..1080 }
                .maxByOrNull { it.qualityRank.toLong() * 100_000_000L + it.bandwidth }
            ?: variants.maxByOrNull { it.bandwidth }
            ?: preview

        return preview.url to full.url
    }

    private fun parseUrlExpiryMs(url: String, nowMs: Long): Long {
        val m = Regex("""[?&]Expires=(\d{9,12})""").find(url)
        val epochSec = m?.groupValues?.getOrNull(1)?.toLongOrNull()
        if (epochSec != null) {
            val safeExpiry = (epochSec * 1000L) - 5 * 60_000L
            if (safeExpiry > nowMs) return safeExpiry
        }
        return nowMs + DEFAULT_TTL_MS
    }
}
