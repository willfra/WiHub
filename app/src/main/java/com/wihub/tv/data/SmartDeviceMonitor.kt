package com.wihub.tv.data

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.tv.TvInputInfo
import android.media.tv.TvInputManager
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.storage.StorageManager
import java.util.concurrent.ConcurrentHashMap

enum class SmartDeviceKind(val id: String) {
    XBOX("xbox"),
    NOTEBOOK("notebook"),
    PLAYSTATION("playstation"),
    SWITCH("switch"),
    HDMI_GENERIC("generic"),
    USB_DRIVE("usb");

    companion object {
        fun fromId(raw: String): SmartDeviceKind {
            return values().firstOrNull { it.id.equals(raw.trim(), ignoreCase = true) }
                ?: HDMI_GENERIC
        }
    }
}

data class HdmiPortProfile(
    val portKey: String, // e.g., "hdmi_1", "hdmi_2"
    val label: String,   // e.g., "Notebook", "Xbox"
    val kind: String     // "auto", "xbox", "notebook", "playstation", "switch", "generic"
)

data class SmartDockItem(
    val id: String,
    val title: String,
    val subtitle: String,
    val badge: String,
    val kind: SmartDeviceKind,
    val tvInputSource: TvInputSource? = null,
    val usbVolumeName: String? = null,
    val isStandby: Boolean = false,
    val isWaking: Boolean = false,
    val lanConsole: KnownLanConsole? = null,
    val portKey: String = ""
)

data class PhysicalHdmiPort(
    val inputId: String,
    val targetInputId: String,
    val portKey: String,
    val baseLabel: String,
    val isConnected: Boolean,
    val connectedAtMs: Long,
    val cecName: String,
    val customLabel: String,
    val cecVendorId: Int
)

data class SmartScanResult(
    val items: List<SmartDockItem>,
    val updatedKnownConsoles: List<KnownLanConsole>,
    val consolesChanged: Boolean
)

/**
 * Scalable multi-TV, multi-network, multi-console SmartDeviceEngine:
 * Combines HDMI-CEC (TvInputManager + Vendor ID), open LAN discovery (Xbox SmartGlass UDP 5050
 * + PlayStation UDP 987/9302), temporal HDMI auto-binding, manual port fallback, and USB drives.
 */
