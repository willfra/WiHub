package com.wihub.tv.ui

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load
import coil.memory.MemoryCache
import com.wihub.tv.R
import com.wihub.tv.catalog.MediaItemSummary
import com.wihub.tv.data.WatchProgressDatabase
import com.wihub.tv.data.WatchProgressItem
import com.wihub.tv.telemetry.PosterFailureAggregator

class ContinueWatchingAdapter(
    private val onClick: (WatchProgressItem) -> Unit,
    private val onLongClick: ((WatchProgressItem, View) -> Unit)? = null
) : RecyclerView.Adapter<ContinueWatchingAdapter.Holder>() {

    private var items: List<WatchProgressItem> = emptyList()

    init {
        setHasStableIds(true)
    }

    override fun getItemId(position: Int): Long = items[position].contentId.hashCode().toLong()

    fun submit(newItems: List<WatchProgressItem>) {
        if (items == newItems) return
        val oldList = items
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize(): Int = oldList.size
            override fun getNewListSize(): Int = newItems.size
            override fun areItemsTheSame(oldPos: Int, newPos: Int): Boolean =
                oldList[oldPos].contentId == newItems[newPos].contentId
            override fun areContentsTheSame(oldPos: Int, newPos: Int): Boolean =
                oldList[oldPos] == newItems[newPos]
        })
        items = newItems
        diff.dispatchUpdatesTo(this)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val v = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_continue_card, parent, false)
        RoundedOutline.apply(v, 12f)
        FocusAnimator.attach(v, 1.04f, limeGlowElevation = 8f)
        val holder = Holder(v)
        FocusAnimator.attachLongPressOk(
            view = v,
            onClick = { holder.boundItem?.let(onClick) },
            onLongClick = onLongClick?.let { cb ->
                { view -> holder.boundItem?.let { cb(it, view) } }
            }
        )
        return holder
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val item = items[position]
        holder.boundItem = item
        val pct = item.progressPercent().coerceIn(1, 100)
        holder.title.text = item.title
        holder.subtitle.text = item.subtitle.ifBlank { if (item.mediaType == "series") "Série" else "Filme" }
        holder.progress.progress = pct
        holder.remaining.text = if (item.isCompleted()) "Assistido" else "$pct%"

        val img = ImageUrlOptimizer.optimizeBackdropUrl(item.backdropUrl)
        if (img.isNotBlank()) {
            val (wPx, hPx) = ImageUrlOptimizer.dpSizePx(
                holder.itemView.resources.displayMetrics.density, 210, 118, 420, 236
            )
            holder.thumb.load(img) {
                crossfade(false)
                bitmapConfig(Bitmap.Config.RGB_565)
                size(wPx, hPx)
            }
        } else {
            holder.thumb.dispose()
            holder.thumb.setImageDrawable(null)
        }
    }

    override fun getItemCount(): Int = items.size

    class Holder(v: View) : RecyclerView.ViewHolder(v) {
        var boundItem: WatchProgressItem? = null
        val thumb: ImageView = v.findViewById(R.id.continueThumb)
        val title: TextView = v.findViewById(R.id.continueTitle)
        val subtitle: TextView = v.findViewById(R.id.continueSubtitle)
        val progress: ProgressBar = v.findViewById(R.id.continueProgress)
        val remaining: TextView = v.findViewById(R.id.continueRemaining)
    }
}

