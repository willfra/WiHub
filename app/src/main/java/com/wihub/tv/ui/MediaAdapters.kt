package com.wihub.tv.ui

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
import com.wihub.tv.R
import com.wihub.tv.catalog.MediaItemSummary
import com.wihub.tv.data.WatchProgressDatabase
import com.wihub.tv.data.WatchProgressItem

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
 * Sharp (0dp radius), tight-spaced 2:3 vertical Netflix-style poster adapter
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
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize(): Int = oldList.size
            override fun getNewListSize(): Int = newItems.size
            override fun areItemsTheSame(oldPos: Int, newPos: Int): Boolean {
                val o = oldList[oldPos]
                val n = newItems[newPos]
                return o.id == n.id && o.type == n.type
            }
            override fun areContentsTheSame(oldPos: Int, newPos: Int): Boolean {
                if (rankMode && oldPos != newPos) return false
                val o = oldList[oldPos]
                val n = newItems[newPos]
                return o.name == n.name &&
                    o.posterUrl == n.posterUrl &&
                    o.backgroundUrl == n.backgroundUrl &&
                    o.imdbRating == n.imdbRating &&
                    o.releaseInfo == n.releaseInfo &&
                    o.releasedAt == n.releasedAt
            }
        })
        items = newItems
        diff.dispatchUpdatesTo(this)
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
            if (hasFocus) onFocused?.invoke(item)
            onCardFocusChanged?.invoke(item, view, hasFocus)
        }
        return holder
    }

    override fun onBindViewHolder(holder: Holder, position: Int, payloads: MutableList<Any>) {
        if (payloads.contains(PAYLOAD_BADGES)) {
            val item = items[position]
            holder.boundItem = item
            bindBadges(holder, item, position)
            return
        }
        onBindViewHolder(holder, position)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val item = items[position]
        holder.boundItem = item
        if (!holder.itemView.hasFocus()) {
            InlineTrailerController.resetCardViewToPortrait(holder.itemView)
        }
        holder.title.text = item.name
        bindBadges(holder, item, position)

        val rawImg = item.posterUrl.ifBlank { item.backgroundUrl }
        val img = ImageUrlOptimizer.optimizePosterUrl(rawImg)
        if (img.isNotBlank()) {
            val (wPx, hPx) = ImageUrlOptimizer.dpSizePx(
                holder.itemView.resources.displayMetrics.density, 140, 208, 280, 416
            )
            holder.poster.load(img) {
                crossfade(false)
                bitmapConfig(Bitmap.Config.RGB_565)
                size(wPx, hPx)
            }
        } else {
            holder.poster.dispose()
            holder.poster.setImageDrawable(null)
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
        holder.boundItem = null
        InlineTrailerController.resetCardViewToPortrait(holder.itemView)
        super.onViewRecycled(holder)
    }

    override fun getItemCount(): Int = items.size

    class Holder(v: View) : RecyclerView.ViewHolder(v) {
        var boundItem: MediaItemSummary? = null
        val poster: ImageView = v.findViewById(R.id.posterImage)
        val title: TextView = v.findViewById(R.id.posterTitle)
        val rankBadge: TextView = v.findViewById(R.id.posterRankBadge)
        val favBadge: ImageView = v.findViewById(R.id.posterFavBadge)
        val laterBadge: ImageView = v.findViewById(R.id.posterLaterBadge)
        val imdbBadge: TextView = v.findViewById(R.id.posterImdbBadge)
        val releaseBadge: TextView = v.findViewById(R.id.posterReleaseBadge)
    }

    companion object {
        private const val PAYLOAD_BADGES = "badges"
    }
}
