package com.wihub.tv.catalog

import com.wihub.tv.network.NetworkModule
import com.wihub.tv.network.NetworkModule.awaitString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.time.ZoneId

/**
 * Fetches upcoming movies and series from IMDb GraphQL (`comingSoon`) using the same public
 * keyless endpoint already used by [TrailerRepository].
 *
 * Results carry standard IMDb IDs (`tt...`) so [CatalogCacheManager] seamlessly translates titles,
 * synopses, and artwork to PT-BR via FenixFlix `/meta`, while [TrailerRepository] resolves official
 * trailers for inline focus previews.
 */
object UpcomingCatalogClient {

    private const val IMDB_GRAPHQL_URL = "https://api.graphql.imdb.com/"
    private const val BROWSER_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    private const val WINDOW_DAYS_AHEAD = 240L
    private const val REQUEST_TIMEOUT_MS = 10_000L

    private val COMING_SOON_QUERY = """
        query(${'$'}type: ComingSoonType!, ${'$'}from: Date!, ${'$'}to: Date!) {
          comingSoon(
            first: 45,
            comingSoonType: ${'$'}type,
            regionOverride: "US",
            releasingOnOrAfter: ${'$'}from,
            releasingOnOrBefore: ${'$'}to
          ) {
            edges {
              node {
                id
                titleText { text }
                releaseYear { year }
                releaseDate { year month day }
                meterRanking { currentRank }
                primaryImage { url }
                plot { plotText { plainText } }
                titleGenres { genres { genre { text } } }
              }
            }
          }
        }
    """.trimIndent()

    suspend fun fetchUpcoming(
        type: String, // "movie" or "series"
        limit: Int = 18,
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault()
    ): List<MediaItemSummary> = withContext(Dispatchers.IO) {
        val today = ReleaseDateUtils.todayDate(nowMs, zone)
        val fromStr = today.plusDays(1).toString()
        val toStr = today.plusDays(WINDOW_DAYS_AHEAD).toString()
        val gqlType = if (type.equals("series", ignoreCase = true)) "TV" else "MOVIE"

        val payload = JSONObject().apply {
            put("query", COMING_SOON_QUERY)
            put(
                "variables",
                JSONObject().apply {
                    put("type", gqlType)
                    put("from", fromStr)
                    put("to", toStr)
                }
            )
        }.toString()

        val req = Request.Builder()
            .url(IMDB_GRAPHQL_URL)
            .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .header("User-Agent", BROWSER_USER_AGENT)
            .header("Origin", "https://www.imdb.com")
            .header("Referer", "https://www.imdb.com/")
            .header("x-imdb-client-name", "imdb-web-next")
            .build()

        val body = withTimeoutOrNull(REQUEST_TIMEOUT_MS) {
            NetworkModule.stremioClient.awaitString(req, logTag = "WiHubUpcoming")
        } ?: return@withContext emptyList()

        parseComingSoonJson(body, type = type, limit = limit, nowMs = nowMs, zone = zone)
    }

    /**
     * Pure JVM parser for IMDb `comingSoon` GraphQL response:
     * - Strictly keeps only titles whose global release date is in the future (filters re-releases)
     * - Requires a valid poster URL so shelves stay visually clean on TV
     * - Ranks by IMDb popularity (`meterRanking.currentRank`) with chronological tie-breaking
     */
    fun parseComingSoonJson(
        raw: String,
        type: String,
        limit: Int = 18,
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault()
    ): List<MediaItemSummary> {
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyList()
        val edges = root.optJSONObject("data")
            ?.optJSONObject("comingSoon")
            ?.optJSONArray("edges") ?: return emptyList()

        data class RankedCandidate(
            val item: MediaItemSummary,
            val rank: Int,
            val epochDay: Long
        )

        val mediaType = if (type.equals("series", ignoreCase = true)) "series" else "movie"
        val candidates = ArrayList<RankedCandidate>(edges.length())

        for (i in 0 until edges.length()) {
            val node = edges.optJSONObject(i)?.optJSONObject("node") ?: continue
            val id = node.optString("id", "").trim()
            val title = node.optJSONObject("titleText")?.optString("text", "")?.trim().orEmpty()
            if (!id.startsWith("tt", ignoreCase = true) || title.isEmpty()) continue

            val poster = node.optJSONObject("primaryImage")?.optString("url", "")?.trim().orEmpty()
            if (poster.isEmpty()) continue

            val rd = node.optJSONObject("releaseDate")
            val rYear = rd?.optInt("year", 0)?.takeIf { it > 0 }
                ?: node.optJSONObject("releaseYear")?.optInt("year", 0)?.takeIf { it > 0 }
                ?: 0
            val rMonth = rd?.optInt("month", 0)?.takeIf { it in 1..12 }
            val rDay = rd?.optInt("day", 0)?.takeIf { it in 1..31 }

            val releasedAt = when {
                rYear > 0 && rMonth != null && rDay != null ->
                    String.format("%04d-%02d-%02d", rYear, rMonth, rDay)
                rYear > 0 && rMonth != null ->
                    String.format("%04d-%02d", rYear, rMonth)
                else -> ""
            }
            val releaseInfo = if (rYear > 0) rYear.toString() else ""

            if (!ReleaseDateUtils.isUpcoming(releasedAt, releaseInfo, nowMs, zone)) {
                continue
            }

            val genres = mutableListOf<String>()
            node.optJSONObject("titleGenres")?.optJSONArray("genres")?.let { arr ->
                for (g in 0 until arr.length()) {
                    val text = arr.optJSONObject(g)
                        ?.optJSONObject("genre")
                        ?.optString("text", "")
                        ?.trim()
                        .orEmpty()
                    if (text.isNotEmpty()) {
                        genres.add(StremioAddonClient.translateGenrePt(text))
                    }
                }
            }

            val plot = node.optJSONObject("plot")
                ?.optJSONObject("plotText")
                ?.optString("plainText", "")
                ?.trim()
                .orEmpty()

            val rank = node.optJSONObject("meterRanking")
                ?.optInt("currentRank", Int.MAX_VALUE)
                ?.takeIf { it > 0 }
                ?: Int.MAX_VALUE

            val summary = MediaItemSummary(
                id = id,
                type = mediaType,
                name = title,
                posterUrl = poster,
                backgroundUrl = "",
                releaseInfo = releaseInfo,
                imdbRating = "",
                description = plot,
                genres = genres,
                logoUrl = "",
                sourceManifestUrl = StremioAddonClient.CINEMETA_MANIFEST,
                releasedAt = releasedAt
            )
            candidates.add(
                RankedCandidate(
                    item = summary,
                    rank = rank,
                    epochDay = ReleaseDateUtils.upcomingSortEpochDay(releasedAt, releaseInfo)
                )
            )
        }

        val sorted = candidates.sortedWith(
            compareBy<RankedCandidate> { it.rank == Int.MAX_VALUE }
                .thenBy { it.rank }
                .thenBy { it.epochDay }
        ).map { it.item }

        return CatalogAggregator.deduplicate(sorted).take(limit)
    }
}
