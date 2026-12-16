package com.wihub.tv.catalog

import java.text.Normalizer

/**
 * Pure, JVM-testable search ranking, artwork/source quality filtering, and live
 * autocomplete suggestion builder for [com.wihub.tv.ui.SearchActivity].
 *
 * Solves the "Rick and Morty" noise problem:
 * - Streaming add-on hits (e.g. FenixFlix `busca_fenix`) are Tier 1: guaranteed
 *   playable sources, HD TMDB posters, and PT-BR metadata.
 * - Unverified catalog-only hits (e.g. Cinemeta) are strictly filtered to require
 *   valid poster artwork AND a real IMDb rating, eliminating unrated shorts, fan clips,
 *   and unmade IMDb entries that have broken covers and zero playable streams.
 * - Ranks movies and series together by textual relevance + source reliability + rating
 *   instead of blindly concatenating all movies before all series.
 */
object SearchResultRanker {

    private val DIACRITICS = Regex("\\p{InCombiningDiacriticalMarks}+")
    private val NON_ALNUM_SPACE = Regex("[^a-z0-9\\s]+")
    private val MULTI_SPACE = Regex("\\s+")

    internal fun normalizeText(raw: String): String {
        val decomposed = Normalizer.normalize(raw.trim().lowercase(), Normalizer.Form.NFD)
        val ascii = DIACRITICS.replace(decomposed, "")
        return MULTI_SPACE.replace(NON_ALNUM_SPACE.replace(ascii, " "), " ").trim()
    }

    private val STOP_WORDS = setOf("and", "e", "the", "of", "de", "da", "do", "das", "dos", "a", "o", "as", "os")

    private data class Candidate(
        val item: MediaItemSummary,
        val hasVerifiedSource: Boolean,
        val aliases: List<String> = emptyList()
    )

    fun rankAndFilter(
        query: String,
        verifiedSourceHits: List<MediaItemSummary>,
        catalogHits: List<MediaItemSummary>,
        limit: Int = 24
    ): List<MediaItemSummary> {
        val merged = LinkedHashMap<String, Candidate>()
        val titleKeyToMapKey = HashMap<String, String>()

        fun absorb(item: MediaItemSummary, verified: Boolean) {
            val cleanId = item.id.trim().lowercase()
            val titleKey = CatalogAggregator.normalizeTitleKey(item.name, item.type)
            val titleSlug = titleKey.substringAfter(":")
            val existingKey = when {
                cleanId.isNotEmpty() && merged.containsKey(cleanId) -> cleanId
                titleSlug.isNotEmpty() && titleKeyToMapKey.containsKey(titleKey) -> titleKeyToMapKey[titleKey]
                else -> null
            }

            if (existingKey != null) {
                val prev = merged[existingKey]!!
                val combinedItem = mergeCandidateItem(
                    existing = prev.item,
                    existingVerified = prev.hasVerifiedSource,
                    incoming = item,
                    incomingVerified = verified
                )
                merged[existingKey] = Candidate(
                    item = combinedItem,
                    hasVerifiedSource = prev.hasVerifiedSource || verified,
                    aliases = (prev.aliases + item.name).distinct()
                )
            } else {
                val mapKey = cleanId.ifEmpty { titleKey.ifEmpty { item.name.lowercase() } }
                merged[mapKey] = Candidate(
                    item = item,
                    hasVerifiedSource = verified,
                    aliases = listOf(item.name)
                )
                if (titleSlug.isNotEmpty()) {
                    titleKeyToMapKey[titleKey] = mapKey
                }
            }
        }

        verifiedSourceHits.forEach { absorb(it, verified = true) }
        catalogHits.forEach { absorb(it, verified = false) }

        val allCandidates = merged.values.toList()
        if (allCandidates.isEmpty()) return emptyList()

        val hasAnyVerified = allCandidates.any { it.hasVerifiedSource }

        // Strict quality pass: valid artwork + (verified playable source OR established IMDb title with rating)
        val strict = allCandidates.filter { c ->
            val hasPoster = c.item.posterUrl.isNotBlank()
            val hasAnyArt = hasPoster || c.item.backgroundUrl.isNotBlank()
            if (!hasAnyArt) return@filter false
            if (c.hasVerifiedSource) return@filter true

            val rating = c.item.numericImdbRating()
            val year = c.item.releaseYearInt()
            if (!hasPoster || rating <= 0.0) return@filter false
            if (hasAnyVerified && rating < 4.0 && year <= 0) return@filter false
            true
        }

        // Safe fallback: if strict pass eliminated everything (e.g. very niche query),
        // keep items that at least have a poster image.
        val pool = when {
            strict.isNotEmpty() -> strict
            else -> allCandidates.filter { it.item.posterUrl.isNotBlank() || it.item.backgroundUrl.isNotBlank() }
                .ifEmpty { allCandidates }
        }

        val normQuery = normalizeText(query)
        val queryTokens = normQuery.split(' ').filter { it.length >= 2 && it !in STOP_WORDS }

        return pool
            .sortedWith(
                compareByDescending<Candidate> { scoreCandidate(it, normQuery, queryTokens) }
                    .thenByDescending { it.hasVerifiedSource }
                    .thenByDescending { it.item.numericImdbRating() }
                    .thenByDescending { it.item.releaseYearInt() }
            )
            .map { it.item }
            .take(limit)
    }

