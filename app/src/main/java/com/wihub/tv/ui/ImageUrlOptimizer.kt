package com.wihub.tv.ui

import kotlin.math.roundToInt

/**
 * Pure image URL downscaler & density-aware sizing helpers for low-RAM TV devices.
 */
object ImageUrlOptimizer {

    private val TMDB_POSTER_LARGE_REGEX = Regex(
        """(https?://image\.tmdb\.org/t/p/)(original|w1280|w780|w600_and_h900_bestv2|w500)(/)""",
        RegexOption.IGNORE_CASE
    )
    private val TMDB_BACKDROP_ORIG_REGEX = Regex(
        """(https?://image\.tmdb\.org/t/p/)(original|w1920_and_h\d+_[a-z0-9_]+|w600_and_h900_bestv2)(/)""",
        RegexOption.IGNORE_CASE
    )
    private val METAHUB_POSTER_LARGE_REGEX = Regex("""(https?://images\.metahub\.space/poster/)large(/)""", RegexOption.IGNORE_CASE)
    private val METAHUB_BG_LARGE_REGEX = Regex("""(https?://images\.metahub\.space/background/)large(/)""", RegexOption.IGNORE_CASE)
    private val AMAZON_V1_REGEX = Regex(
        """(https?://[^/\s]*media-amazon\.com/images/[^\s?#]+?)\.?_V1_[^/?#]*\.(jpe?g|png|webp)""",
        RegexOption.IGNORE_CASE
    )

    fun optimizePosterUrl(url: String): String {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return ""
        return trimmed
            .replace(TMDB_POSTER_LARGE_REGEX, "$1w342$3")
            .replace(METAHUB_POSTER_LARGE_REGEX, "$1medium$2")
            .replace(AMAZON_V1_REGEX, "$1._V1_QL75_UX342_.jpg")
    }

    fun optimizeBackdropUrl(url: String): String {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return ""
        return trimmed
            .replace(TMDB_BACKDROP_ORIG_REGEX, "$1w1280$3")
            .replace(METAHUB_BG_LARGE_REGEX, "$1medium$2")
            .replace(AMAZON_V1_REGEX, "$1._V1_QL80_UX1280_.jpg")
    }

    fun dpSizePx(density: Float, dpW: Int, dpH: Int, maxW: Int, maxH: Int): Pair<Int, Int> {
        val safeDensity = density.coerceAtLeast(1f)
        val w = (dpW * safeDensity).roundToInt().coerceIn(dpW, maxW)
        val h = (dpH * safeDensity).roundToInt().coerceIn(dpH, maxH)
        return w to h
    }
}
