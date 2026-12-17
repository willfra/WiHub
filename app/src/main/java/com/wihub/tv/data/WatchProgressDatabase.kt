package com.wihub.tv.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.wihub.tv.billing.MonthlyUsageStats
import com.wihub.tv.billing.SyncLibraryItemRecord
import com.wihub.tv.billing.SyncWatchProgressRecord
import com.wihub.tv.catalog.EpisodeItem
import com.wihub.tv.catalog.MediaItemSummary
import com.wihub.tv.catalog.ReleaseDateUtils
import com.wihub.tv.player.PlaybackCreditsPolicy
import com.wihub.tv.telemetry.TelemetryReporter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong

data class WatchProgressItem(
    val contentId: String,
    val mediaType: String, // "movie" or "series"
    val title: String,
    val subtitle: String,
    val backdropUrl: String,
    val streamUrl: String,
    val externalDeepLink: String = "",
    val positionMs: Long,
    val durationMs: Long,
    val updatedAt: Long,
    val logoUrl: String = "",
    val streamLabel: String = "",
    val completed: Boolean = false,
    val sourceManifestUrl: String = ""
) {
    fun progressPercent(): Int {
        if (completed) return 100
        if (durationMs <= 0L) return if (positionMs > 0L) 15 else 8
        return ((positionMs.coerceIn(0L, durationMs) * 100L) / durationMs).toInt().coerceIn(0, 100)
    }

    fun isCompleted(): Boolean = completed ||
        PlaybackCreditsPolicy.isReachedCreditsOrCompleted(mediaType, positionMs, durationMs, null)

    fun remainingLabel(): String {
        if (isCompleted()) return "Assistido"
        if (durationMs <= 0L) return "Continuar"
        val remMin = ((durationMs - positionMs).coerceAtLeast(0L) / 60_000L).toInt()
        if (remMin <= 1) return "Quase no fim"
        val hours = remMin / 60
        val mins = remMin % 60
        return when {
            hours > 0 && mins > 0 -> "${hours}h ${mins}min restantes"
            hours > 0 -> "${hours}h restantes"
            else -> "$mins min restantes"
        }
    }

    fun toMediaSummary(): MediaItemSummary = MediaItemSummary(
        id = contentId.substringBefore(":"),
        type = mediaType,
        name = title,
        posterUrl = backdropUrl,
        backgroundUrl = backdropUrl,
        releaseInfo = subtitle,
        imdbRating = "",
        description = "",
        logoUrl = logoUrl,
        sourceManifestUrl = sourceManifestUrl
    )
}

enum class WatchNowKind {
    JUST_RELEASED,
    WATCH_LATER,
    UPCOMING_REMINDER
}

data class LibraryEntry(
    val item: MediaItemSummary,
    val savedAsUpcoming: Boolean = false,
    val addedAt: Long = 0L
)

data class WatchNowCandidate(
    val item: MediaItemSummary,
    val kind: WatchNowKind
)

class WatchProgressDatabase(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "wihub_watch.db", null, DB_VERSION) {

    init {
        runCatching { setWriteAheadLoggingEnabled(true) }
            .onFailure { err ->
                safeLogE(TAG, "Falha ao habilitar WAL no watch_progress", err)
                TelemetryReporter.recordSqliteErrorThrottled("watch_progress", "enable_wal", err)
            }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(buildCreateWatchProgressTableSql("watch_progress"))
        createUserLibraryTable(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            runCatching {
                db.execSQL("ALTER TABLE watch_progress ADD COLUMN logo_url TEXT NOT NULL DEFAULT ''")
            }.onFailure { safeLogE(TAG, "onUpgrade v2 failed", it) }
        }
        if (oldVersion < 3) {
            runCatching {
                db.execSQL("ALTER TABLE watch_progress ADD COLUMN stream_label TEXT NOT NULL DEFAULT ''")
            }.onFailure { safeLogE(TAG, "onUpgrade v3 failed", it) }
        }
        if (oldVersion < 4) {
            runCatching {
                db.execSQL("ALTER TABLE watch_progress ADD COLUMN completed INTEGER NOT NULL DEFAULT 0")
            }.onFailure { safeLogE(TAG, "onUpgrade v4 failed", it) }
            runCatching { createUserLibraryTable(db) }
                .onFailure { safeLogE(TAG, "onUpgrade v4 createUserLibraryTable failed", it) }
        }
        if (oldVersion < 5) {
            runCatching {
                db.execSQL("ALTER TABLE watch_progress ADD COLUMN hidden_from_continue INTEGER NOT NULL DEFAULT 0")
            }.onFailure { safeLogE(TAG, "onUpgrade v5 failed", it) }
        }
        if (oldVersion < 6) {
            runCatching {
                db.execSQL("ALTER TABLE watch_progress ADD COLUMN source_manifest_url TEXT NOT NULL DEFAULT ''")
            }.onFailure { safeLogE(TAG, "onUpgrade v6 failed", it) }
        }
        if (oldVersion < 7) {
            runCatching {
                db.execSQL("ALTER TABLE user_library ADD COLUMN released_at TEXT NOT NULL DEFAULT ''")
            }.onFailure { safeLogE(TAG, "onUpgrade v7 released_at failed", it) }
            runCatching {
                db.execSQL("ALTER TABLE user_library ADD COLUMN saved_as_upcoming INTEGER NOT NULL DEFAULT 0")
            }.onFailure { safeLogE(TAG, "onUpgrade v7 saved_as_upcoming failed", it) }
        }
        if (oldVersion < 8) {
            runCatching {
                db.execSQL("ALTER TABLE watch_progress ADD COLUMN external_deep_link TEXT NOT NULL DEFAULT ''")
            }.onFailure { safeLogE(TAG, "onUpgrade v8 failed", it) }
        }
        if (oldVersion < 9) {
            runCatching {
                val existingColumns = readTableColumns(db, "watch_progress")
                if (needsLegacyDeepLinkRebuild(existingColumns)) {
                    val statements = buildLegacyDeepLinkMigrationSqlStatements(existingColumns)
                    db.beginTransaction()
                    try {
                        statements.forEach { sql -> db.execSQL(sql) }
                        db.setTransactionSuccessful()
                    } finally {
                        db.endTransaction()
                    }
                }
            }.onFailure { safeLogE(TAG, "onUpgrade v9 watch_progress rebuild failed", it) }
        }
        if (oldVersion < 10) {
            runCatching {
                val wpCols = readTableColumns(db, "watch_progress")
                if ("deleted_at" !in wpCols) {
                    db.execSQL("ALTER TABLE watch_progress ADD COLUMN deleted_at INTEGER NOT NULL DEFAULT 0")
                }
                if ("sync_dirty" !in wpCols) {
                    db.execSQL("ALTER TABLE watch_progress ADD COLUMN sync_dirty INTEGER NOT NULL DEFAULT 1")
                }
                val libCols = readTableColumns(db, "user_library")
                if ("updated_at" !in libCols) {
                    db.execSQL("ALTER TABLE user_library ADD COLUMN updated_at INTEGER NOT NULL DEFAULT 0")
                    db.execSQL("UPDATE user_library SET updated_at = added_at WHERE updated_at = 0")
                }
                if ("deleted_at" !in libCols) {
                    db.execSQL("ALTER TABLE user_library ADD COLUMN deleted_at INTEGER NOT NULL DEFAULT 0")
                }
                if ("sync_dirty" !in libCols) {
                    db.execSQL("ALTER TABLE user_library ADD COLUMN sync_dirty INTEGER NOT NULL DEFAULT 1")
                }
            }.onFailure { safeLogE(TAG, "onUpgrade v10 cloud sync columns failed", it) }
        }
    }

