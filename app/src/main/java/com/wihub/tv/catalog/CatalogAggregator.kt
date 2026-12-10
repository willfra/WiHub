package com.wihub.tv.catalog

import java.text.Normalizer
import java.util.Calendar

enum class MediaSortMode(val labelPt: String) {
    DEFAULT("Padrão"),
    IMDB_RATING("Melhor nota IMDb"),
    RECENT("Mais recentes");

    fun next(): MediaSortMode = when (this) {
        DEFAULT -> IMDB_RATING
        IMDB_RATING -> RECENT
        RECENT -> DEFAULT
    }
}

/**
 * Pure, unit-tested catalog aggregation utilities:
 * - Strict deduplication by IMDb/source ID and normalized title (removes [L], [D], (Dublado), years, etc.)
 * - True round-robin (1-by-1) interleaving across multiple sources
 * - IMDb rating / recent sorting
 * - Current-year releases ranking with PT-BR enrichment
 */
object CatalogAggregator {

    private val DIACRITICS = Regex("\\p{InCombiningDiacriticalMarks}+")
    private val BRACKET_TAGS = Regex("""\[[^\]]*]|\((?:dublado|legendado|dual|4k|hd|fhd|pt-?br|cam|19\d{2}|20\d{2})[^)]*\)""", RegexOption.IGNORE_CASE)
    private val TRAILING_YEAR = Regex("""\s+(19\d{2}|20\d{2})$""")
    private val NON_ALNUM = Regex("[^a-z0-9]+")

    fun normalizeTitleKey(title: String, type: String): String {
        val noTags = BRACKET_TAGS.replace(title, " ").trim()
        val noYear = TRAILING_YEAR.replace(noTags, "").trim()
        val decomposed = Normalizer.normalize(noYear.lowercase(), Normalizer.Form.NFD)
        val ascii = DIACRITICS.replace(decomposed, "")
        val slug = NON_ALNUM.replace(ascii, "").trim()
        return "${type.lowercase()}:$slug"
    }

    /**
     * Deduplicates within a single list by both item ID and normalized title+type.
     * When a duplicate is encountered, enriches the kept entry if the duplicate carries richer metadata.
     */
    fun deduplicate(items: List<MediaItemSummary>): List<MediaItemSummary> {
        val result = ArrayList<MediaItemSummary>(items.size)
        val idToIndex = HashMap<String, Int>()
        val titleToIndex = HashMap<String, Int>()

        for (item in items) {
            val cleanId = item.id.trim().lowercase()
            val titleKey = normalizeTitleKey(item.name, item.type)
            val existingIdx = idToIndex[cleanId] ?: if (titleKey.substringAfter(":").isNotEmpty()) titleToIndex[titleKey] else null

            if (existingIdx != null) {
                result[existingIdx] = mergeRicher(result[existingIdx], item)
            } else {
                val idx = result.size
                result.add(item)
                if (cleanId.isNotEmpty()) idToIndex[cleanId] = idx
                if (titleKey.substringAfter(":").isNotEmpty()) titleToIndex[titleKey] = idx
            }
        }
        return result
    }

    /**
     * Interleaves items 1-by-1 (round-robin) across all non-empty sources:
     * S0[0], S1[0], S2[0], S0[1], S1[1], S2[1]...
     * Deduplicates on the fly by ID and normalized title so no slot is wasted on duplicates.
     */
    fun interleaveRoundRobin(
        sources: List<List<MediaItemSummary>>,
        limit: Int = 24
    ): List<MediaItemSummary> {
        val active = sources.filter { it.isNotEmpty() }
        if (active.isEmpty()) return emptyList()

        val cursors = IntArray(active.size)
        val result = ArrayList<MediaItemSummary>(limit)
        val seenIds = HashSet<String>()
        val seenTitles = HashSet<String>()

        while (result.size < limit) {
            var progressed = false
            for (sIdx in active.indices) {
                val list = active[sIdx]
                var addedFromThisSource = false
                while (cursors[sIdx] < list.size && !addedFromThisSource) {
                    val candidate = list[cursors[sIdx]++]
                    val idKey = candidate.id.trim().lowercase()
                    val titleKey = normalizeTitleKey(candidate.name, candidate.type)
                    val titleSlug = titleKey.substringAfter(":")
                    val isDup = (idKey.isNotEmpty() && idKey in seenIds) ||
                        (titleSlug.isNotEmpty() && titleKey in seenTitles)
                    if (!isDup) {
                        if (idKey.isNotEmpty()) seenIds.add(idKey)
                        if (titleSlug.isNotEmpty()) seenTitles.add(titleKey)
                        result.add(candidate)
                        addedFromThisSource = true
                        progressed = true
                        if (result.size >= limit) return result
                    }
                }
            }
            if (!progressed) break
        }
        return result
    }

