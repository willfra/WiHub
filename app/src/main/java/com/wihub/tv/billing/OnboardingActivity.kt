package com.wihub.tv.billing

import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import com.wihub.tv.R
import com.wihub.tv.ui.AcrylicBackdrop
import com.wihub.tv.ui.RoundedOutline
import com.wihub.tv.ui.WiHubBaseActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * First-run TV onboarding & QR Code device pairing flow:
 * 1. Welcome screen explaining the 30-day free trial (with an "Apps only" option so launcher users are never trapped).
 * 2. Live QR Code + human-readable `WIH-XXXX` code polling `/api/tv/pair/poll`.
 * 3. Smooth completion animation applying remote initial setup (weather city, wallpaper, optional M3U) and returning to Home.
 */
class OnboardingActivity : WiHubBaseActivity() {

    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var pairingJob: Job? = null
    private var hasCompleted = false

    private lateinit var welcomeContainer: View
    private lateinit var qrContainer: View
    private lateinit var connectedContainer: View
    private lateinit var checkIcon: View
    private lateinit var connectedTitle: TextView
    private lateinit var connectedSubtitle: TextView

    private lateinit var welcomeTitle: TextView
    private lateinit var btnStartActivation: TextView
    private lateinit var btnWelcomeAppsOnly: TextView

    private lateinit var tvPairingCode: TextView
    private lateinit var tvPairingUrl: TextView
    private lateinit var tvPairingStatus: TextView
    private lateinit var qrImageView: ImageView
    private lateinit var qrLoading: ProgressBar
    private lateinit var btnRegenerateCode: TextView
    private lateinit var btnQrAppsOnly: TextView

