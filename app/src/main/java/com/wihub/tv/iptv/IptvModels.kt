package com.wihub.tv.iptv

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class LiveChannel(
    val id: String,
    val playlistName: String,
    val tvgId: String,
    val name: String,
    val groupTitle: String,
    val logoUrl: String,
    val streamUrl: String,
    val isFavorite: Boolean = false,
    val backupUrls: List<String> = emptyList(),
    val httpHeaders: Map<String, String> = emptyMap(),
    val backupHeaders: Map<String, Map<String, String>> = emptyMap(),
    val sourcePlaylistUrl: String = ""
) {
    fun allStreamUrls(): List<String> {
        val list = ArrayList<String>(1 + backupUrls.size)
        if (streamUrl.isNotBlank()) list.add(streamUrl)
        backupUrls.forEach { if (it.isNotBlank() && it !in list) list.add(it) }
        return list
    }

    /**
     * Returns the specific HTTP headers bound to [url] (preserving per-backup Referer/Origin/UA),
     * falling back to primary [httpHeaders] when [url] matches [streamUrl] or has no dedicated entry.
     */
    fun headersForUrl(url: String): Map<String, String> {
        val clean = url.trim()
        if (clean.isEmpty()) return httpHeaders
        backupHeaders[clean]?.let { return it }
        return if (clean == streamUrl.trim()) httpHeaders else emptyMap()
    }
}

data class EpgProgram(
    val channelTvgId: String,
    val title: String,
    val startUtcMs: Long,
    val endUtcMs: Long
) {
    fun progressPercent(nowMs: Long = System.currentTimeMillis()): Int {
        val total = endUtcMs - startUtcMs
        if (total <= 0L) return 0
        val elapsed = (nowMs - startUtcMs).coerceIn(0L, total)
        return ((elapsed * 100L) / total).toInt().coerceIn(0, 100)
    }

    fun timeRangeLabel(): String {
        val fmt = SimpleDateFormat("HH:mm", Locale.getDefault())
        return "${fmt.format(Date(startUtcMs))} - ${fmt.format(Date(endUtcMs))}"
    }
}

data class LiveChannelWithNow(
    val channel: LiveChannel,
    val currentProgram: EpgProgram?
)

data class LiveChannelWithSchedule(
    val channel: LiveChannel,
    val currentProgram: EpgProgram?,
    val programsInWindow: List<EpgProgram> = emptyList()
) {
    fun toWithNow(): LiveChannelWithNow = LiveChannelWithNow(channel, currentProgram)
}
