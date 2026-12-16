package com.wihub.tv.ui

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Outline
import android.view.FocusFinder
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.PathInterpolator
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.doOnPreDraw
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.wihub.tv.R
import com.wihub.tv.data.AppRepository
import com.wihub.tv.data.InstalledApp
import com.wihub.tv.data.SmartDeviceKind
import com.wihub.tv.data.SmartDockItem
import com.wihub.tv.data.TvInputSource
import java.util.Collections

object RoundedOutline {
    fun apply(view: View, radiusDp: Float = 14f) {
        view.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, outline: Outline) {
                val r = radiusDp * v.resources.displayMetrics.density
                outline.setRoundRect(0, 0, v.width, v.height, r)
            }
        }
        view.clipToOutline = true
    }
}

/**
 * Spring focus physics for TV navigation:
 * Interruptible GPU-composited SpringAnimation (scaleX, scaleY, translationZ).
 */
object FocusAnimator {
    private const val STIFFNESS = 380f
    private const val DAMPING = 0.66f

    fun attach(
        view: View,
        scale: Float = 1.07f,
        limeGlowElevation: Float = 0f,
        onFocus: ((View, Boolean) -> Unit)? = null
    ) {
        view.setOnFocusChangeListener { v, hasFocus ->
            val target = if (hasFocus) scale else 1.0f
            spring(v, DynamicAnimation.SCALE_X, target)
            spring(v, DynamicAnimation.SCALE_Y, target)
            v.animate()
                .translationZ(if (hasFocus) 4f else 0f)
                .setDuration(140L)
                .start()
            onFocus?.invoke(v, hasFocus)
        }
    }

    private val easeOutCubic = PathInterpolator(0.22f, 1f, 0.36f, 1f)
    private val easeOutBack = PathInterpolator(0.4f, 0f, 0.2f, 1f)

    fun showPopoverElastic(
        popover: View,
        scrim: View,
        anchorView: View? = null,
        spotlightRadiusDp: Float? = null
    ) {
        // Capture real live screen content behind the popover BEFORE showing scrim/popover, blurring off Main
        AcrylicBackdrop.captureWindowBlurOffMain(popover.rootView, excludeViews = listOf(popover, scrim)) {
            if (popover.isAttachedToWindow && popover.visibility == View.VISIBLE) {
                popover.invalidate()
            }
        }

        if (scrim is SpotlightScrimView) {
            scrim.setSpotlightAnchor(anchorView, spotlightRadiusDp)
        }
        scrim.animate().cancel()
        scrim.alpha = 0f
        scrim.visibility = View.VISIBLE
        scrim.animate().alpha(1f).setDuration(200L).setInterpolator(easeOutCubic).start()

        popover.animate().cancel()
        popover.visibility = View.VISIBLE
        popover.alpha = 0f
        popover.doOnPreDraw {
            if (scrim is SpotlightScrimView) {
                scrim.setSpotlightAnchor(anchorView, spotlightRadiusDp)
            }
            applyAnchorPivot(popover, anchorView)
            popover.scaleX = 0.84f
            popover.scaleY = 0.84f
            popover.invalidate()
            popover.animate()
                .alpha(1f)
                .setDuration(170L)
                .setInterpolator(easeOutCubic)
                .start()
            spring(popover, DynamicAnimation.SCALE_X, 1.0f, stiffness = 430f, damping = 0.62f)
            spring(popover, DynamicAnimation.SCALE_Y, 1.0f, stiffness = 430f, damping = 0.62f)
        }
    }

