package com.wihub.tv.catalog

data class MediaItemSummary(
    val id: String,
    val type: String, // "movie" or "series"
    val name: String,
    val posterUrl: String,
    val backgroundUrl: String,
    val releaseInfo: String,
    val imdbRating: String,
    val description: String,
    val genres: List<String> = emptyList(),
    val logoUrl: String = "",
    val sourceManifestUrl: String = "",
    val releasedAt: String = ""
) {
    fun bestBackdrop(): String {
        if (backgroundUrl.isNotBlank()) return backgroundUrl
        val imdbId = id.substringBefore(":").trim()
        if (imdbId.startsWith("tt", ignoreCase = true) && imdbId.length >= 7) {
            return "https://images.metahub.space/background/medium/$imdbId/img"
        }
        return posterUrl
    }

    fun fallbackPosterUrl(): String? {
        val imdbId = id.substringBefore(":").trim()
        return if (imdbId.startsWith("tt", ignoreCase = true) && imdbId.length > 2) {
            "https://images.metahub.space/poster/medium/$imdbId/img"
        } else {
            null
        }
    }

    fun fallbackPoster(): String = posterUrl
    fun typeLabelPt(): String = if (type == "series") "Série" else "Filme"

    fun numericImdbRating(): Double {
        return imdbRating.trim().replace(',', '.').toDoubleOrNull() ?: -1.0
    }

    fun releaseYearInt(): Int {
        val parsed = ReleaseDateUtils.parseReleaseDate(releasedAt, releaseInfo)
        if (parsed != null) return parsed.year
        val m = YEAR_REGEX.find(releaseInfo) ?: return 0
        return m.value.toIntOrNull() ?: 0
    }

    fun isUpcoming(nowMs: Long = System.currentTimeMillis()): Boolean =
        ReleaseDateUtils.isUpcoming(releasedAt, releaseInfo, nowMs)

    fun upcomingBadgeText(nowMs: Long = System.currentTimeMillis()): String =
        ReleaseDateUtils.formatPosterBadge(releasedAt, releaseInfo, nowMs)

    fun upcomingCountdownText(nowMs: Long = System.currentTimeMillis()): String =
        ReleaseDateUtils.formatDetailCountdown(releasedAt, releaseInfo, nowMs)

    companion object {
        private val YEAR_REGEX = Regex("""(19\d{2}|20\d{2})""")
    }
}

data class EpisodeItem(
    val id: String, // e.g., tt0944947:1:1
    val season: Int,
    val episode: Int,
    val title: String,
    val thumbnailUrl: String,
    val overview: String,
    val releasedAt: String = ""
) {
    fun isUpcoming(nowMs: Long = System.currentTimeMillis()): Boolean =
        releasedAt.isNotBlank() && ReleaseDateUtils.isUpcoming(releasedAt, "", nowMs)
}

data class MediaDetails(
    val summary: MediaItemSummary,
    val episodes: List<EpisodeItem>
)

data class ExternalSubtitle(
    val id: String,
    val lang: String,
    val label: String,
    val url: String
)

enum class StreamAudioProfile(val labelPt: String) {
    DUBLADO("Português (Dublado)"),
    DUAL_AUDIO("Dual Áudio (PT-BR / Original)"),
    LEGENDADO("Original (Legendado)"),
    UNKNOWN("Padrão")
}

