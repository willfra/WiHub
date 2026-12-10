package com.wihub.tv.data

import android.content.Context
import android.net.wifi.WifiManager
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException

data class DiscoveredLanConsole(
    val consoleId: String,      // UUID (Xbox) or host-id (PlayStation)
    val kind: SmartDeviceKind,  // XBOX or PLAYSTATION
    val name: String,           // Friendly name ("Xbox", "Xbox One", "Xbox Series X", "PS5", ...)
    val liveId: String,         // Xbox Live ID (16-char hex from X.509 CN) for Power-On 0xDD02
    val ipAddress: String,      // Current LAN IPv4 address
    val isOnline: Boolean       // true = powered on; false = standby (PlayStation 620)
)

/**
 * Zero-config LAN discovery & remote power-on engine for game consoles.
 * Works generically across any TV, subnet, router, or console without hardcoded IPs/IDs:
 * - Xbox One / Xbox Series S / Xbox Series X: SmartGlass UDP 5050 (0xDD00 discover, 0xDD02 wake)
 * - PlayStation 4 / PlayStation 5: Second Screen / Remote Play UDP 987 & 9302 (SRCH HTTP-like)
 */
object LanConsoleDiscovery {

    const val XBOX_SMARTGLASS_PORT = 5050
    const val PS4_DISCOVERY_PORT = 987
    const val PS5_DISCOVERY_PORT = 9302

    // Xbox SmartGlass Discovery Request (v2): type=0xdd00, payload=10B, version=0, flags=0, client=4, min=0, max=2
    private val XBOX_DISCOVERY_PACKET = byteArrayOf(
        0xDD.toByte(), 0x00, 0x00, 0x0A, 0x00, 0x00, 0x00, 0x00,
        0x00, 0x00, 0x00, 0x04, 0x00, 0x00, 0x00, 0x02
    )

    private val PS_DISCOVERY_PACKET =
        "SRCH * HTTP/1.1\ndevice-discovery-protocol-version:00030010\n".toByteArray(Charsets.US_ASCII)

    // ASN.1 OID 2.5.4.3 (X.509 Common Name) = 06 03 55 04 03
    private val OID_COMMON_NAME = byteArrayOf(0x06, 0x03, 0x55, 0x04, 0x03)
    private val XBOX_LIVE_ID_REGEX = Regex("^[A-F0-9]{16}$")

    fun discoverAll(context: Context, timeoutMs: Int = 700): List<DiscoveredLanConsole> {
        val result = LinkedHashMap<String, DiscoveredLanConsole>()
        val lock = acquireMulticastLock(context)
        try {
            val broadcasts = resolveBroadcastAddresses()
            var xboxList: List<DiscoveredLanConsole> = emptyList()
            var psList: List<DiscoveredLanConsole> = emptyList()
            val latch = java.util.concurrent.CountDownLatch(2)
            val xboxThread = Thread({
                try {
                    xboxList = discoverXbox(broadcasts, timeoutMs)
                } finally {
                    latch.countDown()
                }
            }, "wihub-lan-xbox")
            val psThread = Thread({
                try {
                    psList = discoverPlayStation(broadcasts, (timeoutMs * 0.8f).toInt().coerceAtLeast(450))
                } finally {
                    latch.countDown()
                }
            }, "wihub-lan-ps")
            xboxThread.start()
            psThread.start()
            latch.await((timeoutMs + 500L), java.util.concurrent.TimeUnit.MILLISECONDS)
            xboxList.forEach { c ->
                result[c.consoleId.lowercase()] = c
            }
            psList.forEach { c ->
                val key = c.consoleId.lowercase()
                if (!result.containsKey(key)) result[key] = c
            }
        } finally {
            runCatching { lock?.release() }
        }
        return result.values.toList()
    }

