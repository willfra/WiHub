package com.wihub.tv.player

/**
 * Pure playback policy for credits detection, completion thresholds, and next-episode prompt
 * timing across movies and series. Kept Android-free so every rule is unit-tested on the JVM.
 */
object PlaybackCreditsPolicy {

    private const val ONE_MINUTE_MS = 60_000L
    private const val LONG_MOVIE_DURATION_MS = 75L * ONE_MINUTE_MS
    private const val LONG_SERIES_DURATION_MS = 25L * ONE_MINUTE_MS
    private const val LONG_EPISODE_PROMPT_THRESHOLD_MS = 45L * ONE_MINUTE_MS

    private const val MAX_SERIES_CREDITS_REMAINING_MS = 5L * ONE_MINUTE_MS
    private const val MAX_MOVIE_CREDITS_REMAINING_MS = 15L * ONE_MINUTE_MS
    private const val MAX_NEXT_EPISODE_PROMPT_FROM_CREDITS_MS = 180_000L
    private const val MIN_NEXT_EPISODE_PROMPT_MS = 15_000L

    private const val FALLBACK_LONG_EPISODE_PROMPT_MS = 45_000L
    private const val FALLBACK_SHORT_EPISODE_PROMPT_MS = 30_000L

    private const val MOVIE_LONG_REMAINING_FALLBACK_MS = 8L * ONE_MINUTE_MS
    private const val SERIES_LONG_REMAINING_FALLBACK_MS = 60_000L
    private const val SERIES_SHORT_REMAINING_FALLBACK_MS = 35_000L

    /**
     * Validates an external credits start timestamp against the actual media duration so
     * mismatched cuts (e.g., extended/director's cut or bad crowdsourced segments) are ignored.
     *
     * - Series: must fall within [80%, 99%] of duration and have <= 5 min remaining.
     * - Movies: must fall within [82%, 99%] of duration and have <= 15 min remaining.
     */
    fun sanitizeCreditsStartMs(
        mediaType: String,
        durationMs: Long,
        rawStartMs: Long?
    ): Long? {
        if (durationMs <= 0L || rawStartMs == null || rawStartMs <= 0L || rawStartMs >= durationMs) {
            return null
        }
        val remainingMs = durationMs - rawStartMs
        val ratio = rawStartMs.toDouble() / durationMs.toDouble()
        val isSeries = mediaType.equals("series", ignoreCase = true)
        val minRatio = if (isSeries) 0.80 else 0.82
        val maxRatio = 0.99
        val maxRemainingMs = if (isSeries) MAX_SERIES_CREDITS_REMAINING_MS else MAX_MOVIE_CREDITS_REMAINING_MS
        if (ratio < minRatio || ratio > maxRatio || remainingMs > maxRemainingMs) {
            return null
        }
        return rawStartMs
    }

    /**
     * Computes how many milliseconds before the end of an episode the "Próximo episódio" card
     * should appear.
     *
     * - If a valid [creditsStartMs] is available and remaining <= 180s, uses `durationMs - creditsStartMs`
     *   clamped to at least 15s.
     * - Otherwise falls back to 45s for episodes >= 45 min and 30s for shorter episodes (never 25s).
     */
    fun resolveNextEpisodePromptMs(durationMs: Long, creditsStartMs: Long?): Long {
        val validCredits = sanitizeCreditsStartMs("series", durationMs, creditsStartMs)
        if (validCredits != null) {
            val remainingMs = (durationMs - validCredits).coerceAtLeast(0L)
            if (remainingMs <= MAX_NEXT_EPISODE_PROMPT_FROM_CREDITS_MS) {
                return remainingMs.coerceAtLeast(MIN_NEXT_EPISODE_PROMPT_MS)
            }
        }
        return if (durationMs >= LONG_EPISODE_PROMPT_THRESHOLD_MS) {
            FALLBACK_LONG_EPISODE_PROMPT_MS
        } else {
            FALLBACK_SHORT_EPISODE_PROMPT_MS
        }
    }

    /**
     * Determines whether playback has reached the credits or completion threshold for a movie or
     * series episode.
     */
    fun isReachedCreditsOrCompleted(
        mediaType: String,
        positionMs: Long,
        durationMs: Long,
        creditsStartMs: Long?
    ): Boolean {
        if (durationMs <= 0L || positionMs <= 0L) return false
        val clampedPos = positionMs.coerceIn(0L, durationMs)
        val validCredits = sanitizeCreditsStartMs(mediaType, durationMs, creditsStartMs)
        if (validCredits != null && clampedPos >= validCredits) {
            return true
        }
        val remainingMs = (durationMs - clampedPos).coerceAtLeast(0L)
        val progressPercent = ((clampedPos * 100L) / durationMs).toInt().coerceIn(0, 100)
        return if (mediaType.equals("series", ignoreCase = true)) {
            if (durationMs >= LONG_SERIES_DURATION_MS) {
                remainingMs <= SERIES_LONG_REMAINING_FALLBACK_MS || progressPercent >= 94
            } else {
                remainingMs <= SERIES_SHORT_REMAINING_FALLBACK_MS || progressPercent >= 95
            }
        } else {
            if (durationMs >= LONG_MOVIE_DURATION_MS) {
                progressPercent >= 92 ||
                    (progressPercent >= 90 && remainingMs <= MOVIE_LONG_REMAINING_FALLBACK_MS)
            } else {
                progressPercent >= 94
            }
        }
    }
}
