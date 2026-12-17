package com.wihub.tv.billing

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.ImageView
import android.widget.TextView
import com.wihub.tv.MainActivity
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
 * TV Support Paywall & Account Status screen.
 *
 * Displays:
 * - Current account state (Trial, Active, Grace Period, Streaming Paused, or Exempt)
 * - Transparent 30-day usage & estimated savings panel (NO fixed price buttons — pay what you want >= R$ 1)
 * - QR Code pointing to the one-tap mobile handoff URL (`/apoiar?t=...`)
 * - Live background polling (every 4s while paused or in grace) that automatically unlocks and closes
 *   the moment PIX or Card support is confirmed on the user's phone.
 */
class SupportPaywallActivity : WiHubBaseActivity() {

    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var pollJob: Job? = null
    private var hasUnlockedAnimation = false
    private var initialStateWasPaused = false
    private var initialStateWasGrace = false
    private var confirmSignOutArmed = false

    private lateinit var mainContent: View
    private lateinit var unlockedContainer: View
    private lateinit var checkIcon: View
    private lateinit var unlockedTitle: TextView
    private lateinit var unlockedSubtitle: TextView

    private lateinit var tvAccountEmail: TextView
    private lateinit var tvEyebrow: TextView
    private lateinit var tvTitle: TextView
    private lateinit var tvEconomyHeadline: TextView
    private lateinit var tvEconomyComparison: TextView
    private lateinit var tvEconomyCallout: TextView
    private lateinit var tvStatus: TextView
    private lateinit var tvShortUrl: TextView
    private lateinit var qrImageView: ImageView

    private lateinit var btnVerifyNow: TextView
    private lateinit var btnBackToLauncher: TextView
    private lateinit var btnSwitchAccount: TextView

