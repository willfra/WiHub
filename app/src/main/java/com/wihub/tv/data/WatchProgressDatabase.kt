package com.wihub.tv.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.wihub.tv.billing.MonthlyUsageStats
import com.wihub.tv.catalog.MediaItemSummary
import com.wihub.tv.catalog.ReleaseDateUtils
import com.wihub.tv.player.PlaybackCreditsPolicy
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
        }
        val rowId = db.insertWithOnConflict("watch_progress", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        handleUpsertRowId(rowId, item.contentId) {
            // Once playback actually progresses, automatically remove from "Assistir depois"
            val baseId = item.contentId.substringBefore(":").trim()
            removeFromLibrary(LIST_WATCH_LATER, item.contentId)
            if (baseId.isNotEmpty() && baseId != item.contentId.trim()) {
                removeFromLibrary(LIST_WATCH_LATER, baseId)
            }
            bumpDataVersion()
        }
    }

    /** Removes an item ONLY from Home "Continuar assistindo", preserving it in "Minha área" history. */
    fun hideFromContinueWatching(contentId: String) {
        val cv = ContentValues().apply { put("hidden_from_continue", 1) }
        writableDatabase.update("watch_progress", cv, "content_id = ?", arrayOf(contentId))
        bumpDataVersion()
    }

    /** Permanently removes an item from both Watch History ("Minha área") and Continue Watching. */
    fun remove(contentId: String) {
        writableDatabase.delete("watch_progress", "content_id = ?", arrayOf(contentId))
        bumpDataVersion()
    }

    /**
     * Home "Continuar assistindo": only genuinely in-progress items (>= 60s watched)
     * and not hidden by the user. Does not impose a percentage floor on long movies.
     */
    fun listRecent(limit: Int = 12): List<WatchProgressItem> =
        queryWatchProgress(buildRecentContinueWhereClause(limit))

    /** User Area "Assistidos e onde parou": complete watch history (including items dismissed from Home). */
    fun listWatchedHistory(limit: Int = 30): List<WatchProgressItem> =
        queryWatchProgress("ORDER BY updated_at DESC LIMIT $limit")

    /**
     * Computes real 30-day playback usage for the transparent savings & support summary.
     * Groups multi-episode series by base content id so each series counts once as a unique title.
     */
    fun computeMonthlyUsageStats(nowMs: Long = System.currentTimeMillis()): MonthlyUsageStats {
        val cutoff = nowMs - 30L * 24L * 60L * 60L * 1000L
        var titles = 0
        var totalMs = 0L
        runCatching {
            readableDatabase.rawQuery(
                "SELECT COUNT(DISTINCT CASE WHEN instr(content_id, ':') > 0 THEN substr(content_id, 1, instr(content_id, ':') - 1) ELSE content_id END), " +
                    "COALESCE(SUM(CASE WHEN completed = 1 AND duration_ms > position_ms THEN duration_ms ELSE position_ms END), 0) " +
                    "FROM watch_progress WHERE updated_at >= ? AND position_ms >= ?",
                arrayOf(cutoff.toString(), MIN_CONTINUE_POSITION_MS.toString())
            ).use { c ->
                if (c.moveToFirst()) {
                    titles = c.getInt(0).coerceAtLeast(0)
                    totalMs = c.getLong(1).coerceAtLeast(0L)
                }
            }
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
    // Personal Library: Favoritos & Assistir depois (ready for future sync)
    // -------------------------------------------------------------------------
    fun isInLibrary(listType: String, contentId: String): Boolean {
        val cleanId = contentId.trim()
        if (cleanId.isEmpty()) return false
        readableDatabase.rawQuery(
            "SELECT 1 FROM user_library WHERE list_type = ? AND content_id = ? LIMIT 1",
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
            put("added_at", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("user_library", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        updateCacheOnAdd(listType, cleanId)
        if (listType == LIST_WATCH_LATER) {
            cachedNewlyReleasedIds = cachedNewlyReleasedIds - cleanId
        }
        bumpDataVersion()
    }

    fun updateLibraryReleaseDate(contentId: String, releasedAt: String) {
        val cleanId = contentId.trim()
        val cleanDate = releasedAt.trim()
        if (cleanId.isEmpty() || cleanDate.isEmpty()) return
        val cv = ContentValues().apply { put("released_at", cleanDate) }
        val updated = writableDatabase.update(
            "user_library",
            cv,
            "content_id = ? AND (released_at = '' OR length(released_at) < length(?))",
            arrayOf(cleanId, cleanDate)
        )
        if (updated > 0) {
            refreshLibraryMemoryCache()
            bumpDataVersion()
        }
    }

    fun removeFromLibrary(listType: String, contentId: String) {
        val cleanId = contentId.trim()
        writableDatabase.delete(
            "user_library",
            "list_type = ? AND content_id = ?",
            arrayOf(listType, cleanId)
        )
        updateCacheOnRemove(listType, cleanId)
        if (listType == LIST_WATCH_LATER) {
            cachedNewlyReleasedIds = cachedNewlyReleasedIds - cleanId
        }
        bumpDataVersion()
    }

    /**
     * Non-blocking library toggle for UI interactions: updates the in-memory cache immediately
     * and persists the SQLite write asynchronously on [ioScope].
     */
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
            "SELECT list_type, content_id, release_info, released_at, saved_as_upcoming FROM user_library",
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
        cachedFavoriteIds = favs
        cachedWatchLaterIds = later
        cachedNewlyReleasedIds = newlyReleased
        libraryCacheLoaded = true
    }

    fun listLibraryEntries(listType: String, limit: Int = 50): List<LibraryEntry> {
        val list = mutableListOf<LibraryEntry>()
        readableDatabase.rawQuery(
            "SELECT content_id, media_type, name, poster_url, background_url, release_info, imdb_rating, description, logo_url, source_manifest_url, released_at, saved_as_upcoming, added_at " +
                "FROM user_library WHERE list_type = ? ORDER BY added_at DESC LIMIT $limit",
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

    companion object {
        private const val TAG = "WiHubWatchDb"
        const val DB_VERSION = 9
        const val LIST_FAVORITE = "favorite"
        const val LIST_WATCH_LATER = "watch_later"
        const val MIN_CONTINUE_POSITION_MS = 60_000L // >= 60s watched

        @Volatile
        private var instance: WatchProgressDatabase? = null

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
                source_manifest_url TEXT NOT NULL DEFAULT ''
            )
            """.trimIndent()

        fun needsLegacyDeepLinkRebuild(columns: Set<String>): Boolean =
            columns.any { it.equals("stremio_deep_link", ignoreCase = true) }

        /**
         * Generates the atomic SQLite migration statements that drop the legacy NOT NULL
         * `stremio_deep_link` column while preserving all rows and migrating any link value into
         * `external_deep_link`. Returns an empty list if the table is already clean.
         */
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
            "WHERE completed = 0 AND hidden_from_continue = 0 " +
                "AND position_ms >= $MIN_CONTINUE_POSITION_MS " +
                "ORDER BY updated_at DESC LIMIT $limit"

        /**
         * Guards post-upsert side effects (removing from Watch Later & bumping [dataVersion]) so
         * a silent SQLite write failure (`rowId == -1L`) never mutates library state or caches.
         */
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
                    }
            }
        }

        fun isFavoriteCached(contentId: String): Boolean = contentId.trim() in cachedFavoriteIds

        fun isWatchLaterCached(contentId: String): Boolean = contentId.trim() in cachedWatchLaterIds

        fun isNewlyReleasedCached(contentId: String): Boolean = contentId.trim() in cachedNewlyReleasedIds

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
