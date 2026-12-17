package com.wihub.tv.iptv

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Log
import com.wihub.tv.telemetry.TelemetryReporter
import org.json.JSONObject

class IptvDatabase(context: Context) : SQLiteOpenHelper(context.applicationContext, "wihub_iptv.db", null, 4) {

    init {
        runCatching { setWriteAheadLoggingEnabled(true) }
            .onFailure { err ->
                runCatching { Log.w(TAG, "WAL enable failed: ${err.message}") }
                TelemetryReporter.recordSqliteErrorThrottled("iptv", "enable_wal", err)
            }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE channels (
                id TEXT PRIMARY KEY,
                playlist_name TEXT NOT NULL,
                tvg_id TEXT NOT NULL,
                name TEXT NOT NULL,
                group_title TEXT NOT NULL,
                logo_url TEXT NOT NULL,
                stream_url TEXT NOT NULL,
                is_favorite INTEGER NOT NULL DEFAULT 0,
                sort_order INTEGER NOT NULL DEFAULT 0,
                backup_urls TEXT NOT NULL DEFAULT '',
                http_headers TEXT NOT NULL DEFAULT '',
                backup_headers TEXT NOT NULL DEFAULT '',
                source_playlist_url TEXT NOT NULL DEFAULT ''
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_channels_group ON channels(group_title)")
        db.execSQL("CREATE INDEX idx_channels_fav ON channels(is_favorite)")

        db.execSQL(
            """
            CREATE TABLE epg_programs (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                channel_tvg_id TEXT NOT NULL,
                title TEXT NOT NULL,
                start_utc_ms INTEGER NOT NULL,
                end_utc_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_epg_lookup ON epg_programs(channel_tvg_id, start_utc_ms, end_utc_ms)")

        db.execSQL(
            """
            CREATE TABLE sync_meta (
                key TEXT PRIMARY KEY,
                value TEXT NOT NULL
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            runCatching {
                db.execSQL("ALTER TABLE channels ADD COLUMN backup_urls TEXT NOT NULL DEFAULT ''")
            }.onFailure { err ->
                runCatching { Log.w(TAG, "Upgrade v2 failed: ${err.message}") }
                TelemetryReporter.recordSqliteErrorThrottled("iptv", "upgrade_v2", err)
            }
        }
        if (oldVersion < 3) {
            runCatching {
                db.execSQL("ALTER TABLE channels ADD COLUMN http_headers TEXT NOT NULL DEFAULT ''")
            }.onFailure { err ->
                runCatching { Log.w(TAG, "Upgrade v3 failed: ${err.message}") }
                TelemetryReporter.recordSqliteErrorThrottled("iptv", "upgrade_v3", err)
            }
        }
        if (oldVersion < 4) {
            runCatching {
                db.execSQL("ALTER TABLE channels ADD COLUMN backup_headers TEXT NOT NULL DEFAULT ''")
            }.onFailure { err ->
                runCatching { Log.w(TAG, "Upgrade v4 backup_headers failed: ${err.message}") }
                TelemetryReporter.recordSqliteErrorThrottled("iptv", "upgrade_v4_backup_headers", err)
            }
            runCatching {
                db.execSQL("ALTER TABLE channels ADD COLUMN source_playlist_url TEXT NOT NULL DEFAULT ''")
            }.onFailure { err ->
                runCatching { Log.w(TAG, "Upgrade v4 source_playlist_url failed: ${err.message}") }
                TelemetryReporter.recordSqliteErrorThrottled("iptv", "upgrade_v4_source_playlist", err)
            }
        }
    }

    fun getFavoriteUrls(): Set<String> {
        val favs = HashSet<String>()
        readableDatabase.rawQuery("SELECT stream_url, backup_urls FROM channels WHERE is_favorite = 1", null).use { c ->
            while (c.moveToNext()) {
                favs.add(c.getString(0))
                val backups = c.getString(1)
                if (!backups.isNullOrBlank()) {
                    backups.split("\n").filter { it.isNotBlank() }.forEach { favs.add(it) }
                }
            }
        }
        return favs
    }

    fun replaceChannels(channels: List<LiveChannel>) {
        val db = writableDatabase
        val existingFavs = getFavoriteUrls()
        db.beginTransaction()
        try {
            db.delete("channels", null, null)
            val stmt = db.compileStatement(
                "INSERT OR REPLACE INTO channels (id, playlist_name, tvg_id, name, group_title, logo_url, stream_url, is_favorite, sort_order, backup_urls, http_headers, backup_headers, source_playlist_url) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)"
            )
            channels.forEachIndexed { idx, ch ->
                val isFav = if (ch.isFavorite || ch.allStreamUrls().any { it in existingFavs }) 1L else 0L
                stmt.clearBindings()
                stmt.bindString(1, ch.id)
                stmt.bindString(2, ch.playlistName)
                stmt.bindString(3, ch.tvgId)
                stmt.bindString(4, ch.name)
                stmt.bindString(5, ch.groupTitle)
                stmt.bindString(6, ch.logoUrl)
                stmt.bindString(7, ch.streamUrl)
                stmt.bindLong(8, isFav)
                stmt.bindLong(9, idx.toLong())
                stmt.bindString(10, ch.backupUrls.joinToString("\n"))
                stmt.bindString(11, encodeHeaders(ch.httpHeaders))
                stmt.bindString(12, encodeBackupHeaders(ch.backupHeaders))
                stmt.bindString(13, ch.sourcePlaylistUrl)
                stmt.executeInsert()
            }
            setMetaInternal(db, "last_channels_sync", System.currentTimeMillis().toString())
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun replaceEpgPrograms(programs: List<EpgProgram>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("epg_programs", null, null)
            val stmt = db.compileStatement(
                "INSERT INTO epg_programs (channel_tvg_id, title, start_utc_ms, end_utc_ms) VALUES (?, ?, ?, ?)"
            )
            programs.forEach { p ->
                stmt.clearBindings()
                stmt.bindString(1, p.channelTvgId)
                stmt.bindString(2, p.title)
                stmt.bindLong(3, p.startUtcMs)
                stmt.bindLong(4, p.endUtcMs)
                stmt.executeInsert()
            }
            setMetaInternal(db, "last_epg_sync", System.currentTimeMillis().toString())
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun toggleFavorite(channelId: String): Boolean {
        val db = writableDatabase
        var currentlyFav = false
        db.rawQuery("SELECT is_favorite FROM channels WHERE id = ?", arrayOf(channelId)).use { c ->
            if (c.moveToFirst()) currentlyFav = c.getInt(0) == 1
        }
        val next = !currentlyFav
        val cv = ContentValues().apply { put("is_favorite", if (next) 1 else 0) }
        db.update("channels", cv, "id = ?", arrayOf(channelId))
        return next
    }

    fun getLastChannelsSync(): Long = getMeta("last_channels_sync")?.toLongOrNull() ?: 0L
    fun getLastEpgSync(): Long = getMeta("last_epg_sync")?.toLongOrNull() ?: 0L
    fun getLastPlaylistsSignature(): String = getMeta("last_playlists_sig").orEmpty()

    fun setLastPlaylistsSignature(sig: String) {
        setMetaInternal(writableDatabase, "last_playlists_sig", sig)
    }

    fun getChannelCount(): Int {
        readableDatabase.rawQuery("SELECT COUNT(*) FROM channels", null).use { c ->
            return if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    fun getGroups(): List<String> {
        val groups = mutableListOf<String>()
        readableDatabase.rawQuery(
            "SELECT DISTINCT group_title FROM channels ORDER BY group_title COLLATE NOCASE ASC",
            null
        ).use { c ->
            while (c.moveToNext()) groups.add(c.getString(0))
        }
        return groups
    }

    fun setFavoritesBatch(channelIds: Collection<String>) {
        if (channelIds.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            channelIds.chunked(500).forEach { chunk ->
                val placeholders = chunk.joinToString(",") { "?" }
                db.execSQL("UPDATE channels SET is_favorite = 1 WHERE id IN ($placeholders)", chunk.toTypedArray())
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun searchChannels(query: String, limit: Int = 20, nowMs: Long = System.currentTimeMillis()): List<LiveChannel> {
        val clean = query.trim()
        if (clean.isEmpty()) return emptyList()
        val escaped = clean.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
        val pattern = "%$escaped%"
        val safeLimit = limit.coerceIn(1, 200)
        val sql = """
            SELECT c.id, c.playlist_name, c.tvg_id, c.name, c.group_title, c.logo_url, c.stream_url, c.is_favorite, c.backup_urls, c.http_headers, c.backup_headers, c.source_playlist_url
            FROM channels c
            WHERE c.name LIKE ? ESCAPE '\' COLLATE NOCASE
               OR c.group_title LIKE ? ESCAPE '\' COLLATE NOCASE
               OR (c.tvg_id != '' AND EXISTS (
                   SELECT 1 FROM epg_programs e
                   WHERE e.channel_tvg_id = c.tvg_id
                     AND e.start_utc_ms <= ?
                     AND e.end_utc_ms > ?
                     AND e.title LIKE ? ESCAPE '\' COLLATE NOCASE
               ))
            ORDER BY c.is_favorite DESC, c.sort_order ASC
            LIMIT $safeLimit
        """.trimIndent()
        val list = ArrayList<LiveChannel>(safeLimit.coerceAtMost(32))
        readableDatabase.rawQuery(
            sql,
            arrayOf(pattern, pattern, nowMs.toString(), nowMs.toString(), pattern)
        ).use { c ->
            while (c.moveToNext()) {
                val rawBackups = c.getString(8).orEmpty()
                val backups = if (rawBackups.isBlank()) emptyList() else rawBackups.split("\n").filter { it.isNotBlank() }
                list.add(
                    LiveChannel(
                        id = c.getString(0),
                        playlistName = c.getString(1),
                        tvgId = c.getString(2),
                        name = c.getString(3),
                        groupTitle = c.getString(4),
                        logoUrl = c.getString(5),
                        streamUrl = c.getString(6),
                        isFavorite = c.getInt(7) == 1,
                        backupUrls = backups,
                        httpHeaders = decodeHeaders(c.getString(9)),
                        backupHeaders = decodeBackupHeaders(c.getString(10)),
                        sourcePlaylistUrl = c.getString(11).orEmpty()
                    )
                )
            }
        }
        return list
    }

    fun queryChannels(group: String? = null, favoritesOnly: Boolean = false, limit: Int? = null): List<LiveChannel> {
        val list = mutableListOf<LiveChannel>()
        val where = mutableListOf<String>()
        val args = mutableListOf<String>()
        if (favoritesOnly) where.add("is_favorite = 1")
        if (!group.isNullOrBlank()) {
            where.add("group_title = ?")
            args.add(group)
        }
        val whereClause = if (where.isEmpty()) "" else "WHERE " + where.joinToString(" AND ")
        val limitClause = if (limit != null && limit > 0) " LIMIT $limit" else ""
        val sql = "SELECT id, playlist_name, tvg_id, name, group_title, logo_url, stream_url, is_favorite, backup_urls, http_headers, backup_headers, source_playlist_url " +
            "FROM channels $whereClause ORDER BY is_favorite DESC, sort_order ASC$limitClause"

        readableDatabase.rawQuery(sql, args.toTypedArray()).use { c ->
            while (c.moveToNext()) {
                val rawBackups = c.getString(8).orEmpty()
                val backups = if (rawBackups.isBlank()) emptyList() else rawBackups.split("\n").filter { it.isNotBlank() }
                list.add(
                    LiveChannel(
                        id = c.getString(0),
                        playlistName = c.getString(1),
                        tvgId = c.getString(2),
                        name = c.getString(3),
                        groupTitle = c.getString(4),
                        logoUrl = c.getString(5),
                        streamUrl = c.getString(6),
                        isFavorite = c.getInt(7) == 1,
                        backupUrls = backups,
                        httpHeaders = decodeHeaders(c.getString(9)),
                        backupHeaders = decodeBackupHeaders(c.getString(10)),
                        sourcePlaylistUrl = c.getString(11).orEmpty()
                    )
                )
            }
        }
        return list
    }

    private fun encodeHeaders(headers: Map<String, String>): String {
        if (headers.isEmpty()) return ""
        return runCatching { JSONObject(headers).toString() }
            .onFailure { err ->
                runCatching { Log.w(TAG, "encodeHeaders failed: ${err.message}") }
                TelemetryReporter.recordSqliteErrorThrottled("iptv", "encode_headers", err)
            }
            .getOrDefault("")
    }

    private fun decodeHeaders(raw: String?): Map<String, String> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            val obj = JSONObject(raw)
            val map = LinkedHashMap<String, String>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next().trim()
                val v = obj.optString(k, "").trim()
                if (k.isNotEmpty() && v.isNotEmpty()) map[k] = v
            }
            if (map.isEmpty()) emptyMap() else map
        }.onFailure { err ->
            runCatching { Log.w(TAG, "decodeHeaders failed: ${err.message}") }
            TelemetryReporter.recordSqliteErrorThrottled("iptv", "decode_headers", err)
        }.getOrDefault(emptyMap())
    }

    private fun encodeBackupHeaders(map: Map<String, Map<String, String>>): String =
        encodeBackupHeadersJson(map)

    private fun decodeBackupHeaders(raw: String?): Map<String, Map<String, String>> =
        decodeBackupHeadersJson(raw)

    fun getCurrentProgramsMap(nowMs: Long = System.currentTimeMillis()): Map<String, EpgProgram> {
        val map = HashMap<String, EpgProgram>()
        readableDatabase.rawQuery(
            "SELECT channel_tvg_id, title, start_utc_ms, end_utc_ms FROM epg_programs WHERE start_utc_ms <= ? AND end_utc_ms > ?",
            arrayOf(nowMs.toString(), nowMs.toString())
        ).use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0)
                if (!map.containsKey(id)) {
                    map[id] = EpgProgram(id, c.getString(1), c.getLong(2), c.getLong(3))
                }
            }
        }
        return map
    }

    fun getProgramsInWindowMap(windowStartMs: Long, windowEndMs: Long): Map<String, List<EpgProgram>> {
        val map = HashMap<String, MutableList<EpgProgram>>()
        readableDatabase.rawQuery(
            "SELECT channel_tvg_id, title, start_utc_ms, end_utc_ms FROM epg_programs " +
                "WHERE end_utc_ms > ? AND start_utc_ms < ? ORDER BY start_utc_ms ASC",
            arrayOf(windowStartMs.toString(), windowEndMs.toString())
        ).use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0)
                val list = map.getOrPut(id) { mutableListOf() }
                list.add(EpgProgram(id, c.getString(1), c.getLong(2), c.getLong(3)))
            }
        }
        return map
    }

    private fun getMeta(key: String): String? {
        readableDatabase.rawQuery("SELECT value FROM sync_meta WHERE key = ?", arrayOf(key)).use { c ->
            return if (c.moveToFirst()) c.getString(0) else null
        }
    }

    private fun setMetaInternal(db: SQLiteDatabase, key: String, value: String) {
        val cv = ContentValues().apply {
            put("key", key)
            put("value", value)
        }
        db.insertWithOnConflict("sync_meta", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    companion object {
        private const val TAG = "WiHubIptvDb"

        @Volatile
        private var instance: IptvDatabase? = null

        fun getInstance(context: Context): IptvDatabase {
            instance?.let { return it }
            return synchronized(this) {
                instance ?: IptvDatabase(context.applicationContext).also { instance = it }
            }
        }

        fun encodeBackupHeadersJson(map: Map<String, Map<String, String>>): String {
            if (map.isEmpty()) return ""
            return runCatching {
                val root = JSONObject()
                map.forEach { (url, hdrs) ->
                    if (url.isNotBlank() && hdrs.isNotEmpty()) {
                        root.put(url, JSONObject(hdrs))
                    }
                }
                if (root.length() == 0) "" else root.toString()
            }.onFailure { err ->
                runCatching { Log.w(TAG, "encodeBackupHeaders failed: ${err.message}") }
                TelemetryReporter.recordSqliteErrorThrottled("iptv", "encode_backup_headers", err)
            }.getOrDefault("")
        }

        fun decodeBackupHeadersJson(raw: String?): Map<String, Map<String, String>> {
            if (raw.isNullOrBlank()) return emptyMap()
            return runCatching {
                val root = JSONObject(raw)
                val result = LinkedHashMap<String, Map<String, String>>()
                val urls = root.keys()
                while (urls.hasNext()) {
                    val u = urls.next().trim()
                    val inner = root.optJSONObject(u) ?: continue
                    val hdrMap = LinkedHashMap<String, String>()
                    val hKeys = inner.keys()
                    while (hKeys.hasNext()) {
                        val hk = hKeys.next().trim()
                        val hv = inner.optString(hk, "").trim()
                        if (hk.isNotEmpty() && hv.isNotEmpty()) hdrMap[hk] = hv
                    }
                    if (u.isNotEmpty() && hdrMap.isNotEmpty()) result[u] = hdrMap
                }
                if (result.isEmpty()) emptyMap() else result
            }.onFailure { err ->
                runCatching { Log.w(TAG, "decodeBackupHeaders failed: ${err.message}") }
                TelemetryReporter.recordSqliteErrorThrottled("iptv", "decode_backup_headers", err)
            }.getOrDefault(emptyMap())
        }
    }
}
