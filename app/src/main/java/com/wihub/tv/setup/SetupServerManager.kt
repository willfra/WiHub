package com.wihub.tv.setup

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.wihub.tv.data.WeatherRepository
import com.wihub.tv.data.WiHubConfigStore
import kotlin.random.Random

/**
 * Holds the active LocalWebServer across activity transitions so that once the phone
 * connects via QR Code and the TV animates back to the Home screen, the user can keep
 * editing and saving settings from the phone seamlessly.
 */
object SetupServerManager {
    private const val IDLE_TIMEOUT_MS = 15 * 60_000L

    private val mainHandler = Handler(Looper.getMainLooper())
    private var server: LocalWebServer? = null
    private var currentPin: String = ""
    private var currentPort: Int = 0
    private var onStatusListener: ((String) -> Unit)? = null
    private var onConnectedListener: (() -> Unit)? = null
    private var onConfigSavedListener: (() -> Unit)? = null

    private val idleStopRunnable = Runnable { stop() }

    data class SessionInfo(val pin: String, val port: Int)

    fun startOrReuse(
        context: Context,
        onStatus: (String) -> Unit,
        onConnected: () -> Unit
    ): SessionInfo {
        onStatusListener = onStatus
        onConnectedListener = onConnected

        val existing = server
        if (existing != null && currentPort > 0 && currentPin.isNotBlank()) {
            resetIdleTimer()
            return SessionInfo(currentPin, currentPort)
        }

        val appCtx = context.applicationContext
        val pin = (100000 + Random.nextInt(900000)).toString()
        val srv = LocalWebServer(
            context = appCtx,
            configStore = WiHubConfigStore(appCtx),
            weatherRepo = WeatherRepository(appCtx),
            pin = pin,
            onStatusUpdate = { msg ->
                resetIdleTimer()
                mainHandler.post { onStatusListener?.invoke(msg) }
            },
            onClientAuthenticated = {
                resetIdleTimer()
                mainHandler.post { onConnectedListener?.invoke() }
            },
            onConfigSaved = {
                resetIdleTimer()
                mainHandler.post { onConfigSavedListener?.invoke() }
            }
        )
        val port = runCatching { srv.start() }.getOrDefault(0)
        if (port > 0) {
            server = srv
            currentPin = pin
            currentPort = port
            resetIdleTimer()
        }
        return SessionInfo(pin, port)
    }

    fun detachUiCallbacks() {
        onStatusListener = null
        onConnectedListener = null
    }

    fun setConfigSavedListener(listener: (() -> Unit)?) {
        onConfigSavedListener = listener
    }

    fun stop() {
        mainHandler.removeCallbacks(idleStopRunnable)
        server?.stop()
        server = null
        currentPort = 0
        currentPin = ""
    }

    private fun resetIdleTimer() {
        mainHandler.removeCallbacks(idleStopRunnable)
        mainHandler.postDelayed(idleStopRunnable, IDLE_TIMEOUT_MS)
    }
}