    private fun mergeCandidateItem(
        existing: MediaItemSummary,
        existingVerified: Boolean,
        incoming: MediaItemSummary,
        incomingVerified: Boolean
    ): MediaItemSummary {
        // Prefer PT-BR title/poster/description from verified streaming source (e.g. FenixFlix)
        // while keeping IMDb rating, logo, backdrop, genres, and release info from whichever has it.
        val preferIncomingMeta = incomingVerified && !existingVerified
        val primary = if (preferIncomingMeta) incoming else existing
        val secondary = if (preferIncomingMeta) existing else incoming
        val keepId = if (primary.id.startsWith("tt", ignoreCase = true)) {
            primary.id
        } else {
            secondary.id.ifBlank { primary.id }
        }
        return primary.copy(
            id = keepId,
            name = primary.name.ifBlank { secondary.name },
            posterUrl = primary.posterUrl.ifBlank { secondary.posterUrl },
            backgroundUrl = primary.backgroundUrl.ifBlank { secondary.backgroundUrl },
            releaseInfo = primary.releaseInfo.ifBlank { secondary.releaseInfo },
            imdbRating = primary.imdbRating.ifBlank { secondary.imdbRating },
            description = primary.description.ifBlank { secondary.description },
            genres = primary.genres.ifEmpty { secondary.genres },
            logoUrl = primary.logoUrl.ifBlank { secondary.logoUrl },
            sourceManifestUrl = primary.sourceManifestUrl.ifBlank { secondary.sourceManifestUrl },
            releasedAt = ReleaseDateUtils.preferRicherDate(primary.releasedAt, secondary.releasedAt)
        )
    }

    private fun scoreCandidate(
        candidate: Candidate,
        normQuery: String,
        queryTokens: List<String>
    ): Int {
        val item = candidate.item
        var score = 0

        if (normQuery.isNotEmpty()) {
            val allNames = (listOf(item.name) + candidate.aliases).distinct()
            val bestTextScore = allNames.maxOfOrNull { title ->
                val normTitle = normalizeText(title)
                if (normTitle.isEmpty()) return@maxOfOrNull 0
                val base = when {
                    normTitle == normQuery -> 1000
                    normTitle.startsWith("$normQuery ") || normTitle.startsWith("$normQuery:") ||
                        normTitle.startsWith(normQuery) -> 720
                    normTitle.contains(normQuery) -> 480
                    queryTokens.isNotEmpty() && queryTokens.all { normTitle.contains(it) } -> 600
                    queryTokens.isNotEmpty() -> {
                        val matched = queryTokens.count { normTitle.contains(it) }
                        matched * 75
                    }
                    else -> 0
                }
                val extraChars = (normTitle.length - normQuery.length).coerceAtLeast(0)
                base - (extraChars * 2).coerceAtMost(80)
            } ?: 0
            score += bestTextScore
        }

        if (candidate.hasVerifiedSource) score += 420
        if (item.posterUrl.isNotBlank()) score += 120
        val rating = item.numericImdbRating()
        if (rating > 0.0) score += (rating * 25.0).toInt().coerceAtMost(250)
        if (item.releaseYearInt() > 0) score += 40
        if (item.isUpcoming()) score -= 60
        return score
    }

    /**
     * Builds deduplicated live autocomplete suggestion chips while typing.
     * Ranks prefix matches first, then substring matches, then token matches.
     */
    fun buildAutocompleteSuggestions(
        query: String,
        localTitles: List<String>,
        remoteTitles: List<String> = emptyList(),
        limit: Int = 8
    ): List<String> {
        val normQuery = normalizeText(query)
        if (normQuery.isEmpty()) return emptyList()
        val queryTokens = normQuery.split(' ').filter { it.length >= 2 }

        val seen = LinkedHashMap<String, String>()
        fun addTitle(raw: String) {
            val clean = raw.trim()
            if (clean.length < 2) return
            val norm = normalizeText(clean)
            if (norm.isEmpty()) return
            if (!seen.containsKey(norm)) {
                seen[norm] = clean
            }
        }
        remoteTitles.forEach { addTitle(it) }
        localTitles.forEach { addTitle(it) }

        return seen.entries
            .mapNotNull { (norm, display) ->
                val rank = when {
                    norm == normQuery -> 400
                    norm.startsWith(normQuery) -> 300
                    norm.contains(normQuery) -> 200
                    queryTokens.isNotEmpty() && queryTokens.all { norm.contains(it) } -> 140
                    queryTokens.isNotEmpty() && queryTokens.any { norm.contains(it) } -> 80
                    else -> 0
                }
                if (rank <= 0) null else Triple(rank, display.length, display)
            }
            .sortedWith(compareByDescending<Triple<Int, Int, String>> { it.first }.thenBy { it.second })
            .map { it.third }
            .take(limit)
    }
}
