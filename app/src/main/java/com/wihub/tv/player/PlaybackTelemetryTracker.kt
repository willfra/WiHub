package com.wihub.tv.player

import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.analytics.AnalyticsListener
import com.wihub.tv.telemetry.TelemetryReporter
import org.json.JSONObject

/**
 * Pure, JVM-testable QoE state machine for a single VOD or Live TV playback session.
 * - Measures TTFF strictly from Play intent until first rendered frame, with breakdown
 *   (`sourceResolveMs`, `probeMs`, `playerBufferMs`).
 * - Accumulates `watchedMs` strictly in real time while `isPlaying == true` (immune to pauses/seeks).
 * - Counts post-reveal rebuffers (ignoring intentional user seeks) and stall watchdog timeouts.
 * - Guarantees idempotent emission of AT MOST ONE `playback_session` payload per session.
 */
class PlaybackSessionMetrics(
    val mode: String, // "vod" | "live"
    val contentId: String,
    val title: String,
    val mediaType: String,
    val originSurface: String = "",
    val isLowRam: Boolean = false,
    val isUserCustomHost: Boolean = false,
    val isUserCustomAddon: Boolean = false,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private val intentStartMs: Long = clockMs()

    var addonId: String = ""
    var sourceHost: String = ""
    var durationMs: Long = 0L
    var videoResolution: String = ""
    var audioProfile: String = ""
    var subtitleMode: String = SUBTITLE_NONE
    var completed: Boolean = false
    var lastErrorCode: String? = null
    var decoderError: Boolean = false
    var lastVideoMimeType: String = ""
    var lastVideoCodecs: String = ""
    var lastVideoWidth: Int = 0
    var lastVideoHeight: Int = 0
    var lastAudioMimeType: String = ""

    private var resolveStartMs: Long = 0L
    private var sourceResolveMs: Int? = null
    private var probeStartMs: Long = 0L
    private var probeAccumMs: Long = 0L
    private var hasProbeTiming: Boolean = false
    private var prepareStartMs: Long = 0L

    var firstFrameRendered: Boolean = false
        private set
    var ttffMs: Int? = null
        private set
    var playerBufferMs: Int? = null
        private set

    private var isCurrentlyPlaying: Boolean = false
    private var playSegmentStartMs: Long = 0L
    private var watchedAccumMs: Long = 0L

    private var isPostRevealBuffering: Boolean = false
    private var rebufferStartMs: Long = 0L
    private var ignoreNextBufferingUntilMs: Long = 0L
    var rebufferCount: Int = 0
        private set
    private var rebufferAccumMs: Long = 0L

    var stallTimeoutCount: Int = 0
        private set
    var failoverCount: Int = 0
        private set

    private var emitted: Boolean = false

    val watchedMs: Long
        get() {
            val open = if (isCurrentlyPlaying && playSegmentStartMs > 0L) {
                (clockMs() - playSegmentStartMs).coerceAtLeast(0L)
            } else {
                0L
            }
            return watchedAccumMs + open
        }

    val rebufferMs: Int
        get() {
            val open = if (isPostRevealBuffering && rebufferStartMs > 0L) {
                (clockMs() - rebufferStartMs).coerceAtLeast(0L)
            } else {
                0L
            }
            return (rebufferAccumMs + open).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
        }

    fun markSourceResolveStart() {
        resolveStartMs = clockMs()
    }

    fun markSourceResolveEnd() {
        if (resolveStartMs > 0L) {
            sourceResolveMs = (clockMs() - resolveStartMs).coerceIn(0L, 120_000L).toInt()
            resolveStartMs = 0L
        }
    }

    fun markProbeStart() {
        probeStartMs = clockMs()
    }

    fun markProbeEnd() {
        if (probeStartMs > 0L) {
            probeAccumMs += (clockMs() - probeStartMs).coerceIn(0L, 60_000L)
            hasProbeTiming = true
            probeStartMs = 0L
        }
    }

    fun markPlayerPrepareStart(rawHost: String, customHost: Boolean = isUserCustomHost) {
        if (rawHost.isNotBlank()) {
            sourceHost = TelemetryReporter.sanitizeHost(rawHost, isUserCustom = customHost)
        }
        prepareStartMs = clockMs()
    }

    fun recordFailover() {
        failoverCount += 1
        closeRebufferSegment()
        closePlayingSegment()
    }

    fun recordStallTimeout() {
        stallTimeoutCount += 1
        closeRebufferSegment()
        closePlayingSegment()
    }

    fun markUserSeek() {
        // Ignore the brief buffering state caused by an intentional scrub/seek for 3s
        ignoreNextBufferingUntilMs = clockMs() + 3_000L
        closeRebufferSegment()
    }

    fun onFirstFrameRendered() {
        if (firstFrameRendered) return
        val now = clockMs()
        firstFrameRendered = true
        ttffMs = (now - intentStartMs).coerceIn(0L, 300_000L).toInt()
        if (prepareStartMs > 0L) {
            playerBufferMs = (now - prepareStartMs).coerceIn(0L, 180_000L).toInt()
        }
    }

    fun onIsPlayingChanged(playing: Boolean) {
        if (playing) {
            closeRebufferSegment()
            if (!isCurrentlyPlaying) {
                isCurrentlyPlaying = true
                playSegmentStartMs = clockMs()
            }
        } else {
            closePlayingSegment()
        }
    }

    fun onPlaybackStateChanged(state: Int, playWhenReady: Boolean) {
        when (state) {
            Player.STATE_BUFFERING -> {
                closePlayingSegment()
                val now = clockMs()
                if (firstFrameRendered && playWhenReady && now > ignoreNextBufferingUntilMs) {
                    if (!isPostRevealBuffering) {
                        isPostRevealBuffering = true
                        rebufferStartMs = now
                        rebufferCount += 1
                    }
                }
            }
            Player.STATE_READY -> {
                closeRebufferSegment()
            }
            Player.STATE_ENDED -> {
                closeRebufferSegment()
                closePlayingSegment()
                completed = true
            }
            Player.STATE_IDLE -> {
                closeRebufferSegment()
                closePlayingSegment()
            }
        }
    }

    fun onVideoFormatChanged(
        width: Int,
        height: Int,
        mimeType: String? = null,
        codecs: String? = null
    ) {
        if (!mimeType.isNullOrBlank()) lastVideoMimeType = mimeType.take(64)
        if (!codecs.isNullOrBlank()) lastVideoCodecs = codecs.take(64)
        if (width > 0) lastVideoWidth = width
        if (height > 0) lastVideoHeight = height
        if (height <= 0 && width <= 0) return
        videoResolution = when {
            height >= 2000 || width >= 3600 -> "4K"
            height >= 1000 || width >= 1800 -> "1080p"
            height >= 680 || width >= 1200 -> "720p"
            height > 0 -> "${height}p"
            else -> ""
        }
    }

    fun onAudioFormatChanged(mimeType: String?) {
        if (!mimeType.isNullOrBlank()) {
            lastAudioMimeType = mimeType.take(64)
        }
    }

    fun buildDecoderFailurePayload(errorCode: String, rawMirrorHost: String): JSONObject {
        val safeHost = TelemetryReporter.sanitizeHost(rawMirrorHost, isUserCustom = isUserCustomHost)
        return JSONObject().apply {
            put("errorCode", errorCode.take(80))
            put("mimeType", lastVideoMimeType.ifBlank { "unknown" })
            if (lastVideoCodecs.isNotBlank()) put("codecs", lastVideoCodecs)
            if (lastVideoWidth > 0) put("width", lastVideoWidth)
            if (lastVideoHeight > 0) put("height", lastVideoHeight)
            if (lastAudioMimeType.isNotBlank()) put("audioMimeType", lastAudioMimeType)
            put("mirrorHost", safeHost.ifBlank { sourceHost })
            put("isLowRam", isLowRam)
            put("contentId", contentId.take(120))
            put("title", title.take(200))
        }
    }

    fun recordFatalError(errorCode: String, isDecoder: Boolean) {
        lastErrorCode = errorCode.take(80)
        if (isDecoder) decoderError = true
        closeRebufferSegment()
        closePlayingSegment()
    }

    /**
     * Finalizes the session and builds the sanitized JSON payload at most ONCE.
     * Returns `null` if already emitted (idempotent across channel switches, onStop, onDestroy).
     */
    fun finishAndBuildPayload(): JSONObject? {
        if (emitted) return null
        emitted = true
        closeRebufferSegment()
        closePlayingSegment()

        val abandonedBeforePlay = !firstFrameRendered && lastErrorCode == null
        val safeAddon = TelemetryReporter.sanitizeHost(addonId, isUserCustom = isUserCustomAddon)
        val safeHost = TelemetryReporter.sanitizeHost(sourceHost, isUserCustom = isUserCustomHost)
        val cleanSubMode = when (subtitleMode.lowercase()) {
            SUBTITLE_EMBEDDED -> SUBTITLE_EMBEDDED
            SUBTITLE_EXTERNAL -> SUBTITLE_EXTERNAL
            else -> SUBTITLE_NONE
        }

        return JSONObject().apply {
            put("mode", mode)
            put("contentId", contentId.take(120))
            put("title", title.take(200))
            put("mediaType", mediaType.take(32))
            put("originSurface", originSurface.take(48))
            put("addonId", safeAddon)
            put("isUserCustomAddon", isUserCustomAddon)
            put("sourceHost", safeHost)
            put("isUserCustomHost", isUserCustomHost)
            put("isLowRam", isLowRam)
            if (ttffMs != null) put("ttffMs", ttffMs)
            if (sourceResolveMs != null) put("sourceResolveMs", sourceResolveMs)
            if (hasProbeTiming) put("probeMs", probeAccumMs.coerceIn(0L, 60_000L).toInt())
            if (playerBufferMs != null) put("playerBufferMs", playerBufferMs)
            put("subtitleMode", cleanSubMode)
            put("watchedMs", watchedAccumMs.coerceIn(0L, 86_400_000L))
            put("durationMs", durationMs.coerceIn(0L, 86_400_000L))
            put("rebufferCount", rebufferCount)
            put("rebufferMs", rebufferAccumMs.coerceIn(0L, 86_400_000L).toInt())
            put("stallTimeoutCount", stallTimeoutCount)
            put("failoverCount", failoverCount)
            put("abandonedBeforePlay", abandonedBeforePlay)
            put("completed", completed)
            if (!lastErrorCode.isNullOrBlank()) put("errorCode", lastErrorCode)
            put("decoderError", decoderError)
            put("videoResolution", videoResolution)
            put("audioProfile", audioProfile)
        }
    }

    private fun closePlayingSegment() {
        if (isCurrentlyPlaying && playSegmentStartMs > 0L) {
            watchedAccumMs += (clockMs() - playSegmentStartMs).coerceAtLeast(0L)
        }
        isCurrentlyPlaying = false
        playSegmentStartMs = 0L
    }

    private fun closeRebufferSegment() {
        if (isPostRevealBuffering && rebufferStartMs > 0L) {
            rebufferAccumMs += (clockMs() - rebufferStartMs).coerceAtLeast(0L)
        }
        isPostRevealBuffering = false
        rebufferStartMs = 0L
    }

    companion object {
        const val SUBTITLE_NONE = "none"
        const val SUBTITLE_EMBEDDED = "embedded"
        const val SUBTITLE_EXTERNAL = "external"

        /**
         * Infers the proper Media3 subtitle MIME type from external subtitle URL
         * instead of hardcoding APPLICATION_SUBRIP (which breaks WebVTT / ASS files).
         */
        fun resolveSubtitleMimeType(url: String?): String {
            val clean = url?.trim()?.lowercase()?.substringBefore('?')?.substringBefore('#').orEmpty()
            return when {
                clean.endsWith(".vtt") || clean.endsWith(".webvtt") -> MimeTypes.TEXT_VTT
                clean.endsWith(".ass") || clean.endsWith(".ssa") -> MimeTypes.TEXT_SSA
                clean.endsWith(".ttml") || clean.endsWith(".dfxp") || clean.endsWith(".xml") ->
                    MimeTypes.APPLICATION_TTML
                else -> MimeTypes.APPLICATION_SUBRIP
            }
        }

        /**
         * Builds a sanitized, non-empty list of add-ons / mirror keys attempted before all sources failed,
         * collapsing private/user-configured addon URLs strictly to `"custom_host"` and normalizing spaces
         * in display addon labels so [TelemetryReporter.sanitizeHost] preserves them.
         */
        fun buildSanitizedAddonsTried(
            sourceManifestUrl: String,
            addonNames: List<String>,
            mirrorFallbackKeys: List<String> = emptyList()
        ): List<String> {
            val out = LinkedHashSet<String>()
            val manifestClean = sourceManifestUrl.trim()
            if (manifestClean.isNotEmpty()) {
                val safeManifest = TelemetryReporter.sanitizeHost(
                    manifestClean,
                    isUserCustom = TelemetryReporter.isCustomAddonUrl(manifestClean)
                )
                if (safeManifest.isNotEmpty()) out.add(safeManifest)
            }
            addonNames.forEach { rawName ->
                val trimmed = rawName.trim()
                if (trimmed.isEmpty()) return@forEach
                val safe = if (trimmed.startsWith("http://", ignoreCase = true) ||
                    trimmed.startsWith("https://", ignoreCase = true)
                ) {
                    TelemetryReporter.sanitizeHost(
                        trimmed,
                        isUserCustom = TelemetryReporter.isCustomAddonUrl(trimmed)
                    )
                } else {
                    val normalizedToken = trimmed.lowercase()
                        .replace(Regex("""[^a-z0-9._-]+"""), "_")
                        .trim('_')
                        .take(80)
                    TelemetryReporter.sanitizeHost(normalizedToken)
                }
                if (safe.isNotEmpty()) out.add(safe)
            }
            if (out.isEmpty()) {
                mirrorFallbackKeys.forEach { rawKey ->
                    val safe = TelemetryReporter.sanitizeHost(rawKey)
                    if (safe.isNotEmpty()) out.add(safe)
                }
            }
            return out.toList()
        }
    }
}

