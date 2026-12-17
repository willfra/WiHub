package com.wihub.tv.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Bundle
import android.text.format.DateUtils
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.wihub.tv.R
import com.wihub.tv.billing.AccountSessionStore
import com.wihub.tv.billing.BillingManager
import com.wihub.tv.billing.QrCodeGenerator
import com.wihub.tv.data.AppRepository
import com.wihub.tv.data.CloudSyncManager
import com.wihub.tv.data.UiScalePreferences
import com.wihub.tv.data.WallpaperCatalog
import com.wihub.tv.data.WeatherRepository
import com.wihub.tv.data.WiHubConfig
import com.wihub.tv.data.WiHubConfigStore
import com.wihub.tv.iptv.IptvRepository
import com.wihub.tv.telemetry.TelemetryReporter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class SettingsActivity : WiHubBaseActivity() {

    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var configStore: WiHubConfigStore
    private lateinit var appRepo: AppRepository
    private lateinit var weatherRepo: WeatherRepository
    private lateinit var iptvRepo: IptvRepository
    private var currentConfig: WiHubConfig = WiHubConfig()

    private lateinit var tabAppearance: TextView
    private lateinit var tabWeather: TextView
    private lateinit var tabSync: TextView
    private lateinit var tabAccount: TextView
    private lateinit var tabSystem: TextView
    private lateinit var categoryTabs: List<TextView>

    private lateinit var panelAppearance: View
    private lateinit var panelWeather: View
    private lateinit var panelSync: View
    private lateinit var panelAccount: View
    private lateinit var panelSystem: View

    private lateinit var headerSubtitle: TextView
    private lateinit var wallpapersRecycler: RecyclerView
    private lateinit var wallpaperAdapter: SettingsWallpaperAdapter
    private lateinit var btnScaleMinus: TextView
    private lateinit var btnScalePlus: TextView
    private lateinit var txtScaleValue: TextView

    private lateinit var btnToggleWeather: TextView
    private lateinit var btnToggleAutoLoc: TextView
    private lateinit var txtCitySummary: TextView

    private lateinit var txtSyncStatus: TextView
    private lateinit var btnSyncNow: TextView
    private lateinit var btnRefreshIptvNow: TextView
    private lateinit var txtSourcesSummary: TextView

    private lateinit var txtAccountInfo: TextView
    private lateinit var settingsQrImage: ImageView
    private lateinit var txtAccountUrl: TextView
    private lateinit var btnManageSupport: TextView
    private lateinit var btnSignOut: TextView

    private lateinit var txtSystemInfo: TextView
    private lateinit var btnToggleDiagnostics: TextView
    private lateinit var btnOpenAndroid: TextView

    private var activeTab: Int = TAB_APPEARANCE
    private var signOutArmed: Boolean = false

    private val locationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        enableAutoLocationAndSave()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        configStore = WiHubConfigStore(this)
        appRepo = AppRepository(this)
        weatherRepo = WeatherRepository(this)
        iptvRepo = IptvRepository(this)

        val blurView: ImageView = findViewById(R.id.settingsAcrylicBlurView)
        AcrylicBackdrop.cachedAcrylicBitmap?.let { blurView.setImageBitmap(it) }

        bindViews()
        currentConfig = configStore.load()
        refreshAllPanels()

        val requestedTab = intent.getIntExtra(EXTRA_INITIAL_TAB, TAB_APPEARANCE)
            .coerceIn(TAB_APPEARANCE, TAB_SYSTEM)
        selectTab(requestedTab)
        categoryTabs.getOrNull(requestedTab)?.requestFocus()

        observeSyncStatus()
    }

    override fun onResume() {
        super.onResume()
        currentConfig = configStore.load()
        refreshAllPanels()
    }

    override fun onDestroy() {
        uiScope.cancel()
        super.onDestroy()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            val focused = currentFocus
            if (focused != null) {
                if (focused in categoryTabs && event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    focusFirstInActivePanel()
                    return true
                }
                if (focused !in categoryTabs && event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                    val rv = findParentRecycler(focused)
                    val atLeftmost = when {
                        rv === wallpapersRecycler ->
                            (rv.findContainingViewHolder(focused)?.bindingAdapterPosition ?: 0) <= 0
                        focused === btnScalePlus -> false
                        focused === btnSignOut -> false
                        else -> true
                    }
                    if (atLeftmost) {
                        categoryTabs.getOrNull(activeTab)?.requestFocus()
                        return true
                    }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun bindViews() {
        headerSubtitle = findViewById(R.id.settingsHeaderSubtitle)

        tabAppearance = findViewById(R.id.tabSettingsAppearance)
        tabWeather = findViewById(R.id.tabSettingsWeather)
        tabSync = findViewById(R.id.tabSettingsSync)
        tabAccount = findViewById(R.id.tabSettingsAccount)
        tabSystem = findViewById(R.id.tabSettingsSystem)
        categoryTabs = listOf(tabAppearance, tabWeather, tabSync, tabAccount, tabSystem)

        panelAppearance = findViewById(R.id.panelAppearance)
        panelWeather = findViewById(R.id.panelWeather)
        panelSync = findViewById(R.id.panelSync)
        panelAccount = findViewById(R.id.panelAccount)
        panelSystem = findViewById(R.id.panelSystem)

        categoryTabs.forEachIndexed { idx, tab ->
            FocusAnimator.attach(tab, 1.03f) { _, hasFocus ->
                if (hasFocus) selectTab(idx)
            }
            tab.setOnClickListener {
                selectTab(idx)
                focusFirstInActivePanel()
            }
        }

        // Appearance
        wallpapersRecycler = findViewById(R.id.settingsWallpapersRecycler)
        wallpapersRecycler.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        wallpaperAdapter = SettingsWallpaperAdapter { entry ->
            selectWallpaper(entry.id)
        }
        wallpapersRecycler.adapter = wallpaperAdapter

        btnScaleMinus = findViewById(R.id.btnSettingsScaleMinus)
        btnScalePlus = findViewById(R.id.btnSettingsScalePlus)
        txtScaleValue = findViewById(R.id.txtSettingsScaleValue)
        listOf(btnScaleMinus, btnScalePlus).forEach { FocusAnimator.attach(it, 1.06f) }
        btnScaleMinus.setOnClickListener { adjustUiScale(-UiScalePreferences.STEP_PERCENT) }
        btnScalePlus.setOnClickListener { adjustUiScale(+UiScalePreferences.STEP_PERCENT) }

        // Weather
        btnToggleWeather = findViewById(R.id.btnSettingsToggleWeather)
        btnToggleAutoLoc = findViewById(R.id.btnSettingsToggleAutoLoc)
        txtCitySummary = findViewById(R.id.txtSettingsCitySummary)
        listOf(btnToggleWeather, btnToggleAutoLoc).forEach { FocusAnimator.attach(it, 1.03f) }
        btnToggleWeather.setOnClickListener {
            val next = !currentConfig.showWeather
            val updated = currentConfig.copy(showWeather = next)
            currentConfig = updated
            uiScope.launch {
                withContext(Dispatchers.IO) { configStore.save(updated) }
                CloudSyncManager.pushAccountConfigChangeAsync(this@SettingsActivity, showWeather = next)
                refreshWeatherPanel()
                toast(if (next) "Clima ativado na tela inicial" else "Clima ocultado na tela inicial")
            }
        }
        btnToggleAutoLoc.setOnClickListener {
            if (currentConfig.autoLocation) {
                val updated = currentConfig.copy(autoLocation = false)
                currentConfig = updated
                uiScope.launch {
                    withContext(Dispatchers.IO) { configStore.save(updated) }
                    CloudSyncManager.pushAccountConfigChangeAsync(
                        this@SettingsActivity,
                        weatherAuto = false,
                        weatherCity = updated.cityName,
                        weatherLat = updated.latitude,
                        weatherLon = updated.longitude
                    )
                    refreshWeatherPanel()
                    toast("Localização automática desativada")
                }
            } else {
                val hasPerm = ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                ) == PackageManager.PERMISSION_GRANTED
                if (hasPerm) {
                    enableAutoLocationAndSave()
                } else {
                    locationPermissionLauncher.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
                }
            }
        }

        // Sync & Live TV
        txtSyncStatus = findViewById(R.id.txtSettingsSyncStatus)
        btnSyncNow = findViewById(R.id.btnSettingsSyncNow)
        btnRefreshIptvNow = findViewById(R.id.btnSettingsRefreshIptvNow)
        txtSourcesSummary = findViewById(R.id.txtSettingsSourcesSummary)
        listOf(btnSyncNow, btnRefreshIptvNow).forEach { FocusAnimator.attach(it, 1.03f) }
        btnSyncNow.setOnClickListener {
            val store = AccountSessionStore(this)
            if (!store.hasCredentials()) {
                toast("Conecte sua conta WiHub primeiro para sincronizar.")
                BillingManager.openAccountOrSupport(this)
                return@setOnClickListener
            }
            toast("Sincronizando configurações, favoritos e assistidos...")
            uiScope.launch {
                val ok = CloudSyncManager.syncAll(this@SettingsActivity, force = true)
                currentConfig = withContext(Dispatchers.IO) { configStore.load() }
                refreshAllPanels()
                toast(if (ok) "Conta sincronizada com sucesso!" else "Não foi possível conectar ao servidor.")
            }
        }
        btnRefreshIptvNow.setOnClickListener {
            toast("Atualizando canais e guia EPG...")
            uiScope.launch {
                val res = iptvRepo.syncIfStale(force = true)
                toast("${res.channelCount} canais atualizados!")
            }
        }

        // Account & Mobile QR (pure orientation link -> wihub.app/conta, zero local server)
        txtAccountInfo = findViewById(R.id.txtSettingsAccountInfo)
        settingsQrImage = findViewById(R.id.settingsQrImage)
        txtAccountUrl = findViewById(R.id.txtSettingsAccountUrl)
        btnManageSupport = findViewById(R.id.btnSettingsManageSupport)
        btnSignOut = findViewById(R.id.btnSettingsSignOut)
        RoundedOutline.apply(findViewById(R.id.settingsQrCard), 12f)
        listOf(btnManageSupport, btnSignOut).forEach { FocusAnimator.attach(it, 1.04f) }

        btnManageSupport.setOnClickListener {
            BillingManager.openAccountOrSupport(this)
        }
        btnSignOut.setOnClickListener {
            if (!AccountSessionStore(this).hasCredentials()) {
                toast("Esta TV não está vinculada a uma conta.")
                return@setOnClickListener
            }
            if (!signOutArmed) {
                signOutArmed = true
                btnSignOut.text = "Confirmar desconexão"
                toast("Pressione OK novamente para desconectar esta TV")
            } else {
                signOutArmed = false
                BillingManager.signOut(this)
                refreshAccountPanel()
                toast("TV desconectada da conta.")
            }
        }

        // System
        txtSystemInfo = findViewById(R.id.txtSettingsSystemInfo)
        btnToggleDiagnostics = findViewById(R.id.btnSettingsToggleDiagnostics)
        btnOpenAndroid = findViewById(R.id.btnSettingsOpenAndroid)
        listOf(btnToggleDiagnostics, btnOpenAndroid).forEach { FocusAnimator.attach(it, 1.03f) }
        btnToggleDiagnostics.setOnClickListener {
            val next = !currentConfig.diagnosticsEnabled
            val updated = currentConfig.copy(diagnosticsEnabled = next)
            currentConfig = updated
            uiScope.launch {
                withContext(Dispatchers.IO) {
                    configStore.save(updated)
                    TelemetryReporter.setEnabled(next, this@SettingsActivity)
                }
                CloudSyncManager.pushDiagnosticsEnabledAsync(this@SettingsActivity, next)
                refreshSystemPanel()
                toast(
                    if (next) "Diagnósticos anônimos ativados"
                    else "Diagnósticos desativados e arquivos locais apagados"
                )
            }
        }
        btnOpenAndroid.setOnClickListener {
            appRepo.openTvSettings()
        }
    }

    private fun selectTab(tabIndex: Int) {
        activeTab = tabIndex
        signOutArmed = false
        btnSignOut.text = "Desconectar esta TV"

        val lime = ContextCompat.getColor(this, R.color.brand_lime)
        val ivory = ContextCompat.getColor(this, R.color.brand_ivory)
        categoryTabs.forEachIndexed { i, tv ->
            val selected = i == tabIndex
            tv.isSelected = selected
            tv.setTextColor(if (selected) lime else ivory)
        }

        panelAppearance.visibility = if (tabIndex == TAB_APPEARANCE) View.VISIBLE else View.GONE
        panelWeather.visibility = if (tabIndex == TAB_WEATHER) View.VISIBLE else View.GONE
        panelSync.visibility = if (tabIndex == TAB_SYNC) View.VISIBLE else View.GONE
        panelAccount.visibility = if (tabIndex == TAB_ACCOUNT_WEB) View.VISIBLE else View.GONE
        panelSystem.visibility = if (tabIndex == TAB_SYSTEM) View.VISIBLE else View.GONE
    }

    private fun focusFirstInActivePanel() {
        val target: View? = when (activeTab) {
            TAB_APPEARANCE -> wallpapersRecycler.getChildAt(0) ?: btnScaleMinus
            TAB_WEATHER -> btnToggleWeather
            TAB_SYNC -> btnSyncNow
            TAB_ACCOUNT_WEB -> btnManageSupport
            TAB_SYSTEM -> btnToggleDiagnostics
            else -> null
        }
        target?.requestFocus()
    }

    private fun refreshAllPanels() {
        val store = AccountSessionStore(this)
        headerSubtitle.text = store.accountEmail.ifBlank { "Conta não conectada" }
        refreshAppearancePanel()
        refreshWeatherPanel()
        refreshSyncPanel()
        refreshAccountPanel()
        refreshSystemPanel()
    }

    private fun refreshAppearancePanel() {
        txtScaleValue.text = "${UiScalePreferences.getPercent(this)}%"
        val customFile = configStore.customWallpaperFile
        val hasCustom = customFile.exists() && customFile.length() > 128
        val items = buildList {
            add(WallpaperRowEntry("auto", "Automático (Dia & Noite)", assetPath = "wallpapers/night_lencois.webp"))
            if (hasCustom) {
                add(WallpaperRowEntry("custom", "Foto personalizada (local)", localFile = customFile))
            }
            WallpaperCatalog.all.forEach { wp ->
                add(WallpaperRowEntry(wp.id, wp.label, assetPath = wp.assetPath))
            }
        }
        wallpaperAdapter.submit(items, currentConfig.wallpaperId)
    }

    private fun selectWallpaper(wallpaperId: String) {
        val updated = currentConfig.copy(wallpaperId = wallpaperId)
        currentConfig = updated
        uiScope.launch {
            withContext(Dispatchers.IO) { configStore.save(updated) }
            val mode = when (wallpaperId) {
                "auto" -> "auto"
                "custom" -> "custom"
                else -> "fixed"
            }
            if (mode != "custom") {
                CloudSyncManager.pushAccountConfigChangeAsync(
                    context = this@SettingsActivity,
                    deviceWallpaperMode = mode,
                    deviceWallpaperId = wallpaperId
                )
            }
            refreshAppearancePanel()
            toast("Papel de parede: ${WallpaperCatalog.labelFor(wallpaperId)}")
        }
    }

    private fun adjustUiScale(delta: Int) {
        val current = UiScalePreferences.getPercent(this)
        val next = (current + delta).coerceIn(UiScalePreferences.MIN_PERCENT, UiScalePreferences.MAX_PERCENT)
        if (next == current) {
            toast("Limite de escala atingido ($next%)")
            return
        }
        UiScalePreferences.setPercent(this, next)
        val updated = currentConfig.copy(uiScalePercent = next)
        currentConfig = updated
        uiScope.launch {
            withContext(Dispatchers.IO) { configStore.save(updated) }
            toast("Tamanho da interface nesta TV: $next%")
            recreate()
        }
    }

    private fun refreshWeatherPanel() {
        btnToggleWeather.text = if (currentConfig.showWeather) {
            "Mostrar clima na tela inicial: Ativado"
        } else {
            "Mostrar clima na tela inicial: Desativado"
        }
        btnToggleAutoLoc.text = if (currentConfig.autoLocation) {
            "Localização automática: Ativada"
        } else {
            "Localização automática: Desativada"
        }
        txtCitySummary.text = "Cidade atual: ${currentConfig.cityName.ifBlank { "Automática" }}"
    }

    private fun enableAutoLocationAndSave() {
        toast("Detectando localização automática...")
        uiScope.launch {
            val detected = weatherRepo.detectAutomaticLocation()
            val updated = if (detected != null) {
                currentConfig.copy(
                    autoLocation = true,
                    cityName = detected.name,
                    latitude = detected.latitude,
                    longitude = detected.longitude
                )
            } else {
                currentConfig.copy(autoLocation = true)
            }
            currentConfig = updated
            withContext(Dispatchers.IO) { configStore.save(updated) }
            CloudSyncManager.pushAccountConfigChangeAsync(
                context = this@SettingsActivity,
                weatherAuto = true
            )
            refreshWeatherPanel()
            toast(if (detected != null) "Localização atualizada: ${detected.name}" else "Localização automática ativada")
        }
    }

    private fun refreshSyncPanel() {
        val plCount = currentConfig.playlists.size
        val enabledAddons = currentConfig.addons.count { it.enabled }
        txtSourcesSummary.text = "Listas IPTV ativas: $plCount\nFontes de streaming ativas: $enabledAddons de ${currentConfig.addons.size}\n\nPara adicionar ou remover listas M3U/EPG e fontes HTTP, acesse wihub.app/conta pelo celular."
    }

    private fun observeSyncStatus() {
        uiScope.launch {
            CloudSyncManager.status.collectLatest { st ->
                txtSyncStatus.text = when {
                    st.syncing -> "Sincronizando com sua conta WiHub..."
                    st.lastError != null -> "Aviso: ${st.lastError}"
                    st.lastSyncMs > 0L -> {
                        val rel = DateUtils.getRelativeTimeSpanString(
                            st.lastSyncMs,
                            System.currentTimeMillis(),
                            DateUtils.MINUTE_IN_MILLIS
                        )
                        "Última sincronização: $rel"
                    }
                    else -> "Sincronização automática ativa"
                }
            }
        }
    }

    private fun refreshAccountPanel() {
        val store = AccountSessionStore(this)
        val snap = BillingManager.refreshLocalEvaluation(this)
        val deviceName = store.getFriendlyDeviceName()
        val email = store.accountEmail.ifBlank { "Nenhuma conta conectada" }
        txtAccountInfo.text = "$email  •  ${snap.shortStatusBadge()}  •  Dispositivo: $deviceName"

        val baseUrl = store.getApiBaseUrl().trimEnd('/')
        val accountUrl = "$baseUrl/conta"
        txtAccountUrl.text = accountUrl.removePrefix("https://").removePrefix("http://")
        QrCodeGenerator.generate(accountUrl, 360)?.let { bmp ->
            settingsQrImage.setImageBitmap(bmp)
        }
        btnSignOut.visibility = if (store.hasCredentials()) View.VISIBLE else View.GONE
    }

    private fun refreshSystemPanel() {
        val verName = BillingManager.getAppVersionName(this)
        val deviceName = AccountSessionStore(this).getFriendlyDeviceName()
        txtSystemInfo.text = "WiHub TV  •  Versão $verName\nDispositivo: $deviceName\nEscala local: ${UiScalePreferences.getPercent(this)}%"
        btnToggleDiagnostics.text = if (currentConfig.diagnosticsEnabled) {
            "Enviar diagnósticos anônimos: Ativado"
        } else {
            "Enviar diagnósticos anônimos: Desativado"
        }
    }

    private fun findParentRecycler(view: View): RecyclerView? {
        var cur: View? = view.parent as? View
        while (cur != null) {
            if (cur is RecyclerView) return cur
            cur = cur.parent as? View
        }
        return null
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private data class WallpaperRowEntry(
        val id: String,
        val label: String,
        val assetPath: String? = null,
        val localFile: File? = null
    )

    private class SettingsWallpaperAdapter(
        private val onSelect: (WallpaperRowEntry) -> Unit
    ) : RecyclerView.Adapter<SettingsWallpaperAdapter.Holder>() {

        private var items: List<WallpaperRowEntry> = emptyList()
        private var selectedId: String = "auto"

        fun submit(newItems: List<WallpaperRowEntry>, activeId: String) {
            items = newItems
            selectedId = activeId
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val v = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_settings_wallpaper, parent, false)
            RoundedOutline.apply(v, 10f)
            FocusAnimator.attach(v, 1.06f)
            return Holder(v)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val entry = items[position]
            holder.label.text = entry.label
            val active = entry.id == selectedId
            holder.activeBadge.visibility = if (active) View.VISIBLE else View.GONE
            holder.itemView.setOnClickListener { onSelect(entry) }

            val src: Any? = when {
                entry.localFile != null -> entry.localFile
                !entry.assetPath.isNullOrBlank() -> "file:///android_asset/${entry.assetPath}"
                else -> null
            }
            if (src != null) {
                holder.thumb.load(src) {
                    crossfade(false)
                    bitmapConfig(Bitmap.Config.RGB_565)
                    size(340, 220)
                }
            }
        }

        override fun getItemCount(): Int = items.size

        class Holder(v: View) : RecyclerView.ViewHolder(v) {
            val thumb: ImageView = v.findViewById(R.id.settingsWallThumb)
            val label: TextView = v.findViewById(R.id.settingsWallLabel)
            val activeBadge: TextView = v.findViewById(R.id.settingsWallActiveBadge)
        }
    }

    companion object {
        const val EXTRA_INITIAL_TAB = "initial_tab"
        const val TAB_APPEARANCE = 0
        const val TAB_WEATHER = 1
        const val TAB_SYNC = 2
        const val TAB_ACCOUNT_WEB = 3
        const val TAB_SYSTEM = 4

        fun launch(context: Context, initialTab: Int = TAB_APPEARANCE) {
            val intent = Intent(context, SettingsActivity::class.java).apply {
                putExtra(EXTRA_INITIAL_TAB, initialTab)
            }
            context.startActivity(intent)
        }
    }
}