    private var lastQrUrlRendered: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_support_paywall)

        val blurView: ImageView = findViewById(R.id.paywallAcrylicBlurView)
        AcrylicBackdrop.cachedAcrylicBitmap?.let { blurView.setImageBitmap(it) }

        mainContent = findViewById(R.id.paywallMainContent)
        unlockedContainer = findViewById(R.id.paywallUnlockedContainer)
        checkIcon = findViewById(R.id.paywallCheckIcon)
        unlockedTitle = findViewById(R.id.paywallUnlockedTitle)
        unlockedSubtitle = findViewById(R.id.paywallUnlockedSubtitle)

        tvAccountEmail = findViewById(R.id.tvPaywallAccountEmail)
        tvEyebrow = findViewById(R.id.tvPaywallEyebrow)
        tvTitle = findViewById(R.id.tvPaywallTitle)
        tvEconomyHeadline = findViewById(R.id.tvEconomyHeadline)
        tvEconomyComparison = findViewById(R.id.tvEconomyComparison)
        tvEconomyCallout = findViewById(R.id.tvEconomyCallout)
        tvStatus = findViewById(R.id.tvPaywallStatus)
        tvShortUrl = findViewById(R.id.tvPaywallShortUrl)
        qrImageView = findViewById(R.id.paywallQrImageView)

        btnVerifyNow = findViewById(R.id.btnVerifySupportNow)
        btnBackToLauncher = findViewById(R.id.btnBackToLauncher)
        btnSwitchAccount = findViewById(R.id.btnSwitchAccount)

        RoundedOutline.apply(findViewById(R.id.paywallQrCardFrame), 16f)

        val initial = BillingManager.refreshLocalEvaluation(this)
        initialStateWasPaused = initial.state == AccessState.STREAMING_PAUSED
        initialStateWasGrace = initial.state == AccessState.GRACE_PERIOD
        renderSnapshot(initial)
        TelemetryReporter.recordEvent(
            "paywall_opened",
            org.json.JSONObject().apply {
                put("state", initial.state.name)
                put("isOfflineExpired", initial.isOfflineExpired)
                put("daysRemaining", initial.daysRemaining)
                put("graceDaysRemaining", initial.graceDaysRemaining)
            }
        )

        btnVerifyNow.setOnClickListener { manualVerifyNow() }
        btnBackToLauncher.setOnClickListener { returnToLauncherPage1() }
        btnSwitchAccount.setOnClickListener { handleSwitchAccountClick() }

        btnVerifyNow.post { btnVerifyNow.requestFocus() }

        // Immediately sync once on open to pull fresh handoff QR + economy report, then poll every 4s
        startSyncAndPollingLoop()
    }

    private fun renderSnapshot(snap: BillingSnapshot) {
        tvAccountEmail.text = if (snap.email.isNotBlank()) "Conta: ${snap.email}" else ""

        when (snap.state) {
            AccessState.STREAMING_PAUSED -> {
                if (snap.isOfflineExpired) {
                    tvEyebrow.text = "VALIDAÇÃO OFFLINE EXPIRADA"
                    tvTitle.text = "Conecte a TV à internet para validar sua conta"
                    tvStatus.text = "Sua tela inicial e apps continuam livres. Ao reconectar, clique em 'Já apoiei · Verificar'."
                } else {
                    tvEyebrow.text = "STREAMING PAUSADO · APPS LIVRES"
                    tvTitle.text = "Apoie o WiHub e continue assistindo"
                    tvStatus.text = "Escaneie o QR Code pelo celular. Assim que o apoio confirmar, a TV libera sozinha."
                }
                btnVerifyNow.text = "Já apoiei · Verificar"
            }
            AccessState.GRACE_PERIOD -> {
                val plural = if (snap.graceDaysRemaining == 1) "dia restante" else "dias restantes"
                tvEyebrow.text = "CARÊNCIA · ${snap.graceDaysRemaining} ${plural.uppercase()}"
                tvTitle.text = "Seu mês terminou — mantenha o WiHub ativo"
                tvStatus.text = "Você ainda tem ${snap.graceDaysRemaining} $plural de streaming liberado. Escaneie para renovar."
                btnVerifyNow.text = "Já apoiei · Verificar"
            }
            AccessState.TRIAL -> {
                tvEyebrow.text = "TESTE GRÁTIS · ${snap.daysRemaining} DIAS RESTANTES"
                tvTitle.text = "Aproveitando o WiHub? Apoie quando quiser"
                tvStatus.text = "Se você apoiar antes do teste terminar, os +30 dias são somados ao prazo restante."
                btnVerifyNow.text = "Atualizar status"
            }
            AccessState.ACTIVE -> {
                tvEyebrow.text = "APOIO ATIVO · ${snap.daysRemaining} DIAS RESTANTES"
                tvTitle.text = "Obrigado por apoiar o WiHub!"
                tvStatus.text = "Seu acesso completo está ativo. Escaneie o QR Code se quiser gerenciar sua conta ou renovar."
                btnVerifyNow.text = "Atualizar status"
            }
            AccessState.EXEMPT -> {
                tvEyebrow.text = "ACESSO VITALÍCIO"
                tvTitle.text = "Sua conta tem acesso liberado"
                tvStatus.text = "Todos os recursos do WiHub estão liberados nesta conta."
                btnVerifyNow.text = "Atualizar status"
            }
            AccessState.UNLINKED -> {
                tvEyebrow.text = "CONTA DESCONECTADA"
                tvTitle.text = "Conecte sua conta para liberar o Streaming"
                tvStatus.text = "Clique em 'Trocar conta' para abrir o QR Code de ativação."
            }
        }

        val economy = snap.economy ?: BillingManager.computeLocalEconomy(this)
        tvEconomyHeadline.text = economy.headline
        tvEconomyComparison.text = economy.comparisonLine
        tvEconomyCallout.text = economy.supportCallout

        val baseUrl = BillingManager.getApiBaseUrl(this)
        val qrTargetUrl = snap.supportShortUrl.ifBlank { "$baseUrl/apoiar" }
        tvShortUrl.text = qrTargetUrl
            .removePrefix("https://")
            .removePrefix("http://")
            .substringBefore("?")

        if (qrTargetUrl != lastQrUrlRendered) {
            lastQrUrlRendered = qrTargetUrl
            uiScope.launch {
                val bmp = withContext(Dispatchers.Default) {
                    QrCodeGenerator.generate(qrTargetUrl, 420)
                }
                if (bmp != null) {
                    qrImageView.setImageBitmap(bmp)
                }
            }
        }
    }

    private fun startSyncAndPollingLoop() {
        pollJob?.cancel()
        pollJob = uiScope.launch {
            // Immediate refresh to get fresh /apoiar?t=... token & latest status
            val firstSync = BillingManager.syncEntitlement(this@SupportPaywallActivity, force = true)
            handleSyncedSnapshot(firstSync)

            // Keep polling every 4s while user is viewing paywall / grace screen so mobile payment unlocks automatically
            while (isActive && !hasUnlockedAnimation) {
                delay(4_000L)
                val current = BillingManager.currentSnapshot(this@SupportPaywallActivity)
                if (current.state == AccessState.EXEMPT || current.state == AccessState.UNLINKED) {
                    break
                }
                val updated = BillingManager.syncEntitlement(this@SupportPaywallActivity, force = true)
                handleSyncedSnapshot(updated)
            }
        }
    }

    private fun manualVerifyNow() {
        tvStatus.text = "Verificando pagamento no servidor..."
        uiScope.launch {
            val updated = BillingManager.syncEntitlement(this@SupportPaywallActivity, force = true)
            if (handleSyncedSnapshot(updated)) return@launch
            tvStatus.text = when (updated.state) {
                AccessState.ACTIVE -> "Apoio ativo confirmado (${updated.daysRemaining} dias restantes)!"
                AccessState.TRIAL -> "Teste grátis ativo (${updated.daysRemaining} dias restantes)."
                AccessState.EXEMPT -> "Acesso vitalício confirmado."
                AccessState.GRACE_PERIOD -> "Ainda não detectamos um novo apoio. Se acabou de pagar via PIX, aguarde alguns segundos."
                AccessState.STREAMING_PAUSED -> "Ainda aguardando confirmação do apoio. Assim que concluir no celular, tente novamente."
                AccessState.UNLINKED -> "TV desvinculada da conta. Clique em 'Trocar conta' para conectar novamente."
            }
        }
    }

    private fun handleSyncedSnapshot(snap: BillingSnapshot): Boolean {
        renderSnapshot(snap)
        val unlockedFromPause = initialStateWasPaused && snap.isStreamingAllowed
        val renewedFromGrace = initialStateWasGrace && snap.state == AccessState.ACTIVE
        if (unlockedFromPause || renewedFromGrace) {
            playUnlockedAndClose(snap)
            return true
        }
        return false
    }

    private fun playUnlockedAndClose(snap: BillingSnapshot) {
        if (hasUnlockedAnimation || isFinishing) return
        hasUnlockedAnimation = true
        pollJob?.cancel()

        unlockedSubtitle.text = if (snap.state == AccessState.ACTIVE) {
            "Streaming liberado (${snap.daysRemaining} dias ativos) · voltando ao WiHub..."
        } else {
            "Streaming liberado · voltando ao WiHub..."
        }

        val easeOut = PathInterpolator(0.23f, 1f, 0.32f, 1f)
        mainContent.animate()
            .alpha(0f)
            .scaleX(0.96f)
            .scaleY(0.96f)
            .setDuration(240L)
            .setInterpolator(easeOut)
            .withEndAction {
                mainContent.visibility = View.GONE
                unlockedContainer.visibility = View.VISIBLE

                checkIcon.alpha = 0f
                checkIcon.scaleX = 0.86f
                checkIcon.scaleY = 0.86f
                unlockedTitle.alpha = 0f
                unlockedTitle.translationY = 12f * resources.displayMetrics.density
                unlockedSubtitle.alpha = 0f
                unlockedSubtitle.translationY = 12f * resources.displayMetrics.density

                checkIcon.animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(320L)
                    .setInterpolator(PathInterpolator(0.22f, 1.24f, 0.36f, 1f))
                    .start()

                unlockedTitle.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setStartDelay(80L)
                    .setDuration(260L)
                    .setInterpolator(easeOut)
                    .start()

                unlockedSubtitle.animate()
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

    private fun returnToLauncherPage1() {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        startActivity(intent)
        finish()
    }

    private fun handleSwitchAccountClick() {
        if (!confirmSignOutArmed) {
            confirmSignOutArmed = true
            btnSwitchAccount.text = "Confirmar saída"
            tvStatus.text = "Clique novamente em 'Confirmar saída' para desconectar esta TV da conta atual."
            return
        }
        BillingManager.signOut(this)
        startActivity(
            Intent(this, OnboardingActivity::class.java).apply {
                putExtra(OnboardingActivity.EXTRA_FROM_STREAMING_GATE, true)
            }
        )
        finish()
    }

    override fun onDestroy() {
        pollJob?.cancel()
        uiScope.cancel()
        super.onDestroy()
    }
}