    /**
     * Strictly traps D-Pad directional navigation inside [modalContainer] so focus
     * NEVER leaks behind a modal/popover. Only BACK or an option click exits the modal.
     */
    fun trapFocusInside(modalContainer: View, currentFocus: View?, event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN) return false
        val direction = when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> View.FOCUS_UP
            KeyEvent.KEYCODE_DPAD_DOWN -> View.FOCUS_DOWN
            KeyEvent.KEYCODE_DPAD_LEFT -> View.FOCUS_LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> View.FOCUS_RIGHT
            else -> return false
        }
        val group = modalContainer as? ViewGroup ?: return true
        val insideFocused = currentFocus?.takeIf { isDescendant(it, group) }
        val next = FocusFinder.getInstance().findNextFocus(group, insideFocused, direction)
        if (next != null && isDescendant(next, group)) {
            next.requestFocus()
        } else if (insideFocused == null) {
            // Focus somehow escaped -> pull it back inside the modal immediately
            group.requestFocus()
        }
        // Always consume directional keys while modal is open so focus never escapes
        return true
    }

    private fun isDescendant(view: View, ancestor: View): Boolean {
        var cur: View? = view
        while (cur != null) {
            if (cur === ancestor) return true
            cur = cur.parent as? View
        }
        return false
    }

    fun hidePopover(
        popover: View,
        scrim: View,
        anchorView: View? = null,
        onHidden: (() -> Unit)? = null
    ) {
        scrim.animate().cancel()
        scrim.animate()
            .alpha(0f)
            .setDuration(160L)
            .setInterpolator(easeOutBack)
            .withEndAction { scrim.visibility = View.GONE }
            .start()

        cancelSprings(popover)
        applyAnchorPivot(popover, anchorView)
        popover.animate().cancel()
        popover.animate()
            .alpha(0f)
            .scaleX(0.85f)
            .scaleY(0.85f)
            .setDuration(165L)
            .setInterpolator(easeOutBack)
            .withEndAction {
                popover.visibility = View.GONE
                popover.scaleX = 1f
                popover.scaleY = 1f
                popover.alpha = 1f
                onHidden?.invoke()
            }
            .start()
    }

    fun showOverlayElastic(
        overlay: View,
        content: View? = null,
        anchorView: View? = null,
        skipBlurCapture: Boolean = false
    ) {
        // Capture real live screen content behind the overlay BEFORE showing it, blurring off Main
        if (!skipBlurCapture) {
            AcrylicBackdrop.captureWindowBlurOffMain(overlay.rootView, excludeViews = listOf(overlay)) {
                if (overlay.isAttachedToWindow && overlay.visibility == View.VISIBLE) {
                    (content ?: overlay).invalidate()
                }
            }
        }

        overlay.animate().cancel()
        overlay.alpha = 0f
        overlay.visibility = View.VISIBLE
        overlay.animate().alpha(1f).setDuration(210L).setInterpolator(easeOutCubic).start()

        val target = content ?: return
        target.animate().cancel()
        target.alpha = 0f
        target.doOnPreDraw {
            applyAnchorPivot(target, anchorView)
            target.scaleX = 0.86f
            target.scaleY = 0.86f
            target.invalidate()
            target.animate()
                .alpha(1f)
                .setDuration(180L)
                .setInterpolator(easeOutCubic)
                .start()
            spring(target, DynamicAnimation.SCALE_X, 1.0f, stiffness = 420f, damping = 0.64f)
            spring(target, DynamicAnimation.SCALE_Y, 1.0f, stiffness = 420f, damping = 0.64f)
        }
    }

    fun hideOverlayElastic(
        overlay: View,
        content: View? = null,
        anchorView: View? = null,
        onHidden: (() -> Unit)? = null
    ) {
        val target = content
        if (target != null) {
            cancelSprings(target)
            applyAnchorPivot(target, anchorView)
            target.animate().cancel()
            target.animate()
                .alpha(0f)
                .scaleX(0.88f)
                .scaleY(0.88f)
                .setDuration(165L)
                .setInterpolator(easeOutBack)
                .start()
        }
        overlay.animate().cancel()
        overlay.animate()
            .alpha(0f)
            .setDuration(175L)
            .setInterpolator(easeOutBack)
            .withEndAction {
                overlay.visibility = View.GONE
                overlay.alpha = 1f
                target?.let {
                    it.scaleX = 1f
                    it.scaleY = 1f
                    it.alpha = 1f
                }
                onHidden?.invoke()
            }
            .start()
    }

    private fun applyAnchorPivot(target: View, anchorView: View?) {
        val w = target.width.toFloat().coerceAtLeast(1f)
        val h = target.height.toFloat().coerceAtLeast(1f)
        if (anchorView == null || !anchorView.isShown) {
            target.pivotX = w / 2f
            target.pivotY = h / 2f
            return
        }
        val anchorLoc = IntArray(2)
        val targetLoc = IntArray(2)
        anchorView.getLocationInWindow(anchorLoc)
        target.getLocationInWindow(targetLoc)
        val anchorCenterX = anchorLoc[0] + anchorView.width / 2f
        val anchorCenterY = anchorLoc[1] + anchorView.height / 2f
        target.pivotX = (anchorCenterX - targetLoc[0]).coerceIn(0f, w)
        target.pivotY = (anchorCenterY - targetLoc[1]).coerceIn(0f, h)
    }

    private fun cancelSprings(view: View) {
        (view.getTag(R.id.root) as? SpringAnimation)?.cancel()
        (view.getTag(R.id.topBar) as? SpringAnimation)?.cancel()
        (view.getTag(R.id.homeScroll) as? SpringAnimation)?.cancel()
    }

    /**
     * Reliable Android TV D-Pad long-press OK / MENU detector that swallows ACTION_UP
     * after long-press so onClick never fires accidentally on TCL/Bluetooth remotes.
     */
    fun attachLongPressOk(
        view: View,
        onClick: (View) -> Unit,
        onLongClick: ((View) -> Unit)?
    ) {
        if (onLongClick == null) {
            view.setOnKeyListener(null)
            view.setOnLongClickListener(null)
            view.setOnClickListener { onClick(it) }
            return
        }
        var longPressHandled = false
        view.setOnKeyListener { v, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_MENU && event.action == KeyEvent.ACTION_DOWN) {
                onLongClick(v)
                return@setOnKeyListener true
            }
            val isOk = keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER
            if (!isOk) return@setOnKeyListener false
            when (event.action) {
                KeyEvent.ACTION_DOWN -> {
                    if (event.repeatCount == 0) {
                        longPressHandled = false
                        event.startTracking()
                    } else if (!longPressHandled && (event.isLongPress || event.repeatCount >= 1)) {
                        longPressHandled = true
                        onLongClick(v)
                        return@setOnKeyListener true
                    }
                    false
                }
                KeyEvent.ACTION_UP -> {
                    if (longPressHandled) {
                        longPressHandled = false
                        true
                    } else {
                        false
                    }
                }
                else -> false
            }
        }
        view.setOnClickListener { v ->
            if (!longPressHandled) onClick(v)
        }
        view.setOnLongClickListener { v ->
            if (!longPressHandled) {
                longPressHandled = true
                onLongClick(v)
            }
            true
        }
    }

    private fun spring(
        view: View,
        prop: DynamicAnimation.ViewProperty,
        target: Float,
        stiffness: Float = STIFFNESS,
        damping: Float = DAMPING
    ) {
        val tagKey = when (prop) {
            DynamicAnimation.SCALE_X -> R.id.root
            DynamicAnimation.SCALE_Y -> R.id.topBar
            else -> R.id.homeScroll
        }
        val existing = view.getTag(tagKey) as? SpringAnimation
        val anim = existing ?: SpringAnimation(view, prop, target).also {
            it.spring = SpringForce(target).apply {
                this.stiffness = stiffness
                this.dampingRatio = damping
            }
            view.setTag(tagKey, it)
        }
        anim.spring.stiffness = stiffness
        anim.spring.dampingRatio = damping
        anim.animateToFinalPosition(target)
    }
}

