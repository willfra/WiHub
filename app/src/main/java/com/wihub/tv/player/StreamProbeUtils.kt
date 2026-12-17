package com.wihub.tv.player

import androidx.media3.common.MimeTypes

object StreamProbeUtils {
    private val DIRECT_MEDIA_EXTENSIONS = setOf(
        ".mp4", ".mkv", ".webm", ".ts", ".m4v", ".mov", ".avi", ".flv", ".3gp"
    )
    private val VOLATILE_TOKEN_PARAMS = listOf(
        "token=", "auth=", "sig=", "signature=", "expires=", "exp=", "key=", "hash=", "hdnts="
    )

    fun isDashModuleAvailable(): Boolean = runCatching {
        Class.forName("androidx.media3.exoplayer.dash.DashMediaSource\$Factory")
    }.isSuccess

    fun stripBomAndWhitespace(raw: String): String {
        return raw.trimStart('\uFEFF', ' ', '\t', '\r', '\n')
    }

    fun hasKnownDirectExtension(url: String): Boolean {
        val cleanPath = url.substringBefore('?').substringBefore('#').lowercase()
        return DIRECT_MEDIA_EXTENSIONS.any { cleanPath.endsWith(it) }
    }

    fun isExplicitHlsUrl(url: String): Boolean {
        val low = url.lowercase()
        val cleanPath = low.substringBefore('?').substringBefore('#')
        return cleanPath.endsWith(".m3u8") ||
            low.contains(".m3u8?") ||
            low.contains(".m3u8#") ||
            low.contains("output=m3u8") ||
            low.contains("type=m3u8") ||
            low.contains("format=hls")
    }

    fun isDashUrlOrCt(url: String, contentType: String, head: String): Boolean {
        val cleanHead = stripBomAndWhitespace(head)
        val lowUrl = url.lowercase()
        val cleanPath = lowUrl.substringBefore('?').substringBefore('#')
        val lowCt = contentType.lowercase()
        return cleanPath.endsWith(".mpd") ||
            lowUrl.contains(".mpd?") ||
            lowCt.contains("dash+xml") ||
            cleanHead.startsWith("<MPD", ignoreCase = true)
    }

    fun shouldSkipPreProbe(url: String): Boolean {
        return isExplicitHlsUrl(url) || hasKnownDirectExtension(url)
    }

    fun detectMimeType(
        url: String,
        contentType: String,
        head: String,
        dashSupported: Boolean = isDashModuleAvailable()
    ): String? {
        val cleanHead = stripBomAndWhitespace(head)
        val lowCt = contentType.lowercase()
        return when {
            isExplicitHlsUrl(url) ||
                lowCt.contains("mpegurl") ||
                lowCt.contains("m3u8") ||
                cleanHead.startsWith("#EXTM3U", ignoreCase = true) -> MimeTypes.APPLICATION_M3U8
            dashSupported && isDashUrlOrCt(url, contentType, cleanHead) -> MimeTypes.APPLICATION_MPD
            else -> null
        }
    }

    fun isNonMediaPayload(contentType: String, head: String): Boolean {
        val lowCt = contentType.lowercase()
        val cleanHead = stripBomAndWhitespace(head)
        val isM3u8 = cleanHead.startsWith("#EXTM3U", ignoreCase = true)
        if (isM3u8) return false

        if (lowCt.contains("text/html") ||
            lowCt.contains("application/xhtml") ||
            lowCt.contains("application/json") ||
            lowCt.contains("text/json") ||
            lowCt.contains("application/problem+json")
        ) {
            return true
        }
        if (cleanHead.startsWith("<!DOCTYPE", ignoreCase = true) ||
            cleanHead.startsWith("<html", ignoreCase = true)
        ) {
            return true
        }
        if (cleanHead.startsWith("{") &&
            (lowCt.contains("json") || lowCt.contains("text/") ||
                cleanHead.contains("\"error\"", ignoreCase = true) ||
                cleanHead.contains("\"message\"", ignoreCase = true) ||
                cleanHead.contains("\"status\"", ignoreCase = true) ||
                cleanHead.contains("\"code\"", ignoreCase = true))
        ) {
            return true
        }
        if ((cleanHead.startsWith("<?xml", ignoreCase = true) ||
                cleanHead.startsWith("<Error", ignoreCase = true)) &&
            !cleanHead.contains("<MPD", ignoreCase = true)
        ) {
            return true
        }
        if (lowCt.startsWith("text/plain") && cleanHead.isNotEmpty()) {
            return true
        }
        return false
    }

    const val PROBE_RANGE_HEADER = "bytes=0-16383"
    const val PROBE_TIMEOUT_MS = 2_500L

    data class BufferPolicy(
        val minBufferMs: Int,
        val maxBufferMs: Int,
        val bufferForPlaybackMs: Int,
        val bufferForPlaybackAfterRebufferMs: Int
    )

    /**
     * Tuned ExoPlayer buffer policy: fast first-frame startup (`bufferForPlaybackMs`)
     * paired with conservative `bufferForPlaybackAfterRebufferMs` to preserve 0 rebuffers.
     */
    fun computeBufferPolicy(isTrailer: Boolean, isLowRam: Boolean): BufferPolicy = when {
        isTrailer -> BufferPolicy(
            minBufferMs = 3_000,
            maxBufferMs = 12_000,
            bufferForPlaybackMs = 800,
            bufferForPlaybackAfterRebufferMs = 2_500
        )
        isLowRam -> BufferPolicy(
            minBufferMs = 8_000,
            maxBufferMs = 20_000,
            bufferForPlaybackMs = 800,
            bufferForPlaybackAfterRebufferMs = 3_500
        )
        else -> BufferPolicy(
            minBufferMs = 10_000,
            maxBufferMs = 25_000,
            bufferForPlaybackMs = 1_000,
            bufferForPlaybackAfterRebufferMs = 3_500
        )
    }

    /**
     * Accepts both HTTP 200 (server ignored Range) and HTTP 206 (Partial Content) for 16 KB probes.
     */
    fun isAcceptedProbeStatus(httpCode: Int): Boolean = httpCode == 200 || httpCode == 206

    /**
     * When ExoPlayer receives an auth/gone status on a redirected final URL, fall back to rawUrl.
     */
    fun shouldFallbackFromRedirectUrl(httpCode: Int): Boolean = httpCode in setOf(401, 403, 404, 410)

    fun hasVolatileRedirectToken(rawUrl: String, finalUrl: String): Boolean {
        if (finalUrl == rawUrl) return false
        val lowFinal = finalUrl.lowercase()
        return VOLATILE_TOKEN_PARAMS.any { lowFinal.contains(it) }
    }
}