data class ResolvedStream(
    val addonName: String,
    val title: String,
    val directHttpUrl: String?, // non-null if playable natively in Media3
    val infoHash: String?,      // non-null if P2P/torrent (not playable via HTTP)
    val httpHeaders: Map<String, String> = emptyMap()
) {
    val isDirectHttp: Boolean
        get() = !directHttpUrl.isNullOrBlank() &&
            (directHttpUrl.startsWith("http://", ignoreCase = true) ||
                directHttpUrl.startsWith("https://", ignoreCase = true))

    val isCam: Boolean
        get() = isCamLabel(title)

    val is4k: Boolean
        get() = is4kLabel(title)

    val audioProfile: StreamAudioProfile
        get() = detectAudioProfile(title)

    companion object {
        private val CAM_REGEX = Regex(
            """(?i)(^|[\s\[\(\-_•·|/:])(hd-?cam|cam-?rip|cam|hd-?ts|telesync|telecine|ts|tc|cinema|c[aâ]mera)($|[\s\]\)\-_•·|/:])"""
        )
        private val UHD_4K_REGEX = Regex(
            """(?i)(^|[\s\[\(\-_•·|/:])(4k|2160p|uhd)($|[\s\]\)\-_•·|/:])"""
        )
        private val DTS_REGEX = Regex(
            """(?i)(^|[\s\[\(\-_•·|/:.])dts(-?hd|:?x)?($|[\s\]\)\-_•·|/:.])"""
        )
        private val TRUEHD_REGEX = Regex(
            """(?i)(^|[\s\[\(\-_•·|/:.])true-?hd($|[\s\]\)\-_•·|/:.])"""
        )

        fun isCamLabel(label: String): Boolean = CAM_REGEX.containsMatchIn(label)
        fun is4kLabel(label: String): Boolean = UHD_4K_REGEX.containsMatchIn(label)
        fun isDtsLabel(label: String): Boolean = DTS_REGEX.containsMatchIn(label)
        fun isTrueHdLabel(label: String): Boolean = TRUEHD_REGEX.containsMatchIn(label)

        fun detectAudioProfile(label: String): StreamAudioProfile {
            val low = label.lowercase()
            return when {
                low.contains("dual") || low.contains("multi") -> StreamAudioProfile.DUAL_AUDIO
                low.contains("leg") || low.contains("sub") -> StreamAudioProfile.LEGENDADO
                low.contains("dub") || low.contains("pt-br") || low.contains("ptbr") || low.contains("nacional") ->
                    StreamAudioProfile.DUBLADO
                else -> StreamAudioProfile.UNKNOWN
            }
        }

        private fun extractServerTokens(label: String): Set<String> {
            return label.lowercase()
                .split(Regex("""[\s·•|/:\-\[\]()]+"""))
                .map { it.trim() }
                .filter { it.length >= 3 && it !in setOf("hd", "fhd", "uhd", "full", "dub", "dublado", "leg", "legendado", "pt", "br", "dual", "audio", "áudio", "mp4", "mkv", "hls") }
                .toSet()
        }

        /**
         * Identifies the upstream mirror/host key from FenixFlix/add-on titles
         * (e.g. "crown", "zeus", "farah", "hollymovies", "badger", "fenixhub") OR falls back
         * to the real normalized hostname of [directHttpUrl] so ANY new mirror can be
         * tracked, demoted locally or mitigated via remoteRules.
         */
        fun extractServerKey(label: String, directHttpUrl: String? = null): String {
            val low = label.lowercase()
            val known = listOf(
                "crown", "zeus", "farah", "badger", "hypex", "hollymovies", "fenixhub",
                "viper", "aurora", "atlas", "titan", "phoenix"
            )
            val fromLabel = known.firstOrNull { low.contains(it) }
            if (fromLabel != null) return fromLabel
            return extractHostname(directHttpUrl)
        }

        fun extractHostname(url: String?): String {
            val trimmed = url?.trim().orEmpty()
            if (trimmed.isEmpty()) return ""
            return runCatching {
                java.net.URI(trimmed).host?.lowercase()?.trim()?.removePrefix("[")?.removeSuffix("]").orEmpty()
            }.getOrDefault("")
        }

        private fun matchesHostRule(
            stream: ResolvedStream,
            rules: Set<String>
        ): Boolean {
            if (rules.isEmpty()) return false
            val srvKey = extractServerKey(stream.title, stream.directHttpUrl)
            if (srvKey.isNotEmpty() && srvKey in rules) return true
            val host = extractHostname(stream.directHttpUrl)
            if (host.isEmpty()) return false
            if (host in rules) return true
            return rules.any { rule -> rule.contains('.') && host.endsWith(".$rule") }
        }

        /**
         * Orders playable HTTP streams keeping non-CAM streams first, filtering [blockedStreamHosts],
         * demoting mirrors that failed in this session ([failedServerKeys]) or were remotely demoted
         * ([demotedStreamHosts]), and demoting streams whose video/audio codecs exceed device capabilities
         * ([supports4k], [supportsDts], [supportsTrueHd]) below compatible 1080p/720p streams.
         */
        fun prioritizeStreams(
            streams: List<ResolvedStream>,
            preferredUrl: String? = null,
            preferredProfile: StreamAudioProfile? = null,
            preferredTitleHint: String? = null,
            failedServerKeys: Set<String> = emptySet(),
            supports4k: Boolean = true,
            supportsDts: Boolean = true,
            supportsTrueHd: Boolean = true,
            demotedStreamHosts: Set<String> = emptySet(),
            blockedStreamHosts: Set<String> = emptySet()
        ): List<ResolvedStream> {
            val direct = streams.filter { s ->
                s.isDirectHttp && (
                    (!preferredUrl.isNullOrBlank() && s.directHttpUrl == preferredUrl) ||
                        !matchesHostRule(s, blockedStreamHosts)
                    )
            }
            val unique = LinkedHashMap<String, ResolvedStream>()
            direct.forEach { s ->
                val key = s.directHttpUrl ?: return@forEach
                val existing = unique[key]
                if (existing == null || (existing.httpHeaders.isEmpty() && s.httpHeaders.isNotEmpty())) {
                    unique[key] = s
                }
            }
            val list = unique.values.toList()
            val hintClean = preferredTitleHint?.trim().orEmpty()
            val hintProfile = if (hintClean.isNotBlank()) detectAudioProfile(hintClean) else StreamAudioProfile.UNKNOWN
            val hintTokens = if (hintClean.isNotBlank()) extractServerTokens(hintClean) else emptySet()
            val combinedDemoted = if (demotedStreamHosts.isEmpty()) {
                failedServerKeys
            } else {
                failedServerKeys + demotedStreamHosts
            }

            return list.sortedWith(
                compareBy<ResolvedStream> { s ->
                    // Explicit user selection always stays #1; otherwise push broken/demoted mirrors last
                    if (!preferredUrl.isNullOrBlank() && s.directHttpUrl == preferredUrl) {
                        0
                    } else if (matchesHostRule(s, combinedDemoted)) {
                        2
                    } else {
                        1
                    }
                }.thenBy { s ->
                    val incompatible = (s.is4k && !supports4k) ||
                        (isDtsLabel(s.title) && !supportsDts) ||
                        (isTrueHdLabel(s.title) && !supportsTrueHd)
                    when {
                        s.isCam -> 2
                        incompatible -> 1
                        else -> 0
                    }
                }.thenBy { s ->
                    when {
                        !preferredUrl.isNullOrBlank() && s.directHttpUrl == preferredUrl -> 0
                        preferredProfile != null && s.audioProfile == preferredProfile -> 0
                        preferredProfile != null && s.audioProfile == StreamAudioProfile.DUAL_AUDIO -> 1
                        hintClean.isNotBlank() && s.title.equals(hintClean, ignoreCase = true) -> 1
                        hintTokens.isNotEmpty() &&
                            extractServerTokens(s.title).intersect(hintTokens).isNotEmpty() &&
                            (hintProfile == StreamAudioProfile.UNKNOWN || s.audioProfile == hintProfile) -> 2
                        hintProfile != StreamAudioProfile.UNKNOWN && s.audioProfile == hintProfile -> 3
                        else -> 4
                    }
                }
            )
        }
    }
}