class AppsAdapter(
    private val onSmartDeviceClick: (SmartDockItem) -> Unit = {},
    private val onAppLongClick: (InstalledApp, View) -> Unit = { _, _ -> },
    private val showAllTile: Boolean = false,
    private val onShowAllClick: (() -> Unit)? = null,
    private val onAppClick: (InstalledApp) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private var smartDevices: List<SmartDockItem> = emptyList()
    private val apps: MutableList<InstalledApp> = mutableListOf()
    private var hiddenCount: Int = 0
    private var reorderingPackage: String? = null

    private val hasShowAllTile: Boolean
        get() = showAllTile && hiddenCount > 0

    init {
        setHasStableIds(true)
    }

    override fun getItemId(position: Int): Long {
        return when {
            position < smartDevices.size -> ("smart:" + smartDevices[position].id).hashCode().toLong()
            position < smartDevices.size + apps.size ->
                ("app:" + apps[position - smartDevices.size].packageName).hashCode().toLong()
            else -> SHOW_ALL_ITEM_ID
        }
    }

    fun submit(
        newApps: List<InstalledApp>,
        newSmartDevices: List<SmartDockItem> = smartDevices,
        hiddenCount: Int = 0
    ) {
        val nextHiddenCount = hiddenCount.coerceAtLeast(0)
        val sameApps = apps.size == newApps.size &&
            apps.indices.all { apps[it].packageName == newApps[it].packageName && apps[it].label == newApps[it].label }
        val sameSmart = smartDevices == newSmartDevices
        if (sameApps && sameSmart && this.hiddenCount == nextHiddenCount) return

        val oldSmart = smartDevices
        val oldApps = apps.toList()
        val oldHiddenCount = this.hiddenCount
        val oldHasShowAll = showAllTile && oldHiddenCount > 0
        val newHasShowAll = showAllTile && nextHiddenCount > 0
        val oldTotal = oldSmart.size + oldApps.size + if (oldHasShowAll) 1 else 0
        val newTotal = newSmartDevices.size + newApps.size + if (newHasShowAll) 1 else 0
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize(): Int = oldTotal
            override fun getNewListSize(): Int = newTotal
            override fun areItemsTheSame(oldPos: Int, newPos: Int): Boolean {
                val oldIsShowAll = oldHasShowAll && oldPos == oldSmart.size + oldApps.size
                val newIsShowAll = newHasShowAll && newPos == newSmartDevices.size + newApps.size
                if (oldIsShowAll || newIsShowAll) return oldIsShowAll && newIsShowAll
                val oldIsSmart = oldPos < oldSmart.size
                val newIsSmart = newPos < newSmartDevices.size
                if (oldIsSmart != newIsSmart) return false
                return if (oldIsSmart) {
                    oldSmart[oldPos].id == newSmartDevices[newPos].id
                } else {
                    oldApps[oldPos - oldSmart.size].packageName == newApps[newPos - newSmartDevices.size].packageName
                }
            }
            override fun areContentsTheSame(oldPos: Int, newPos: Int): Boolean {
                val oldIsShowAll = oldHasShowAll && oldPos == oldSmart.size + oldApps.size
                if (oldIsShowAll) return oldHiddenCount == nextHiddenCount
                val oldIsSmart = oldPos < oldSmart.size
                return if (oldIsSmart) {
                    oldSmart[oldPos] == newSmartDevices[newPos]
                } else {
                    val o = oldApps[oldPos - oldSmart.size]
                    val n = newApps[newPos - newSmartDevices.size]
                    o.packageName == n.packageName && o.label == n.label
                }
            }
        })
        apps.clear()
        apps.addAll(newApps)
        smartDevices = newSmartDevices
        this.hiddenCount = nextHiddenCount
        diff.dispatchUpdatesTo(this)
    }

    fun submitSmartDevices(newSmartDevices: List<SmartDockItem>) {
        if (smartDevices == newSmartDevices) return
        smartDevices = newSmartDevices
        notifyDataSetChanged()
    }

    fun setReorderingPackage(pkg: String?) {
        val prevPkg = reorderingPackage
        if (prevPkg == pkg) return
        reorderingPackage = pkg
        if (prevPkg != null) {
            val prevIdx = apps.indexOfFirst { it.packageName == prevPkg }
            if (prevIdx >= 0) notifyItemChanged(smartDevices.size + prevIdx)
        }
        if (pkg != null) {
            val newIdx = apps.indexOfFirst { it.packageName == pkg }
            if (newIdx >= 0) notifyItemChanged(smartDevices.size + newIdx)
        }
        if (hasShowAllTile && (prevPkg == null) != (pkg == null)) {
            notifyItemChanged(smartDevices.size + apps.size)
        }
    }

    fun moveApp(packageName: String, delta: Int): Int {
        val fromIdx = apps.indexOfFirst { it.packageName == packageName }
        if (fromIdx < 0) return -1
        val toIdx = (fromIdx + delta).coerceIn(0, apps.lastIndex)
        if (toIdx == fromIdx) return smartDevices.size + fromIdx
        Collections.swap(apps, fromIdx, toIdx)
        notifyItemMoved(smartDevices.size + fromIdx, smartDevices.size + toIdx)
        return smartDevices.size + toIdx
    }

    fun adapterPositionOf(packageName: String): Int {
        val idx = apps.indexOfFirst { it.packageName == packageName }
        return if (idx >= 0) smartDevices.size + idx else -1
    }

    fun currentAppOrder(): List<String> = apps.map { it.packageName }

    fun restoreOrder(order: List<String>) {
        val sorted = AppRepository.sortApps(apps, order)
        apps.clear()
        apps.addAll(sorted)
        notifyDataSetChanged()
    }

    override fun getItemViewType(position: Int): Int {
        return when {
            position < smartDevices.size -> TYPE_SMART
            position < smartDevices.size + apps.size -> TYPE_APP
            else -> TYPE_SHOW_ALL
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            TYPE_SMART -> {
                val v = inflater.inflate(R.layout.item_smart_device_card, parent, false)
                RoundedOutline.apply(v, 14f)
                FocusAnimator.attach(v, 1.08f)
                val holder = SmartHolder(v)
                v.setOnClickListener {
                    val pos = holder.bindingAdapterPosition
                    if (pos in smartDevices.indices) onSmartDeviceClick(smartDevices[pos])
                }
                holder
            }
            TYPE_SHOW_ALL -> {
                val v = inflater.inflate(R.layout.item_app_show_all_card, parent, false)
                RoundedOutline.apply(v, 14f)
                FocusAnimator.attach(v, 1.06f)
                v.setOnClickListener {
                    if (reorderingPackage == null) {
                        onShowAllClick?.invoke()
                    }
                }
                ShowAllHolder(v)
            }
            else -> {
                val v = inflater.inflate(R.layout.item_app_card, parent, false)
                RoundedOutline.apply(v, 14f)
                FocusAnimator.attach(v, 1.08f)
                val holder = AppHolder(v)
                FocusAnimator.attachLongPressOk(
                    view = v,
                    onClick = {
                        val idx = holder.bindingAdapterPosition - smartDevices.size
                        if (idx in apps.indices) onAppClick(apps[idx])
                    },
                    onLongClick = { view ->
                        val idx = holder.bindingAdapterPosition - smartDevices.size
                        if (idx in apps.indices) onAppLongClick(apps[idx], view)
                    }
                )
                holder
            }
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        if (holder is SmartHolder) {
            val item = smartDevices[position]
            holder.title.text = item.title
            holder.subtitle.text = item.subtitle
            val (bgColor, iconRes) = when (item.kind) {
                SmartDeviceKind.XBOX -> Color.parseColor("#FF107C10") to R.drawable.ic_device_xbox
                SmartDeviceKind.PLAYSTATION -> Color.parseColor("#FF003791") to R.drawable.ic_device_playstation
                SmartDeviceKind.SWITCH -> Color.parseColor("#FFE60012") to R.drawable.ic_device_switch
                SmartDeviceKind.NOTEBOOK -> Color.parseColor("#FF252A30") to R.drawable.ic_device_laptop
                SmartDeviceKind.USB_DRIVE -> Color.parseColor("#FF2A2F35") to R.drawable.ic_device_usb
                SmartDeviceKind.HDMI_GENERIC -> Color.parseColor("#FF262A2E") to R.drawable.ic_nav_inputs
            }
            holder.root.setBackgroundColor(bgColor)
            holder.icon.setImageResource(iconRes)
            holder.icon.imageTintList = ColorStateList.valueOf(Color.parseColor("#FFFFFFFF"))
            return
        }

        if (holder is ShowAllHolder) {
            holder.subtitle.text = if (hiddenCount == 1) "+1 oculto" else "+$hiddenCount ocultos"
            val isReordering = reorderingPackage != null
            holder.itemView.alpha = if (isReordering) 0.35f else 1f
            holder.itemView.isFocusable = !isReordering
            holder.itemView.isClickable = !isReordering
            return
        }

        val appHolder = holder as AppHolder
        val app = apps[position - smartDevices.size]
        if (app.banner != null) {
            appHolder.banner.visibility = View.VISIBLE
            appHolder.fallback.visibility = View.GONE
            appHolder.banner.setImageDrawable(app.banner)
        } else {
            appHolder.banner.visibility = View.GONE
            appHolder.fallback.visibility = View.VISIBLE
            appHolder.icon.setImageDrawable(app.icon)
            appHolder.label.text = app.label
        }

        val isMoving = app.packageName == reorderingPackage
        appHolder.reorderOverlay.visibility = if (isMoving) View.VISIBLE else View.GONE
        val liftPx = if (isMoving) -6f * appHolder.itemView.resources.displayMetrics.density else 0f
        if (appHolder.itemView.translationY != liftPx) {
            appHolder.itemView.animate()
                .translationY(liftPx)
                .setDuration(180L)
                .start()
        }
    }

    override fun getItemCount(): Int = smartDevices.size + apps.size + if (hasShowAllTile) 1 else 0

    class AppHolder(v: View) : RecyclerView.ViewHolder(v) {
        val banner: ImageView = v.findViewById(R.id.appBanner)
        val fallback: View = v.findViewById(R.id.appIconFallback)
        val icon: ImageView = v.findViewById(R.id.appIcon)
        val label: TextView = v.findViewById(R.id.appLabel)
        val reorderOverlay: View = v.findViewById(R.id.appReorderOverlay)
    }

    class SmartHolder(v: View) : RecyclerView.ViewHolder(v) {
        val root: View = v.findViewById(R.id.smartCardRoot)
        val icon: ImageView = v.findViewById(R.id.smartDeviceIcon)
        val title: TextView = v.findViewById(R.id.smartDeviceTitle)
        val subtitle: TextView = v.findViewById(R.id.smartDeviceSubtitle)
    }

    class ShowAllHolder(v: View) : RecyclerView.ViewHolder(v) {
        val subtitle: TextView = v.findViewById(R.id.showAllSubtitle)
    }

    companion object {
        private const val TYPE_SMART = 0
        private const val TYPE_APP = 1
        private const val TYPE_SHOW_ALL = 2
        const val SHOW_ALL_ITEM_ID: Long = Long.MIN_VALUE + 7L
    }
}

