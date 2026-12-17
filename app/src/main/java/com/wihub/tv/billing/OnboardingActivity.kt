package com.wihub.tv.billing

import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.wihub.tv.R
import com.wihub.tv.telemetry.TelemetryReporter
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
 * 1. Welcome screen explaining the 30-day free trial (with a temporary "Fazer depois" escape so launcher users are never trapped).
 * 2. Live QR Code + human-readable `WIH-XXXX` code polling `/api/tv/pair/poll`.
 * 3. Smooth completion applying remote initial setup (weather, wallpaper, UI scale, IPTV/EPG, addons)
 *    or presenting support options clearly when free trial was already used on the account/TV.
 */
class OnboardingActivity : WiHubBaseActivity() {

    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var pairingJob: Job? = null
    private var hasCompleted = false
    private var isOfflineErrorState = false
    private var awaitingManualChoiceAfterConnect = false

    private lateinit var welcomeContainer: View
    private lateinit var qrContainer: View
    private lateinit var connectedContainer: View
    private lateinit var checkIcon: View
    private lateinit var connectedTitle: TextView
    private lateinit var connectedSubtitle: TextView
    private lateinit var connectedActionsRow: View
    private lateinit var btnConnectedSupport: TextView
    private lateinit var btnConnectedAppsOnly: TextView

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
        connectedActionsRow = findViewById(R.id.onboardingConnectedActions)
        btnConnectedSupport = findViewById(R.id.btnConnectedSupport)
        btnConnectedAppsOnly = findViewById(R.id.btnConnectedAppsOnly)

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
        btnWelcomeAppsOnly.setOnClickListener { deferForThisSessionAndExit() }
        btnRegenerateCode.setOnClickListener { startPairingFlow() }
        btnQrAppsOnly.setOnClickListener { deferForThisSessionAndExit() }

        btnConnectedSupport.setOnClickListener {
            startActivity(Intent(this, SupportPaywallActivity::class.java))
            setResult(RESULT_OK)
            finish()
        }
        btnConnectedAppsOnly.setOnClickListener {
            setResult(RESULT_OK)
            finish()
        }