class MediaCatalogAdapter(
    private val matchParentWidth: Boolean = false,
    private val onClick: (MediaItemSummary) -> Unit
) : RecyclerView.Adapter<MediaCatalogAdapter.Holder>() {

    private var items: List<MediaItemSummary> = emptyList()

    init {
        setHasStableIds(true)
    }

    override fun getItemId(position: Int): Long {
        val item = items[position]
        return "${item.type}:${item.id}".hashCode().toLong()
    }

    fun submit(newItems: List<MediaItemSummary>) {
        if (items == newItems) return
        val oldList = items
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize(): Int = oldList.size
            override fun getNewListSize(): Int = newItems.size
            override fun areItemsTheSame(oldPos: Int, newPos: Int): Boolean =
                oldList[oldPos].id == newItems[newPos].id && oldList[oldPos].type == newItems[newPos].type
            override fun areContentsTheSame(oldPos: Int, newPos: Int): Boolean =
                oldList[oldPos] == newItems[newPos]
        })
        items = newItems
        diff.dispatchUpdatesTo(this)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val v = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_media_card, parent, false)
        if (matchParentWidth) {
            val lp = v.layoutParams
            lp.width = ViewGroup.LayoutParams.MATCH_PARENT
            v.layoutParams = lp
        }
        RoundedOutline.apply(v, 14f)
        FocusAnimator.attach(v, 1.05f)
        val holder = Holder(v)
        v.setOnClickListener { holder.boundItem?.let(onClick) }
        return holder
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val item = items[position]
        holder.boundItem = item
        holder.title.text = item.name
        val year = item.releaseInfo.take(9)
        holder.meta.text = if (year.isNotBlank()) "${item.typeLabelPt()} · $year" else item.typeLabelPt()

        if (item.imdbRating.isNotBlank()) {
            holder.rating.visibility = View.VISIBLE
            holder.rating.text = "★ ${item.imdbRating.replace('.', ',')}"
        } else {
            holder.rating.visibility = View.GONE
        }

        val img = ImageUrlOptimizer.optimizeBackdropUrl(item.bestBackdrop())
        if (img.isNotBlank()) {
            val (wPx, hPx) = ImageUrlOptimizer.dpSizePx(
                holder.itemView.resources.displayMetrics.density, 180, 105, 360, 210
            )
            holder.backdrop.load(img) {
                crossfade(false)
                bitmapConfig(Bitmap.Config.RGB_565)
                size(wPx, hPx)
            }
        } else {
            holder.backdrop.dispose()
            holder.backdrop.setImageDrawable(null)
        }
    }

    override fun getItemCount(): Int = items.size

    class Holder(v: View) : RecyclerView.ViewHolder(v) {
        var boundItem: MediaItemSummary? = null
        val backdrop: ImageView = v.findViewById(R.id.mediaBackdrop)
        val title: TextView = v.findViewById(R.id.mediaTitle)
        val meta: TextView = v.findViewById(R.id.mediaMeta)
        val rating: TextView = v.findViewById(R.id.mediaRating)
    }
}

/**
 * Sharp (0dp radius), tight-spaced 2:3 vertical vertical poster adapter
 * with Lima #DDF477 neon selection border + soft GPU glow.
 */
