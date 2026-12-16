package com.wihub.tv.player

/**
 * Pure state machine guarding VOD episode transitions and monotonic session tokens so that:
 * - Clicking "Próximo episódio" while the previous episode is still finishing never lets a late
 *   `STATE_ENDED` skip a second episode (2x skip bug).
 * - Rapid double-clicks on "Próximo episódio" are debounced while a transition is in flight.
 * - Stale coroutines (meta/stream fetch, stream probe, credits lookup) abort once a newer episode
 *   or reload session starts.
 * - Late `onPlayerError` events from the previous episode are ignored while the next episode's
 *   streams are still being resolved.
 */
class EpisodeTransitionGuard {

    var sessionToken: Long = 0L
        private set

    var isTransitioning: Boolean = false
        private set

    var hasRevealedVideo: Boolean = false
        private set

    /**
     * Starts a fresh playback session (initial player load or manual retry).
     */
    fun onInitialLoadStarted(): Long {
        sessionToken += 1L
        isTransitioning = false
        hasRevealedVideo = false
        return sessionToken
    }

    /**
     * Marks the current session as switching source/audio/subtitle within the same episode
     * without changing [sessionToken] or clearing an in-flight episode transition flag.
     */
    fun onSourceSwitching() {
        hasRevealedVideo = false
    }

    /**
     * Marks video as revealed for [token], ending any active transition. Ignores stale tokens.
     */
    fun onVideoRevealed(token: Long) {
        if (!isCurrentSession(token)) return
        hasRevealedVideo = true
        isTransitioning = false
    }

    /**
     * Ends an in-flight transition when playback stops at an error modal or CAM confirmation
     * prompt, keeping [hasRevealedVideo] false so stale `STATE_ENDED` events remain ignored.
     */
    fun onTransitionFailedOrPrompted(token: Long) {
        if (!isCurrentSession(token)) return
        isTransitioning = false
        hasRevealedVideo = false
    }

    /**
     * Attempts to begin transitioning to the next episode.
     *
     * @param fromEnded `true` when triggered by `Player.STATE_ENDED`; `false` on manual button click.
     * @return the new monotonic session token if allowed, or `null` if blocked as duplicate/stale.
     */
    fun tryBeginNextEpisode(fromEnded: Boolean): Long? {
        if (isTransitioning) return null
        if (fromEnded && !hasRevealedVideo) return null
        isTransitioning = true
        hasRevealedVideo = false
        sessionToken += 1L
        return sessionToken
    }

    /**
     * Returns `true` only when `Player.STATE_ENDED` belongs to an actively revealed episode and no
     * next-episode transition is already in progress.
     */
    fun shouldHandlePlayerEnded(): Boolean = !isTransitioning && hasRevealedVideo

    /**
     * Returns `true` when an `onPlayerError` arrives while streams for the new episode are not yet
     * populated (e.g. stale error from the outgoing episode during splash/stream resolution).
     */
    fun shouldIgnoreLateError(streamsEmpty: Boolean): Boolean =
        streamsEmpty && (isTransitioning || !hasRevealedVideo)

    /**
     * Returns `true` if [token] matches the active session.
     */
    fun isCurrentSession(token: Long): Boolean = token > 0L && token == sessionToken
}
