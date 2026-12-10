package com.wihub.tv.iptv

import android.content.Context
import com.wihub.tv.data.PlaylistConfig
import com.wihub.tv.data.WiHubConfigStore
import com.wihub.tv.network.NetworkModule
import com.wihub.tv.network.NetworkModule.awaitCall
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

        // 1. Download & parse all M3U playlists in parallel
        val rawChannels = coroutineScope {
            playlists.map { pl ->
                async { fetchPlaylistChannels(pl, forceNetwork = forceNetwork) }
            }.awaitAll().filterNotNull().flatten()
        }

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

        // 3. Globally merge & deduplicate channels across all playlists (preserving backup URLs for failover!)
        val mergedChannels = ChannelDeduplicator.mergeAndDeduplicate(rawChannels, epgChannelIds)
        if (mergedChannels.isNotEmpty()) {
            db.replaceChannels(mergedChannels)
            db.setLastPlaylistsSignature(playlistSig)
        }
        if (allPrograms.isNotEmpty()) {
            db.replaceEpgPrograms(allPrograms)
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

    private suspend fun fetchPlaylistChannels(pl: PlaylistConfig, forceNetwork: Boolean = false): List<LiveChannel>? = try {
        val reqBuilder = Request.Builder().url(pl.m3uUrl).header("User-Agent", "WiHub/0.2")
        if (forceNetwork) reqBuilder.cacheControl(CacheControl.FORCE_NETWORK)
        val req = reqBuilder.build()
        client.awaitCall(req).use { resp ->
            if (!resp.isSuccessful) {
                NetworkModule.safeLogWarn("WiHubIptv", "M3U HTTP ${resp.code} ${pl.name} (${req.url.host})")
                return null
            }
            val body = resp.body ?: return null
            M3uParser.parse(body.byteStream(), pl.name)
        }
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        NetworkModule.safeLogWarn("WiHubIptv", "M3U ${pl.name} falhou: ${t.javaClass.simpleName}: ${t.message}")
        null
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
}
