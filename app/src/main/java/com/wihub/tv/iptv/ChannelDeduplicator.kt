package com.wihub.tv.iptv

import com.wihub.tv.data.RemoteRulesHolder
import java.text.Normalizer

/**
 * Globally deduplicates Brazilian IPTV channels across multiple merged M3U playlists
 * (Pluto TV, Samsung TV Plus, Free-TV, IPTV-com, IPTV-org, and custom playlists).
 *
 * Keeps ONE clean entry per broadcaster (best EPG + logo + display name) and stores all
 * additional distinct stream URLs inside [LiveChannel.backupUrls] along with per-URL
 * [LiveChannel.backupHeaders] for automatic failover.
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
        epgChannelIds: Set<String> = emptySet(),
        deadHosts: Set<String> = RemoteRulesHolder.get().deadIptvHosts.toSet()
    ): List<LiveChannel> {
        if (channels.isEmpty()) return emptyList()
        val effectiveDeadHosts = if (deadHosts.isEmpty()) setOf("otteravision.com") else deadHosts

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
            val ranked = bucket.sortedByDescending { scoreChannel(it, epgChannelIds, effectiveDeadHosts) }
            val winner = ranked.first()
            val bestTvgId = ranked.firstOrNull { it.tvgId.isNotBlank() && it.tvgId in epgChannelIds }?.tvgId
                ?: ranked.firstOrNull { it.tvgId.isNotBlank() }?.tvgId
                ?: winner.tvgId
            val bestLogo = ranked.firstOrNull { it.logoUrl.startsWith("http", ignoreCase = true) }?.logoUrl
                ?: winner.logoUrl
            val anyFav = ranked.any { it.isFavorite }

            val allUrls = LinkedHashSet<String>()
            val headersByUrl = LinkedHashMap<String, Map<String, String>>()
            ranked.forEach { c ->
                val mainUrl = c.streamUrl.trim()
                if (mainUrl.isNotBlank()) {
                    allUrls.add(mainUrl)
                    val mainHdrs = c.headersForUrl(mainUrl)
                    if (mainHdrs.isNotEmpty() && !headersByUrl.containsKey(mainUrl)) {
                        headersByUrl[mainUrl] = mainHdrs
                    }
                }
                c.backupUrls.forEach { u ->
                    val clean = u.trim()
                    if (clean.isNotBlank()) {
                        allUrls.add(clean)
                        val bHdrs = c.backupHeaders[clean] ?: c.httpHeaders
                        if (bHdrs.isNotEmpty() && !headersByUrl.containsKey(clean)) {
                            headersByUrl[clean] = bHdrs
                        }
                    }
                }
            }
            val orderedUrls = allUrls.sortedBy { if (isKnownDeadStreamHost(it, effectiveDeadHosts)) 1 else 0 }
            val primaryUrl = orderedUrls.firstOrNull() ?: winner.streamUrl
            val backups = orderedUrls.drop(1)
            val primaryHeaders = headersByUrl[primaryUrl] ?: emptyMap()
            val preservedBackupHeaders = LinkedHashMap<String, Map<String, String>>()
            orderedUrls.forEach { u ->
                val hdrs = headersByUrl[u]
                if (!hdrs.isNullOrEmpty()) {
                    preservedBackupHeaders[u] = hdrs
                }
            }

            winner.copy(
                name = cleanDisplayName(winner.name),
                tvgId = bestTvgId,
                logoUrl = bestLogo,
                streamUrl = primaryUrl,
                backupUrls = backups,
                isFavorite = anyFav,
                httpHeaders = primaryHeaders,
                backupHeaders = preservedBackupHeaders
            )
        }
    }

    fun isKnownDeadStreamHost(
        url: String,
        deadHosts: Set<String> = RemoteRulesHolder.get().deadIptvHosts.toSet()
    ): Boolean {
        val effective = if (deadHosts.isEmpty()) setOf("otteravision.com") else deadHosts
        val low = url.lowercase()
        return effective.any { host ->
            val clean = host.trim().lowercase()
            clean.isNotEmpty() && low.contains(clean)
        }
    }

    private fun scoreChannel(ch: LiveChannel, epgIds: Set<String>, deadHosts: Set<String>): Int {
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
        if (isKnownDeadStreamHost(ch.streamUrl, deadHosts)) {
            score -= 50
        }
        return score
    }
}