    /**
     * Enriches IMDb catalog items with Portuguese titles/descriptions/posters from PT-BR sources
     * whenever the same IMDb ID exists in [ptIndex], while preserving the IMDb rating and order.
     */
    fun enrichWithPortuguese(
        imdbItems: List<MediaItemSummary>,
        ptIndex: Map<String, MediaItemSummary>
    ): List<MediaItemSummary> {
        if (ptIndex.isEmpty()) return deduplicate(imdbItems)
        val enriched = imdbItems.map { item ->
            val pt = ptIndex[item.id.trim().lowercase()]
            if (pt != null) {
                item.copy(
                    name = pt.name.ifBlank { item.name },
                    description = pt.description.ifBlank { item.description },
                    posterUrl = pt.posterUrl.ifBlank { item.posterUrl },
                    backgroundUrl = item.backgroundUrl.ifBlank { pt.backgroundUrl },
                    imdbRating = item.imdbRating.ifBlank { pt.imdbRating },
                    releaseInfo = item.releaseInfo.ifBlank { pt.releaseInfo },
                    logoUrl = item.logoUrl.ifBlank { pt.logoUrl },
                    releasedAt = ReleaseDateUtils.preferRicherDate(item.releasedAt, pt.releasedAt)
                )
            } else {
                item
            }
        }
        return deduplicate(enriched)
    }

    /**
     * Splits a catalog list into `(released, upcoming)` while preserving original relative ordering.
     */
    fun partitionByRelease(
        items: List<MediaItemSummary>,
        nowMs: Long = System.currentTimeMillis()
    ): Pair<List<MediaItemSummary>, List<MediaItemSummary>> {
        val released = ArrayList<MediaItemSummary>(items.size)
        val upcoming = ArrayList<MediaItemSummary>()
        for (item in items) {
            if (item.isUpcoming(nowMs)) {
                upcoming.add(item)
            } else {
                released.add(item)
            }
        }
        return released to upcoming
    }

    /**
     * Builds the ranked "Lançamentos do ano" list from IMDb year + IMDb catalog sources,
     * excluding unreleased future titles, filtered to [targetYear] (with graceful fallback
     * to [targetYear - 1] if sparse), enriched with PT-BR metadata and sorted by IMDb rating descending.
     */
    fun buildYearReleases(
        imdbYearItems: List<MediaItemSummary>,
        imdbExtraItems: List<MediaItemSummary> = emptyList(),
        ptIndex: Map<String, MediaItemSummary> = emptyMap(),
        targetYear: Int = currentYear(),
        limit: Int = 20,
        nowMs: Long = System.currentTimeMillis()
    ): List<MediaItemSummary> {
        val combined = deduplicate(imdbYearItems + imdbExtraItems)
            .filter { !it.isUpcoming(nowMs) }
        val exactYear = combined.filter { it.releaseYearInt() == targetYear }
        val pool = if (exactYear.size >= 8) {
            exactYear
        } else {
            val recentTwo = combined.filter { it.releaseYearInt() >= targetYear - 1 }
            if (recentTwo.isNotEmpty()) recentTwo else combined
        }
        val enriched = enrichWithPortuguese(pool, ptIndex)
        return enriched.sortedWith(
            compareByDescending<MediaItemSummary> { it.releaseYearInt() == targetYear }
                .thenByDescending { it.numericImdbRating() }
                .thenByDescending { it.posterUrl.isNotBlank() }
        ).take(limit)
    }

    fun sortItems(items: List<MediaItemSummary>, mode: MediaSortMode): List<MediaItemSummary> {
        return when (mode) {
            MediaSortMode.DEFAULT -> items
            MediaSortMode.IMDB_RATING -> items.sortedWith(
                compareByDescending<MediaItemSummary> { it.numericImdbRating() }
                    .thenByDescending { it.releaseYearInt() }
            )
            MediaSortMode.RECENT -> items.sortedWith(
                compareByDescending<MediaItemSummary> { it.releaseYearInt() }
                    .thenByDescending { it.numericImdbRating() }
            )
        }
    }

    fun currentYear(): Int = Calendar.getInstance().get(Calendar.YEAR)

    private fun mergeRicher(primary: MediaItemSummary, secondary: MediaItemSummary): MediaItemSummary {
        // Prefer standard IMDb ID (tt...) over proprietary ID if one of them has it
        val keepPrimaryId = primary.id.startsWith("tt", ignoreCase = true) || !secondary.id.startsWith("tt", ignoreCase = true)
        val base = if (keepPrimaryId) primary else secondary
        val other = if (keepPrimaryId) secondary else primary
        return base.copy(
            name = cleanDisplayTitle(base.name).ifBlank { cleanDisplayTitle(other.name) },
            posterUrl = base.posterUrl.ifBlank { other.posterUrl },
            backgroundUrl = base.backgroundUrl.ifBlank { other.backgroundUrl },
            releaseInfo = base.releaseInfo.ifBlank { other.releaseInfo },
            imdbRating = base.imdbRating.ifBlank { other.imdbRating },
            description = base.description.ifBlank { other.description },
            genres = base.genres.ifEmpty { other.genres },
            logoUrl = base.logoUrl.ifBlank { other.logoUrl },
            sourceManifestUrl = base.sourceManifestUrl.ifBlank { other.sourceManifestUrl },
            releasedAt = ReleaseDateUtils.preferRicherDate(base.releasedAt, other.releasedAt)
        )
    }

    private fun cleanDisplayTitle(raw: String): String {
        return BRACKET_TAGS.replace(raw, "").trim().replace(Regex("\\s{2,}"), " ")
    }
}