class PosterCatalogAdapter(
    showRankBadges: Boolean = false,
    private val onClick: (MediaItemSummary) -> Unit,
    private val onFocused: ((MediaItemSummary) -> Unit)? = null,
    private val onLongClick: ((MediaItemSummary, View) -> Unit)? = null,
    private val onCardClick: ((MediaItemSummary, View) -> Unit)? = null,
    private val onCardFocusChanged: ((MediaItemSummary, View, Boolean) -> Unit)? = null
) : RecyclerView.Adapter<PosterCatalogAdapter.Holder>() {

    private var showRankBadgesState: Boolean = showRankBadges
    private var items: List<MediaItemSummary> = emptyList()

    init {
        setHasStableIds(true)
    }

    override fun getItemId(position: Int): Long {
        val item = items[position]
        return "${item.type}:${item.id}".hashCode().toLong()
    }

    fun setShowRankBadges(show: Boolean) {
        if (showRankBadgesState != show) {
            showRankBadgesState = show
            if (items.isNotEmpty()) {
                notifyItemRangeChanged(0, items.size, PAYLOAD_BADGES)
            }
        }
    }

    fun refreshBadgesOnly() {
        if (items.isNotEmpty()) {
            notifyItemRangeChanged(0, items.size, PAYLOAD_BADGES)
        }
    }

    fun submit(newItems: List<MediaItemSummary>) {
        if (items == newItems) return
        val oldList = items
        val rankMode = showRankBadgesState
        val failedSnapshot = snapshotFailedUrls()
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize(): Int = oldList.size
            override fun getNewListSize(): Int = newItems.size
            override fun areItemsTheSame(oldPos: Int, newPos: Int): Boolean {
                val o = oldList[oldPos]
                val n = newItems[newPos]
                return o.id == n.id && o.type == n.type
            }
            override fun areContentsTheSame(oldPos: Int, newPos: Int): Boolean {
                return computeChangePayload(
                    oldItem = oldList[oldPos],
                    newItem = newItems[newPos],
                    oldPos = oldPos,
                    newPos = newPos,
                    rankMode = rankMode,
                    failedUrls = failedSnapshot
                ) == null
            }
            override fun getChangePayload(oldPos: Int, newPos: Int): Any? {
                return computeChangePayload(
                    oldItem = oldList[oldPos],
                    newItem = newItems[newPos],
                    oldPos = oldPos,
                    newPos = newPos,
                    rankMode = rankMode,
                    failedUrls = failedSnapshot
                )
            }
        })
        items = newItems
        diff.dispatchUpdatesTo(this)
    }

    /**
     * Replaces all items immediately without DiffUtil animations.
     * Used when recycling shelf ViewHolders across different categories.
     */
    @SuppressLint("NotifyDataSetChanged")
    fun replaceAllImmediate(newItems: List<MediaItemSummary>) {
        items = newItems
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val v = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_poster_card, parent, false)
        val holder = Holder(v)
        FocusAnimator.attachLongPressOk(
            view = v,
            onClick = {
                val item = holder.boundItem ?: return@attachLongPressOk
                if (onCardClick != null) {
                    onCardClick.invoke(item, v)
                } else {
                    onClick(item)
                }
            },
            onLongClick = onLongClick?.let { cb ->
                { view ->
                    holder.boundItem?.let { item -> cb(item, view) }
                }
            }
        )
        FocusAnimator.attach(v, scale = 1.06f) { view, hasFocus ->
            val item = holder.boundItem ?: return@attach
            val parentRv = view.parent as? RecyclerView
            WatchedSpineController.onCardFocusChanged(view, parentRv, hasFocus)
            if (hasFocus) onFocused?.invoke(item)
            onCardFocusChanged?.invoke(item, view, hasFocus)
        }
        return holder
    }

    override fun onBindViewHolder(holder: Holder, position: Int, payloads: MutableList<Any>) {
        if (payloads.isEmpty()) {
            onBindViewHolder(holder, position)
            return
        }
        val flags = HashSet<String>()
        payloads.forEach { p ->
            when (p) {
                is String -> flags.add(p)
                is Iterable<*> -> p.forEach { elem -> if (elem is String) flags.add(elem) }
            }
        }
        val known = flags.any { it == PAYLOAD_TEXT || it == PAYLOAD_IMAGE || it == PAYLOAD_BADGES }
        if (!known) {
            onBindViewHolder(holder, position)
            return
        }
        val item = items[position]
        holder.boundItem = item
        if (PAYLOAD_TEXT in flags) {
            holder.title.text = item.name
        }
        if (PAYLOAD_BADGES in flags) {
            bindBadges(holder, item, position)
            bindWatchedSpineState(holder, item)
        }
        if (PAYLOAD_IMAGE in flags) {
            bindPosterImage(holder, item)
        }
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val item = items[position]
        holder.boundItem = item
        bindWatchedSpineState(holder, item)
        if (!holder.itemView.hasFocus()) {
            InlineTrailerController.resetCardViewToPortrait(holder.itemView)
        }
        holder.title.text = item.name
        bindBadges(holder, item, position)
        bindPosterImage(holder, item)
    }

    private fun bindWatchedSpineState(holder: Holder, item: MediaItemSummary) {
        val isWatched = WatchProgressDatabase.isTitleWatchedCached(item.type, item.id)
        val keepExpanded = isWatched && holder.itemView.hasFocus() && WatchedSpineController.isSpineExpanded(holder.itemView)
        WatchedSpineController.applyImmediateState(
            cardView = holder.itemView,
            isWatchedSpine = isWatched,
            expanded = keepExpanded
        )

        if (!isWatched) {
            if (holder.loadedSpineLogoUrl != null) {
                holder.spineLogo.dispose()
                holder.spineLogo.setImageDrawable(null)
                holder.loadedSpineLogoUrl = null
            }
            return
        }

        holder.spineFallbackTitle.text = item.name
        val logoUrl = item.logoUrl.ifBlank {
            if (item.id.startsWith("tt", ignoreCase = true)) {
                "https://images.metahub.space/logo/medium/${item.id}/img"
            } else {
                ""
            }
        }
        if (logoUrl.isBlank()) {
            holder.spineLogo.dispose()
            holder.spineLogo.setImageDrawable(null)
            holder.spineLogo.visibility = View.GONE
            holder.spineFallbackTitle.visibility = View.VISIBLE
            holder.loadedSpineLogoUrl = null
            return
        }
        if (holder.loadedSpineLogoUrl == logoUrl && holder.spineLogo.drawable != null) {
            holder.spineLogo.visibility = View.VISIBLE
            holder.spineFallbackTitle.visibility = View.GONE
            return
        }
        holder.spineLogo.visibility = View.GONE
        holder.spineFallbackTitle.visibility = View.VISIBLE
        val itemKey = itemKey(item)
        holder.spineLogo.load(logoUrl) {
            crossfade(false)
            bitmapConfig(Bitmap.Config.ARGB_8888)
            size(260, 72)
            listener(
                onSuccess = { _, _ ->
                    if (holder.boundItem?.let { itemKey(it) } == itemKey) {
                        holder.loadedSpineLogoUrl = logoUrl
                        holder.spineLogo.visibility = View.VISIBLE
                        holder.spineFallbackTitle.visibility = View.GONE
                    }
                },
                onError = { _, _ ->
                    if (holder.boundItem?.let { itemKey(it) } == itemKey) {
                        holder.loadedSpineLogoUrl = null
                        holder.spineLogo.visibility = View.GONE
                        holder.spineFallbackTitle.visibility = View.VISIBLE
                    }
                }
            )
        }
    }

    private fun bindPosterImage(holder: Holder, item: MediaItemSummary) {
        val itemKey = itemKey(item)
        val sameItem = holder.boundItemKey == itemKey
        val previousCacheKey = if (sameItem) holder.loadedMemoryCacheKey else null
        holder.boundItemKey = itemKey

        val candidates = buildPosterFallbackChain(item, snapshotFailedUrls())
        if (candidates.isEmpty()) {
            holder.poster.dispose()
            holder.poster.setImageResource(R.drawable.poster_placeholder_bg)
            holder.loadedImageUrl = null
            holder.loadedMemoryCacheKey = null
            return
        }

        val targetUrl = candidates[0]
        if (sameItem && holder.loadedImageUrl == targetUrl && holder.poster.drawable != null) {
            return
        }

        val (wPx, hPx) = ImageUrlOptimizer.dpSizePx(
            holder.itemView.resources.displayMetrics.density, 140, 208, 280, 416
        )
        loadCandidateAt(holder, itemKey, candidates, 0, previousCacheKey, wPx, hPx)
    }

    private fun loadCandidateAt(
        holder: Holder,
        itemKey: String,
        candidates: List<String>,
        index: Int,
        previousCacheKey: MemoryCache.Key?,
        wPx: Int,
        hPx: Int
    ) {
        if (index !in candidates.indices) {
            if (holder.boundItemKey == itemKey) {
                holder.loadedImageUrl = null
                holder.loadedMemoryCacheKey = null
                holder.poster.setImageResource(R.drawable.poster_placeholder_bg)
            }
            return
        }
        val url = candidates[index]
        val isLast = index == candidates.lastIndex
        holder.poster.load(url) {
            crossfade(false)
            bitmapConfig(Bitmap.Config.RGB_565)
            size(wPx, hPx)
            if (previousCacheKey != null) {
                placeholderMemoryCacheKey(previousCacheKey)
            } else {
                placeholder(R.drawable.poster_placeholder_bg)
            }
            if (isLast) {
                error(R.drawable.poster_placeholder_bg)
            }
            listener(
                onSuccess = { _, result ->
                    if (holder.boundItemKey == itemKey) {
                        holder.loadedImageUrl = url
                        holder.loadedMemoryCacheKey = result.memoryCacheKey
                    }
                },
                onError = { _, _ ->
                    markUrlFailed(url)
                    if (holder.boundItemKey == itemKey) {
                        if (!isLast) {
                            holder.poster.post {
                                if (holder.boundItemKey == itemKey) {
                                    loadCandidateAt(holder, itemKey, candidates, index + 1, previousCacheKey, wPx, hPx)
                                }
                            }
                        } else {
                            holder.loadedImageUrl = null
                            holder.loadedMemoryCacheKey = null
                            holder.poster.setImageResource(R.drawable.poster_placeholder_bg)
                        }
                    }
                }
            )
        }
    }

    private fun bindBadges(holder: Holder, item: MediaItemSummary, position: Int) {
        if (showRankBadgesState) {
            holder.rankBadge.text = "#${position + 1}"
            holder.rankBadge.visibility = View.VISIBLE
        } else {
            holder.rankBadge.visibility = View.GONE
        }
        holder.favBadge.visibility =
            if (WatchProgressDatabase.isFavoriteCached(item.id)) View.VISIBLE else View.GONE
        holder.laterBadge.visibility =
            if (WatchProgressDatabase.isWatchLaterCached(item.id)) View.VISIBLE else View.GONE

        val ctx = holder.itemView.context
        when {
            WatchProgressDatabase.isNewlyReleasedCached(item.id) -> {
                holder.releaseBadge.text = "ESTREOU!"
                holder.releaseBadge.setBackgroundResource(R.drawable.poster_released_badge_bg)
                holder.releaseBadge.setTextColor(ContextCompat.getColor(ctx, R.color.brand_petrol))
                holder.releaseBadge.visibility = View.VISIBLE
                holder.imdbBadge.visibility = View.GONE
            }
            item.isUpcoming() -> {
                holder.releaseBadge.text = item.upcomingBadgeText()
                holder.releaseBadge.setBackgroundResource(R.drawable.poster_upcoming_badge_bg)
                holder.releaseBadge.setTextColor(ContextCompat.getColor(ctx, R.color.brand_lime))
                holder.releaseBadge.visibility = View.VISIBLE
                holder.imdbBadge.visibility = View.GONE
            }
            else -> {
                holder.releaseBadge.visibility = View.GONE
                val score = item.numericImdbRating()
                if (score > 0.0) {
                    holder.imdbBadge.text = "★ ${String.format("%.1f", score).replace('.', ',')}"
                    holder.imdbBadge.visibility = View.VISIBLE
                } else {
                    holder.imdbBadge.visibility = View.GONE
                }
            }
        }
    }

    override fun onViewRecycled(holder: Holder) {
        WatchedSpineController.cancelPendingAndAnim(holder.itemView)
        WatchedSpineController.applyImmediateState(holder.itemView, isWatchedSpine = false, expanded = false)
        holder.boundItem = null
        holder.boundItemKey = null
        holder.loadedImageUrl = null
        holder.loadedSpineLogoUrl = null
        holder.loadedMemoryCacheKey = null
        holder.poster.dispose()
        holder.poster.setImageDrawable(null)
        holder.spineLogo.dispose()
        holder.spineLogo.setImageDrawable(null)
        InlineTrailerController.resetCardViewToPortrait(holder.itemView)
        super.onViewRecycled(holder)
    }

    override fun getItemCount(): Int = items.size

    class Holder(v: View) : RecyclerView.ViewHolder(v) {
        var boundItem: MediaItemSummary? = null
        var boundItemKey: String? = null
        var loadedImageUrl: String? = null
        var loadedSpineLogoUrl: String? = null
        var loadedMemoryCacheKey: MemoryCache.Key? = null
        val poster: ImageView = v.findViewById(R.id.posterImage)
        val title: TextView = v.findViewById(R.id.posterTitle)
        val rankBadge: TextView = v.findViewById(R.id.posterRankBadge)
        val favBadge: ImageView = v.findViewById(R.id.posterFavBadge)
        val laterBadge: ImageView = v.findViewById(R.id.posterLaterBadge)
        val imdbBadge: TextView = v.findViewById(R.id.posterImdbBadge)
        val releaseBadge: TextView = v.findViewById(R.id.posterReleaseBadge)
        val spineLogo: ImageView = v.findViewById(R.id.posterSpineLogo)
        val spineFallbackTitle: TextView = v.findViewById(R.id.posterSpineFallbackTitle)
    }

    companion object {
        const val PAYLOAD_TEXT = "text"
        const val PAYLOAD_IMAGE = "image"
        const val PAYLOAD_BADGES = "badges"

        private const val MAX_FAILED_URLS = 256
        private val failedUrlsLock = Any()
        private val failedPosterUrls = object : LinkedHashMap<String, Boolean>(MAX_FAILED_URLS, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean {
                return size > MAX_FAILED_URLS
            }
        }

        private fun itemKey(item: MediaItemSummary): String =
            "${item.type.lowercase()}:${item.id.trim().lowercase()}"

        fun markUrlFailed(url: String) {
            val clean = url.trim()
            if (clean.isEmpty()) return
            var addedNew = false
            synchronized(failedUrlsLock) {
                if (!failedPosterUrls.containsKey(clean)) {
                    addedNew = true
                }
                failedPosterUrls[clean] = true
            }
            if (addedNew) {
                PosterFailureAggregator.shared.recordFailure(clean)
            }
        }

        fun isUrlFailed(url: String): Boolean {
            val clean = url.trim()
            if (clean.isEmpty()) return false
            synchronized(failedUrlsLock) {
                return failedPosterUrls.containsKey(clean)
            }
        }

        fun failedUrlCount(): Int = synchronized(failedUrlsLock) { failedPosterUrls.size }

        internal fun clearFailedUrlsForTest() {
            synchronized(failedUrlsLock) {
                failedPosterUrls.clear()
            }
        }

        private fun snapshotFailedUrls(): Set<String> = synchronized(failedUrlsLock) {
            if (failedPosterUrls.isEmpty()) emptySet() else failedPosterUrls.keys.toHashSet()
        }

        /**
         * Builds the ordered poster fallback chain skipping URLs known to have failed:
         * 1. Optimized primary poster URL
         * 2. Metahub IMDb fallback poster URL (for `tt...` IDs)
         * 3. Optimized backdrop URL
         */
        fun buildPosterFallbackChain(
            item: MediaItemSummary,
            failedUrls: Set<String> = emptySet()
        ): List<String> {
            val chain = ArrayList<String>(3)
            fun addIfValid(url: String?) {
                val clean = url?.trim().orEmpty()
                if (clean.isNotEmpty() && clean !in failedUrls && clean !in chain) {
                    chain.add(clean)
                }
            }
            addIfValid(ImageUrlOptimizer.optimizePosterUrl(item.posterUrl))
            addIfValid(item.fallbackPosterUrl())
            addIfValid(ImageUrlOptimizer.optimizeBackdropUrl(item.backgroundUrl))
            return chain
        }

        /**
         * Pure DiffUtil change-payload calculation so title-only or badge-only updates
         * never trigger a poster image reload.
         */
        fun computeChangePayload(
            oldItem: MediaItemSummary,
            newItem: MediaItemSummary,
            oldPos: Int,
            newPos: Int,
            rankMode: Boolean,
            failedUrls: Set<String> = emptySet()
        ): Set<String>? {
            val payloads = LinkedHashSet<String>(3)
            if (oldItem.name != newItem.name) {
                payloads.add(PAYLOAD_TEXT)
            }
            val oldImg = buildPosterFallbackChain(oldItem, failedUrls).firstOrNull().orEmpty()
            val newImg = buildPosterFallbackChain(newItem, failedUrls).firstOrNull().orEmpty()
            if (oldImg != newImg) {
                payloads.add(PAYLOAD_IMAGE)
            }
            val badgesChanged = (rankMode && oldPos != newPos) ||
                oldItem.imdbRating != newItem.imdbRating ||
                oldItem.releaseInfo != newItem.releaseInfo ||
                oldItem.releasedAt != newItem.releasedAt
            if (badgesChanged) {
                payloads.add(PAYLOAD_BADGES)
            }
            return if (payloads.isEmpty()) null else payloads
        }
    }
}