class SmartDevicesAdapter(
    private val onClick: (SmartDockItem) -> Unit,
    private val onLongClick: ((SmartDockItem, View) -> Unit)? = null
) : RecyclerView.Adapter<AppsAdapter.SmartHolder>() {

    private var items: List<SmartDockItem> = emptyList()

    init {
        setHasStableIds(true)
    }

    override fun getItemId(position: Int): Long = items[position].id.hashCode().toLong()

    fun submit(newItems: List<SmartDockItem>) {
        if (items == newItems) return
        val oldList = items
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize(): Int = oldList.size
            override fun getNewListSize(): Int = newItems.size
            override fun areItemsTheSame(oldPos: Int, newPos: Int): Boolean =
                oldList[oldPos].id == newItems[newPos].id
            override fun areContentsTheSame(oldPos: Int, newPos: Int): Boolean =
                oldList[oldPos] == newItems[newPos]
        })
        items = newItems
        diff.dispatchUpdatesTo(this)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): AppsAdapter.SmartHolder {
        val v = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_smart_device_card, parent, false)
        RoundedOutline.apply(v, 12f)
        FocusAnimator.attach(v, 1.07f)
        val holder = AppsAdapter.SmartHolder(v)
        if (onLongClick != null) {
            FocusAnimator.attachLongPressOk(
                view = v,
                onClick = {
                    val pos = holder.bindingAdapterPosition
                    if (pos in items.indices) onClick(items[pos])
                },
                onLongClick = { view ->
                    val pos = holder.bindingAdapterPosition
                    if (pos in items.indices) onLongClick.invoke(items[pos], view)
                }
            )
        } else {
            v.setOnClickListener {
                val pos = holder.bindingAdapterPosition
                if (pos in items.indices) onClick(items[pos])
            }
        }
        return holder
    }

    override fun onBindViewHolder(holder: AppsAdapter.SmartHolder, position: Int) {
        val item = items[position]
        holder.title.text = item.title
        holder.subtitle.text = item.subtitle

        (holder.root.tag as? android.animation.ObjectAnimator)?.cancel()
        holder.root.tag = null
        holder.root.alpha = 1f

        val (activeBg, wakingBg, standbyIconTint, iconRes) = when (item.kind) {
            SmartDeviceKind.XBOX -> SmartBrandStyle(
                activeBg = Color.parseColor("#FF107C10"),
                wakingBg = Color.parseColor("#FF0B580B"),
                standbyIconTint = Color.parseColor("#FF1FB11F"),
                iconRes = R.drawable.ic_device_xbox
            )
            SmartDeviceKind.PLAYSTATION -> SmartBrandStyle(
                activeBg = Color.parseColor("#FF003791"),
                wakingBg = Color.parseColor("#FF002460"),
                standbyIconTint = Color.parseColor("#FF2E7BFF"),
                iconRes = R.drawable.ic_device_playstation
            )
            SmartDeviceKind.SWITCH -> SmartBrandStyle(
                activeBg = Color.parseColor("#FFE60012"),
                wakingBg = Color.parseColor("#FF94000C"),
                standbyIconTint = Color.parseColor("#FFFF2A3B"),
                iconRes = R.drawable.ic_device_switch
            )
            SmartDeviceKind.NOTEBOOK -> SmartBrandStyle(
                activeBg = Color.parseColor("#FF252A30"),
                wakingBg = Color.parseColor("#FF252A30"),
                standbyIconTint = Color.parseColor("#FFF7F5EA"),
                iconRes = R.drawable.ic_device_laptop
            )
            SmartDeviceKind.USB_DRIVE -> SmartBrandStyle(
                activeBg = Color.parseColor("#FF2A2F35"),
                wakingBg = Color.parseColor("#FF2A2F35"),
                standbyIconTint = Color.parseColor("#FFF7F5EA"),
                iconRes = R.drawable.ic_device_usb
            )
            SmartDeviceKind.HDMI_GENERIC -> SmartBrandStyle(
                activeBg = Color.parseColor("#FF262A2E"),
                wakingBg = Color.parseColor("#FF262A2E"),
                standbyIconTint = Color.parseColor("#FFF7F5EA"),
                iconRes = R.drawable.ic_nav_inputs
            )
        }
        holder.icon.setImageResource(iconRes)

        when {
            item.isWaking -> {
                holder.root.setBackgroundColor(wakingBg)
                holder.icon.imageTintList = ColorStateList.valueOf(Color.WHITE)
                holder.icon.alpha = 0.96f
                holder.title.setTextColor(Color.parseColor("#FFF7F5EA"))
                holder.subtitle.setTextColor(Color.parseColor("#FFDDF477"))
                val pulse = android.animation.ObjectAnimator.ofFloat(holder.root, View.ALPHA, 0.72f, 1.0f).apply {
                    duration = 700L
                    repeatMode = android.animation.ValueAnimator.REVERSE
                    repeatCount = android.animation.ValueAnimator.INFINITE
                    start()
                }
                holder.root.tag = pulse
            }
            item.isStandby -> {
                holder.root.setBackgroundResource(R.drawable.quick_access_card_bg)
                holder.icon.imageTintList = ColorStateList.valueOf(standbyIconTint)
                holder.icon.alpha = 0.92f
                holder.title.setTextColor(Color.parseColor("#E6F7F5EA"))
                holder.subtitle.setTextColor(Color.parseColor("#9CF7F5EA"))
            }
            else -> {
                holder.root.setBackgroundColor(activeBg)
                holder.icon.imageTintList = ColorStateList.valueOf(Color.WHITE)
                holder.icon.alpha = 1f
                holder.title.setTextColor(Color.parseColor("#FFF7F5EA"))
                holder.subtitle.setTextColor(Color.parseColor("#CCF7F5EA"))
            }
        }
    }

    override fun onViewRecycled(holder: AppsAdapter.SmartHolder) {
        (holder.root.tag as? android.animation.ObjectAnimator)?.cancel()
        holder.root.tag = null
        holder.root.alpha = 1f
        super.onViewRecycled(holder)
    }

    override fun getItemCount(): Int = items.size

    private data class SmartBrandStyle(
        val activeBg: Int,
        val wakingBg: Int,
        val standbyIconTint: Int,
        val iconRes: Int
    )
}