    private fun readTableColumns(db: SQLiteDatabase, tableName: String): Set<String> {
        val columns = LinkedHashSet<String>()
        db.rawQuery("PRAGMA table_info($tableName)", null).use { c ->
            val nameIndex = c.getColumnIndex("name")
            while (c.moveToNext()) {
                val colName = if (nameIndex >= 0) c.getString(nameIndex) else c.getString(1)
                if (!colName.isNullOrBlank()) columns.add(colName)
            }
        }
        return columns
    }

    private fun createUserLibraryTable(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS user_library (
                list_type TEXT NOT NULL,
                content_id TEXT NOT NULL,
                media_type TEXT NOT NULL,
                name TEXT NOT NULL,
                poster_url TEXT NOT NULL,
                background_url TEXT NOT NULL,
                release_info TEXT NOT NULL,
                imdb_rating TEXT NOT NULL,
                description TEXT NOT NULL,
                logo_url TEXT NOT NULL DEFAULT '',
                source_manifest_url TEXT NOT NULL DEFAULT '',
                released_at TEXT NOT NULL DEFAULT '',
                saved_as_upcoming INTEGER NOT NULL DEFAULT 0,
                added_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL DEFAULT 0,
                deleted_at INTEGER NOT NULL DEFAULT 0,
                sync_dirty INTEGER NOT NULL DEFAULT 1,
                PRIMARY KEY (list_type, content_id)
            )
            """.trimIndent()
        )
    }

    fun upsert(item: WatchProgressItem) {
        val db = writableDatabase
        val isDone = item.isCompleted()
        val cv = ContentValues().apply {
            put("content_id", item.contentId)
            put("media_type", item.mediaType)
            put("title", item.title)
            put("subtitle", item.subtitle)
            put("backdrop_url", item.backdropUrl)
            put("stream_url", item.streamUrl)
            put("external_deep_link", "")
            put("position_ms", if (isDone && item.durationMs > 0L) item.durationMs else item.positionMs)
            put("duration_ms", item.durationMs)
            put("updated_at", item.updatedAt)
            put("logo_url", item.logoUrl)
            put("stream_label", item.streamLabel)
            put("completed", if (isDone) 1 else 0)
            put("hidden_from_continue", 0)
            put("source_manifest_url", item.sourceManifestUrl)
            put("deleted_at", 0L)
            put("sync_dirty", 1)
        }
        val rowId = db.insertWithOnConflict("watch_progress", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        handleUpsertRowId(rowId, item.contentId) {
            updateWatchedCache(item.mediaType, item.contentId, completed = isDone)
            val baseId = item.contentId.substringBefore(":").trim()
            removeFromLibrary(LIST_WATCH_LATER, item.contentId)
            if (baseId.isNotEmpty() && baseId != item.contentId.trim()) {
                removeFromLibrary(LIST_WATCH_LATER, baseId)
            }
            bumpDataVersion()
            notifyLocalMutation()
        }
    }

    /** Removes an item ONLY from Home "Continuar assistindo", preserving it in "Minha área" history. */
    fun hideFromContinueWatching(contentId: String) {
        val now = System.currentTimeMillis()
        val cv = ContentValues().apply {
            put("hidden_from_continue", 1)
            put("updated_at", now)
            put("sync_dirty", 1)
        }
        writableDatabase.update("watch_progress", cv, "content_id = ?", arrayOf(contentId))
        bumpDataVersion()
        notifyLocalMutation()
    }

    /** Soft-deletes (tombstone) an item from Watch History & Continue Watching so deletion syncs across devices. */
    fun remove(contentId: String) {
        val cleanId = contentId.trim()
        if (cleanId.isEmpty()) return
        val now = System.currentTimeMillis()
        val cv = ContentValues().apply {
            put("deleted_at", now)
            put("updated_at", now)
            put("completed", 0)
            put("sync_dirty", 1)
        }
        writableDatabase.update("watch_progress", cv, "content_id = ?", arrayOf(cleanId))
        updateWatchedCache("movie", cleanId, completed = false)
        updateWatchedCache("series", cleanId, completed = false)
        bumpDataVersion()
        notifyLocalMutation()
    }

    // -------------------------------------------------------------------------
    // Watched state management (Movies, Series & Individual Episodes)
    // -------------------------------------------------------------------------

    fun markTitleWatched(item: MediaItemSummary, nowMs: Long = System.currentTimeMillis()) {
        val cleanId = item.id.trim()
        if (cleanId.isEmpty()) return
        val wp = WatchProgressItem(
            contentId = cleanId,
            mediaType = item.type,
            title = item.name,
            subtitle = item.releaseInfo,
            backdropUrl = item.bestBackdrop().ifBlank { item.posterUrl },
            streamUrl = "",
            positionMs = 1L,
            durationMs = 1L,
            updatedAt = nowMs,
            logoUrl = item.logoUrl,
            completed = true,
            sourceManifestUrl = item.sourceManifestUrl
        )
        upsert(wp)
    }

    fun unmarkTitleWatched(mediaType: String, contentId: String, nowMs: Long = System.currentTimeMillis()) {
        val cleanId = contentId.trim()
        if (cleanId.isEmpty()) return
        val cv = ContentValues().apply {
            put("completed", 0)
            put("position_ms", 0L)
            put("hidden_from_continue", 1)
            put("deleted_at", nowMs)
            put("updated_at", nowMs)
            put("sync_dirty", 1)
        }
        writableDatabase.update("watch_progress", cv, "content_id = ?", arrayOf(cleanId))
        updateWatchedCache(mediaType, cleanId, completed = false)
        bumpDataVersion()
        notifyLocalMutation()
    }

    fun markEpisodeWatched(
        series: MediaItemSummary,
        episode: EpisodeItem,
        allReleasedEpisodes: List<EpisodeItem> = emptyList(),
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        val epId = episode.id.trim()
        if (epId.isEmpty()) return false
        val wp = WatchProgressItem(
            contentId = epId,
            mediaType = "series",
            title = series.name,
            subtitle = "T${episode.season} E${episode.episode} · ${episode.title}",
            backdropUrl = episode.thumbnailUrl.ifBlank { series.bestBackdrop() },
            streamUrl = "",
            positionMs = 1L,
            durationMs = 1L,
            updatedAt = nowMs,
            logoUrl = series.logoUrl,
            completed = true,
            sourceManifestUrl = series.sourceManifestUrl
        )
        upsert(wp)
        return if (allReleasedEpisodes.isNotEmpty()) {
            syncSeriesCompletionFromEpisodes(series, allReleasedEpisodes, nowMs + 1L)
        } else {
            false
        }
    }

    fun unmarkEpisodeWatched(
        seriesId: String,
        episodeId: String,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val cleanEpId = episodeId.trim()
        val cleanSeriesId = seriesId.trim()
        if (cleanEpId.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            val epCv = ContentValues().apply {
                put("completed", 0)
                put("position_ms", 0L)
                put("deleted_at", nowMs)
                put("updated_at", nowMs)
                put("sync_dirty", 1)
            }
            db.update("watch_progress", epCv, "content_id = ?", arrayOf(cleanEpId))
            updateWatchedCache("series", cleanEpId, completed = false)

            // If an episode is unmarked, the parent series is no longer 100% watched
            if (cleanSeriesId.isNotEmpty() && isTitleWatchedCached("series", cleanSeriesId)) {
                val seriesCv = ContentValues().apply {
                    put("completed", 0)
                    put("deleted_at", nowMs)
                    put("updated_at", nowMs)
                    put("sync_dirty", 1)
                }
                db.update("watch_progress", seriesCv, "content_id = ?", arrayOf(cleanSeriesId))
                updateWatchedCache("series", cleanSeriesId, completed = false)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        bumpDataVersion()
        notifyLocalMutation()
    }

    fun markSeriesWatched(
        series: MediaItemSummary,
        releasedEpisodes: List<EpisodeItem>,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val cleanSeriesId = series.id.trim()
        if (cleanSeriesId.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            // Mark every released episode as completed
            releasedEpisodes.forEach { ep ->
                val epId = ep.id.trim()
                if (epId.isNotEmpty()) {
                    val cv = ContentValues().apply {
                        put("content_id", epId)
                        put("media_type", "series")
                        put("title", series.name)
                        put("subtitle", "T${ep.season} E${ep.episode} · ${ep.title}")
                        put("backdrop_url", ep.thumbnailUrl.ifBlank { series.bestBackdrop() })
                        put("stream_url", "")
                        put("external_deep_link", "")
                        put("position_ms", 1L)
                        put("duration_ms", 1L)
                        put("updated_at", nowMs)
                        put("logo_url", series.logoUrl)
                        put("stream_label", "")
                        put("completed", 1)
                        put("hidden_from_continue", 1)
                        put("source_manifest_url", series.sourceManifestUrl)
                        put("deleted_at", 0L)
                        put("sync_dirty", 1)
                    }
                    db.insertWithOnConflict("watch_progress", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
                    updateWatchedCache("series", epId, completed = true)
                }
            }
            // Mark the parent series itself as completed
            val seriesCv = ContentValues().apply {
                put("content_id", cleanSeriesId)
                put("media_type", "series")
                put("title", series.name)
                put("subtitle", series.releaseInfo)
                put("backdrop_url", series.bestBackdrop().ifBlank { series.posterUrl })
                put("stream_url", "")
                put("external_deep_link", "")
                put("position_ms", 1L)
                put("duration_ms", 1L)
                put("updated_at", nowMs)
                put("logo_url", series.logoUrl)
                put("stream_label", "")
                put("completed", 1)
                put("hidden_from_continue", 1)
                put("source_manifest_url", series.sourceManifestUrl)
                put("deleted_at", 0L)
                put("sync_dirty", 1)
            }
            db.insertWithOnConflict("watch_progress", null, seriesCv, SQLiteDatabase.CONFLICT_REPLACE)
            updateWatchedCache("series", cleanSeriesId, completed = true)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        removeFromLibrary(LIST_WATCH_LATER, cleanSeriesId)
        bumpDataVersion()
        notifyLocalMutation()
    }

    fun unmarkSeriesWatched(
        seriesId: String,
        episodes: List<EpisodeItem> = emptyList(),
        nowMs: Long = System.currentTimeMillis()
    ) {
        val cleanSeriesId = seriesId.trim()
        if (cleanSeriesId.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            val cv = ContentValues().apply {
                put("completed", 0)
                put("position_ms", 0L)
                put("deleted_at", nowMs)
                put("updated_at", nowMs)
                put("sync_dirty", 1)
            }
            db.update("watch_progress", cv, "content_id = ? OR content_id LIKE ?", arrayOf(cleanSeriesId, "$cleanSeriesId:%"))
            updateWatchedCache("series", cleanSeriesId, completed = false)
            episodes.forEach { ep -> updateWatchedCache("series", ep.id.trim(), completed = false) }
            // Also prune any cached episode IDs for this series
            cachedWatchedEpisodeIds = cachedWatchedEpisodeIds.filterNot { it.startsWith("$cleanSeriesId:") }.toSet()
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        bumpDataVersion()
        notifyLocalMutation()
    }

    /**
     * Checks if every released episode of [series] is watched; if so, marks the parent series
     * as completed automatically so it transforms into a watched shelf spine across all screens.
     */
    fun syncSeriesCompletionFromEpisodes(
        series: MediaItemSummary,
        releasedEpisodes: List<EpisodeItem>,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        val cleanSeriesId = series.id.trim()
        if (cleanSeriesId.isEmpty() || releasedEpisodes.isEmpty()) return false
        val watchedForSeries = queryCompletedEpisodeIdsForSeries(cleanSeriesId)
        val releasedIds = releasedEpisodes.map { it.id.trim() }.filter { it.isNotEmpty() }
        val allDone = isSeriesCompletedFromEpisodes(releasedIds, watchedForSeries)
        val wasDone = isTitleWatchedCached("series", cleanSeriesId)
        if (allDone && !wasDone) {
            markTitleWatched(series, nowMs)
            return true
        } else if (!allDone && wasDone) {
            unmarkTitleWatched("series", cleanSeriesId, nowMs)
            return false
        }
        return allDone
    }

    private fun queryCompletedEpisodeIdsForSeries(seriesId: String): Set<String> {
        val out = HashSet<String>()
        readableDatabase.rawQuery(
            "SELECT content_id FROM watch_progress WHERE content_id LIKE ? AND completed = 1 AND deleted_at = 0",
            arrayOf("$seriesId:%")
        ).use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0)?.trim().orEmpty()
                if (id.isNotEmpty()) out.add(id)
            }
        }
        return out
    }

    /**
     * Non-blocking watched toggle for poster cards (movies or whole series).
     */
    fun toggleTitleWatchedCached(item: MediaItemSummary): Boolean {
        val cleanId = item.id.trim()
        if (cleanId.isEmpty()) return false
        val wasWatched = isTitleWatchedCached(item.type, cleanId)
        val nextWatched = !wasWatched
        updateWatchedCache(item.type, cleanId, completed = nextWatched)
        bumpDataVersion()
        ioScope.launch {
            if (nextWatched) {
                if (item.type == "series") {
                    markSeriesWatched(item, emptyList())
                } else {
                    markTitleWatched(item)
                }
            } else {
                if (item.type == "series") {
                    unmarkSeriesWatched(cleanId)
                } else {
                    unmarkTitleWatched(item.type, cleanId)
                }
            }
        }
        return nextWatched
    }

    /**
     * Home "Continuar assistindo": only genuinely in-progress items (>= 60s watched),
     * not completed, not hidden, and not soft-deleted.
     */
    fun listRecent(limit: Int = 12): List<WatchProgressItem> =
        queryWatchProgress(buildRecentContinueWhereClause(limit))

    /** User Area "Assistidos e onde parou": complete watch history (excluding soft-deleted items). */
    fun listWatchedHistory(limit: Int = 30): List<WatchProgressItem> =
        queryWatchProgress("WHERE deleted_at = 0 ORDER BY updated_at DESC LIMIT $limit")

    fun computeMonthlyUsageStats(nowMs: Long = System.currentTimeMillis()): MonthlyUsageStats {
        val cutoff = nowMs - 30L * 24L * 60L * 60L * 1000L
        var titles = 0
        var totalMs = 0L
        runCatching {
            readableDatabase.rawQuery(
                "SELECT COUNT(DISTINCT CASE WHEN instr(content_id, ':') > 0 THEN substr(content_id, 1, instr(content_id, ':') - 1) ELSE content_id END), " +
                    "COALESCE(SUM(CASE WHEN completed = 1 AND duration_ms > position_ms THEN duration_ms ELSE position_ms END), 0) " +
                    "FROM watch_progress WHERE deleted_at = 0 AND updated_at >= ? AND position_ms >= ?",
                arrayOf(cutoff.toString(), MIN_CONTINUE_POSITION_MS.toString())
            ).use { c ->
                if (c.moveToFirst()) {
                    titles = c.getInt(0).coerceAtLeast(0)
                    totalMs = c.getLong(1).coerceAtLeast(0L)
                }
            }
        }.onFailure { err ->
            safeLogE(TAG, "Falha em computeMonthlyUsageStats", err)
            TelemetryReporter.recordSqliteErrorThrottled("watch_progress", "computeMonthlyUsageStats", err)
        }
        return MonthlyUsageStats(
            titlesWatched30d = titles,
            minutesWatched30d = (totalMs / 60_000L).toInt().coerceAtLeast(0),
            liveSessions30d = 0
        )
    }

    private fun queryWatchProgress(clause: String): List<WatchProgressItem> {
        val list = mutableListOf<WatchProgressItem>()
        readableDatabase.rawQuery(
            "SELECT content_id, media_type, title, subtitle, backdrop_url, stream_url, external_deep_link, position_ms, duration_ms, updated_at, logo_url, stream_label, completed, source_manifest_url " +
                "FROM watch_progress $clause",
            null
        ).use { c ->
            while (c.moveToNext()) {
                list.add(
                    WatchProgressItem(
                        contentId = c.getString(0),
                        mediaType = c.getString(1),
                        title = c.getString(2),
                        subtitle = c.getString(3),
                        backdropUrl = c.getString(4),
                        streamUrl = c.getString(5),
                        externalDeepLink = c.getString(6),
                        positionMs = c.getLong(7),
                        durationMs = c.getLong(8),
                        updatedAt = c.getLong(9),
                        logoUrl = c.getString(10),
                        streamLabel = c.getString(11),
                        completed = c.getInt(12) == 1,
                        sourceManifestUrl = c.getString(13).orEmpty()
                    )
                )
            }
        }
        return list
    }

    // -------------------------------------------------------------------------
    // Personal Library: Favoritos & Assistir depois (cloud-synced)
    // -------------------------------------------------------------------------
    fun isInLibrary(listType: String, contentId: String): Boolean {
        val cleanId = contentId.trim()
        if (cleanId.isEmpty()) return false
        readableDatabase.rawQuery(
            "SELECT 1 FROM user_library WHERE list_type = ? AND content_id = ? AND deleted_at = 0 LIMIT 1",
            arrayOf(listType, cleanId)
        ).use { c -> return c.moveToFirst() }
    }

    fun toggleLibrary(listType: String, item: MediaItemSummary): Boolean {
        val cleanId = item.id.trim()
        if (cleanId.isEmpty()) return false
        return if (isInLibrary(listType, cleanId)) {
            removeFromLibrary(listType, cleanId)
            false
        } else {
            addToLibrary(listType, item)
            true
        }
    }

    fun addToLibrary(listType: String, item: MediaItemSummary) {
        val cleanId = item.id.trim()
        val isUpcomingNow = item.isUpcoming()
        val now = System.currentTimeMillis()
        val cv = ContentValues().apply {
            put("list_type", listType)
            put("content_id", cleanId)
            put("media_type", item.type)
            put("name", item.name)
            put("poster_url", item.posterUrl)
            put("background_url", item.backgroundUrl)
            put("release_info", item.releaseInfo)
            put("imdb_rating", item.imdbRating)
            put("description", item.description)
            put("logo_url", item.logoUrl)
            put("source_manifest_url", item.sourceManifestUrl)
            put("released_at", item.releasedAt)
            put("saved_as_upcoming", if (isUpcomingNow) 1 else 0)
            put("added_at", now)
            put("updated_at", now)
            put("deleted_at", 0L)
            put("sync_dirty", 1)
        }
        writableDatabase.insertWithOnConflict("user_library", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        updateCacheOnAdd(listType, cleanId)
        if (listType == LIST_WATCH_LATER) {
            cachedNewlyReleasedIds = cachedNewlyReleasedIds - cleanId
        }
        bumpDataVersion()
        notifyLocalMutation()
    }

    fun updateLibraryReleaseDate(contentId: String, releasedAt: String) {
        val cleanId = contentId.trim()
        val cleanDate = releasedAt.trim()
        if (cleanId.isEmpty() || cleanDate.isEmpty()) return
        val cv = ContentValues().apply {
            put("released_at", cleanDate)
            put("updated_at", System.currentTimeMillis())
            put("sync_dirty", 1)
        }
        val updated = writableDatabase.update(
            "user_library",
            cv,
            "content_id = ? AND deleted_at = 0 AND (released_at = '' OR length(released_at) < length(?))",
            arrayOf(cleanId, cleanDate)
        )
        if (updated > 0) {
            refreshLibraryMemoryCache()
            bumpDataVersion()
            notifyLocalMutation()
        }
    }

    fun removeFromLibrary(listType: String, contentId: String) {
        val cleanId = contentId.trim()
        if (cleanId.isEmpty()) return
        val now = System.currentTimeMillis()
        val cv = ContentValues().apply {
            put("deleted_at", now)
            put("updated_at", now)
            put("sync_dirty", 1)
        }
        writableDatabase.update(
            "user_library",
            cv,
            "list_type = ? AND content_id = ? AND deleted_at = 0",
            arrayOf(listType, cleanId)
        )
        updateCacheOnRemove(listType, cleanId)
        if (listType == LIST_WATCH_LATER) {
            cachedNewlyReleasedIds = cachedNewlyReleasedIds - cleanId
        }
        bumpDataVersion()
        notifyLocalMutation()
    }

    fun toggleLibraryCached(listType: String, item: MediaItemSummary): Boolean {
        val cleanId = item.id.trim()
        if (cleanId.isEmpty()) return false
        val wasIn = if (listType == LIST_FAVORITE) {
            isFavoriteCached(cleanId)
        } else {
            isWatchLaterCached(cleanId)
        }
        if (wasIn) {
            updateCacheOnRemove(listType, cleanId)
        } else {
            updateCacheOnAdd(listType, cleanId)
        }
        bumpDataVersion()
        ioScope.launch {
            if (wasIn) {
                removeFromLibrary(listType, cleanId)
            } else {
                addToLibrary(listType, item)
            }
        }
        return !wasIn
    }

    fun latestInLibrary(listType: String): MediaItemSummary? = listLibrary(listType, limit = 1).firstOrNull()

    fun pickWatchNowCandidate(nowMs: Long = System.currentTimeMillis()): WatchNowCandidate? {
        val entries = listLibraryEntries(LIST_WATCH_LATER, limit = 50)
        return selectWatchNowCandidate(entries, nowMs)
    }

    fun refreshLibraryMemoryCache(nowMs: Long = System.currentTimeMillis()) {
        val favs = HashSet<String>()
        val later = HashSet<String>()
        val newlyReleased = HashSet<String>()
        readableDatabase.rawQuery(
            "SELECT list_type, content_id, release_info, released_at, saved_as_upcoming FROM user_library WHERE deleted_at = 0",
            null
        ).use { c ->
            while (c.moveToNext()) {
                val lt = c.getString(0)
                val id = c.getString(1)
                val relInfo = c.getString(2).orEmpty()
                val relAt = c.getString(3).orEmpty()
                val savedUp = c.getInt(4) == 1
                if (lt == LIST_FAVORITE) {
                    favs.add(id)
                } else if (lt == LIST_WATCH_LATER) {
                    later.add(id)
                    if (ReleaseDateUtils.isNewlyReleasedSinceSaved(relAt, relInfo, savedUp, nowMs)) {
                        newlyReleased.add(id)
                    }
                }
            }
        }

        val watchedMovies = HashSet<String>()
        val watchedSeries = HashSet<String>()
        val watchedEpisodes = HashSet<String>()
        readableDatabase.rawQuery(
            "SELECT content_id, media_type FROM watch_progress WHERE completed = 1 AND deleted_at = 0",
            null
        ).use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0)?.trim().orEmpty()
                val mt = c.getString(1)?.trim().orEmpty()
                if (id.isEmpty()) continue
                when {
                    mt == "series" && id.contains(":") -> watchedEpisodes.add(id)
                    mt == "series" -> watchedSeries.add(id)
                    else -> watchedMovies.add(id)
                }
            }
        }

        cachedFavoriteIds = favs
        cachedWatchLaterIds = later
        cachedNewlyReleasedIds = newlyReleased
        cachedWatchedMovieIds = watchedMovies
        cachedWatchedSeriesIds = watchedSeries
        cachedWatchedEpisodeIds = watchedEpisodes
        libraryCacheLoaded = true
    }

    fun listLibraryEntries(listType: String, limit: Int = 50): List<LibraryEntry> {
        val list = mutableListOf<LibraryEntry>()
        readableDatabase.rawQuery(
            "SELECT content_id, media_type, name, poster_url, background_url, release_info, imdb_rating, description, logo_url, source_manifest_url, released_at, saved_as_upcoming, added_at " +
                "FROM user_library WHERE list_type = ? AND deleted_at = 0 ORDER BY added_at DESC LIMIT $limit",
            arrayOf(listType)
        ).use { c ->
            while (c.moveToNext()) {
                val summary = MediaItemSummary(
                    id = c.getString(0),
                    type = c.getString(1),
                    name = c.getString(2),
                    posterUrl = c.getString(3),
                    backgroundUrl = c.getString(4),
                    releaseInfo = c.getString(5),
                    imdbRating = c.getString(6),
                    description = c.getString(7),
                    logoUrl = c.getString(8),
                    sourceManifestUrl = c.getString(9),
                    releasedAt = c.getString(10).orEmpty()
                )
                list.add(
                    LibraryEntry(
                        item = summary,
                        savedAsUpcoming = c.getInt(11) == 1,
                        addedAt = c.getLong(12)
                    )
                )
            }
        }
        return list
    }

    fun listLibrary(listType: String, limit: Int = 50): List<MediaItemSummary> =
        listLibraryEntries(listType, limit).map { it.item }

    // -------------------------------------------------------------------------
    // Cloud Sync Delta Helpers (LWW + Tombstones)
    // -------------------------------------------------------------------------

    fun getDirtyWatchProgressForSync(limit: Int = 400): List<SyncWatchProgressRecord> {
        val out = mutableListOf<SyncWatchProgressRecord>()
        readableDatabase.rawQuery(
            "SELECT content_id, media_type, title, subtitle, backdrop_url, stream_url, position_ms, duration_ms, logo_url, stream_label, completed, hidden_from_continue, source_manifest_url, updated_at, deleted_at " +
                "FROM watch_progress WHERE sync_dirty = 1 ORDER BY updated_at ASC LIMIT $limit",
            null
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    SyncWatchProgressRecord(
                        contentId = c.getString(0),
                        mediaType = c.getString(1),
                        title = c.getString(2),
                        subtitle = c.getString(3),
                        backdropUrl = c.getString(4),
                        streamUrl = c.getString(5),
                        positionMs = c.getLong(6),
                        durationMs = c.getLong(7),
                        logoUrl = c.getString(8),
                        streamLabel = c.getString(9),
                        completed = c.getInt(10) == 1,
                        hiddenFromContinue = c.getInt(11) == 1,
                        sourceManifestUrl = c.getString(12).orEmpty(),
                        updatedAtMs = c.getLong(13),
                        deletedAtMs = c.getLong(14)
                    )
                )
            }
        }
        return out
    }

    fun getDirtyLibraryItemsForSync(limit: Int = 400): List<SyncLibraryItemRecord> {
        val out = mutableListOf<SyncLibraryItemRecord>()
        readableDatabase.rawQuery(
            "SELECT list_type, content_id, media_type, name, poster_url, background_url, release_info, imdb_rating, description, logo_url, source_manifest_url, released_at, saved_as_upcoming, added_at, updated_at, deleted_at " +
                "FROM user_library WHERE sync_dirty = 1 ORDER BY updated_at ASC LIMIT $limit",
            null
        ).use { c ->
            while (c.moveToNext()) {
                val addedAt = c.getLong(13)
                val updatedAt = c.getLong(14).takeIf { it > 0L } ?: addedAt
                out.add(
                    SyncLibraryItemRecord(
                        listType = c.getString(0),
                        contentId = c.getString(1),
                        mediaType = c.getString(2),
                        name = c.getString(3),
                        posterUrl = c.getString(4),
                        backgroundUrl = c.getString(5),
                        releaseInfo = c.getString(6),
                        imdbRating = c.getString(7),
                        description = c.getString(8),
                        logoUrl = c.getString(9),
                        sourceManifestUrl = c.getString(10),
                        releasedAt = c.getString(11),
                        savedAsUpcoming = c.getInt(12) == 1,
                        addedAtMs = addedAt,
                        updatedAtMs = updatedAt,
                        deletedAtMs = c.getLong(15)
                    )
                )
            }
        }
        return out
    }

    fun clearDirtyFlags(
        watchRecords: List<SyncWatchProgressRecord>,
        libraryRecords: List<SyncLibraryItemRecord>
    ) {
        if (watchRecords.isEmpty() && libraryRecords.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            val cleanCv = ContentValues().apply { put("sync_dirty", 0) }
            watchRecords.forEach { w ->
                db.update(
                    "watch_progress",
                    cleanCv,
                    "content_id = ? AND updated_at <= ?",
                    arrayOf(w.contentId, w.updatedAtMs.toString())
                )
            }
            libraryRecords.forEach { l ->
                db.update(
                    "user_library",
                    cleanCv,
                    "list_type = ? AND content_id = ? AND updated_at <= ?",
                    arrayOf(l.listType, l.contentId, l.updatedAtMs.toString())
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /**
     * Merges remote delta rows using Last-Write-Wins without re-marking them dirty.
     * Returns true if any local row was created or updated.
     */
    fun mergeRemoteMediaDelta(
        watchItems: List<SyncWatchProgressRecord>,
        libraryItems: List<SyncLibraryItemRecord>
    ): Boolean {
        if (watchItems.isEmpty() && libraryItems.isEmpty()) return false
        val db = writableDatabase
        var anyChanged = false
        db.beginTransaction()
        try {
            watchItems.forEach { r ->
                val localUpdated = readWatchProgressUpdatedAt(db, r.contentId)
                if (localUpdated == null || r.updatedAtMs >= localUpdated) {
                    val cv = ContentValues().apply {
                        put("content_id", r.contentId)
                        put("media_type", r.mediaType)
                        put("title", r.title)
                        put("subtitle", r.subtitle)
                        put("backdrop_url", r.backdropUrl)
                        put("stream_url", r.streamUrl)
                        put("external_deep_link", "")
                        put("position_ms", r.positionMs)
                        put("duration_ms", r.durationMs)
                        put("updated_at", r.updatedAtMs)
                        put("logo_url", r.logoUrl)
                        put("stream_label", r.streamLabel)
                        put("completed", if (r.completed) 1 else 0)
                        put("hidden_from_continue", if (r.hiddenFromContinue) 1 else 0)
                        put("source_manifest_url", r.sourceManifestUrl)
                        put("deleted_at", r.deletedAtMs)
                        put("sync_dirty", 0)
                    }
                    db.insertWithOnConflict("watch_progress", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
                    anyChanged = true
                }
            }

            libraryItems.forEach { l ->
                val localUpdated = readLibraryUpdatedAt(db, l.listType, l.contentId)
                if (localUpdated == null || l.updatedAtMs >= localUpdated) {
                    val cv = ContentValues().apply {
                        put("list_type", l.listType)
                        put("content_id", l.contentId)
                        put("media_type", l.mediaType)
                        put("name", l.name)
                        put("poster_url", l.posterUrl)
                        put("background_url", l.backgroundUrl)
                        put("release_info", l.releaseInfo)
                        put("imdb_rating", l.imdbRating)
                        put("description", l.description)
                        put("logo_url", l.logoUrl)
                        put("source_manifest_url", l.sourceManifestUrl)
                        put("released_at", l.releasedAt)
                        put("saved_as_upcoming", if (l.savedAsUpcoming) 1 else 0)
                        put("added_at", l.addedAtMs)
                        put("updated_at", l.updatedAtMs)
                        put("deleted_at", l.deletedAtMs)
                        put("sync_dirty", 0)
                    }
                    db.insertWithOnConflict("user_library", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
                    anyChanged = true
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }

        if (anyChanged) {
            refreshLibraryMemoryCache()
            bumpDataVersion()
        }
        return anyChanged
    }

    private fun readWatchProgressUpdatedAt(db: SQLiteDatabase, contentId: String): Long? {
        db.rawQuery("SELECT updated_at FROM watch_progress WHERE content_id = ? LIMIT 1", arrayOf(contentId))
            .use { c -> return if (c.moveToFirst()) c.getLong(0) else null }
    }

    private fun readLibraryUpdatedAt(db: SQLiteDatabase, listType: String, contentId: String): Long? {
        db.rawQuery(
            "SELECT updated_at FROM user_library WHERE list_type = ? AND content_id = ? LIMIT 1",
            arrayOf(listType, contentId)
        ).use { c -> return if (c.moveToFirst()) c.getLong(0) else null }
    }

    companion object {
        private const val TAG = "WiHubWatchDb"
        const val DB_VERSION = 10
        const val LIST_FAVORITE = "favorite"
        const val LIST_WATCH_LATER = "watch_later"
        const val MIN_CONTINUE_POSITION_MS = 60_000L // >= 60s watched

        @Volatile
        private var instance: WatchProgressDatabase? = null

        @Volatile
        var onLocalMutationListener: (() -> Unit)? = null

        @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
        private val dbDispatcher = Dispatchers.IO.limitedParallelism(1)
        val ioScope: CoroutineScope = CoroutineScope(SupervisorJob() + dbDispatcher)
        val dataVersion: AtomicLong = AtomicLong(0L)
        private val _dataVersionFlow = MutableStateFlow(0L)
        val dataVersionFlow: StateFlow<Long> = _dataVersionFlow.asStateFlow()
        private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

        internal fun bumpDataVersion(): Long {
            val next = dataVersion.incrementAndGet()
            _dataVersionFlow.value = next
            return next
        }

        private fun notifyLocalMutation() {
            runCatching { onLocalMutationListener?.invoke() }
        }

        internal fun safeLogE(tag: String, message: String, error: Throwable? = null) {
            runCatching {
                if (error != null) Log.e(tag, message, error) else Log.e(tag, message)
            }
        }

        fun buildCreateWatchProgressTableSql(tableName: String = "watch_progress"): String =
            """
            CREATE TABLE $tableName (
                content_id TEXT PRIMARY KEY,
                media_type TEXT NOT NULL,
                title TEXT NOT NULL,
                subtitle TEXT NOT NULL,
                backdrop_url TEXT NOT NULL,
                stream_url TEXT NOT NULL,
                external_deep_link TEXT NOT NULL DEFAULT '',
                position_ms INTEGER NOT NULL,
                duration_ms INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                logo_url TEXT NOT NULL DEFAULT '',
                stream_label TEXT NOT NULL DEFAULT '',
                completed INTEGER NOT NULL DEFAULT 0,
                hidden_from_continue INTEGER NOT NULL DEFAULT 0,
                source_manifest_url TEXT NOT NULL DEFAULT '',
                deleted_at INTEGER NOT NULL DEFAULT 0,
                sync_dirty INTEGER NOT NULL DEFAULT 1
            )
            """.trimIndent()

        fun needsLegacyDeepLinkRebuild(columns: Set<String>): Boolean =
            columns.any { it.equals("stremio_deep_link", ignoreCase = true) }

        fun buildLegacyDeepLinkMigrationSqlStatements(existingColumns: Set<String>): List<String> {
            if (!needsLegacyDeepLinkRebuild(existingColumns)) return emptyList()
            val normalized = existingColumns.map { it.lowercase() }.toSet()
            val hasExternal = "external_deep_link" in normalized
            val externalLinkExpr = if (hasExternal) {
                "COALESCE(NULLIF(external_deep_link, ''), stremio_deep_link, '')"
            } else {
                "COALESCE(stremio_deep_link, '')"
            }
            val logoExpr = if ("logo_url" in normalized) "COALESCE(logo_url, '')" else "''"
            val streamLabelExpr = if ("stream_label" in normalized) "COALESCE(stream_label, '')" else "''"
            val completedExpr = if ("completed" in normalized) "COALESCE(completed, 0)" else "0"
            val hiddenExpr = if ("hidden_from_continue" in normalized) "COALESCE(hidden_from_continue, 0)" else "0"
            val manifestExpr = if ("source_manifest_url" in normalized) "COALESCE(source_manifest_url, '')" else "''"

            val copySql = """
                INSERT OR REPLACE INTO watch_progress_new (
                    content_id, media_type, title, subtitle, backdrop_url, stream_url,
                    external_deep_link, position_ms, duration_ms, updated_at,
                    logo_url, stream_label, completed, hidden_from_continue, source_manifest_url
                )
                SELECT
                    content_id, media_type, title, subtitle, backdrop_url, stream_url,
                    $externalLinkExpr, position_ms, duration_ms, updated_at,
                    $logoExpr, $streamLabelExpr, $completedExpr, $hiddenExpr, $manifestExpr
                FROM watch_progress
            """.trimIndent()

            return listOf(
                "DROP TABLE IF EXISTS watch_progress_new",
                buildCreateWatchProgressTableSql("watch_progress_new"),
                copySql,
                "DROP TABLE watch_progress",
                "ALTER TABLE watch_progress_new RENAME TO watch_progress"
            )
        }

        fun buildRecentContinueWhereClause(limit: Int = 12): String =
            "WHERE deleted_at = 0 AND completed = 0 AND hidden_from_continue = 0 " +
                "AND position_ms >= $MIN_CONTINUE_POSITION_MS " +
                "ORDER BY updated_at DESC LIMIT $limit"

        fun handleUpsertRowId(
            rowId: Long,
            contentId: String,
            onSuccess: () -> Unit
        ): Boolean {
            if (rowId == -1L) {
                safeLogE(TAG, "Falha ao gravar watch_progress (rowId=-1) para contentId=$contentId")
                return false
            }
            onSuccess()
            return true
        }

        /** Pure helper checking whether every released episode of a series is watched. */
        fun isSeriesCompletedFromEpisodes(
            releasedEpisodeIds: Collection<String>,
            watchedEpisodeIds: Set<String>
        ): Boolean {
            val cleanReleased = releasedEpisodeIds.map { it.trim() }.filter { it.isNotEmpty() }
            if (cleanReleased.isEmpty()) return false
            return cleanReleased.all { it in watchedEpisodeIds }
        }

        fun getInstance(context: Context): WatchProgressDatabase {
            instance?.let { return it }
            return synchronized(this) {
                instance ?: WatchProgressDatabase(context.applicationContext).also { instance = it }
            }
        }

        suspend fun <T> withDb(block: () -> T): T = withContext(dbDispatcher) { block() }

        @Volatile
        var cachedFavoriteIds: Set<String> = emptySet()
            private set

        @Volatile
        var cachedWatchLaterIds: Set<String> = emptySet()
            private set

        @Volatile
        var cachedNewlyReleasedIds: Set<String> = emptySet()
            private set

        @Volatile
        var cachedWatchedMovieIds: Set<String> = emptySet()
            private set

        @Volatile
        var cachedWatchedSeriesIds: Set<String> = emptySet()
            private set

        @Volatile
        var cachedWatchedEpisodeIds: Set<String> = emptySet()
            private set

        @Volatile
        private var libraryCacheLoaded: Boolean = false

        fun selectWatchNowCandidate(
            entries: List<LibraryEntry>,
            nowMs: Long = System.currentTimeMillis()
        ): WatchNowCandidate? {
            if (entries.isEmpty()) return null
            val justReleased = entries.firstOrNull { e ->
                ReleaseDateUtils.isNewlyReleasedSinceSaved(
                    e.item.releasedAt,
                    e.item.releaseInfo,
                    e.savedAsUpcoming,
                    nowMs
                )
            }
            if (justReleased != null) {
                return WatchNowCandidate(justReleased.item, WatchNowKind.JUST_RELEASED)
            }
            val released = entries.firstOrNull { !it.item.isUpcoming(nowMs) }
            if (released != null) {
                return WatchNowCandidate(released.item, WatchNowKind.WATCH_LATER)
            }
            val soonest = entries.minByOrNull {
                ReleaseDateUtils.upcomingSortEpochDay(it.item.releasedAt, it.item.releaseInfo)
            } ?: entries.first()
            return WatchNowCandidate(soonest.item, WatchNowKind.UPCOMING_REMINDER)
        }

        fun ensureLibraryCacheLoaded(context: Context) {
            if (libraryCacheLoaded) return
            runCatching { getInstance(context).refreshLibraryMemoryCache() }
                .onFailure { err ->
                    safeLogE(TAG, "Falha ao carregar cache de biblioteca SQLite", err)
                    TelemetryReporter.recordSqliteErrorThrottled("watch_progress", "refreshLibraryMemoryCache", err)
                }
        }

        fun ensureLibraryCacheLoadedAsync(context: Context, onLoaded: (() -> Unit)? = null) {
            if (libraryCacheLoaded) {
                onLoaded?.let { mainHandler.post(it) }
                return
            }
            val appCtx = context.applicationContext
            ioScope.launch {
                ensureLibraryCacheLoaded(appCtx)
                onLoaded?.let { mainHandler.post(it) }
            }
        }

        fun saveAsync(context: Context, item: WatchProgressItem) {
            val appCtx = context.applicationContext
            ioScope.launch {
                runCatching { getInstance(appCtx).upsert(item) }
                    .onFailure { err ->
                        safeLogE(TAG, "Falha em saveAsync para contentId=${item.contentId}", err)
                        TelemetryReporter.recordSqliteErrorThrottled("watch_progress", "saveAsync", err)
                    }
            }
        }

        fun isFavoriteCached(contentId: String): Boolean = contentId.trim() in cachedFavoriteIds

        fun isWatchLaterCached(contentId: String): Boolean = contentId.trim() in cachedWatchLaterIds

        fun isNewlyReleasedCached(contentId: String): Boolean = contentId.trim() in cachedNewlyReleasedIds

        fun isTitleWatchedCached(mediaType: String, contentId: String): Boolean {
            val clean = contentId.trim()
            if (clean.isEmpty()) return false
            return if (mediaType.equals("series", ignoreCase = true)) {
                clean in cachedWatchedSeriesIds
            } else {
                clean in cachedWatchedMovieIds
            }
        }

        fun isEpisodeWatchedCached(episodeId: String): Boolean {
            val clean = episodeId.trim()
            if (clean.isEmpty()) return false
            if (clean in cachedWatchedEpisodeIds) return true
            val seriesId = clean.substringBefore(":").trim()
            return seriesId.isNotEmpty() && seriesId in cachedWatchedSeriesIds
        }

        private fun updateWatchedCache(mediaType: String, contentId: String, completed: Boolean) {
            val clean = contentId.trim()
            if (clean.isEmpty()) return
            when {
                mediaType.equals("series", ignoreCase = true) && clean.contains(":") -> {
                    cachedWatchedEpisodeIds = if (completed) cachedWatchedEpisodeIds + clean else cachedWatchedEpisodeIds - clean
                }
                mediaType.equals("series", ignoreCase = true) -> {
                    cachedWatchedSeriesIds = if (completed) cachedWatchedSeriesIds + clean else cachedWatchedSeriesIds - clean
                }
                else -> {
                    cachedWatchedMovieIds = if (completed) cachedWatchedMovieIds + clean else cachedWatchedMovieIds - clean
                }
            }
        }

        private fun updateCacheOnAdd(listType: String, id: String) {
            if (id.isEmpty()) return
            if (listType == LIST_FAVORITE) cachedFavoriteIds = cachedFavoriteIds + id
            else if (listType == LIST_WATCH_LATER) cachedWatchLaterIds = cachedWatchLaterIds + id
        }

        private fun updateCacheOnRemove(listType: String, id: String) {
            if (id.isEmpty()) return
            if (listType == LIST_FAVORITE) cachedFavoriteIds = cachedFavoriteIds - id
            else if (listType == LIST_WATCH_LATER) cachedWatchLaterIds = cachedWatchLaterIds - id
        }
    }
}