    private var fromStreamingGate = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_onboarding)

        fromStreamingGate = intent.getBooleanExtra(EXTRA_FROM_STREAMING_GATE, false)

        val blurView: ImageView = findViewById(R.id.onboardingAcrylicBlurView)
        AcrylicBackdrop.cachedAcrylicBitmap?.let { blurView.setImageBitmap(it) }

        welcomeContainer = findViewById(R.id.onboardingWelcomeContainer)
        qrContainer = findViewById(R.id.onboardingQrContainer)
        connectedContainer = findViewById(R.id.onboardingConnectedContainer)
        checkIcon = findViewById(R.id.onboardingCheckIcon)
        connectedTitle = findViewById(R.id.onboardingConnectedTitle)
        connectedSubtitle = findViewById(R.id.onboardingConnectedSubtitle)

        welcomeTitle = findViewById(R.id.welcomeTitle)
        btnStartActivation = findViewById(R.id.btnStartActivation)
        btnWelcomeAppsOnly = findViewById(R.id.btnWelcomeAppsOnly)

        tvPairingCode = findViewById(R.id.tvPairingCode)
        tvPairingUrl = findViewById(R.id.tvPairingUrl)
        tvPairingStatus = findViewById(R.id.tvPairingStatus)
        qrImageView = findViewById(R.id.onboardingQrImageView)
        qrLoading = findViewById(R.id.onboardingQrLoading)
        btnRegenerateCode = findViewById(R.id.btnRegenerateCode)
        btnQrAppsOnly = findViewById(R.id.btnQrAppsOnly)

        RoundedOutline.apply(findViewById(R.id.onboardingQrCardFrame), 16f)

        if (fromStreamingGate) {
            welcomeTitle.text = "Conecte sua conta para liberar o Streaming"
        }

        btnStartActivation.setOnClickListener { enterQrStep() }
        btnWelcomeAppsOnly.setOnClickListener { exitToAppsOnly() }
        btnRegenerateCode.setOnClickListener { startPairingFlow() }
        btnQrAppsOnly.setOnClickListener { exitToAppsOnly() }

        if (fromStreamingGate) {
            enterQrStep()
        } else {
            btnStartActivation.post { btnStartActivation.requestFocus() }
        }
    }

    private fun enterQrStep() {
        welcomeContainer.visibility = View.GONE
        qrContainer.visibility = View.VISIBLE
        btnRegenerateCode.post { btnRegenerateCode.requestFocus() }
        startPairingFlow()
    }

    private fun exitToAppsOnly() {
        BillingManager.setAppsOnlyMode(this, true)
        finish()
    }

    private fun startPairingFlow() {
        pairingJob?.cancel()
        qrLoading.visibility = View.VISIBLE
        qrImageView.setImageBitmap(null)
        tvPairingCode.text = "--- ----"
        tvPairingStatus.text = "Gerando código de ativação..."

        val baseUrl = BillingManager.getApiBaseUrl(this)
        val deviceHash = BillingManager.getDeviceHash(this)
        val deviceName = BillingManager.getFriendlyDeviceName(this)
        val appVersion = BillingManager.getAppVersionName(this)

        pairingJob = uiScope.launch {
            val started = WiHubAccountClient.startPairing(baseUrl, deviceHash, deviceName, appVersion)
            if (started == null) {
                qrLoading.visibility = View.GONE
                tvPairingCode.text = "SEM CONEXÃO"
                tvPairingUrl.text = baseUrl.removePrefix("https://").removePrefix("http://")
                tvPairingStatus.text =
                    "Não foi possível conectar ao servidor. Verifique a internet e clique em 'Gerar novo código' ou use 'Só Apps da TV'."
                return@launch
            }

            tvPairingCode.text = started.userCode
            tvPairingUrl.text = started.shortActivateUrl
            tvPairingStatus.text = "Aguardando ativação no celular..."

            val bitmap = withContext(Dispatchers.Default) {
                QrCodeGenerator.generate(started.qrUrl, 420)
            }
            qrLoading.visibility = View.GONE
            if (bitmap != null) {
                qrImageView.setImageBitmap(bitmap)
            }

            val intervalMs = (started.pollIntervalSec.coerceIn(2, 10) * 1000L)
            while (isActive && !hasCompleted) {
                delay(intervalMs)
                if (System.currentTimeMillis() >= started.expiresAtMs) {
                    tvPairingStatus.text = "Código expirado. Clique em 'Gerar novo código' para continuar."
                    return@launch
                }

                val poll = WiHubAccountClient.pollPairing(baseUrl, started.deviceCode) ?: continue
                when (poll.status) {
                    "APPROVED" -> {
                        val snap = withContext(Dispatchers.IO) {
                            BillingManager.onPairingApproved(this@OnboardingActivity, poll)
                        }
                        playConnectedAndFinish(snap)
                        return@launch
                    }
                    "EXPIRED", "INVALID", "CONSUMED" -> {
                        tvPairingStatus.text = "Código expirado. Clique em 'Gerar novo código' para gerar outro."
                        return@launch
                    }
                    else -> {
                        // Still PENDING
                    }
                }
            }
        }
    }

    private fun playConnectedAndFinish(snapshot: BillingSnapshot) {
        if (hasCompleted || isFinishing) return
        hasCompleted = true
        pairingJob?.cancel()

        connectedSubtitle.text = when (snapshot.state) {
            AccessState.TRIAL -> "Seus ${snapshot.daysRemaining} dias grátis começaram · abrindo o WiHub..."
            AccessState.ACTIVE -> "Acesso ativo confirmado (${snapshot.email}) · abrindo o WiHub..."
            AccessState.EXEMPT -> "Acesso vitalício confirmado · abrindo o WiHub..."
            else -> "Conta conectada (${snapshot.email}) · abrindo o WiHub..."
        }

        val easeOut = PathInterpolator(0.23f, 1f, 0.32f, 1f)
        qrContainer.animate()
            .alpha(0f)
            .scaleX(0.96f)
            .scaleY(0.96f)
            .setDuration(240L)
            .setInterpolator(easeOut)
            .withEndAction {
                qrContainer.visibility = View.GONE
                connectedContainer.visibility = View.VISIBLE

                checkIcon.alpha = 0f
                checkIcon.scaleX = 0.85f
                checkIcon.scaleY = 0.85f
                connectedTitle.alpha = 0f
                connectedTitle.translationY = 12f * resources.displayMetrics.density
                connectedSubtitle.alpha = 0f
                connectedSubtitle.translationY = 12f * resources.displayMetrics.density

                checkIcon.animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(320L)
                    .setInterpolator(PathInterpolator(0.22f, 1.24f, 0.36f, 1f))
                    .start()

                connectedTitle.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setStartDelay(80L)
                    .setDuration(260L)
                    .setInterpolator(easeOut)
                    .start()

                connectedSubtitle.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setStartDelay(140L)
                    .setDuration(260L)
                    .setInterpolator(easeOut)
                    .start()

                uiScope.launch {
                    delay(1_900L)
                    if (!isFinishing) {
                        setResult(RESULT_OK)
                        finish()
                    }
                }
            }
            .start()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (qrContainer.visibility == View.VISIBLE && !fromStreamingGate && !hasCompleted) {
                pairingJob?.cancel()
                qrContainer.visibility = View.GONE
                welcomeContainer.visibility = View.VISIBLE
                btnStartActivation.post { btnStartActivation.requestFocus() }
                return true
            }
            exitToAppsOnly()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onDestroy() {
        pairingJob?.cancel()
        uiScope.cancel()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_FROM_STREAMING_GATE = "extra_from_streaming_gate"
    }
}
