package com.wihub.tv.iptv

import java.text.Normalizer

/**
 * Globally deduplicates Brazilian IPTV channels across multiple merged M3U playlists
 * (Pluto TV, Samsung TV Plus, Free-TV, IPTV-com, IPTV-org, and custom playlists).
 *
 * Keeps ONE clean entry per broadcaster (best EPG + logo + display name) and stores all
 * additional distinct stream URLs inside [LiveChannel.backupUrls] for automatic failover.
 */
object ChannelDeduplicator {

    private val DIACRITICS = Regex("\\p{InCombiningDiacriticalMarks}+")
    private val BRACKET_FLAGS = Regex("""\[[^\]]*]|\([^)]*\)""")
    private val SPECIAL_MARKS = Regex("""[ⓎⓇ™®©|•·]""")
    private val NOISE_TOKENS = Regex("""\b(fhd|uhd|hd|sd|4k|1080p|720p|480p|brasil|brazil|br|pt-?br|online|ao vivo|live)\b""", RegexOption.IGNORE_CASE)
    private val NON_ALNUM = Regex("[^a-z0-9]+")

    fun normalizeChannelKey(name: String): String {
        val noBrackets = BRACKET_FLAGS.replace(name, " ")
        val noMarks = SPECIAL_MARKS.replace(noBrackets, " ")
        val decomposed = Normalizer.normalize(noMarks.lowercase(), Normalizer.Form.NFD)
        val ascii = DIACRITICS.replace(decomposed, "")
        val withoutNoise = NOISE_TOKENS.replace(ascii, " ")
        val slug = NON_ALNUM.replace(withoutNoise, "").trim()
        return slug.ifEmpty { NON_ALNUM.replace(ascii, "").trim() }
    }

    fun cleanDisplayName(name: String): String {
        return BRACKET_FLAGS.replace(name, "")
            .replace("Ⓨ", "")
            .replace(Regex("\\s{2,}"), " ")
            .trim()
            .ifEmpty { name.trim() }
    }

    fun mergeAndDeduplicate(
        channels: List<LiveChannel>,
        epgChannelIds: Set<String> = emptySet()
    ): List<LiveChannel> {
        if (channels.isEmpty()) return emptyList()

        // Group duplicates by normalized name key (or exact non-blank tvgId matching an existing group)
        val groups = ArrayList<MutableList<LiveChannel>>()
        val nameKeyToGroup = HashMap<String, Int>()
        val tvgIdToGroup = HashMap<String, Int>()

        for (ch in channels) {
            val nameKey = normalizeChannelKey(ch.name)
            val tvgKey = ch.tvgId.trim().lowercase()

            val existingIdx = (tvgKey.takeIf { it.isNotEmpty() }?.let { tvgIdToGroup[it] })
                ?: (nameKey.takeIf { it.isNotEmpty() }?.let { nameKeyToGroup[it] })

            if (existingIdx != null) {
                groups[existingIdx].add(ch)
                if (tvgKey.isNotEmpty()) tvgIdToGroup.putIfAbsent(tvgKey, existingIdx)
                if (nameKey.isNotEmpty()) nameKeyToGroup.putIfAbsent(nameKey, existingIdx)
            } else {
                val idx = groups.size
                groups.add(mutableListOf(ch))
                if (tvgKey.isNotEmpty()) tvgIdToGroup[tvgKey] = idx
                if (nameKey.isNotEmpty()) nameKeyToGroup[nameKey] = idx
            }
        }

        return groups.map { bucket ->
            val ranked = bucket.sortedByDescending { scoreChannel(it, epgChannelIds) }
            val winner = ranked.first()
            val bestTvgId = ranked.firstOrNull { it.tvgId.isNotBlank() && it.tvgId in epgChannelIds }?.tvgId
                ?: ranked.firstOrNull { it.tvgId.isNotBlank() }?.tvgId
                ?: winner.tvgId
            val bestLogo = ranked.firstOrNull { it.logoUrl.startsWith("http", ignoreCase = true) }?.logoUrl
                ?: winner.logoUrl
            val anyFav = ranked.any { it.isFavorite }

            val allUrls = LinkedHashSet<String>()
            val headersByUrl = HashMap<String, Map<String, String>>()
            ranked.forEach { c ->
                val mainUrl = c.streamUrl.trim()
                if (mainUrl.isNotBlank()) {
                    allUrls.add(mainUrl)
                    if (c.httpHeaders.isNotEmpty() && !headersByUrl.containsKey(mainUrl)) {
                        headersByUrl[mainUrl] = c.httpHeaders
                    }
                }
                c.backupUrls.forEach { u ->
                    val clean = u.trim()
                    if (clean.isNotBlank()) {
                        allUrls.add(clean)
                        if (c.httpHeaders.isNotEmpty() && !headersByUrl.containsKey(clean)) {
                            headersByUrl[clean] = c.httpHeaders
                        }
                    }
                }
            }
            val orderedUrls = allUrls.sortedBy { if (isKnownDeadStreamHost(it)) 1 else 0 }
            val primaryUrl = orderedUrls.firstOrNull() ?: winner.streamUrl
            val backups = orderedUrls.drop(1)
            val primaryHeaders = headersByUrl[primaryUrl] ?: winner.httpHeaders

            winner.copy(
                name = cleanDisplayName(winner.name),
                tvgId = bestTvgId,
                logoUrl = bestLogo,
                streamUrl = primaryUrl,
                backupUrls = backups,
                isFavorite = anyFav,
                httpHeaders = primaryHeaders
            )
        }
    }

    fun isKnownDeadStreamHost(url: String): Boolean {
        return url.contains("otteravision.com", ignoreCase = true)
    }

    private fun scoreChannel(ch: LiveChannel, epgIds: Set<String>): Int {
        var score = 0
        if (ch.tvgId.isNotBlank() && ch.tvgId in epgIds) score += 100
        if (ch.logoUrl.startsWith("http", ignoreCase = true)) score += 40
        if (!ch.name.contains("geo-blocked", ignoreCase = true) && !ch.name.contains("not 24/7", ignoreCase = true)) {
            score += 15
        }
        val pl = ch.playlistName.lowercase()
        score += when {
            pl.contains("pluto") -> 25
            pl.contains("samsung") -> 22
            pl.contains("free-tv") -> 18
            pl.contains("iptv-com") -> 14
            pl.contains("iptv-org") -> 10
            else -> 20 // user custom playlist
        }
        if (isKnownDeadStreamHost(ch.streamUrl)) {
            score -= 50
        }
        return score
    }
}