enum class MissingSourceReason(val wireValue: String) {
    ZERO_SOURCES("zero_sources"),
    TORRENT_ONLY("torrent_only"),
    CAM_ONLY("cam_only"),
    NO_DIGITAL_YET("no_digital_yet"),
    ADDON_TIMEOUT("addon_timeout"),
    ALL_SOURCES_FAILED("all_sources_failed");

    companion object {
        /**
         * Pure classifier distinguishing the 6 root causes of missing/unplayable streams.
         */
        fun classify(
            playableHttpStreams: List<ResolvedStream>,
            torrentOnlyCount: Int,
            hadTimeout: Boolean,
            theatricalStatus: TheatricalStatus,
            allSourcesFailedInPlayer: Boolean = false
        ): MissingSourceReason? {
            if (allSourcesFailedInPlayer) return ALL_SOURCES_FAILED
            if (playableHttpStreams.isNotEmpty()) {
                return if (theatricalStatus == TheatricalStatus.CAM_ONLY || playableHttpStreams.all { it.isCam }) {
                    CAM_ONLY
                } else {
                    null
                }
            }
            return when {
                theatricalStatus == TheatricalStatus.NO_DIGITAL_YET -> NO_DIGITAL_YET
                torrentOnlyCount > 0 -> TORRENT_ONLY
                hadTimeout -> ADDON_TIMEOUT
                else -> ZERO_SOURCES
            }
        }
    }
}