    /**
     * Quick unicast + broadcast check to see if a specific Xbox has woken up on the LAN.
     */
    fun pingXboxOnline(
        context: Context,
        expectedConsoleId: String,
        expectedLiveId: String,
        lastIp: String,
        timeoutMs: Int = 750
    ): DiscoveredLanConsole? {
        val lock = acquireMulticastLock(context)
        try {
            val targets = buildList {
                if (lastIp.isNotBlank()) {
                    runCatching { InetAddress.getByName(lastIp) }.getOrNull()?.let { add(it) }
                }
                addAll(resolveBroadcastAddresses())
            }.distinct()
            val found = discoverXbox(targets, timeoutMs)
            return found.firstOrNull { c ->
                (expectedConsoleId.isNotBlank() && c.consoleId.equals(expectedConsoleId, ignoreCase = true)) ||
                    (expectedLiveId.isNotBlank() && c.liveId.equals(expectedLiveId, ignoreCase = true))
            } ?: found.firstOrNull()
        } finally {
            runCatching { lock?.release() }
        }
    }

    /**
     * Sends Xbox SmartGlass Power On (0xDD02) pulses to both [lastIp] (unicast) and every
     * active IPv4 subnet broadcast address on UDP 5050 so DHCP IP changes never break wake-up.
     */
    suspend fun wakeXbox(context: Context, liveId: String, lastIp: String = ""): Boolean {
        val cleanLiveId = liveId.trim().uppercase()
        if (cleanLiveId.isEmpty()) return false
        val packetBytes = buildXboxPowerOnPacket(cleanLiveId)
        val lock = acquireMulticastLock(context)
        return try {
            val targets = buildList {
                if (lastIp.isNotBlank()) {
                    runCatching { InetAddress.getByName(lastIp) }.getOrNull()?.let { add(it) }
                }
                addAll(resolveBroadcastAddresses())
            }.distinct()
            DatagramSocket().use { socket ->
                socket.broadcast = true
                repeat(5) { attempt ->
                    targets.forEach { addr ->
                        runCatching {
                            val dp = DatagramPacket(packetBytes, packetBytes.size, addr, XBOX_SMARTGLASS_PORT)
                            socket.send(dp)
                        }
                    }
                    if (attempt < 4) {
                        kotlinx.coroutines.delay(320L)
                    }
                }
            }
            true
        } catch (_: Exception) {
            false
        } finally {
            runCatching { lock?.release() }
        }
    }

    private fun discoverXbox(targets: List<InetAddress>, timeoutMs: Int): List<DiscoveredLanConsole> {
        val found = LinkedHashMap<String, DiscoveredLanConsole>()
        runCatching {
            DatagramSocket().use { socket ->
                socket.broadcast = true
                socket.soTimeout = 250
                targets.forEach { addr ->
                    runCatching {
                        socket.send(
                            DatagramPacket(
                                XBOX_DISCOVERY_PACKET,
                                XBOX_DISCOVERY_PACKET.size,
                                addr,
                                XBOX_SMARTGLASS_PORT
                            )
                        )
                    }
                }
                val buf = ByteArray(2048)
                val deadline = System.currentTimeMillis() + timeoutMs
                while (System.currentTimeMillis() < deadline) {
                    val dp = DatagramPacket(buf, buf.size)
                    try {
                        socket.receive(dp)
                        val ip = dp.address?.hostAddress.orEmpty()
                        val parsed = parseXboxDiscoveryResponse(dp.data, dp.length, ip)
                        if (parsed != null) {
                            found[parsed.consoleId.lowercase()] = parsed
                        }
                    } catch (_: SocketTimeoutException) {
                        // Keep listening until deadline
                    }
                }
            }
        }
        return found.values.toList()
    }