        if (fromStreamingGate) {
            enterQrStep()
        } else {
            btnStartActivation.post { btnStartActivation.requestFocus() }
        }
    }

    private fun enterQrStep() {
        welcomeContainer.visibility = View.GONE
        qrContainer.visibility = View.VISIBLE
        resetQrButtonsNormalState()
        btnRegenerateCode.post { btnRegenerateCode.requestFocus() }
        startPairingFlow()
    }

    /**
     * Explicit user action ("Fazer depois" / "Abrir Apps da TV (offline)").
     * Defers onboarding ONLY for the current process/boot; pressing HOME never calls this.
     */
    private fun deferForThisSessionAndExit() {
        TelemetryReporter.recordEvent(
            "onboarding_deferred",
            org.json.JSONObject().apply {
                put("fromStreamingGate", fromStreamingGate)
                put("step", if (qrContainer.visibility == View.VISIBLE) "qr" else "welcome")
                put("offlineError", isOfflineErrorState)
            }
        )
        BillingManager.deferOnboardingForThisSession()
        finish()
    }

    private fun resetQrButtonsNormalState() {
        isOfflineErrorState = false
        btnRegenerateCode.text = "Gerar novo código"
        btnRegenerateCode.setBackgroundResource(R.drawable.glass_pill_bg)
        btnRegenerateCode.setTextColor(ContextCompat.getColor(this, R.color.brand_ivory))
        btnQrAppsOnly.text = "Fazer depois"
    }

    private fun applyQrOfflineErrorState(baseUrl: String) {
        isOfflineErrorState = true
        qrLoading.visibility = View.GONE
        tvPairingCode.text = "SEM CONEXÃO"
        tvPairingUrl.text = baseUrl.removePrefix("https://").removePrefix("http://")
        tvPairingStatus.text =
            "Não foi possível conectar ao servidor. Verifique a internet e clique em 'Tentar novamente' ou use 'Abrir Apps da TV (offline)'."
        btnRegenerateCode.text = "Tentar novamente"
        btnRegenerateCode.setBackgroundResource(R.drawable.hero_primary_pill_bg)
        btnRegenerateCode.setTextColor(ContextCompat.getColor(this, R.color.brand_petrol_dark))
        btnQrAppsOnly.text = "Abrir Apps da TV (offline)"
        btnRegenerateCode.post { btnRegenerateCode.requestFocus() }
    }

    private fun startPairingFlow() {
        pairingJob?.cancel()
        resetQrButtonsNormalState()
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
                applyQrOfflineErrorState(baseUrl)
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
                        playConnectedAndFinish(snap, poll)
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

    private fun playConnectedAndFinish(snapshot: BillingSnapshot, poll: PairingPollResult) {
        if (hasCompleted || isFinishing) return
        hasCompleted = true
        pairingJob?.cancel()

        val streamingUnlocked = snapshot.isStreamingAllowed
        awaitingManualChoiceAfterConnect = !streamingUnlocked

        if (streamingUnlocked) {
            connectedTitle.text = "Conta conectada e configurações aplicadas!"
            connectedSubtitle.text = when (snapshot.state) {
                AccessState.TRIAL -> {
                    val days = snapshot.daysRemaining.coerceAtLeast(1)
                    "Avaliação gratuita ativa ($days dias restantes) · abrindo o WiHub..."
                }
                AccessState.ACTIVE -> {
                    "Apoio ativo confirmado (${snapshot.daysRemaining} dias · ${snapshot.email}) · abrindo o WiHub..."
                }
                AccessState.EXEMPT -> "Acesso vitalício confirmado (${snapshot.email}) · abrindo o WiHub..."
                AccessState.GRACE_PERIOD -> {
                    "Conta conectada (${snapshot.email}) · período de carência ativo · abrindo o WiHub..."
                }
                else -> "Conta conectada (${snapshot.email}) · abrindo o WiHub..."
            }
            connectedActionsRow.visibility = View.GONE
        } else {
            connectedTitle.text = "Conta conectada — avaliação gratuita já utilizada nesta conta/TV"
            connectedSubtitle.text = when (poll.trialDenialReason?.trim()?.lowercase()) {
                "device_used", "device_already_claimed" ->
                    "Esta TV já utilizou o período de avaliação gratuita. Apoie o WiHub (a partir de R$ 1,00) para liberar o streaming ou continue nos Apps da TV."
                "account_used", "account_already_used" ->
                    "A conta ${snapshot.email} já utilizou a avaliação gratuita. Apoie o WiHub (a partir de R$ 1,00) para liberar o streaming ou continue nos Apps da TV."
                "already_active" ->
                    "Sua conta já possui um período ativo ou vitalício. Veja os detalhes do apoio ou continue nos Apps da TV."
                else ->
                    "A avaliação gratuita já foi utilizada nesta conta ou TV. Escolha 'Ver opções de apoio' para liberar filmes, séries e TV ao vivo, ou vá para os Apps da TV."
            }
            connectedActionsRow.visibility = View.VISIBLE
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

                if (streamingUnlocked) {
                    uiScope.launch {
                        delay(1_900L)
                        if (!isFinishing) {
                            setResult(RESULT_OK)
                            finish()
                        }
                    }
                } else {
                    connectedActionsRow.alpha = 0f
                    connectedActionsRow.animate()
                        .alpha(1f)
                        .setStartDelay(180L)
                        .setDuration(240L)
                        .setInterpolator(easeOut)
                        .start()
                    btnConnectedSupport.post { btnConnectedSupport.requestFocus() }
                }
            }
            .start()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (awaitingManualChoiceAfterConnect) {
                setResult(RESULT_OK)
                finish()
                return true
            }
            if (qrContainer.visibility == View.VISIBLE && !fromStreamingGate && !hasCompleted) {
                pairingJob?.cancel()
                qrContainer.visibility = View.GONE
                welcomeContainer.visibility = View.VISIBLE
                btnStartActivation.post { btnStartActivation.requestFocus() }
                return true
            }
            if (fromStreamingGate) {
                // Came from tapping Streaming Zone: return cleanly without deferring boot onboarding
                finish()
                return true
            }
            // On boot welcome screen, guide focus explicitly to "Fazer depois" instead of silently deferring
            btnWelcomeAppsOnly.requestFocus()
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