class InputsAdapter(
    private val matchParentWidth: Boolean = false,
    private val onInputClick: (TvInputSource) -> Unit
) : RecyclerView.Adapter<InputsAdapter.Holder>() {

    private var items: List<TvInputSource> = emptyList()

    fun submit(newItems: List<TvInputSource>) {
        if (items == newItems) return
        items = newItems
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val v = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_input_card, parent, false)
        if (matchParentWidth) {
            val lp = v.layoutParams as ViewGroup.MarginLayoutParams
            lp.width = ViewGroup.LayoutParams.MATCH_PARENT
            lp.marginEnd = 0
            lp.bottomMargin = (8 * parent.resources.displayMetrics.density).toInt()
            v.layoutParams = lp
        }
        FocusAnimator.attach(v, 1.04f)
        return Holder(v)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val input = items[position]
        holder.icon.setImageResource(if (input.isLiveTvApp) R.drawable.ic_tv else R.drawable.ic_hdmi)
        holder.title.text = input.title
        holder.subtitle.text = input.subtitle
        holder.itemView.setOnClickListener { onInputClick(input) }
    }

    override fun getItemCount(): Int = items.size

    class Holder(v: View) : RecyclerView.ViewHolder(v) {
        val icon: ImageView = v.findViewById(R.id.inputIcon)
        val title: TextView = v.findViewById(R.id.inputTitle)
        val subtitle: TextView = v.findViewById(R.id.inputSubtitle)
    }
}