    private fun discoverPlayStation(targets: List<InetAddress>, timeoutMs: Int): List<DiscoveredLanConsole> {
        val found = LinkedHashMap<String, DiscoveredLanConsole>()
        val ports = intArrayOf(PS5_DISCOVERY_PORT, PS4_DISCOVERY_PORT)
        runCatching {
            DatagramSocket().use { socket ->
                socket.broadcast = true
                socket.soTimeout = 220
                ports.forEach { port ->
                    targets.forEach { addr ->
                        runCatching {
                            socket.send(
                                DatagramPacket(
                                    PS_DISCOVERY_PACKET,
                                    PS_DISCOVERY_PACKET.size,
                                    addr,
                                    port
                                )
                            )
                        }
                    }
                }
                val buf = ByteArray(2048)
                val deadline = System.currentTimeMillis() + timeoutMs
                while (System.currentTimeMillis() < deadline) {
                    val dp = DatagramPacket(buf, buf.size)
                    try {
                        socket.receive(dp)
                        val ip = dp.address?.hostAddress.orEmpty()
                        val text = String(dp.data, 0, dp.length, Charsets.UTF_8)
                        val parsed = parsePlayStationDiscoveryResponse(text, ip)
                        if (parsed != null) {
                            found[parsed.consoleId.lowercase()] = parsed
                        }
                    } catch (_: SocketTimeoutException) {
                        // Keep listening until deadline
                    }
                }
            }
        }
        return found.values.toList()
    }

    private fun acquireMulticastLock(context: Context): WifiManager.MulticastLock? {
        return runCatching {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            wm?.createMulticastLock("wihub_console_discovery")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }.getOrNull()
    }

