package com.wihub.tv.iptv

import android.content.Context
import com.wihub.tv.data.PlaylistConfig
import com.wihub.tv.data.RemoteRulesHolder
import com.wihub.tv.data.WiHubConfigStore
import com.wihub.tv.network.NetworkModule
import com.wihub.tv.network.NetworkModule.awaitCall
import com.wihub.tv.telemetry.TelemetryReporter
import org.json.JSONObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.CacheControl
import okhttp3.Request
import java.io.BufferedInputStream
import java.util.zip.GZIPInputStream

data class SyncResult(
    val channelCount: Int,
    val programCount: Int
)

class IptvRepository(private val context: Context) {

    private val db = IptvDatabase.getInstance(context.applicationContext)
    private val configStore = WiHubConfigStore(context.applicationContext)

    private val client get() = com.wihub.tv.network.NetworkModule.iptvClient

    suspend fun syncIfStale(force: Boolean = false): SyncResult = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val hasChannels = db.getChannelCount() > 0
        val channelsAge = now - db.getLastChannelsSync()
        val epgAge = now - db.getLastEpgSync()

        val playlists = configStore.load().playlists
        if (playlists.isEmpty()) {
            return@withContext SyncResult(db.getChannelCount(), 0)
        }
        val playlistSig = playlists.joinToString("|") { "${it.m3uUrl}#${it.epgUrl}" }
        val sigChanged = playlistSig != db.getLastPlaylistsSignature()

        if (!force && !sigChanged && hasChannels && channelsAge < 6 * 60 * 60 * 1000L && epgAge < 3 * 60 * 60 * 1000L) {
            return@withContext SyncResult(db.getChannelCount(), 0)
        }

        val forceNetwork = force || sigChanged
        val previousChannels = if (hasChannels) db.queryChannels(limit = null) else emptyList()

        // 1. Download & parse all M3U playlists in parallel (keeping per-playlist success/failure)
        val fetchedByPlaylist: Map<String, List<LiveChannel>?> = coroutineScope {
            playlists.map { pl ->
                async { pl.m3uUrl to fetchPlaylistChannels(pl, forceNetwork = forceNetwork) }
            }.awaitAll().toMap()
        }

        // Preserve cached channels for any playlist that transiently failed so partial outages
        // never wipe out healthy playlists for 6 hours.
        val mergedDecision = mergeSyncedPlaylistsSafely(
            requestedPlaylists = playlists,
            fetchedByPlaylistUrl = fetchedByPlaylist,
            previousCachedChannels = previousChannels,
            playlistsSignatureChanged = sigChanged
        )
        val rawChannels = mergedDecision.combinedChannels

        // 2. Download & parse distinct EPG feeds in parallel (streaming, filtered to our channel tvgIds and [-2h..+24h])
        val allowedTvgIds = rawChannels.mapNotNull { it.tvgId.takeIf { id -> id.isNotBlank() } }.toSet()
        val windowStart = now - 2 * 60 * 60 * 1000L
        val windowEnd = now + 24 * 60 * 60 * 1000L

        val allPrograms = coroutineScope {
            playlists.map { it.epgUrl }
                .filter { it.isNotBlank() }
                .distinct()
                .map { epgUrl ->
                    async { fetchEpgPrograms(epgUrl, allowedTvgIds, windowStart, windowEnd, forceNetwork = forceNetwork) }
                }
                .awaitAll()
                .filterNotNull()
                .flatten()
        }
        val epgChannelIds = allPrograms.map { it.channelTvgId }.toSet()

        // 3. Globally merge & deduplicate channels across all playlists (preserving per-backup headers & remote dead hosts)
        val deadHosts = RemoteRulesHolder.get().deadIptvHosts.toSet()
        val mergedChannels = ChannelDeduplicator.mergeAndDeduplicate(rawChannels, epgChannelIds, deadHosts)
        if (mergedDecision.shouldReplaceDatabase && mergedChannels.isNotEmpty()) {
            db.replaceChannels(mergedChannels)
            db.setLastPlaylistsSignature(playlistSig)
        }
        if (allPrograms.isNotEmpty()) {
            db.replaceEpgPrograms(allPrograms)
        }

