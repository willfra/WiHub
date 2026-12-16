package com.wihub.tv.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DefaultItemAnimator
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.wihub.tv.R
import com.wihub.tv.data.AppRepository
import com.wihub.tv.data.InstalledApp
import com.wihub.tv.data.WiHubConfig
import com.wihub.tv.data.WiHubConfigStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Full-screen grid displaying all installed TV apps (visible on Home first,
 * followed by user-hidden apps at the end). Supports opening on OK and
 * long-pressing OK for the standard Acrylic Popover (Open / Show or Hide / Uninstall).
 */
class AllAppsActivity : WiHubBaseActivity() {

    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var configStore: WiHubConfigStore
    private lateinit var appRepo: AppRepository
    private lateinit var mediaActions: MediaActionsOverlay

    private lateinit var contentView: View
    private lateinit var summaryView: TextView
    private lateinit var recycler: RecyclerView
    private lateinit var emptyView: TextView
    private lateinit var adapter: AllAppsGridAdapter

    private var currentConfig: WiHubConfig = WiHubConfig()
    private var focusFirstHiddenOnInitialLoad: Boolean = false
    private var hasAppliedInitialFocus: Boolean = false
    private var packageReceiverRegistered: Boolean = false

    private val packageChangeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            if (action == Intent.ACTION_PACKAGE_REMOVED &&
                !intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)
            ) {
                val removedPkg = intent.data?.schemeSpecificPart?.trim().orEmpty()
                if (removedPkg.isNotEmpty()) {
                    cleanupRemovedPackage(removedPkg)
                    return
                }
            }
            reloadApps(preservePackageFocus = currentFocusedPackage())
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_all_apps)

        configStore = WiHubConfigStore(this)
        appRepo = AppRepository(this)
        focusFirstHiddenOnInitialLoad = intent.getBooleanExtra(EXTRA_FOCUS_FIRST_HIDDEN, false)

        val rootFrame: FrameLayout = findViewById(R.id.allAppsRoot)
        val blurView: ImageView = findViewById(R.id.allAppsAcrylicBlurView)
        AcrylicBackdrop.cachedAcrylicBitmap?.let { blurView.setImageBitmap(it) }

        contentView = findViewById(R.id.allAppsContent)
        summaryView = findViewById(R.id.allAppsSummary)
        recycler = findViewById(R.id.allAppsRecycler)
        emptyView = findViewById(R.id.allAppsEmpty)

        mediaActions = MediaActionsOverlay(
            activity = this,
            hostRoot = rootFrame,
            watchDb = null
        )

        adapter = AllAppsGridAdapter(
            onAppClick = { entry -> launchApp(entry.app) },
            onAppLongClick = { entry, anchor -> openAppContextMenu(entry, anchor) }
        )

        recycler.layoutManager = GridLayoutManager(this, GRID_SPAN_COUNT)
        recycler.itemAnimator = DefaultItemAnimator().apply {
            supportsChangeAnimations = false
            moveDuration = 200L
        }
        recycler.adapter = adapter

        // Subtle entrance transition consistent with WiHub secondary screens
        contentView.alpha = 0f
        contentView.animate()
            .alpha(1f)
            .setDuration(220L)
            .setInterpolator(PathInterpolator(0.22f, 1f, 0.36f, 1f))
            .start()

        val pkgFilter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        runCatching {
            registerReceiver(packageChangeReceiver, pkgFilter)
            packageReceiverRegistered = true
        }

        reloadApps(preservePackageFocus = null)
    }

    override fun onResume() {
        super.onResume()
        if (hasAppliedInitialFocus) {
            reloadApps(preservePackageFocus = currentFocusedPackage())
        }
    }

    override fun onDestroy() {
        if (packageReceiverRegistered) {
            runCatching { unregisterReceiver(packageChangeReceiver) }
            packageReceiverRegistered = false
        }
        uiScope.cancel()
        super.onDestroy()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (mediaActions.isVisible) {
            return mediaActions.handleKeyEvent(event)
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                finish()
                return true
            }
            if (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT ||
                event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
            ) {
                val focused = currentFocus
                val itemRoot = focused?.let { findRecyclerChild(it) }
                if (itemRoot != null) {
                    val pos = recycler.getChildAdapterPosition(itemRoot)
                    if (pos != RecyclerView.NO_POSITION) {
                        val col = pos % GRID_SPAN_COUNT
                        if (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT && col == 0) {
                            return true
                        }
                        if (event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT &&
                            (col == GRID_SPAN_COUNT - 1 || pos == adapter.itemCount - 1)
                        ) {
                            return true
                        }
                    }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun findRecyclerChild(view: View): View? {
        var cur: View? = view
        while (cur != null) {
            val parent = cur.parent
            if (parent === recycler) return cur
            cur = parent as? View
        }
        return null
    }

    private fun currentFocusedPackage(): String? {
        val focused = currentFocus ?: return null
        val itemRoot = findRecyclerChild(focused) ?: return null
        val pos = recycler.getChildAdapterPosition(itemRoot)
        return adapter.packageAt(pos)
    }

    private fun reloadApps(preservePackageFocus: String?) {
        uiScope.launch {
            val (cfg, entries, firstHiddenIdx) = withContext(Dispatchers.IO) {
                val loadedCfg = configStore.load()
                val installed = appRepo.loadInstalledApps(
                    hiddenPackages = loadedCfg.hiddenPackages.toSet(),
                    customOrder = loadedCfg.appOrder
                )
                val userHiddenSet = loadedCfg.userHiddenApps.toSet()
                val (visible, hidden) = installed.partition { it.packageName !in userHiddenSet }
                val combined = visible.map { GridAppEntry(it, isHidden = false) } +
                    hidden.map { GridAppEntry(it, isHidden = true) }
                val hiddenStart = if (hidden.isNotEmpty()) visible.size else -1
                Triple(loadedCfg, combined, hiddenStart)
            }

            if (isFinishing || isDestroyed) return@launch
            currentConfig = cfg
            applyGridEntries(entries, firstHiddenIdx, preservePackageFocus)
        }
    }

    private fun applyGridEntries(
        entries: List<GridAppEntry>,
        firstHiddenIndex: Int,
        preservePackageFocus: String?
    ) {
        val hiddenCount = entries.count { it.isHidden }
        summaryView.text = formatSummary(entries.size, hiddenCount)
        emptyView.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE

        adapter.submit(entries)

        if (entries.isEmpty()) {
            hasAppliedInitialFocus = true
            return
        }

        val targetIndex = when {
            preservePackageFocus != null -> {
                val idx = entries.indexOfFirst { it.app.packageName == preservePackageFocus }
                if (idx >= 0) idx else 0
            }
            !hasAppliedInitialFocus && focusFirstHiddenOnInitialLoad && firstHiddenIndex in entries.indices -> {
                firstHiddenIndex
            }
            !hasAppliedInitialFocus -> 0
            else -> -1
        }
        hasAppliedInitialFocus = true

        if (targetIndex in entries.indices) {
            focusGridPosition(targetIndex)
        }
    }

    private fun focusGridPosition(position: Int) {
        recycler.scrollToPosition(position)
        recycler.post {
            val holder = recycler.findViewHolderForAdapterPosition(position)
            if (holder != null) {
                holder.itemView.requestFocus()
            } else {
                recycler.post {
                    recycler.findViewHolderForAdapterPosition(position)?.itemView?.requestFocus()
                }
            }
        }
    }

    private fun launchApp(app: InstalledApp) {
        runCatching { startActivity(app.launchIntent) }
            .onFailure {
                Toast.makeText(this, "Não foi possível abrir ${app.label}", Toast.LENGTH_SHORT).show()
            }
    }

    private fun openAppContextMenu(entry: GridAppEntry, anchor: View) {
        val app = entry.app
        val limeColor = ContextCompat.getColor(this, R.color.brand_lime)
        val dangerColor = 0xFFFF9A9A.toInt()

        val toggleOption = if (entry.isHidden) {
            CustomActionOption(
                label = "Mostrar na tela inicial",
                iconRes = R.drawable.ic_app_show,
                tintColor = limeColor,
                onClick = { toggleHiddenState(app, currentlyHidden = true) }
            )
        } else {
            CustomActionOption(
                label = "Ocultar da tela inicial",
                iconRes = R.drawable.ic_app_hide,
                tintColor = null,
                onClick = { toggleHiddenState(app, currentlyHidden = false) }
            )
        }

        val options = listOf(
            CustomActionOption(
                label = "Abrir",
                iconRes = R.drawable.ic_play,
                tintColor = null,
                onClick = { launchApp(app) }
            ),
            toggleOption,
            CustomActionOption(
                label = "Desinstalar",
                iconRes = R.drawable.ic_app_uninstall,
                tintColor = dangerColor,
                onClick = { uninstallApp(app) }
            )
        )

        mediaActions.showCustomOptions(
            title = app.label,
            anchor = anchor,
            options = options
        )
    }

    private fun toggleHiddenState(app: InstalledApp, currentlyHidden: Boolean) {
        val pkg = app.packageName
        val updatedHidden = if (currentlyHidden) {
            currentConfig.userHiddenApps.filterNot { it == pkg }
        } else {
            (currentConfig.userHiddenApps + pkg).distinct()
        }
        // Preserve appOrder untouched so unhiding restores the app's exact Home position
        val updatedConfig = currentConfig.copy(userHiddenApps = updatedHidden)
        currentConfig = updatedConfig

        uiScope.launch {
            withContext(Dispatchers.IO) {
                configStore.save(updatedConfig)
            }
            if (isFinishing || isDestroyed) return@launch
            Toast.makeText(
                this@AllAppsActivity,
                if (currentlyHidden) {
                    "${app.label} voltou para a tela inicial"
                } else {
                    "${app.label} oculto da tela inicial"
                },
                Toast.LENGTH_SHORT
            ).show()
            reloadApps(preservePackageFocus = pkg)
        }
    }

    private fun uninstallApp(app: InstalledApp) {
        if (!AppRepository.canUninstall(this, app.packageName)) {
            Toast.makeText(
                this,
                "${app.label} é um app do sistema e não pode ser desinstalado",
                Toast.LENGTH_SHORT
            ).show()
            return
        }
        val launched = AppRepository.launchUninstall(this, app.packageName)
        if (!launched) {
            Toast.makeText(this, "Não foi possível desinstalar ${app.label}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun cleanupRemovedPackage(removedPkg: String) {
        uiScope.launch {
            withContext(Dispatchers.IO) {
                val cfg = configStore.load()
                if (removedPkg in cfg.userHiddenApps || removedPkg in cfg.appOrder) {
                    val cleaned = cfg.copy(
                        userHiddenApps = cfg.userHiddenApps.filterNot { it == removedPkg },
                        appOrder = cfg.appOrder.filterNot { it == removedPkg }
                    )
                    configStore.save(cleaned)
                }
            }
            reloadApps(preservePackageFocus = currentFocusedPackage())
        }
    }

    private fun formatSummary(total: Int, hidden: Int): String {
        val appsLabel = if (total == 1) "1 app" else "$total apps"
        val hiddenLabel = when (hidden) {
            0 -> "nenhum oculto da tela inicial"
            1 -> "1 oculto da tela inicial"
            else -> "$hidden ocultos da tela inicial"
        }
        return "$appsLabel · $hiddenLabel"
    }

    data class GridAppEntry(
        val app: InstalledApp,
        val isHidden: Boolean
    )

    private class AllAppsGridAdapter(
        private val onAppClick: (GridAppEntry) -> Unit,
        private val onAppLongClick: (GridAppEntry, View) -> Unit
    ) : RecyclerView.Adapter<AllAppsGridAdapter.Holder>() {

        private var items: List<GridAppEntry> = emptyList()

        init {
            setHasStableIds(true)
        }

        override fun getItemId(position: Int): Long =
            items[position].app.packageName.hashCode().toLong()

        fun submit(newItems: List<GridAppEntry>) {
            items = newItems
            notifyDataSetChanged()
        }

        fun packageAt(position: Int): String? =
            items.getOrNull(position)?.app?.packageName

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val v = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_all_apps_card, parent, false)
            val holder = Holder(v)
            RoundedOutline.apply(holder.cardVisual, 14f)
            FocusAnimator.attach(v, 1.06f)
            FocusAnimator.attachLongPressOk(
                view = v,
                onClick = {
                    val pos = holder.bindingAdapterPosition
                    if (pos in items.indices) onAppClick(items[pos])
                },
                onLongClick = { view ->
                    val pos = holder.bindingAdapterPosition
                    if (pos in items.indices) onAppLongClick(items[pos], view)
                }
            )
            return holder
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val entry = items[position]
            val app = entry.app
            if (app.banner != null) {
                holder.banner.visibility = View.VISIBLE
                holder.fallback.visibility = View.GONE
                holder.banner.setImageDrawable(app.banner)
            } else {
                holder.banner.visibility = View.GONE
                holder.fallback.visibility = View.VISIBLE
                holder.icon.setImageDrawable(app.icon)
                holder.fallbackLabel.text = app.label
            }
            holder.name.text = app.label

            val visualAlpha = if (entry.isHidden) 0.48f else 1f
            holder.banner.alpha = visualAlpha
            holder.fallback.alpha = visualAlpha
            holder.name.alpha = if (entry.isHidden) 0.72f else 1f
            holder.hiddenBadge.visibility = if (entry.isHidden) View.VISIBLE else View.GONE
        }

        override fun getItemCount(): Int = items.size

        class Holder(v: View) : RecyclerView.ViewHolder(v) {
            val cardVisual: View = v.findViewById(R.id.allAppCardVisual)
            val banner: ImageView = v.findViewById(R.id.allAppBanner)
            val fallback: View = v.findViewById(R.id.allAppIconFallback)
            val icon: ImageView = v.findViewById(R.id.allAppIcon)
            val fallbackLabel: TextView = v.findViewById(R.id.allAppFallbackLabel)
            val hiddenBadge: View = v.findViewById(R.id.allAppHiddenBadge)
            val name: TextView = v.findViewById(R.id.allAppName)
        }
    }

    companion object {
        const val EXTRA_FOCUS_FIRST_HIDDEN = "extra_focus_first_hidden"
        private const val GRID_SPAN_COUNT = 6

        fun createIntent(context: Context, focusFirstHidden: Boolean = false): Intent {
            return Intent(context, AllAppsActivity::class.java).apply {
                putExtra(EXTRA_FOCUS_FIRST_HIDDEN, focusFirstHidden)
            }
        }
    }
}
