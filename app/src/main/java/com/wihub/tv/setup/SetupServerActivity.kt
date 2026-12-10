package com.wihub.tv.setup

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.ImageView
import android.widget.TextView
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.wihub.tv.R
import com.wihub.tv.ui.AcrylicBackdrop
import com.wihub.tv.ui.RoundedOutline
import com.wihub.tv.ui.WiHubBaseActivity
import java.net.Inet4Address
import java.net.NetworkInterface

class SetupServerActivity : WiHubBaseActivity() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var hasAnimatedConnected = false

    private lateinit var qrMainContent: View
    private lateinit var connectedStateContainer: View
    private lateinit var connectedCheckIcon: View
    private lateinit var connectedTitle: View
    private lateinit var connectedSubtitle: View

    private val finishAfterConnectedRunnable = Runnable {
        if (!isFinishing) finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_setup_server)

        val blurView: ImageView = findViewById(R.id.setupAcrylicBlurView)
        AcrylicBackdrop.cachedAcrylicBitmap?.let { blurView.setImageBitmap(it) }

        qrMainContent = findViewById(R.id.qrMainContent)
        connectedStateContainer = findViewById(R.id.connectedStateContainer)
        connectedCheckIcon = findViewById(R.id.connectedCheckIcon)
        connectedTitle = findViewById(R.id.connectedTitle)
        connectedSubtitle = findViewById(R.id.connectedSubtitle)

        val qrCardFrame: View = findViewById(R.id.qrCardFrame)
        RoundedOutline.apply(qrCardFrame, 16f)

        val qrImageView: ImageView = findViewById(R.id.qrImageView)
        val pinTextView: TextView = findViewById(R.id.pinTextView)
        val urlTextView: TextView = findViewById(R.id.urlTextView)
        val statusView: TextView = findViewById(R.id.serverStatusView)

        val session = SetupServerManager.startOrReuse(
            context = this,
            onStatus = { msg -> statusView.text = msg },
            onConnected = { playConnectedAnimationAndReturnHome() }
        )

        val pinFormatted = if (session.pin.length == 6) {
            "${session.pin.substring(0, 3)} ${session.pin.substring(3)}"
        } else {
            session.pin
        }
        pinTextView.text = pinFormatted

        val ip = findLocalIpv4() ?: "127.0.0.1"
        val baseUrl = "http://$ip:${session.port}"
        val qrAutoUrl = "$baseUrl/?pin=${session.pin}"
        urlTextView.text = baseUrl

        if (session.port > 0) {
            qrImageView.setImageBitmap(generateQrBitmap(qrAutoUrl, 400))
        } else {
            statusView.text = "Não foi possível iniciar o servidor local."
        }
    }

    private fun playConnectedAnimationAndReturnHome() {
        if (hasAnimatedConnected || isFinishing) return
        hasAnimatedConnected = true

        val easeOut = PathInterpolator(0.23f, 1f, 0.32f, 1f)

        // 1. Fade out QR & instructions cleanly (no card, no scale(0))
        qrMainContent.animate()
            .alpha(0f)
            .scaleX(0.96f)
            .scaleY(0.96f)
            .setDuration(240L)
            .setInterpolator(easeOut)
            .withEndAction {
                qrMainContent.visibility = View.GONE

                // 2. Reveal floating check icon + "Conectado" directly over fundo acrílico
                connectedStateContainer.visibility = View.VISIBLE
                connectedCheckIcon.alpha = 0f
                connectedCheckIcon.scaleX = 0.86f
                connectedCheckIcon.scaleY = 0.86f
                connectedTitle.alpha = 0f
                connectedTitle.translationY = 12f * resources.displayMetrics.density
                connectedSubtitle.alpha = 0f
                connectedSubtitle.translationY = 12f * resources.displayMetrics.density

                connectedCheckIcon.animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(320L)
                    .setInterpolator(PathInterpolator(0.22f, 1.24f, 0.36f, 1f))
                    .start()

                connectedTitle.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setStartDelay(90L)
                    .setDuration(280L)
                    .setInterpolator(easeOut)
                    .start()

                connectedSubtitle.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setStartDelay(150L)
                    .setDuration(280L)
                    .setInterpolator(easeOut)
                    .start()

                // 3. Return to WiHub Home while LocalWebServer remains alive in SetupServerManager!
                mainHandler.postDelayed(finishAfterConnectedRunnable, 2_100L)
            }
            .start()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(finishAfterConnectedRunnable)
        SetupServerManager.detachUiCallbacks()
        super.onDestroy()
    }

    private fun findLocalIpv4(): String? {
        return runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
            for (iface in interfaces) {
                if (!iface.isUp || iface.isLoopback) continue
                for (addr in iface.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress ?: continue
                        if (ip.startsWith("192.168.") || ip.startsWith("10.") || ip.startsWith("172.")) {
                            return ip
                        }
                    }
                }
            }
            null
        }.getOrNull()
    }

    private fun generateQrBitmap(content: String, sizePx: Int): Bitmap {
        val hints = mapOf(EncodeHintType.MARGIN to 1)
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
        val pixels = IntArray(sizePx * sizePx)
        for (y in 0 until sizePx) {
            val rowOffset = y * sizePx
            for (x in 0 until sizePx) {
                pixels[rowOffset + x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
            }
        }
        return Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.RGB_565).apply {
            setPixels(pixels, 0, sizePx, 0, 0, sizePx, sizePx)
        }
    }
}