    private fun resolveBroadcastAddresses(): List<InetAddress> {
        val out = LinkedHashSet<InetAddress>()
        runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces()
            while (ifaces != null && ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                for (ia in iface.interfaceAddresses) {
                    if (ia.address is Inet4Address) {
                        ia.broadcast?.let { out.add(it) }
                    }
                }
            }
        }
        runCatching { out.add(InetAddress.getByName("255.255.255.255")) }
        return out.toList()
    }

    // -------------------------------------------------------------------------
    // Pure Kotlin Protocol Parsers & Builders (100% JVM unit-testable)
    // -------------------------------------------------------------------------

    /**
     * Parses an Xbox SmartGlass Discovery Response (0xDD01):
     * - bytes 0..1: type (0xDD01)
     * - bytes 2..3: payload length
     * - bytes 4..5: version (0x0002)
     * - bytes 6..9: flags
     * - bytes 10..11: deviceType (1 = Xbox One / Series)
     * - bytes 12..13: nameLen, followed by UTF-8 name + NUL
     * - next 2 bytes: uuidLen, followed by UTF-8 UUID + NUL
     * - next 4 bytes: lastError, next 2 bytes: certLen, followed by X.509 DER cert containing Live ID CN
     */
    fun parseXboxDiscoveryResponse(data: ByteArray, length: Int, ipAddress: String): DiscoveredLanConsole? {
        if (length < 24 || length > data.size) return null
        val type = readU16BE(data, 0)
        if (type != 0xDD01) return null

        val nameLen = readU16BE(data, 12)
        val nameEnd = 14 + nameLen
        if (nameEnd + 3 > length) return null
        val rawName = String(data, 14, nameLen, Charsets.UTF_8).trim()

        var pos = nameEnd + 1 // skip NUL terminator
        val uuidLen = readU16BE(data, pos)
        pos += 2
        if (pos + uuidLen + 1 > length) return null
        val uuid = String(data, pos, uuidLen, Charsets.UTF_8).trim()
        if (uuid.isEmpty()) return null

        pos += uuidLen + 1 // skip NUL terminator
        var liveId = ""
        if (pos + 6 <= length) {
            val certLen = readU16BE(data, pos + 4)
            val certStart = pos + 6
            val certEnd = (certStart + certLen).coerceAtMost(length)
            if (certLen > 0 && certEnd > certStart) {
                liveId = extractLiveIdFromX509Der(data, certStart, certEnd)
            }
        }

        val friendlyName = normalizeXboxFriendlyName(rawName)
        return DiscoveredLanConsole(
            consoleId = uuid,
            kind = SmartDeviceKind.XBOX,
            name = friendlyName,
            liveId = liveId,
            ipAddress = ipAddress,
            isOnline = true
        )
    }

    /**
     * Builds the official Xbox SmartGlass Power On packet (0xDD02):
     * [0xDD, 0x02][payloadLen:u16][0x00, 0x00][liveIdLen:u16][liveId ASCII][0x00]
     */
    fun buildXboxPowerOnPacket(liveId: String): ByteArray {
        val clean = liveId.trim().uppercase()
        val idBytes = clean.toByteArray(Charsets.US_ASCII)
        val payloadLen = 2 + idBytes.size + 1
        val out = ByteArrayOutputStream(6 + payloadLen)
        // Header: type=0xDD02, payloadLength, version=0x0000
        out.write(0xDD)
        out.write(0x02)
        out.write((payloadLen ushr 8) and 0xFF)
        out.write(payloadLen and 0xFF)
        out.write(0x00)
        out.write(0x00)
        // Payload: liveIdLen (u16 BE) + ASCII bytes + NUL terminator
        out.write((idBytes.size ushr 8) and 0xFF)
        out.write(idBytes.size and 0xFF)
        out.write(idBytes)
        out.write(0x00)
        return out.toByteArray()
    }

    /**
     * Parses PlayStation 4 / PlayStation 5 UDP discovery responses:
     * Example:
     *   HTTP/1.1 200 Ok  (or 620 Server Standby)
     *   host-id:XXXXXXXXXXXX
     *   host-type:PS5
     *   host-name:PS5-LivingRoom
     */
    fun parsePlayStationDiscoveryResponse(text: String, ipAddress: String): DiscoveredLanConsole? {
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty()) return null
        val statusLine = lines[0]
        val isOnline = when {
            statusLine.contains(" 200 ") -> true
            statusLine.contains(" 620 ") -> false
            else -> return null
        }
        val headers = HashMap<String, String>()
        for (i in 1 until lines.size) {
            val sep = lines[i].indexOf(':')
            if (sep > 0) {
                val k = lines[i].substring(0, sep).trim().lowercase()
                val v = lines[i].substring(sep + 1).trim()
                headers[k] = v
            }
        }
        val hostId = headers["host-id"].orEmpty()
        val hostType = headers["host-type"].orEmpty()
        if (hostId.isEmpty() || !hostType.startsWith("PS", ignoreCase = true)) return null
        val hostName = headers["host-name"].orEmpty().ifBlank { hostType }
        return DiscoveredLanConsole(
            consoleId = "ps:$hostId",
            kind = SmartDeviceKind.PLAYSTATION,
            name = hostName,
            liveId = hostId,
            ipAddress = ipAddress,
            isOnline = isOnline
        )
    }

    internal fun normalizeXboxFriendlyName(raw: String): String {
        val trimmed = raw.trim()
        return when {
            trimmed.isEmpty() -> "Xbox"
            trimmed.equals("XboxOne", ignoreCase = true) -> "Xbox One"
            trimmed.equals("XboxSeriesX", ignoreCase = true) -> "Xbox Series X"
            trimmed.equals("XboxSeriesS", ignoreCase = true) -> "Xbox Series S"
            trimmed.equals("XBOXSYSTEMOS", ignoreCase = true) -> "Xbox"
            else -> trimmed
        }
    }

    private fun extractLiveIdFromX509Der(data: ByteArray, start: Int, end: Int): String {
        var i = start
        val cns = mutableListOf<String>()
        while (i <= end - OID_COMMON_NAME.size - 2) {
            var match = true
            for (j in OID_COMMON_NAME.indices) {
                if (data[i + j] != OID_COMMON_NAME[j]) {
                    match = false
                    break
                }
            }
            if (match) {
                val lenIdx = i + OID_COMMON_NAME.size + 1 // skip ASN.1 string tag byte
                if (lenIdx < end) {
                    val strLen = data[lenIdx].toInt() and 0xFF
                    val strStart = lenIdx + 1
                    if (strLen in 4..64 && strStart + strLen <= end) {
                        cns.add(String(data, strStart, strLen, Charsets.UTF_8).trim())
                    }
                    i = strStart + strLen
                    continue
                }
            }
            i++
        }
        return cns.firstOrNull { XBOX_LIVE_ID_REGEX.matches(it.uppercase()) }?.uppercase()
            ?: cns.lastOrNull { !it.contains("CA", ignoreCase = true) }.orEmpty()
    }

    private fun readU16BE(data: ByteArray, offset: Int): Int {
        return ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)
    }
}