        if (mergedChannels.isNotEmpty()) {
            val withEpg = mergedChannels.count { it.tvgId.isNotBlank() && it.tvgId in epgChannelIds }
            val coveragePct = ((withEpg * 100) / mergedChannels.size).coerceIn(0, 100)
            TelemetryReporter.recordEvent(
                "iptv_sync_summary",
                JSONObject().apply {
                    put("channelCount", mergedChannels.size)
                    put("epgCoveragePct", coveragePct)
                    put("failedPlaylistsCount", mergedDecision.failedPlaylistsCount)
                    put("preservedFromCacheCount", mergedDecision.preservedFromCacheCount)
                    put("abortedDropProtection", !mergedDecision.shouldReplaceDatabase)
                }
            )
        }

        SyncResult(
            channelCount = db.getChannelCount(),
            programCount = allPrograms.size
        )
    }

    suspend fun getHomeLiveNow(limit: Int = 14): List<LiveChannelWithNow> = withContext(Dispatchers.IO) {
        val channels = db.queryChannels(limit = null)
        val epgMap = db.getCurrentProgramsMap()
        // Pre-favorite major Brazilian open TV networks on first load if user hasn't favorited any yet
        val hasAnyFav = channels.any { it.isFavorite }
        val normalized = if (!hasAnyFav && channels.isNotEmpty()) {
            val majorIds = ArrayList<String>()
            val updated = channels.map { ch ->
                val rank = majorChannelPriority(ch.name)
                if (rank < 20) {
                    majorIds.add(ch.id)
                    ch.copy(isFavorite = true)
                } else ch
            }
            if (majorIds.isNotEmpty()) {
                db.setFavoritesBatch(majorIds)
            }
            updated
        } else {
            channels
        }

        normalized.sortedWith(
            compareBy<LiveChannel> { majorChannelPriority(it.name) }
                .thenByDescending { it.isFavorite }
                .thenByDescending { epgMap.containsKey(it.tvgId) }
        ).take(limit).map { ch ->
            LiveChannelWithNow(ch, epgMap[ch.tvgId])
        }
    }

    private fun majorChannelPriority(name: String): Int {
        val n = name.lowercase()
        return when {
            n.contains("globo") && !n.contains("novela") -> 0
            n.startsWith("sbt") || n.contains(" sbt") -> 1
            n.contains("record news") || n.startsWith("record") -> 2
            n.startsWith("band") && !n.contains("sports") -> 3
            n.contains("redetv") || n.contains("rede tv") -> 4
            n.contains("tv cultura") || n.startsWith("cultura") -> 5
            n.contains("cnn brasil") -> 6
            n.contains("futura") -> 7
            n.contains("rede brasil") -> 8
            n.contains("jovem pan") -> 9
            n.contains("pluto tv cine sucessos") -> 10
            n.contains("pluto tv filmes") -> 11
            n.contains("pluto tv séries") || n.contains("pluto tv series") -> 12
            else -> 100
        }
    }

    suspend fun getGroups(): List<String> = withContext(Dispatchers.IO) {
        db.getGroups()
    }

    suspend fun getChannelsWithNow(group: String? = null, favoritesOnly: Boolean = false): List<LiveChannelWithNow> =
        withContext(Dispatchers.IO) {
            val channels = db.queryChannels(group = group, favoritesOnly = favoritesOnly, limit = null)
            val epgMap = db.getCurrentProgramsMap()
            channels.map { LiveChannelWithNow(it, epgMap[it.tvgId]) }
        }

    suspend fun getChannelsWithSchedule(
        group: String? = null,
        favoritesOnly: Boolean = false,
        windowStartMs: Long,
        windowEndMs: Long,
        nowMs: Long = System.currentTimeMillis()
    ): List<LiveChannelWithSchedule> = withContext(Dispatchers.IO) {
        val channels = db.queryChannels(group = group, favoritesOnly = favoritesOnly, limit = null)
        val scheduleMap = db.getProgramsInWindowMap(windowStartMs, windowEndMs)
        val sorted = channels.sortedWith(
            compareByDescending<LiveChannel> { it.isFavorite }
                .thenBy { majorChannelPriority(it.name) }
                .thenByDescending { scheduleMap[it.tvgId]?.isNotEmpty() == true }
        )
        sorted.map { ch ->
            val progs = scheduleMap[ch.tvgId].orEmpty()
            val current = progs.firstOrNull { it.startUtcMs <= nowMs && it.endUtcMs > nowMs }
            LiveChannelWithSchedule(ch, current, progs)
        }
    }

    suspend fun toggleFavorite(channelId: String): Boolean = withContext(Dispatchers.IO) {
        db.toggleFavorite(channelId)
    }

    suspend fun getChannelCount(): Int = withContext(Dispatchers.IO) {
        db.getChannelCount()
    }

    suspend fun searchChannelsWithNow(query: String, limit: Int = 20): List<LiveChannelWithNow> =
        withContext(Dispatchers.IO) {
            val clean = query.trim()
            if (clean.isEmpty()) return@withContext emptyList()
            val channels = db.searchChannels(clean, limit = limit)
            if (channels.isEmpty()) return@withContext emptyList()
            val epgMap = db.getCurrentProgramsMap()
            channels.map { LiveChannelWithNow(it, epgMap[it.tvgId]) }
        }

    private suspend fun fetchPlaylistChannels(pl: PlaylistConfig, forceNetwork: Boolean = false): List<LiveChannel>? {
        val isCustom = TelemetryReporter.isCustomPlaylistUrl(pl.m3uUrl)
        val t0 = System.currentTimeMillis()
        return try {
            val reqBuilder = Request.Builder().url(pl.m3uUrl).header("User-Agent", "WiHub/0.2")
            if (forceNetwork) reqBuilder.cacheControl(CacheControl.FORCE_NETWORK)
            val req = reqBuilder.build()
            client.awaitCall(req).use { resp ->
                val latency = (System.currentTimeMillis() - t0).toInt().coerceAtLeast(0)
                if (!resp.isSuccessful) {
                    NetworkModule.safeLogWarn("WiHubIptv", "M3U HTTP ${resp.code} ${pl.name} (${req.url.host})")
                    TelemetryReporter.recordSourceHealth(
                        kind = "iptv_playlist",
                        rawTargetHost = pl.m3uUrl,
                        ok = false,
                        latencyMs = latency,
                        statusCode = resp.code,
                        errorKind = "http_${resp.code}",
                        itemsCount = 0,
                        isUserCustomHost = isCustom
                    )
                    return null
                }
                val body = resp.body ?: return null
                val parsed = M3uParser.parse(body.byteStream(), pl.name).map { ch ->
                    ch.copy(
                        sourcePlaylistUrl = pl.m3uUrl,
                        backupHeaders = if (ch.httpHeaders.isNotEmpty()) {
                            mapOf(ch.streamUrl.trim() to ch.httpHeaders)
                        } else {
                            emptyMap()
                        }
                    )
                }
                TelemetryReporter.recordSourceHealth(
                    kind = "iptv_playlist",
                    rawTargetHost = pl.m3uUrl,
                    ok = parsed.isNotEmpty(),
                    latencyMs = latency,
                    statusCode = resp.code,
                    errorKind = if (parsed.isEmpty()) "empty_playlist" else null,
                    itemsCount = parsed.size,
                    isUserCustomHost = isCustom
                )
                parsed
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            val latency = (System.currentTimeMillis() - t0).toInt().coerceAtLeast(0)
            NetworkModule.safeLogWarn("WiHubIptv", "M3U ${pl.name} falhou: ${t.javaClass.simpleName}: ${t.message}")
            TelemetryReporter.recordSourceHealth(
                kind = "iptv_playlist",
                rawTargetHost = pl.m3uUrl,
                ok = false,
                latencyMs = latency,
                errorKind = t.javaClass.simpleName,
                itemsCount = 0,
                isUserCustomHost = isCustom
            )
            null
        }
    }

    private suspend fun fetchEpgPrograms(
        epgUrl: String,
        allowedIds: Set<String>,
        windowStart: Long,
        windowEnd: Long,
        forceNetwork: Boolean = false
    ): List<EpgProgram>? = try {
        val reqBuilder = Request.Builder().url(epgUrl).header("User-Agent", "WiHub/0.2")
        if (forceNetwork) reqBuilder.cacheControl(CacheControl.FORCE_NETWORK)
        val req = reqBuilder.build()
        client.awaitCall(req).use { resp ->
            if (!resp.isSuccessful) {
                NetworkModule.safeLogWarn("WiHubIptv", "EPG HTTP ${resp.code} (${req.url.host})")
                return null
            }
            val body = resp.body ?: return null
            val bis = BufferedInputStream(body.byteStream(), 8192)
            bis.mark(4)
            val b0 = bis.read()
            val b1 = bis.read()
            bis.reset()
            // Peek gzip magic bytes (handles ?query URLs while avoiding double-unzip if OkHttp decoded Content-Encoding)
            val isGzipMagic = (b0 == 0x1F && b1 == 0x8B)
            val cleanPath = epgUrl.substringBefore('?').substringBefore('#')
            val declaredGz = cleanPath.endsWith(".gz", ignoreCase = true) ||
                resp.header("Content-Encoding").equals("gzip", ignoreCase = true)
            val stream = if (isGzipMagic || (declaredGz && b0 != '<'.code && b0 != 0xEF)) {
                GZIPInputStream(bis)
            } else {
                bis
            }
            stream.use { XmltvEpgParser.parse(it, allowedIds, windowStart, windowEnd) }
        }
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        NetworkModule.safeLogWarn("WiHubIptv", "EPG falhou ($epgUrl): ${t.javaClass.simpleName}: ${t.message}")
        null
    }

    data class SafePlaylistMergeResult(
        val combinedChannels: List<LiveChannel>,
        val shouldReplaceDatabase: Boolean,
        val failedPlaylistsCount: Int,
        val preservedFromCacheCount: Int
    )

    companion object {
        /**
         * Pure non-destructive merge strategy for multi-playlist IPTV syncs:
         * - Keeps freshly downloaded channels for every playlist that succeeded.
         * - Preserves previously cached channels for any playlist that failed or returned empty.
         * - Aborts DB replacement if ALL playlists failed or if an unchanged playlist set
         *   suffers an unexpected >60% channel drop while at least one playlist failed.
         */
        fun mergeSyncedPlaylistsSafely(
            requestedPlaylists: List<PlaylistConfig>,
            fetchedByPlaylistUrl: Map<String, List<LiveChannel>?>,
            previousCachedChannels: List<LiveChannel>,
            playlistsSignatureChanged: Boolean
        ): SafePlaylistMergeResult {
            val combined = ArrayList<LiveChannel>()
            var failedCount = 0
            var preservedCount = 0
            var succeededCount = 0

            for (pl in requestedPlaylists) {
                val fresh = fetchedByPlaylistUrl[pl.m3uUrl]
                if (!fresh.isNullOrEmpty()) {
                    combined.addAll(fresh)
                    succeededCount += 1
                } else {
                    failedCount += 1
                    val cachedForPlaylist = previousCachedChannels.filter { ch ->
                        (ch.sourcePlaylistUrl.isNotBlank() && ch.sourcePlaylistUrl.equals(pl.m3uUrl, ignoreCase = true)) ||
                            ch.playlistName.equals(pl.name, ignoreCase = true)
                    }
                    if (cachedForPlaylist.isNotEmpty()) {
                        combined.addAll(cachedForPlaylist)
                        preservedCount += cachedForPlaylist.size
                    }
                }
            }

            if (succeededCount == 0) {
                return SafePlaylistMergeResult(
                    combinedChannels = previousCachedChannels,
                    shouldReplaceDatabase = false,
                    failedPlaylistsCount = failedCount,
                    preservedFromCacheCount = previousCachedChannels.size
                )
            }

            val abruptDrop = !playlistsSignatureChanged &&
                failedCount > 0 &&
                previousCachedChannels.size >= 20 &&
                combined.size < (previousCachedChannels.size * 40) / 100

            return SafePlaylistMergeResult(
                combinedChannels = combined,
                shouldReplaceDatabase = !abruptDrop && combined.isNotEmpty(),
                failedPlaylistsCount = failedCount,
                preservedFromCacheCount = preservedCount
            )
        }
    }
}
