package com.wihub.tv.ui

import android.graphics.Bitmap
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load
import com.wihub.tv.R
import com.wihub.tv.iptv.LiveChannelWithNow

class LiveChannelAdapter(
    private val matchParentWidth: Boolean = false,
    private val showAllChannelsTile: Boolean = false,
    private val onOpenGuide: (() -> Unit)? = null,
    private val onChannelClick: (List<LiveChannelWithNow>, Int) -> Unit,
    private val onChannelLongClick: ((LiveChannelWithNow) -> Unit)? = null
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private var items: List<LiveChannelWithNow> = emptyList()
    private var totalChannelCount: Int = 0

    init {
        setHasStableIds(true)
    }

    override fun getItemId(position: Int): Long {
        if (showAllChannelsTile && position == 0) return Long.MIN_VALUE
        val idx = if (showAllChannelsTile) position - 1 else position
        return items[idx].channel.id.hashCode().toLong()
    }

    fun submit(newItems: List<LiveChannelWithNow>, totalCount: Int = newItems.size) {
        if (items == newItems && totalChannelCount == totalCount) return
        val oldItems = items
        val oldTotal = totalChannelCount
        val offset = if (showAllChannelsTile) 1 else 0
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize(): Int = oldItems.size + offset
            override fun getNewListSize(): Int = newItems.size + offset
            override fun areItemsTheSame(oldPos: Int, newPos: Int): Boolean {
                if (showAllChannelsTile) {
                    if (oldPos == 0 && newPos == 0) return true
                    if (oldPos == 0 || newPos == 0) return false
                }
                return oldItems[oldPos - offset].channel.id == newItems[newPos - offset].channel.id
            }
            override fun areContentsTheSame(oldPos: Int, newPos: Int): Boolean {
                if (showAllChannelsTile && oldPos == 0) {
                    return oldTotal == totalCount
                }
                return oldItems[oldPos - offset] == newItems[newPos - offset]
            }
        })
        items = newItems
        totalChannelCount = totalCount
        diff.dispatchUpdatesTo(this)
    }

    override fun getItemViewType(position: Int): Int {
        return if (showAllChannelsTile && position == 0) TYPE_ALL else TYPE_CHANNEL
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        if (viewType == TYPE_ALL) {
            val v = inflater.inflate(R.layout.item_live_all_card, parent, false)
            FocusAnimator.attach(v, 1.06f)
            v.setOnClickListener { onOpenGuide?.invoke() }
            return AllHolder(v)
        }
        val v = inflater.inflate(R.layout.item_live_channel_card, parent, false)
        if (matchParentWidth) {
            val lp = v.layoutParams
            lp.width = ViewGroup.LayoutParams.MATCH_PARENT
            v.layoutParams = lp
        }
        FocusAnimator.attach(v, 1.05f)
        val holder = ChannelHolder(v)
        v.setOnClickListener {
            val adapterPos = holder.bindingAdapterPosition
            if (adapterPos == RecyclerView.NO_POSITION) return@setOnClickListener
            val realIdx = (if (showAllChannelsTile) adapterPos - 1 else adapterPos).coerceAtLeast(0)
            if (realIdx in items.indices) onChannelClick(items, realIdx)
        }
        if (onChannelLongClick != null) {
            v.setOnLongClickListener {
                val adapterPos = holder.bindingAdapterPosition
                if (adapterPos == RecyclerView.NO_POSITION) return@setOnLongClickListener false
                val realIdx = (if (showAllChannelsTile) adapterPos - 1 else adapterPos)
                if (realIdx in items.indices) onChannelLongClick.invoke(items[realIdx])
                true
            }
        }
        return holder
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        if (holder is AllHolder) {
            holder.subtitle.text = if (totalChannelCount > 0) {
                "$totalChannelCount canais ao vivo"
            } else {
                "Abrir guia completo"
            }
            return
        }

        val chHolder = holder as ChannelHolder
        val dataIndex = if (showAllChannelsTile) position - 1 else position
        val entry = items[dataIndex]
        val ch = entry.channel
        val prog = entry.currentProgram

        chHolder.name.text = ch.name
        chHolder.favStar.visibility = if (ch.isFavorite) View.VISIBLE else View.GONE

        if (prog != null) {
            chHolder.programTitle.text = prog.title
            chHolder.programTime.text = prog.timeRangeLabel()
            chHolder.progress.progress = prog.progressPercent()
            chHolder.progress.visibility = View.VISIBLE
        } else {
            chHolder.programTitle.text = ch.groupTitle
            chHolder.programTime.text = ch.playlistName
            chHolder.progress.progress = 100
            chHolder.progress.visibility = View.INVISIBLE
        }

        if (ch.logoUrl.isNotBlank()) {
            chHolder.logo.load(ch.logoUrl) {
                crossfade(false)
                bitmapConfig(Bitmap.Config.ARGB_8888)
                size(144, 144)
                placeholder(R.drawable.ic_tv)
                error(R.drawable.ic_tv)
            }
        } else {
            chHolder.logo.dispose()
            chHolder.logo.setImageResource(R.drawable.ic_tv)
        }
    }

    override fun getItemCount(): Int = items.size + if (showAllChannelsTile) 1 else 0

    class AllHolder(v: View) : RecyclerView.ViewHolder(v) {
        val subtitle: TextView = v.findViewById(R.id.allChannelsSubtitle)
    }

    class ChannelHolder(v: View) : RecyclerView.ViewHolder(v) {
        val logo: ImageView = v.findViewById(R.id.channelLogo)
        val name: TextView = v.findViewById(R.id.channelName)
        val favStar: View = v.findViewById(R.id.favStar)
        val programTitle: TextView = v.findViewById(R.id.programTitle)
        val programTime: TextView = v.findViewById(R.id.programTime)
        val progress: ProgressBar = v.findViewById(R.id.programProgress)
    }

    companion object {
        private const val TYPE_ALL = 0
        private const val TYPE_CHANNEL = 1
    }
}