/**
 * Thin ExoPlayer [AnalyticsListener] bridge that feeds [PlaybackSessionMetrics]
 * and flushes the consolidated summary to [TelemetryReporter] once per session.
 */
@OptIn(UnstableApi::class)
class PlaybackTelemetryTracker(
    val metrics: PlaybackSessionMetrics
) : AnalyticsListener {

    override fun onRenderedFirstFrame(
        eventTime: AnalyticsListener.EventTime,
        output: Any,
        renderTimeMs: Long
    ) {
        metrics.onFirstFrameRendered()
    }

    override fun onIsPlayingChanged(eventTime: AnalyticsListener.EventTime, isPlaying: Boolean) {
        metrics.onIsPlayingChanged(isPlaying)
    }

    override fun onPlaybackStateChanged(eventTime: AnalyticsListener.EventTime, state: Int) {
        // playWhenReady is updated via PlayerActivity listener where ExoPlayer instance is directly accessible;
        // AnalyticsListener handles READY/ENDED/IDLE cleanly here as well.
        if (state != Player.STATE_BUFFERING) {
            metrics.onPlaybackStateChanged(state, playWhenReady = true)
        }
    }

    override fun onVideoInputFormatChanged(
        eventTime: AnalyticsListener.EventTime,
        format: Format,
        decoderReuseEvaluation: DecoderReuseEvaluation?
    ) {
        metrics.onVideoFormatChanged(
            width = format.width,
            height = format.height,
            mimeType = format.sampleMimeType ?: format.containerMimeType,
            codecs = format.codecs
        )
    }

    override fun onAudioInputFormatChanged(
        eventTime: AnalyticsListener.EventTime,
        format: Format,
        decoderReuseEvaluation: DecoderReuseEvaluation?
    ) {
        metrics.onAudioFormatChanged(format.sampleMimeType ?: format.containerMimeType)
    }

    override fun onVideoSizeChanged(eventTime: AnalyticsListener.EventTime, videoSize: VideoSize) {
        if (videoSize.width > 0 && videoSize.height > 0) {
            metrics.onVideoFormatChanged(videoSize.width, videoSize.height)
        }
    }

    fun recordDecoderFailureDetail(errorCode: String, rawMirrorHost: String) {
        TelemetryReporter.recordEvent(
            "decoder_failure_detail",
            metrics.buildDecoderFailurePayload(errorCode, rawMirrorHost)
        )
    }

    fun flushOnce() {
        val payload = metrics.finishAndBuildPayload() ?: return
        TelemetryReporter.recordPlaybackSession(payload)
    }
}