class SmartDeviceMonitor(
    private val context: Context,
    private val onChanged: () -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var tvInputMgr: TvInputManager? = null
    private var tvCallback: TvInputManager.TvInputCallback? = null
    private var usbReceiver: BroadcastReceiver? = null
    private var hdmiReceiver: BroadcastReceiver? = null
    private var started = false

    // Tracks recent physical HDMI connect timestamps for automatic correlation with LAN consoles
    private val portConnectedAt = ConcurrentHashMap<String, Long>()
    private val portLastState = ConcurrentHashMap<String, Int>()
    private val consoleLastOnlineAt = ConcurrentHashMap<String, Long>()

    fun start() {
        if (started) return
        started = true

        tvInputMgr = context.getSystemService(Context.TV_INPUT_SERVICE) as? TvInputManager
        tvInputMgr?.let { mgr ->
            val cb = object : TvInputManager.TvInputCallback() {
                override fun onInputStateChanged(inputId: String, state: Int) {
                    val prev = portLastState.put(inputId, state)
                    if (state == TvInputManager.INPUT_STATE_CONNECTED && prev != null && prev != TvInputManager.INPUT_STATE_CONNECTED) {
                        portConnectedAt[inputId] = System.currentTimeMillis()
                    }
                    onChanged()
                }
                override fun onInputAdded(inputId: String) {
                    onChanged()
                }
                override fun onInputRemoved(inputId: String) {
                    onChanged()
                }
                override fun onInputUpdated(inputId: String) {
                    onChanged()
                }
            }
            tvCallback = cb
            runCatching { mgr.registerCallback(cb, mainHandler) }
        }

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                onChanged()
            }
        }
        usbReceiver = receiver
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_MEDIA_MOUNTED)
            addAction(Intent.ACTION_MEDIA_UNMOUNTED)
            addAction(Intent.ACTION_MEDIA_REMOVED)
            addAction(Intent.ACTION_MEDIA_EJECT)
            addDataScheme("file")
        }
        runCatching { context.registerReceiver(receiver, filter) }

        val hdmiBroadcast = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                onChanged()
            }
        }
        hdmiReceiver = hdmiBroadcast
        val hdmiFilter = IntentFilter().apply {
            addAction("android.intent.action.HDMI_PLUGGED")
            addAction("android.hardware.hdmi.action.OSD_MESSAGE")
        }
        runCatching {
            androidx.core.content.ContextCompat.registerReceiver(
                context,
                hdmiBroadcast,
                hdmiFilter,
                androidx.core.content.ContextCompat.RECEIVER_EXPORTED
            )
        }
    }

    fun stop() {
        if (!started) return
        started = false
        tvCallback?.let { cb ->
            runCatching { tvInputMgr?.unregisterCallback(cb) }
        }
        tvCallback = null
        usbReceiver?.let { r ->
            runCatching { context.unregisterReceiver(r) }
        }
        usbReceiver = null
        hdmiReceiver?.let { r ->
            runCatching { context.unregisterReceiver(r) }
        }
        hdmiReceiver = null
    }

    /** Fast local-only scan (HDMI + USB + cached standby consoles) used during cold boot. */
    fun scanActiveDevices(
        profiles: List<HdmiPortProfile>,
        knownConsoles: List<KnownLanConsole> = emptyList(),
        wakingConsoleIds: Set<String> = emptySet()
    ): List<SmartDockItem> {
        val ports = readPhysicalHdmiPorts()
        val hydrated = mergeLiveLastSeen(knownConsoles)
        val correlated = correlateAndBuildDockItems(
            physicalPorts = ports,
            lanConsoles = emptyList(),
            knownConsoles = hydrated,
            profiles = profiles,
            wakingConsoleIds = wakingConsoleIds,
            isLanScan = false
        )
        return correlated.items + scanMountedUsbDrives()
    }

    /**
     * Full SmartDeviceEngine scan (IO thread): runs zero-config LAN discovery (Xbox UDP 5050 +
     * PlayStation UDP 987/9302), merges with HDMI-CEC ports, auto-binds consoles to their HDMI
     * port, and builds both active and standby dock cards.
     */
    fun scanAllDevices(
        profiles: List<HdmiPortProfile>,
        knownConsoles: List<KnownLanConsole>,
        wakingConsoleIds: Set<String> = emptySet(),
        lanTimeoutMs: Int = 900
    ): SmartScanResult {
        val ports = readPhysicalHdmiPorts()
        val lanDiscovered = LanConsoleDiscovery.discoverAll(context, timeoutMs = lanTimeoutMs)
        val now = System.currentTimeMillis()
        lanDiscovered.filter { it.isOnline }.forEach { disc ->
            consoleLastOnlineAt[disc.consoleId.lowercase()] = now
        }
        val hydrated = mergeLiveLastSeen(knownConsoles)
        val correlated = correlateAndBuildDockItems(
            physicalPorts = ports,
            lanConsoles = lanDiscovered,
            knownConsoles = hydrated,
            profiles = profiles,
            wakingConsoleIds = wakingConsoleIds,
            isLanScan = true,
            nowMs = now
        )
        return correlated.copy(items = correlated.items + scanMountedUsbDrives())
    }

    private fun mergeLiveLastSeen(knownConsoles: List<KnownLanConsole>): List<KnownLanConsole> {
        if (consoleLastOnlineAt.isEmpty()) return knownConsoles
        return knownConsoles.map { kc ->
            val memTs = consoleLastOnlineAt[kc.consoleId.lowercase()] ?: 0L
            if (memTs > kc.lastSeenAt) kc.copy(lastSeenAt = memTs) else kc
        }
    }

    fun listPhysicalHdmiPorts(): List<PhysicalHdmiPort> = readPhysicalHdmiPorts()

    fun findHdmiSourceForPortKey(portKey: String): TvInputSource? {
        val ports = readPhysicalHdmiPorts()
        val match = ports.firstOrNull { it.portKey.equals(portKey, ignoreCase = true) }
            ?: ports.firstOrNull()
            ?: return null
        return TvInputSource(
            id = match.targetInputId,
            title = match.baseLabel,
            subtitle = match.baseLabel,
            type = TvInputInfo.TYPE_HDMI
        )
    }

    fun isHdmiPortConnected(portKey: String): Boolean {
        if (portKey.isBlank()) return false
        return readPhysicalHdmiPorts().any {
            it.portKey.equals(portKey, ignoreCase = true) && it.isConnected
        }
    }

    /**
     * Sends remote Power-On pulses to a known Xbox console and waits up to [maxWaitMs] for either
     * its HDMI port to light up (INPUT_STATE_CONNECTED) or the console to answer UDP 5050 online.
     * Returns the target [TvInputSource] as soon as ready, or null if the console did not wake.
     */
    suspend fun wakeConsoleAndAwaitSignal(
        console: KnownLanConsole,
        maxWaitMs: Long = 15_000L
    ): TvInputSource? {
        val kind = SmartDeviceKind.fromId(console.kind)
        if (kind == SmartDeviceKind.XBOX) {
            if (console.liveId.isBlank()) return null
            LanConsoleDiscovery.wakeXbox(context, console.liveId, console.lastIp)
        } else {
            return null
        }

        val deadline = System.currentTimeMillis() + maxWaitMs
        var sawOnlineOnLan = false
        while (System.currentTimeMillis() < deadline) {
            // 1. Check if bound HDMI port (or newly connected HDMI port) already has active video signal!
            val ports = readPhysicalHdmiPorts()
            val boundPort = ports.firstOrNull {
                console.boundPortKey.isNotBlank() && it.portKey.equals(console.boundPortKey, ignoreCase = true)
            }
            if (boundPort != null && boundPort.isConnected) {
                return TvInputSource(
                    id = boundPort.targetInputId,
                    title = console.name,
                    subtitle = boundPort.baseLabel,
                    type = TvInputInfo.TYPE_HDMI
                )
            }
            // 2. Ping console via SmartGlass UDP 5050
            val reply = LanConsoleDiscovery.pingXboxOnline(
                context = context,
                expectedConsoleId = console.consoleId,
                expectedLiveId = console.liveId,
                lastIp = console.lastIp,
                timeoutMs = 750
            )
            if (reply != null && reply.isOnline) {
                sawOnlineOnLan = true
                // Wait briefly for HDMI video sync to appear if bound port isn't connected yet
                val freshPorts = readPhysicalHdmiPorts()
                val active = freshPorts.firstOrNull {
                    console.boundPortKey.isNotBlank() &&
                        it.portKey.equals(console.boundPortKey, ignoreCase = true) &&
                        it.isConnected
                } ?: freshPorts.firstOrNull { it.isConnected }
                if (active != null) {
                    return TvInputSource(
                        id = active.targetInputId,
                        title = console.name,
                        subtitle = active.baseLabel,
                        type = TvInputInfo.TYPE_HDMI
                    )
                }
            }
            kotlinx.coroutines.delay(600L)
        }
        // Console replied online on LAN even if TV delayed reporting HDMI hotplug -> switch to bound port
        if (sawOnlineOnLan) {
            return findHdmiSourceForPortKey(console.boundPortKey)
        }
        return null
    }

    private fun readPhysicalHdmiPorts(): List<PhysicalHdmiPort> {
        val mgr = (tvInputMgr ?: context.getSystemService(Context.TV_INPUT_SERVICE) as? TvInputManager)
            ?: return emptyList()
        val inputs = runCatching { mgr.tvInputList.orEmpty() }.getOrDefault(emptyList())
        val hdmiInputs = inputs.filter { it.isPassthroughInput && it.type == TvInputInfo.TYPE_HDMI }

        val childrenByParent = hdmiInputs
            .filter { !it.parentId.isNullOrBlank() }
            .groupBy { it.parentId!! }
        val physical = hdmiInputs.filter { it.parentId.isNullOrBlank() }

        return physical.map { info ->
            val children = childrenByParent[info.id].orEmpty()
            val portState = runCatching { mgr.getInputState(info.id) }
                .getOrDefault(TvInputManager.INPUT_STATE_DISCONNECTED)
            val prev = portLastState.put(info.id, portState)
            if (portState == TvInputManager.INPUT_STATE_CONNECTED && prev != null && prev != TvInputManager.INPUT_STATE_CONNECTED) {
                portConnectedAt[info.id] = System.currentTimeMillis()
            }
            val activeChild = children.firstOrNull { child ->
                runCatching { mgr.getInputState(child.id) }
                    .getOrDefault(TvInputManager.INPUT_STATE_DISCONNECTED) == TvInputManager.INPUT_STATE_CONNECTED
            }
            val anyCecChild = activeChild ?: children.firstOrNull()
            val isConnected = portState == TvInputManager.INPUT_STATE_CONNECTED || activeChild != null

            val baseLabel = info.loadLabel(context)?.toString()?.trim().orEmpty().ifEmpty { "HDMI" }
            val customLabel = listOfNotNull(
                anyCecChild?.let { runCatching { it.loadCustomLabel(context)?.toString()?.trim() }.getOrNull() },
                anyCecChild?.let { runCatching { it.loadLabel(context)?.toString()?.trim() }.getOrNull() },
                runCatching { info.loadCustomLabel(context)?.toString()?.trim() }.getOrNull()
            ).firstOrNull { it.isNotBlank() && !it.equals(baseLabel, ignoreCase = true) }.orEmpty()

            val (cecName, vendorId) = extractCecInfo(anyCecChild) ?: extractCecInfo(info) ?: ("" to 0)
            val targetInfo = activeChild ?: info
            PhysicalHdmiPort(
                inputId = info.id,
                targetInputId = targetInfo.id,
                portKey = normalizePortKey(baseLabel),
                baseLabel = baseLabel,
                isConnected = isConnected,
                connectedAtMs = portConnectedAt[info.id] ?: 0L,
                cecName = cecName,
                customLabel = customLabel,
                cecVendorId = vendorId
            )
        }
    }

    private fun extractCecInfo(info: TvInputInfo?): Pair<String, Int>? {
        if (info == null) return null
        return runCatching {
            val hdmiInfo = info.javaClass.getMethod("getHdmiDeviceInfo").invoke(info) ?: return null
            val name = runCatching {
                hdmiInfo.javaClass.getMethod("getDisplayName").invoke(hdmiInfo)?.toString()?.trim().orEmpty()
            }.getOrDefault("")
            val vendor = runCatching {
                (hdmiInfo.javaClass.getMethod("getVendorId").invoke(hdmiInfo) as? Int) ?: 0
            }.getOrDefault(0)
            if (name.isNotBlank() || vendor != 0) name to vendor else null
        }.getOrNull()
    }

    private fun scanMountedUsbDrives(): List<SmartDockItem> {
        val sm = context.getSystemService(Context.STORAGE_SERVICE) as? StorageManager
            ?: return emptyList()
        val volumes = runCatching { sm.storageVolumes }.getOrDefault(emptyList())
        return volumes.mapNotNull { vol ->
            if (!vol.isRemovable) return@mapNotNull null
            if (vol.state != Environment.MEDIA_MOUNTED) return@mapNotNull null
            val desc = runCatching { vol.getDescription(context)?.trim().orEmpty() }
                .getOrDefault("")
                .ifEmpty { "Pen Drive" }
            val uuid = vol.uuid ?: desc
            SmartDockItem(
                id = "usb:$uuid",
                title = desc,
                subtitle = "Armazenamento USB",
                badge = "USB",
                kind = SmartDeviceKind.USB_DRIVE,
                usbVolumeName = desc
            )
        }
    }

    companion object {
        // Covers console power-down HDMI tail (Xbox One keeps HDMI 5V hot for ~1-2 min after UDP 5050 stops)
        const val SHUTDOWN_GRACE_MS = 300_000L

        fun normalizePortKey(portLabel: String): String {
            val digits = Regex("\\d+").find(portLabel)?.value
            return if (digits != null) "hdmi_$digits" else portLabel.lowercase().replace(" ", "_")
        }

        /**
         * Pure correlation engine (100% JVM-testable):
         * Merges physical HDMI ports (with CEC info), live LAN consoles (Xbox / PlayStation),
         * persisted per-TV consoles, and manual port profiles into active + standby dock cards.
         */
        fun correlateAndBuildDockItems(
            physicalPorts: List<PhysicalHdmiPort>,
            lanConsoles: List<DiscoveredLanConsole>,
            knownConsoles: List<KnownLanConsole>,
            profiles: List<HdmiPortProfile>,
            wakingConsoleIds: Set<String> = emptySet(),
            isLanScan: Boolean = true,
            nowMs: Long = System.currentTimeMillis()
        ): SmartScanResult {
            val knownMap = LinkedHashMap<String, KnownLanConsole>()
            knownConsoles.forEach { kc -> knownMap[kc.consoleId.lowercase()] = kc }

            val onlineLanIds = HashSet<String>()
            var changed = false

            // 1. Update dynamic per-TV registry with freshly discovered LAN consoles
            lanConsoles.forEach { disc ->
                val key = disc.consoleId.lowercase()
                val prev = knownMap[key]
                val effectiveLastSeen = if (disc.isOnline) nowMs else (prev?.lastSeenAt ?: nowMs)
                val merged = KnownLanConsole(
                    consoleId = disc.consoleId,
                    kind = disc.kind.id,
                    name = disc.name.ifBlank { prev?.name ?: "Xbox" },
                    liveId = disc.liveId.ifBlank { prev?.liveId.orEmpty() },
                    lastIp = disc.ipAddress.ifBlank { prev?.lastIp.orEmpty() },
                    boundPortKey = prev?.boundPortKey.orEmpty(),
                    lastSeenAt = effectiveLastSeen
                )
                if (prev == null ||
                    prev.name != merged.name ||
                    prev.liveId != merged.liveId ||
                    prev.lastIp != merged.lastIp ||
                    (disc.isOnline && nowMs - prev.lastSeenAt >= 60_000L)
                ) {
                    changed = true
                }
                knownMap[key] = merged
                if (disc.isOnline) {
                    onlineLanIds.add(key)
                }
            }

            // 2. Detect explicit CEC consoles on physical ports
            val cecKindByPortKey = HashMap<String, Pair<String, SmartDeviceKind>>()
            physicalPorts.filter { it.isConnected }.forEach { port ->
                val auto = classifyAutoOnly(port.cecName, port.customLabel, port.baseLabel, port.cecVendorId)
                if (auto != null) {
                    cecKindByPortKey[port.portKey] = auto
                }
            }

            // 3. Auto-bind online LAN consoles to their physical HDMI port (zero hardcode!)
            val boundOnlineConsoleByPort = HashMap<String, KnownLanConsole>()
            val claimedPortKeys = HashSet<String>(cecKindByPortKey.keys)

            onlineLanIds.forEach { cidKey ->
                val console = knownMap[cidKey] ?: return@forEach
                val kind = SmartDeviceKind.fromId(console.kind)

                // If a CEC port already detected this same console kind, share that port cleanly
                val matchingCecPort = physicalPorts.firstOrNull { port ->
                    port.isConnected && cecKindByPortKey[port.portKey]?.second == kind
                }
                if (matchingCecPort != null) {
                    if (console.boundPortKey != matchingCecPort.portKey) {
                        knownMap[cidKey] = console.copy(boundPortKey = matchingCecPort.portKey)
                        changed = true
                    }
                    boundOnlineConsoleByPort[matchingCecPort.portKey] = knownMap[cidKey]!!
                    return@forEach
                }

                val unclaimedConnected = physicalPorts.filter { it.isConnected && it.portKey !in claimedPortKeys }
                val recentlyConnected = unclaimedConnected
                    .filter { it.connectedAtMs > 0L && (nowMs - it.connectedAtMs) <= 45_000L }
                    .maxByOrNull { it.connectedAtMs }
                val existingBoundConnected = unclaimedConnected.firstOrNull {
                    console.boundPortKey.isNotBlank() && it.portKey.equals(console.boundPortKey, ignoreCase = true)
                }
                val chosenPort = recentlyConnected
                    ?: existingBoundConnected
                    ?: unclaimedConnected.singleOrNull()

                if (chosenPort != null) {
                    val updated = if (console.boundPortKey != chosenPort.portKey) {
                        changed = true
                        console.copy(boundPortKey = chosenPort.portKey)
                    } else {
                        console
                    }
                    knownMap[cidKey] = updated
                    claimedPortKeys.add(chosenPort.portKey)
                    boundOnlineConsoleByPort[chosenPort.portKey] = updated
                }
            }

            // 4. Build ACTIVE dock items for every connected HDMI port
            val items = mutableListOf<SmartDockItem>()
            val displayedConsoleIds = HashSet<String>()

            physicalPorts.filter { it.isConnected }.forEach { port ->
                val lanConsole = boundOnlineConsoleByPort[port.portKey]
                val cecAuto = cecKindByPortKey[port.portKey]

                // Prevent duplicate "HDMI 1 + Xbox One" during console shutdown tail or cold-boot local scan:
                // If this port is bound to a known console and has NOT been physically unplugged & replugged
                // with another device after the console was last online, never spawn a duplicate generic HDMI card!
                if (lanConsole == null && cecAuto == null) {
                    val boundKnown = knownMap.values.firstOrNull { kc ->
                        kc.boundPortKey.equals(port.portKey, ignoreCase = true) &&
                            kc.consoleId.lowercase() !in onlineLanIds
                    }
                    if (boundKnown != null) {
                        val wasRepluggedAfterConsole = port.connectedAtMs > 0L &&
                            boundKnown.lastSeenAt > 0L &&
                            port.connectedAtMs > boundKnown.lastSeenAt
                        if (!wasRepluggedAfterConsole) {
                            val isWakingBound = boundKnown.consoleId in wakingConsoleIds
                            val withinShutdownTail = boundKnown.lastSeenAt > 0L &&
                                (nowMs - boundKnown.lastSeenAt) in 0L..SHUTDOWN_GRACE_MS
                            if (!isLanScan) {
                                // Cold boot before LAN probe completes: render the bound console as a single active card
                                displayedConsoleIds.add(boundKnown.consoleId.lowercase())
                                val source = TvInputSource(
                                    id = port.targetInputId,
                                    title = boundKnown.name,
                                    subtitle = port.baseLabel,
                                    type = TvInputInfo.TYPE_HDMI
                                )
                                items.add(
                                    SmartDockItem(
                                        id = "console:${boundKnown.consoleId}",
                                        title = boundKnown.name,
                                        subtitle = if (isWakingBound) "Ligando..." else port.baseLabel,
                                        badge = "ATIVO",
                                        kind = SmartDeviceKind.fromId(boundKnown.kind),
                                        tvInputSource = source,
                                        isStandby = false,
                                        isWaking = isWakingBound,
                                        lanConsole = boundKnown,
                                        portKey = port.portKey
                                    )
                                )
                                return@forEach
                            } else if (withinShutdownTail || isWakingBound) {
                                // Console just stopped UDP 5050 while its HDMI 5V output is still powering down:
                                // skip generic HDMI card so Step 5 emits ONLY the single Standby/Waking console card!
                                return@forEach
                            }
                        }
                    }
                }

                val (title, kind, attachedConsole) = when {
                    cecAuto != null -> Triple(
                        lanConsole?.name?.ifBlank { cecAuto.first } ?: cecAuto.first,
                        cecAuto.second,
                        lanConsole
                    )
                    lanConsole != null -> Triple(
                        lanConsole.name,
                        SmartDeviceKind.fromId(lanConsole.kind),
                        lanConsole
                    )
                    else -> {
                        val (t, k) = classifyHdmiDevice(
                            cecName = port.cecName,
                            customLabel = port.customLabel,
                            portLabel = port.baseLabel,
                            profiles = profiles,
                            cecVendorId = port.cecVendorId
                        )
                        Triple(t, k, null)
                    }
                }
                attachedConsole?.let { displayedConsoleIds.add(it.consoleId.lowercase()) }
                val source = TvInputSource(
                    id = port.targetInputId,
                    title = title,
                    subtitle = port.baseLabel,
                    type = TvInputInfo.TYPE_HDMI
                )
                items.add(
                    SmartDockItem(
                        id = attachedConsole?.let { "console:${it.consoleId}" } ?: "hdmi:${port.inputId}",
                        title = title,
                        subtitle = port.baseLabel,
                        badge = "ATIVO",
                        kind = kind,
                        tvInputSource = source,
                        isStandby = false,
                        isWaking = false,
                        lanConsole = attachedConsole,
                        portKey = port.portKey
                    )
                )
            }

            // 5. Build STANDBY (or online-unlinked) cards for known consoles not shown as active HDMI
            knownMap.values.forEach { kc ->
                val cidKey = kc.consoleId.lowercase()
                if (cidKey in displayedConsoleIds) return@forEach

                val isOnlineNow = cidKey in onlineLanIds
                val isWaking = kc.consoleId in wakingConsoleIds
                val kind = SmartDeviceKind.fromId(kc.kind)
                val boundPort = physicalPorts.firstOrNull {
                    kc.boundPortKey.isNotBlank() && it.portKey.equals(kc.boundPortKey, ignoreCase = true)
                } ?: physicalPorts.firstOrNull()

                val source = boundPort?.let {
                    TvInputSource(
                        id = it.targetInputId,
                        title = kc.name,
                        subtitle = it.baseLabel,
                        type = TvInputInfo.TYPE_HDMI
                    )
                }
                val subtitle = when {
                    isWaking -> "Ligando..."
                    isOnlineNow -> boundPort?.baseLabel ?: "Online na rede"
                    else -> "Toque para ligar"
                }
                items.add(
                    SmartDockItem(
                        id = "console:${kc.consoleId}",
                        title = kc.name,
                        subtitle = subtitle,
                        badge = if (isOnlineNow) "ATIVO" else "STANDBY",
                        kind = kind,
                        tvInputSource = source,
                        isStandby = !isOnlineNow,
                        isWaking = isWaking,
                        lanConsole = kc,
                        portKey = boundPort?.portKey ?: kc.boundPortKey
                    )
                )
            }

            return SmartScanResult(
                items = items,
                updatedKnownConsoles = knownMap.values.toList(),
                consolesChanged = changed
            )
        }

        private fun classifyAutoOnly(
            cecName: String,
            customLabel: String,
            portLabel: String,
            cecVendorId: Int
        ): Pair<String, SmartDeviceKind>? {
            val combinedHint = "$cecName $customLabel $portLabel".lowercase()
            return when {
                combinedHint.contains("xbox") ||
                    combinedHint.contains("microsoft") ||
                    cecVendorId == 0x0050F2 || cecVendorId == 0x000D3A ->
                    (cecName.ifBlank { customLabel.ifBlank { "Xbox" } }) to SmartDeviceKind.XBOX
                combinedHint.contains("playstation") ||
                    Regex("\\bps[345]\\b").containsMatchIn(combinedHint) ||
                    cecVendorId == 0x080046 || cecVendorId == 0x00041F ->
                    (cecName.ifBlank { customLabel.ifBlank { "PlayStation" } }) to SmartDeviceKind.PLAYSTATION
                combinedHint.contains("nintendo") ||
                    combinedHint.contains("switch") ||
                    cecVendorId == 0x0009BF || cecVendorId == 0x001AE9 ->
                    (cecName.ifBlank { customLabel.ifBlank { "Nintendo Switch" } }) to SmartDeviceKind.SWITCH
                else -> null
            }
        }

        /**
         * Pure classification logic (JVM-testable):
         * 1. Automatic detection from HDMI-CEC displayName, HDMI-CEC vendorId, TV custom label,
         *    or TV port label (Xbox, PlayStation, Switch, Notebook) — always overrides old port profiles!
         * 2. User-configured port profile fallback (essential for laptops/PCs without CEC)
         */
        fun classifyHdmiDevice(
            cecName: String,
            customLabel: String,
            portLabel: String,
            profiles: List<HdmiPortProfile>,
            cecVendorId: Int = 0
        ): Pair<String, SmartDeviceKind> {
            classifyAutoOnly(cecName, customLabel, portLabel, cecVendorId)?.let { return it }

            val combinedHint = "$cecName $customLabel $portLabel".lowercase()
            if (combinedHint.contains("notebook") || combinedHint.contains("laptop") ||
                combinedHint.contains("macbook") || Regex("\\bpc\\b").containsMatchIn(combinedHint)
            ) {
                return (cecName.ifBlank { customLabel.ifBlank { "Notebook" } }) to SmartDeviceKind.NOTEBOOK
            }

            val portKey = normalizePortKey(portLabel)
            val profile = profiles.firstOrNull {
                it.portKey.equals(portKey, ignoreCase = true) ||
                    it.portKey.equals(portLabel, ignoreCase = true)
            }
            if (profile != null && !profile.kind.equals("auto", ignoreCase = true)) {
                val kind = SmartDeviceKind.fromId(profile.kind)
                val title = profile.label.ifBlank {
                    when (kind) {
                        SmartDeviceKind.XBOX -> "Xbox"
                        SmartDeviceKind.NOTEBOOK -> "Notebook"
                        SmartDeviceKind.PLAYSTATION -> "PlayStation"
                        SmartDeviceKind.SWITCH -> "Nintendo Switch"
                        else -> portLabel
                    }
                }
                return title to kind
            }

            val fallbackTitle = cecName.ifBlank { customLabel.ifBlank { portLabel } }
            return fallbackTitle to SmartDeviceKind.HDMI_GENERIC
        }

        fun openUsbMediaApp(context: Context): Boolean {
            val pm = context.packageManager
            val preferredPackages = listOf(
                "com.tcl.multimedia",
                "com.android.documentsui",
                "com.google.android.documentsui"
            )
            for (pkg in preferredPackages) {
                val launch = pm.getLeanbackLaunchIntentForPackage(pkg)
                    ?: pm.getLaunchIntentForPackage(pkg)
                if (launch != null) {
                    return runCatching {
                        context.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        true
                    }.getOrDefault(false)
                }
            }
            return runCatching {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                true
            }.getOrDefault(false)
        }
    }
}
