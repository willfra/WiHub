package com.wihub.tv.ui

import android.app.Activity
import android.content.res.ColorStateList
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.widget.TextViewCompat
import com.wihub.tv.R
import com.wihub.tv.catalog.EpisodeItem
import com.wihub.tv.catalog.MediaItemSummary
import com.wihub.tv.data.WatchProgressDatabase
import com.wihub.tv.data.WatchProgressItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class CustomActionOption(
    val label: String,
    val iconRes: Int,
    val tintColor: Int? = null,
    val onClick: () -> Unit
)

/**
 * Reusable global Acrylic Popover for long-pressing any Movie/Series poster
 * (Favoritar / Assistir depois / Mais informações), Continue Watching card
 * (Retirar de Continuar assistindo / Mais informações), or custom contextual menus.
 */
class MediaActionsOverlay(
    private val activity: Activity,
    private val hostRoot: FrameLayout,
    private val watchDb: WatchProgressDatabase? = null,
    private val onLibraryChanged: () -> Unit = {}
) {
    private val container: View = LayoutInflater.from(activity)
        .inflate(R.layout.view_media_actions_modal, hostRoot, false)
    private val scrim: View = container.findViewById(R.id.mediaActionsScrim)
    private val popover: View = container.findViewById(R.id.mediaActionsPopover)
    private val titleView: TextView = container.findViewById(R.id.mediaActionsTitle)
    private val opt1: TextView = container.findViewById(R.id.optMediaAction1)
    private val opt2: TextView = container.findViewById(R.id.optMediaAction2)
    private val opt3: TextView = container.findViewById(R.id.optMediaAction3)
    private val opt4: TextView = container.findViewById(R.id.optMediaAction4)

    private var anchorView: View? = null
    private var pendingShowGeneration: Int = 0
    private var isRevealPending: Boolean = false

    init {
        hostRoot.addView(container)
        scrim.setOnClickListener { dismiss() }
        listOf(opt1, opt2, opt3, opt4).forEach { FocusAnimator.attach(it, 1.03f) }
    }

    val isVisible: Boolean
        get() = isRevealPending || popover.visibility == View.VISIBLE

    /** Traps directional D-Pad focus strictly inside this popover while open; BACK closes it. */
    fun handleKeyEvent(event: KeyEvent): Boolean {
        if (!isVisible) return false
        if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_BACK) {
            dismiss()
            return true
        }
        return FocusAnimator.trapFocusInside(popover, activity.currentFocus, event)
    }

    fun showForMedia(item: MediaItemSummary, anchor: View) {
        val db = watchDb ?: WatchProgressDatabase.getInstance(activity)
        anchorView = anchor
        titleView.text = item.name
        resetOptionTints()

        val isFav = WatchProgressDatabase.isFavoriteCached(item.id)
        val isLater = WatchProgressDatabase.isWatchLaterCached(item.id)

        opt1.visibility = View.VISIBLE
        opt1.text = if (isFav) "Remover dos favoritos" else "Favoritar"
        opt1.setTextColor(
            ContextCompat.getColor(activity, if (isFav) R.color.brand_lime else R.color.brand_ivory)
        )
        setOptionIcon(
            opt1,
            if (isFav) R.drawable.ic_nav_favorite_filled else R.drawable.ic_nav_favorite
        )
        opt1.setOnClickListener {
            val added = db.toggleLibraryCached(WatchProgressDatabase.LIST_FAVORITE, item)
            Toast.makeText(
                activity,
                if (added) "${item.name} adicionado aos Favoritos" else "${item.name} removido dos Favoritos",
                Toast.LENGTH_SHORT
            ).show()
            dismiss()
            onLibraryChanged()
        }

        val isUpcoming = item.isUpcoming()
        opt2.visibility = View.VISIBLE
        opt2.text = when {
            isLater && isUpcoming -> "Remover lembrete de estreia"
            isLater -> "Remover de Assistir depois"
            isUpcoming -> "Lembrar na estreia"
            else -> "Assistir depois"
        }
        opt2.setTextColor(
            ContextCompat.getColor(activity, if (isLater) R.color.brand_lime else R.color.brand_ivory)
        )
        setOptionIcon(
            opt2,
            if (isLater) R.drawable.ic_nav_watch_later_filled else R.drawable.ic_nav_watch_later
        )
        opt2.setOnClickListener {
            val added = db.toggleLibraryCached(WatchProgressDatabase.LIST_WATCH_LATER, item)
            Toast.makeText(
                activity,
                when {
                    added && isUpcoming -> "${item.name} salvo! Vamos destacar quando estrear"
                    added -> "${item.name} salvo em Assistir depois"
                    isUpcoming -> "Lembrete de ${item.name} removido"
                    else -> "${item.name} removido de Assistir depois"
                },
                Toast.LENGTH_SHORT
            ).show()
            dismiss()
            onLibraryChanged()
        }

        val isWatched = WatchProgressDatabase.isTitleWatchedCached(item.type, item.id)
        opt3.visibility = View.VISIBLE
        opt3.text = if (isWatched) {
            "Desmarcar assistido"
        } else if (item.type == "series") {
            "Marcar série como assistida"
        } else {
            "Marcar como assistido"
        }
        opt3.setTextColor(
            ContextCompat.getColor(activity, if (isWatched) R.color.brand_lime else R.color.brand_ivory)
        )
        setOptionIcon(
            opt3,
            if (isWatched) R.drawable.ic_check_circle_lime else R.drawable.ic_check_circle_outline
        )
        opt3.setOnClickListener {
            val nowWatched = db.toggleTitleWatchedCached(item)
            Toast.makeText(
                activity,
                if (nowWatched) "${item.name} marcado como assistido" else "${item.name} desmarcado de assistidos",
                Toast.LENGTH_SHORT
            ).show()
            dismiss()
            onLibraryChanged()
        }

        opt4.visibility = View.VISIBLE
        opt4.text = "Mais informações"
        opt4.setTextColor(ContextCompat.getColor(activity, R.color.brand_ivory))
        setOptionIcon(opt4, R.drawable.ic_nav_movies)
        opt4.setOnClickListener {
            dismiss(restoreFocus = false)
            MediaDetailActivity.launch(activity, item)
        }

        positionAndShow(anchor, estimatedHeightDp = 232f)
    }

    fun showForEpisode(
        series: MediaItemSummary,
        episode: EpisodeItem,
        allReleasedEpisodes: List<EpisodeItem>,
        anchor: View,
        onPlay: () -> Unit,
        onChanged: () -> Unit
    ) {
        val db = watchDb ?: WatchProgressDatabase.getInstance(activity)
        anchorView = anchor
        titleView.text = "T${episode.season} E${episode.episode} · ${episode.title}"
        resetOptionTints()

        val isWatched = WatchProgressDatabase.isEpisodeWatchedCached(episode.id)
        opt1.visibility = View.VISIBLE
        opt1.text = if (isWatched) "Desmarcar episódio assistido" else "Marcar episódio como assistido"
        opt1.setTextColor(
            ContextCompat.getColor(activity, if (isWatched) R.color.brand_lime else R.color.brand_ivory)
        )
        setOptionIcon(
            opt1,
            if (isWatched) R.drawable.ic_check_circle_lime else R.drawable.ic_check_circle_outline
        )
        opt1.setOnClickListener {
            dismiss(restoreFocus = true)
            WatchProgressDatabase.ioScope.launch {
                val seriesNowComplete = if (isWatched) {
                    db.unmarkEpisodeWatched(series.id, episode.id)
                    false
                } else {
                    db.markEpisodeWatched(series, episode, allReleasedEpisodes)
                }
                withContext(Dispatchers.Main) {
                    if (!activity.isFinishing && !activity.isDestroyed) {
                        val msg = when {
                            isWatched -> "Episódio T${episode.season} E${episode.episode} desmarcado"
                            seriesNowComplete -> "Todos os episódios concluídos! Série marcada como assistida"
                            else -> "Episódio T${episode.season} E${episode.episode} marcado como assistido"
                        }
                        Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show()
                        onChanged()
                    }
                }
            }
        }

        opt2.visibility = View.VISIBLE
        opt2.text = "Assistir episódio"
        opt2.setTextColor(ContextCompat.getColor(activity, R.color.brand_ivory))
        setOptionIcon(opt2, R.drawable.ic_play)
        opt2.setOnClickListener {
            dismiss(restoreFocus = false)
            onPlay()
        }

        opt3.visibility = View.GONE
        opt4.visibility = View.GONE

        positionAndShow(anchor, estimatedHeightDp = 144f)
    }

    fun showForContinueWatching(
        item: WatchProgressItem,
        anchor: View,
        removeLabel: String = "Retirar de Continuar assistindo",
        deleteFromHistory: Boolean = false,
        onRemoved: () -> Unit
    ) {
        val db = watchDb ?: WatchProgressDatabase.getInstance(activity)
        anchorView = anchor
        titleView.text = item.title
        resetOptionTints()

        opt1.visibility = View.VISIBLE
        opt1.text = removeLabel
        opt1.setTextColor(0xFFFF9A9A.toInt())
        setOptionIcon(opt1, R.drawable.ic_app_uninstall)
        opt1.setOnClickListener {
            WatchProgressDatabase.ioScope.launch {
                if (deleteFromHistory) {
                    db.remove(item.contentId)
                } else {
                    db.hideFromContinueWatching(item.contentId)
                }
                withContext(Dispatchers.Main) {
                    if (!activity.isFinishing && !activity.isDestroyed) {
                        Toast.makeText(
                            activity,
                            if (deleteFromHistory) "${item.title} removido do histórico"
                            else "${item.title} retirado de Continuar assistindo",
                            Toast.LENGTH_SHORT
                        ).show()
                        onRemoved()
                    }
                }
            }
            dismiss(restoreFocus = false)
        }

        opt2.visibility = View.VISIBLE
        opt2.text = "Mais informações"
        opt2.setTextColor(ContextCompat.getColor(activity, R.color.brand_ivory))
        setOptionIcon(opt2, R.drawable.ic_nav_movies)
        opt2.setOnClickListener {
            dismiss(restoreFocus = false)
            MediaDetailActivity.launch(activity, item.toMediaSummary())
        }

        opt3.visibility = View.GONE
        opt4.visibility = View.GONE

        positionAndShow(anchor, estimatedHeightDp = 140f)
    }

    fun showForSmartConsole(
        title: String,
        currentPortLabel: String,
        canCyclePort: Boolean,
        canOpenInput: Boolean,
        anchor: View,
        onCyclePort: () -> Unit,
        onOpenInputNow: () -> Unit,
        onForget: () -> Unit
    ) {
        anchorView = anchor
        titleView.text = title
        resetOptionTints()

        if (canCyclePort) {
            opt1.visibility = View.VISIBLE
            opt1.text = "Trocar porta HDMI ($currentPortLabel)"
            opt1.setTextColor(ContextCompat.getColor(activity, R.color.brand_ivory))
            setOptionIcon(opt1, R.drawable.ic_nav_inputs)
            opt1.setOnClickListener {
                dismiss(restoreFocus = true)
                onCyclePort()
            }
        } else {
            opt1.visibility = View.GONE
        }

        if (canOpenInput) {
            opt2.visibility = View.VISIBLE
            opt2.text = "Abrir entrada HDMI agora"
            opt2.setTextColor(ContextCompat.getColor(activity, R.color.brand_ivory))
            setOptionIcon(opt2, R.drawable.ic_nav_tv)
            opt2.setOnClickListener {
                dismiss(restoreFocus = false)
                onOpenInputNow()
            }
        } else {
            opt2.visibility = View.GONE
        }

        opt3.visibility = View.VISIBLE
        opt3.text = "Esquecer dispositivo"
        opt3.setTextColor(0xFFFF9A9A.toInt())
        setOptionIcon(opt3, R.drawable.ic_app_uninstall)
        opt3.setOnClickListener {
            dismiss(restoreFocus = false)
            onForget()
        }

        val visibleCount = listOf(opt1, opt2, opt3).count { it.visibility == View.VISIBLE }
        opt4.visibility = View.GONE
        positionAndShow(anchor, estimatedHeightDp = 56f + visibleCount * 46f)
    }

    /**
     * Shows up to 3 custom actions in the standard Acrylic Popover anchored to [anchor]
     * (or centered in [hostRoot] if [anchor] is null).
     */
    fun showCustomOptions(
        title: String,
        anchor: View?,
        options: List<CustomActionOption>
    ) {
        if (options.isEmpty()) return
        anchorView = anchor
        titleView.text = title
        val defaultIvory = ContextCompat.getColor(activity, R.color.brand_ivory)
        val slots = listOf(opt1, opt2, opt3, opt4)
        slots.forEachIndexed { index, slot ->
            val opt = options.getOrNull(index)
            if (opt == null) {
                slot.visibility = View.GONE
                slot.setOnClickListener(null)
            } else {
                slot.visibility = View.VISIBLE
                slot.text = opt.label
                slot.setTextColor(opt.tintColor ?: defaultIvory)
                setOptionIcon(slot, opt.iconRes)
                TextViewCompat.setCompoundDrawableTintList(
                    slot,
                    opt.tintColor?.let { ColorStateList.valueOf(it) }
                )
                slot.setOnClickListener {
                    dismiss(restoreFocus = true)
                    opt.onClick()
                }
            }
        }
        val visibleCount = options.size.coerceAtMost(slots.size)
        positionAndShow(anchor, estimatedHeightDp = 56f + visibleCount * 46f)
    }

    private fun setOptionIcon(slot: TextView, iconRes: Int, sizeDp: Float = 18f) {
        val drawable = ContextCompat.getDrawable(activity, iconRes)?.mutate()
        if (drawable != null) {
            val sizePx = (sizeDp * activity.resources.displayMetrics.density).toInt().coerceAtLeast(1)
            drawable.setBounds(0, 0, sizePx, sizePx)
        }
        slot.setCompoundDrawablesRelative(drawable, null, null, null)
    }

    private fun resetOptionTints() {
        listOf(opt1, opt2, opt3, opt4).forEach { slot ->
            TextViewCompat.setCompoundDrawableTintList(slot, null)
        }
    }

    private fun positionAndShow(anchor: View?, estimatedHeightDp: Float) {
        val density = activity.resources.displayMetrics.density
        val popW = (310f * density).toInt()
        val popH = (estimatedHeightDp * density).toInt()
        val margin = (24f * density).toInt()

        val rootW = hostRoot.width.coerceAtLeast(popW + margin * 2)
        val rootH = hostRoot.height.coerceAtLeast(popH + margin * 2)

        val desiredLeft: Int
        val desiredTop: Int
        if (anchor != null) {
            val anchorLoc = IntArray(2)
            anchor.getLocationInWindow(anchorLoc)
            desiredLeft = (anchorLoc[0] + anchor.width / 2 - popW / 2)
                .coerceIn(margin, (rootW - popW - margin).coerceAtLeast(margin))
            val aboveTop = anchorLoc[1] - popH - (12f * density).toInt()
            desiredTop = if (aboveTop >= margin) {
                aboveTop
            } else {
                (anchorLoc[1] + anchor.height + (10f * density).toInt())
                    .coerceIn(margin, (rootH - popH - margin).coerceAtLeast(margin))
            }
        } else {
            desiredLeft = ((rootW - popW) / 2).coerceAtLeast(margin)
            desiredTop = ((rootH - popH) / 2).coerceAtLeast(margin)
        }

        val lp = popover.layoutParams as FrameLayout.LayoutParams
        lp.leftMargin = desiredLeft
        lp.topMargin = desiredTop
        popover.layoutParams = lp

        val generation = ++pendingShowGeneration
        isRevealPending = true
        // Keep modal hidden while PixelCopy captures the exact GPU-composited pixels behind it
        // (preserves FeatheredHeroImageView DST_IN feathering, scrolled shelves, and exact window alignment).
        container.visibility = View.GONE
        popover.visibility = View.GONE
        scrim.visibility = View.GONE

        var revealed = false
        val revealNow = {
            if (!revealed && generation == pendingShowGeneration &&
                !activity.isFinishing && !activity.isDestroyed
            ) {
                revealed = true
                isRevealPending = false
                container.visibility = View.VISIBLE
                FocusAnimator.showPopoverElastic(
                    popover = popover,
                    scrim = scrim,
                    anchorView = anchor,
                    skipBlurCapture = true
                )
                listOf(opt1, opt2, opt3, opt4).firstOrNull { it.visibility == View.VISIBLE }?.requestFocus()
            }
        }

        // Wait 1 frame so any collapsed trailer preview / layout settles before capturing the screen.
        hostRoot.post {
            if (generation != pendingShowGeneration || activity.isFinishing || activity.isDestroyed) return@post
            hostRoot.postDelayed({ revealNow() }, 140L)
            AcrylicBackdrop.captureWindowBlurAsync(activity.window) {
                revealNow()
            }
        }
    }

    fun dismiss(restoreFocus: Boolean = true): Boolean {
        if (!isVisible) return false
        pendingShowGeneration++
        val wasPending = isRevealPending
        isRevealPending = false
        val anchor = anchorView
        if (wasPending && popover.visibility != View.VISIBLE) {
            container.visibility = View.GONE
        } else {
            FocusAnimator.hidePopover(popover, scrim, anchor) {
                container.visibility = View.GONE
            }
        }
        if (restoreFocus) {
            anchor?.takeIf { it.isAttachedToWindow && it.isShown }?.requestFocus()
        }
        return true
    }
}
