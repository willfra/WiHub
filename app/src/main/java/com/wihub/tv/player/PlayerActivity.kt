package com.wihub.tv.player

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.UnrecognizedInputFormatException
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load
import com.wihub.tv.R
import com.wihub.tv.billing.BillingManager
import com.wihub.tv.catalog.CatalogCacheManager
import com.wihub.tv.catalog.EpisodeItem
import com.wihub.tv.catalog.ExternalSubtitle
import com.wihub.tv.catalog.MediaItemSummary
import com.wihub.tv.catalog.ResolvedStream
import com.wihub.tv.catalog.ResolvedTrailer
import com.wihub.tv.catalog.StreamAudioProfile
import com.wihub.tv.catalog.AddonCatalogClient
import com.wihub.tv.catalog.MissingSourceReason
import com.wihub.tv.catalog.TrailerRepository
import com.wihub.tv.data.RemoteRulesHolder
import com.wihub.tv.data.WatchProgressDatabase
import com.wihub.tv.data.WatchProgressItem
import com.wihub.tv.data.WiHubConfigStore
import com.wihub.tv.iptv.IptvRepository
import com.wihub.tv.iptv.LiveChannelWithNow
import com.wihub.tv.network.NetworkModule
import com.wihub.tv.network.NetworkModule.awaitCall
import com.wihub.tv.telemetry.TelemetryReporter
import com.wihub.tv.ui.AcrylicBackdrop
import com.wihub.tv.ui.FocusAnimator
import com.wihub.tv.ui.ImageUrlOptimizer
import com.wihub.tv.ui.LiveGuideActivity
import com.wihub.tv.ui.MediaDetailActivity
import com.wihub.tv.ui.PosterCatalogAdapter
import com.wihub.tv.ui.RoundedOutline
import com.wihub.tv.ui.WiHubBaseActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.util.Locale

data class VodPlayRequest(
    val contentId: String,
    val mediaType: String,
    val title: String,
    val subtitle: String,
    val backdropUrl: String,
    val logoUrl: String = "",
    val streamUrl: String,
    val streamLabel: String = "",
    val candidateStreams: List<ResolvedStream> = emptyList(),
    val initialStreamIndex: Int = 0,
    val startPositionMs: Long,
    val seriesEpisodes: List<EpisodeItem> = emptyList(),
    val currentEpisodeIndex: Int = -1,
    val isTrailer: Boolean = false,
    val trailerMediaItem: MediaItemSummary? = null,
    val httpHeaders: Map<String, String> = emptyMap(),
    val isDubbedTrailer: Boolean = false,
    val streamsPreloaded: Boolean = false,
    val sourceManifestUrl: String = "",
    val originSurface: String = ""
)

@OptIn(UnstableApi::class)
class PlayerActivity : WiHubBaseActivity() {

    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val addonClient = AddonCatalogClient()
    private val transitionGuard = EpisodeTransitionGuard()
    private var activePlaybackSessionToken: Long = 0L
    private var vodFetchJob: Job? = null
    private var streamResolveJob: Job? = null
    private var creditsFetchJob: Job? = null
    private var subtitlesFetchJob: Job? = null
    private var activeCreditsStartMs: Long? = null
    private var currentSourceRetryCount: Int = 0
    private var currentSourceSeekRetried: Boolean = false
    private var currentVodActiveUrl: String = ""
    private var currentSourceFallbackRawUrl: String? = null
    private var currentSourceRetriedRawUrl: Boolean = false
    private var currentSourceRetriedAsHls: Boolean = false
    private var activeVodEffectiveMimeType: String? = null
    private var currentSourceAttemptStartMs: Long = 0L
    private var lastFailureWasDecoderError: Boolean = false
    private var currentLiveRetriedAsHls: Boolean = false
    private var deviceCaps: CodecCapabilitiesSnapshot? = null
    private lateinit var configStore: WiHubConfigStore
    private lateinit var iptvRepo: IptvRepository
    private lateinit var watchDb: WatchProgressDatabase

    private lateinit var playerView: PlayerView
    private lateinit var loadingSplashLayer: View
    private lateinit var loadingBackdrop: ImageView
    private lateinit var loadingPulseContainer: View
    private lateinit var loadingLogo: ImageView
    private lateinit var loadingTitle: TextView
    private lateinit var loadingQualityInfo: TextView
    private lateinit var loadingStatusLog: TextView

    private lateinit var spinner: ProgressBar
    private lateinit var errorOverlay: View
    private lateinit var errorDetail: TextView
    private lateinit var btnRetryStream: TextView
    private lateinit var btnNextOnError: TextView
    private lateinit var btnBackOnError: TextView

    private lateinit var camAlertOverlay: View
    private lateinit var btnCamContinue: TextView
    private lateinit var btnCamCancel: TextView

    private lateinit var audioSubsModalOverlay: View
    private lateinit var audioOptionsRecycler: RecyclerView
    private lateinit var subtitleOptionsRecycler: RecyclerView

    private lateinit var nextEpisodeCard: View
    private lateinit var nextEpThumb: ImageView
    private lateinit var nextEpHeader: TextView
    private lateinit var nextEpTitle: TextView
    private lateinit var nextEpCountdown: TextView
    private lateinit var btnNextEpPlay: TextView
    private lateinit var btnNextEpDismiss: TextView

    private lateinit var upNextOverlay: View
    private lateinit var upNextSubtitle: TextView
    private lateinit var upNextTitle: TextView
    private lateinit var upNextRecycler: RecyclerView
    private lateinit var btnUpNextReplay: TextView
    private lateinit var btnUpNextBack: TextView
    private lateinit var upNextAdapter: PosterCatalogAdapter

    private lateinit var osdOverlay: View
    private lateinit var osdChannelLogo: ImageView
    private lateinit var osdTitle: TextView
    private lateinit var osdSubtitle: TextView
    private lateinit var osdLiveBadge: View
    private lateinit var osdQualityBadge: TextView
    private lateinit var timelineRow: View
    private lateinit var timelineScrubContainer: View
    private lateinit var osdScrubThumb: View
    private lateinit var scrubPreviewTrack: View
    private lateinit var scrubPreviewBox: View
    private lateinit var scrubPreviewTime: TextView
    private lateinit var scrubPreviewDelta: TextView
    private lateinit var osdTimeCurrent: TextView
    private lateinit var osdTimeTotal: TextView
    private lateinit var osdProgress: ProgressBar

    private lateinit var vodControlsGroup: View
    private lateinit var liveControlsGroup: View
    private lateinit var btnOsdPlayPause: ImageButton
    private lateinit var btnTrailerWatchPersistent: TextView
    private lateinit var btnOsdAudioSubs: TextView
    private lateinit var btnOsdSwitchSource: TextView
    private lateinit var btnOsdPrev: ImageButton
    private lateinit var btnOsdNext: ImageButton
    private lateinit var btnOsdFav: ImageButton
    private lateinit var btnOsdGuide: TextView

    private var player: ExoPlayer? = null
    private var activePlayerListener: Player.Listener? = null
    private var playbackTracker: PlaybackTelemetryTracker? = null
    private var hasRevealedLiveChannel: Boolean = false
    private var isVodMode: Boolean = false
    private val isTrailerMode: Boolean
        get() = isVodMode && vodRequest?.isTrailer == true
    private var vodRequest: VodPlayRequest? = null
    private var vodStreams: List<ResolvedStream> = emptyList()
    private var currentVodStreamIndex: Int = 0
    private var activeResumePositionMs: Long = 0L
    private var pendingSeekMs: Long = 0L
    private var justAppliedResumeSeek: Boolean = false
    private var activeLogoUrl: String = ""
    private var externalSubtitles: List<ExternalSubtitle> = emptyList()
    private var selectedExternalSubtitle: ExternalSubtitle? = null
    private var camWarningAccepted: Boolean = false
    private val hasRevealedVideo: Boolean
        get() = transitionGuard.hasRevealedVideo
    private var pulseAnimator: AnimatorSet? = null

    private var isTimelineScrubbing: Boolean = false
    private var scrubOriginMs: Long = 0L
    private var scrubTargetMs: Long = 0L
    private var lastScrubKeyTimeMs: Long = 0L
    private var scrubRepeatStreak: Int = 0

    private var seriesEpisodes: List<EpisodeItem> = emptyList()
    private var currentEpisodeIndex: Int = -1
    private var nextEpisodeDismissed: Boolean = false
    private var nextEpisodeCardBoundId: String? = null
    private var lastSavedProgressTickMs: Long = 0L

    private var playlist: MutableList<LiveChannelWithNow> = mutableListOf()
    private var currentIndex: Int = 0
    private var currentLiveUrlIndex: Int = 0

    private val commitScrubRunnable = Runnable {
        if (isVodMode && isTimelineScrubbing) {
            applyLiveScrubSeek(endScrub = false)
        }
    }

    private val hideOsdRunnable = Runnable {
        if (timelineScrubContainer.hasFocus()) {
            // Keep OSD visible while user is focused on the timeline bar
            scheduleOsdHide()
            return@Runnable
        }
        osdOverlay.animate().alpha(0f).setDuration(240L).withEndAction {
            osdOverlay.visibility = View.GONE
            scrubPreviewBox.visibility = View.GONE
            if (isTrailerMode) {
                btnTrailerWatchPersistent.visibility = View.VISIBLE
                btnTrailerWatchPersistent.requestFocus()
            }
        }.start()
    }

    private val vodLoadTimeoutRunnable = Runnable {
        if (isVodMode && !hasRevealedVideo && camAlertOverlay.visibility != View.VISIBLE && vodStreams.isNotEmpty()) {
            tryNextVodSource("Tempo esgotado na fonte ${currentVodStreamIndex + 1}")
        }
    }

    private val liveLoadTimeoutRunnable = Runnable {
        if (!isVodMode && !hasRevealedLiveChannel && errorOverlay.visibility != View.VISIBLE && playlist.isNotEmpty()) {
            val ch = playlist.getOrNull(currentIndex)?.channel ?: return@Runnable
            val urls = ch.allStreamUrls()
            val curUrl = urls.getOrNull(currentLiveUrlIndex) ?: ch.streamUrl
            val isCustom = TelemetryReporter.isCustomPlaylistUrl(ch.sourcePlaylistUrl)
            TelemetryReporter.recordSourceHealth(
                kind = "iptv_channel",
                rawTargetHost = curUrl,
                ok = false,
                latencyMs = LIVE_LOAD_TIMEOUT_MS.toInt(),
                errorKind = "live_load_timeout",
                isUserCustomHost = isCustom
            )
            advanceLiveBackupOrShowError("Tempo esgotado ao carregar ${ch.name}")
        }
    }

    private val stallWatchdogRunnable = Runnable {
        val exo = player ?: return@Runnable
        if (exo.playbackState != Player.STATE_BUFFERING || !exo.playWhenReady) return@Runnable
        if (isVodMode && hasRevealedVideo) {
            playbackTracker?.metrics?.recordStallTimeout()
            vodStreams.getOrNull(currentVodStreamIndex)?.let { stalled ->
                val srvKey = ResolvedStream.extractServerKey(stalled.title, stalled.directHttpUrl)
                if (srvKey.isNotEmpty()) SessionHolder.recordServerFailure(srvKey, hardConfirmed = false)
                if (!isTrailerMode) {
                    TelemetryReporter.recordSourceHealth(
                        kind = "stream_mirror",
                        rawTargetHost = srvKey.ifEmpty { stalled.directHttpUrl.orEmpty() },
                        ok = false,
                        latencyMs = STALL_WATCHDOG_TIMEOUT_MS.toInt(),
                        errorKind = "stall_timeout"
                    )
                }
            }
            captureCurrentPositionForResume()
            tryNextVodSource("Travamento prolongado na fonte ${currentVodStreamIndex + 1}")
        } else if (!isVodMode && hasRevealedLiveChannel && playlist.isNotEmpty()) {
            playbackTracker?.metrics?.recordStallTimeout()
            val ch = playlist.getOrNull(currentIndex)?.channel ?: return@Runnable
            val urls = ch.allStreamUrls()
            val curUrl = urls.getOrNull(currentLiveUrlIndex) ?: ch.streamUrl
            val isCustom = TelemetryReporter.isCustomPlaylistUrl(ch.sourcePlaylistUrl)
            TelemetryReporter.recordSourceHealth(
                kind = "iptv_channel",
                rawTargetHost = curUrl,
                ok = false,
                latencyMs = STALL_WATCHDOG_TIMEOUT_MS.toInt(),
                errorKind = "stall_timeout",
                isUserCustomHost = isCustom
            )
            advanceLiveBackupOrShowError("Travamento prolongado em ${ch.name}")
        }
    }

    private fun armStallWatchdogIfNeeded() {
        val exo = player ?: return
        val revealed = if (isVodMode) hasRevealedVideo else hasRevealedLiveChannel
        if (revealed && exo.playbackState == Player.STATE_BUFFERING && exo.playWhenReady) {
            mainHandler.removeCallbacks(stallWatchdogRunnable)
            mainHandler.postDelayed(stallWatchdogRunnable, STALL_WATCHDOG_TIMEOUT_MS)
        } else {
            mainHandler.removeCallbacks(stallWatchdogRunnable)
        }
    }

    private fun cancelStallWatchdog() {
        mainHandler.removeCallbacks(stallWatchdogRunnable)
    }

    private fun cancelLiveLoadTimeout() {
        mainHandler.removeCallbacks(liveLoadTimeoutRunnable)
    }

    private fun startNewPlaybackTracker(metrics: PlaybackSessionMetrics) {
        flushPlaybackTracker()
        val tracker = PlaybackTelemetryTracker(metrics)
        playbackTracker = tracker
        player?.addAnalyticsListener(tracker)
    }

    private fun flushPlaybackTracker() {
        val tracker = playbackTracker ?: return
        val exo = player
        if (exo != null) {
            val dur = exo.duration
            if (dur > 0L && dur != C.TIME_UNSET) {
                tracker.metrics.durationMs = dur
            }
            exo.removeAnalyticsListener(tracker)
        }
        tracker.flushOnce()
        playbackTracker = null
    }

    private val vodProgressTicker = object : Runnable {
        override fun run() {
            if (isVodMode && hasRevealedVideo) {
                if (osdOverlay.visibility == View.VISIBLE || isTimelineScrubbing) {
                    updateVodOsdProgress()
                }
                val now = System.currentTimeMillis()
                if (now - lastSavedProgressTickMs >= 4_000L) {
                    lastSavedProgressTickMs = now
                    saveVodProgress()
                }
                val nearEnd = checkAndUpdateNextEpisodeSuggestion()
                mainHandler.postDelayed(this, if (nearEnd) 1_000L else 4_000L)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!BillingManager.ensureStreamingAccess(this, finishIfBlocked = true)) return
        setContentView(R.layout.activity_player)

        configStore = WiHubConfigStore(this)
        iptvRepo = IptvRepository(this)
        watchDb = WatchProgressDatabase.getInstance(this)

        isVodMode = intent.getBooleanExtra(EXTRA_IS_VOD, false)
        if (!isVodMode) {
            BillingManager.recordLiveTvSession(this)
        }
        val caps = DeviceCodecCapabilities.inspect(this).also { deviceCaps = it }
        if (isVodMode) {
            val req = SessionHolder.vodRequest
            if (req == null) {
                finish()
                return
            }
            vodRequest = req
            activeResumePositionMs = req.startPositionMs.coerceAtLeast(0L)
            activeLogoUrl = req.logoUrl
            seriesEpisodes = req.seriesEpisodes
            currentEpisodeIndex = req.currentEpisodeIndex
            val explicitChoice = req.initialStreamIndex > 0 && req.streamUrl.isNotBlank()
            val rules = RemoteRulesHolder.get()
            val directList = ResolvedStream.prioritizeStreams(
                streams = req.candidateStreams,
                preferredUrl = req.streamUrl.takeIf { explicitChoice },
                preferredTitleHint = req.streamLabel,
                failedServerKeys = SessionHolder.failedServersSnapshot(),
                supports4k = caps.supports4kVideo,
                supportsDts = caps.supportsDtsAudio,
                supportsTrueHd = caps.supportsTrueHdAudio,
                demotedStreamHosts = rules.demotedStreamHosts.toSet(),
                blockedStreamHosts = rules.blockedStreamHosts.toSet()
            )
            vodStreams = directList
            currentVodStreamIndex = if (explicitChoice) {
                directList.indexOfFirst { it.directHttpUrl == req.streamUrl }.coerceAtLeast(0)
            } else {
                0
            }
        } else {
            playlist = SessionHolder.channels.toMutableList()
            currentIndex = intent.getIntExtra(EXTRA_INDEX, 0).coerceIn(0, (playlist.size - 1).coerceAtLeast(0))
            if (playlist.isEmpty()) {
                finish()
                return
            }
        }

        bindViews()
    }

    override fun onStart() {
        super.onStart()
        val handoff = if (isTrailerMode) SessionHolder.takeHandoffTrailerPlayer() else null
        if (handoff != null && vodRequest != null) {
            adoptHandoffTrailerPlayer(handoff, vodRequest!!)
        } else {
            initPlayer()
            if (isVodMode) {
                val token = transitionGuard.onInitialLoadStarted()
                startVodSplashAndPlay(vodRequest!!, token)
            } else {
                playChannelAt(currentIndex)
            }
        }
    }

    override fun onPause() {
        cancelStallWatchdog()
        cancelLiveLoadTimeout()
        if (isVodMode && hasRevealedVideo) saveVodProgress()
        super.onPause()
    }

    override fun onStop() {
        vodFetchJob?.cancel()
        vodFetchJob = null
        streamResolveJob?.cancel()
        streamResolveJob = null
        creditsFetchJob?.cancel()
        creditsFetchJob = null
        subtitlesFetchJob?.cancel()
        subtitlesFetchJob = null
        cancelStallWatchdog()
        cancelLiveLoadTimeout()
        mainHandler.removeCallbacksAndMessages(null)
        stopLogoPulse()
        if (isVodMode && hasRevealedVideo) saveVodProgress()
        flushPlaybackTracker()
        releasePlayer()
        super.onStop()
    }

    override fun onDestroy() {
        flushPlaybackTracker()
        uiScope.cancel()
        if (isFinishing) {
            SessionHolder.handoffTrailerPlayer?.release()
            SessionHolder.handoffTrailerPlayer = null
            if (SessionHolder.vodRequest === vodRequest) {
                SessionHolder.vodRequest = null
            }
            if (!isVodMode) {
                SessionHolder.channels = emptyList()
            }
        }
        super.onDestroy()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (audioSubsModalOverlay.visibility == View.VISIBLE) {
                if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                    closeAudioSubsModal()
                    return true
                }
                if (FocusAnimator.trapFocusInside(findViewById(R.id.audioSubsModalCard), currentFocus, event)) {
                    return true
                }
            } else if (camAlertOverlay.visibility == View.VISIBLE) {
                if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                    finish()
                    return true
                }
                if (FocusAnimator.trapFocusInside(findViewById(R.id.camAlertCard), currentFocus, event)) {
                    return true
                }
            } else if (errorOverlay.visibility == View.VISIBLE) {
                if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                    finish()
                    return true
                }
                if (FocusAnimator.trapFocusInside(findViewById(R.id.errorModalCard), currentFocus, event)) {
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (audioSubsModalOverlay.visibility == View.VISIBLE) {
            if (keyCode == KeyEvent.KEYCODE_BACK) {
                closeAudioSubsModal()
                return true
            }
            return super.onKeyDown(keyCode, event)
        }
        if (camAlertOverlay.visibility == View.VISIBLE) {
            if (keyCode == KeyEvent.KEYCODE_BACK) {
                finish()
                return true
            }
            return super.onKeyDown(keyCode, event)
        }

        if (isVodMode) {
            if (upNextOverlay.visibility == View.VISIBLE) {
                if (keyCode == KeyEvent.KEYCODE_BACK) {
                    finish()
                    return true
                }
                return super.onKeyDown(keyCode, event)
            }
            if (nextEpisodeCard.visibility == View.VISIBLE) {
                if (keyCode == KeyEvent.KEYCODE_BACK) {
                    dismissNextEpisodeCard()
                    return true
                }
                return super.onKeyDown(keyCode, event)
            }
            if (keyCode == KeyEvent.KEYCODE_BACK) {
                if (osdOverlay.visibility == View.VISIBLE && hasRevealedVideo && errorOverlay.visibility != View.VISIBLE) {
                    if (isTimelineScrubbing) applyLiveScrubSeek(endScrub = true)
                    hideOsdNow()
                    return true
                }
                return super.onKeyDown(keyCode, event)
            }
            if (!hasRevealedVideo) return super.onKeyDown(keyCode, event)

            val osdVisible = osdOverlay.visibility == View.VISIBLE
            val timelineFocused = osdVisible && timelineScrubContainer.hasFocus()

            if (timelineFocused) {
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        stepTimelineScrub(direction = +1)
                        scheduleOsdHide()
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        stepTimelineScrub(direction = -1)
                        scheduleOsdHide()
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                        if (isTimelineScrubbing) {
                            applyLiveScrubSeek(endScrub = true)
                        } else {
                            togglePlayPause()
                        }
                        scheduleOsdHide()
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        if (isTimelineScrubbing) applyLiveScrubSeek(endScrub = true)
                        btnOsdPlayPause.requestFocus()
                        scheduleOsdHide()
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_UP -> {
                        if (isTrailerMode) {
                            if (isTimelineScrubbing) applyLiveScrubSeek(endScrub = true)
                            btnTrailerWatchPersistent.requestFocus()
                            scheduleOsdHide()
                        }
                        return true
                    }
                }
            }

            // Persistent "Assistir" button above the player in Fullscreen Trailer Mode:
            // OK immediately launches the full movie/series; DOWN reveals player HUD below it!
            if (isTrailerMode && btnTrailerWatchPersistent.hasFocus()) {
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        if (!osdVisible) {
                            showOsd(focusButtons = false)
                        }
                        timelineScrubContainer.requestFocus()
                        scheduleOsdHide()
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        if (!osdVisible) showOsd(focusButtons = false)
                        timelineScrubContainer.requestFocus()
                        stepTimelineScrub(direction = +1)
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        if (!osdVisible) showOsd(focusButtons = false)
                        timelineScrubContainer.requestFocus()
                        stepTimelineScrub(direction = -1)
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_UP -> return true
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                        return super.onKeyDown(keyCode, event)
                    }
                    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                        togglePlayPause()
                        showOsd(focusButtons = false)
                        return true
                    }
                }
            }

            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (!osdVisible) {
                        showOsd(focusButtons = false)
                        timelineScrubContainer.requestFocus()
                        stepTimelineScrub(direction = +1)
                        return true
                    }
                }
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (!osdVisible) {
                        showOsd(focusButtons = false)
                        timelineScrubContainer.requestFocus()
                        stepTimelineScrub(direction = -1)
                        return true
                    }
                }
                KeyEvent.KEYCODE_DPAD_UP -> {
                    if (!osdVisible) {
                        showOsd(focusButtons = false)
                        timelineScrubContainer.requestFocus()
                        return true
                    }
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (!osdVisible) {
                        showOsd(focusButtons = true)
                        return true
                    }
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                    if (!osdVisible && errorOverlay.visibility != View.VISIBLE) {
                        togglePlayPause()
                        showOsd(focusButtons = true)
                        return true
                    }
                }
            }
            if (osdVisible) scheduleOsdHide()
            return super.onKeyDown(keyCode, event)
        }

        // Live TV controls
        when (keyCode) {
            KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_DPAD_UP -> {
                if (errorOverlay.visibility != View.VISIBLE) {
                    stepChannel(+1)
                    return true
                }
            }
            KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (errorOverlay.visibility != View.VISIBLE) {
                    stepChannel(-1)
                    return true
                }
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                if (osdOverlay.visibility != View.VISIBLE && errorOverlay.visibility != View.VISIBLE) {
                    showOsd(focusButtons = true)
                    return true
                }
            }
            KeyEvent.KEYCODE_BACK -> {
                if (osdOverlay.visibility == View.VISIBLE && errorOverlay.visibility != View.VISIBLE) {
                    hideOsdNow()
                    return true
                }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun bindViews() {
        playerView = findViewById(R.id.playerView)
        playerView.subtitleView?.setStyle(
            CaptionStyleCompat(
                Color.parseColor("#F7F5EA"),
                Color.TRANSPARENT,
                Color.TRANSPARENT,
                CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW,
                Color.parseColor("#CC000000"),
                null
            )
        )

        loadingSplashLayer = findViewById(R.id.loadingSplashLayer)
        loadingBackdrop = findViewById(R.id.loadingBackdrop)
        loadingPulseContainer = findViewById(R.id.loadingPulseContainer)
        loadingLogo = findViewById(R.id.loadingLogo)
        loadingTitle = findViewById(R.id.loadingTitle)
        loadingQualityInfo = findViewById(R.id.loadingQualityInfo)
        loadingStatusLog = findViewById(R.id.loadingStatusLog)

        spinner = findViewById(R.id.bufferingSpinner)
        errorOverlay = findViewById(R.id.errorOverlay)
        errorDetail = findViewById(R.id.errorDetail)
        btnRetryStream = findViewById(R.id.btnRetryStream)
        btnNextOnError = findViewById(R.id.btnNextOnError)
        btnBackOnError = findViewById(R.id.btnBackOnError)

        camAlertOverlay = findViewById(R.id.camAlertOverlay)
        btnCamContinue = findViewById(R.id.btnCamContinue)
        btnCamCancel = findViewById(R.id.btnCamCancel)

        audioSubsModalOverlay = findViewById(R.id.audioSubsModalOverlay)
        audioOptionsRecycler = findViewById(R.id.audioOptionsRecycler)
        subtitleOptionsRecycler = findViewById(R.id.subtitleOptionsRecycler)
        audioOptionsRecycler.layoutManager = LinearLayoutManager(this)
        subtitleOptionsRecycler.layoutManager = LinearLayoutManager(this)

        nextEpisodeCard = findViewById(R.id.nextEpisodeCard)
        nextEpThumb = findViewById(R.id.nextEpThumb)
        nextEpHeader = findViewById(R.id.nextEpHeader)
        nextEpTitle = findViewById(R.id.nextEpTitle)
        nextEpCountdown = findViewById(R.id.nextEpCountdown)
        btnNextEpPlay = findViewById(R.id.btnNextEpPlay)
        btnNextEpDismiss = findViewById(R.id.btnNextEpDismiss)
        RoundedOutline.apply(nextEpThumb, 8f)
        btnNextEpPlay.setOnClickListener { playNextEpisode(fromEnded = false) }
        btnNextEpDismiss.setOnClickListener { dismissNextEpisodeCard() }

        upNextOverlay = findViewById(R.id.upNextOverlay)
        upNextSubtitle = findViewById(R.id.upNextSubtitle)
        upNextTitle = findViewById(R.id.upNextTitle)
        upNextRecycler = findViewById(R.id.upNextRecycler)
        btnUpNextReplay = findViewById(R.id.btnUpNextReplay)
        btnUpNextBack = findViewById(R.id.btnUpNextBack)
        upNextAdapter = PosterCatalogAdapter(
            onClick = { summary ->
                MediaDetailActivity.launch(this, summary)
                finish()
            }
        )
        upNextRecycler.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        upNextRecycler.adapter = upNextAdapter
        btnUpNextReplay.setOnClickListener {
            upNextOverlay.visibility = View.GONE
            activeResumePositionMs = 0L
            pendingSeekMs = 0L
            player?.apply {
                seekTo(0L)
                playWhenReady = true
            }
            mainHandler.removeCallbacks(vodProgressTicker)
            mainHandler.postDelayed(vodProgressTicker, 4_000L)
            showOsd(focusButtons = false)
        }
        btnUpNextBack.setOnClickListener { finish() }

        osdOverlay = findViewById(R.id.osdOverlay)
        osdChannelLogo = findViewById(R.id.osdChannelLogo)
        osdTitle = findViewById(R.id.osdTitle)
        osdSubtitle = findViewById(R.id.osdSubtitle)
        osdLiveBadge = findViewById(R.id.osdLiveBadge)
        osdQualityBadge = findViewById(R.id.osdQualityBadge)
        timelineRow = findViewById(R.id.timelineRow)
        timelineScrubContainer = findViewById(R.id.timelineScrubContainer)
        osdScrubThumb = findViewById(R.id.osdScrubThumb)
        scrubPreviewTrack = findViewById(R.id.scrubPreviewTrack)
        scrubPreviewBox = findViewById(R.id.scrubPreviewBox)
        scrubPreviewTime = findViewById(R.id.scrubPreviewTime)
        scrubPreviewDelta = findViewById(R.id.scrubPreviewDelta)
        osdTimeCurrent = findViewById(R.id.osdTimeCurrent)
        osdTimeTotal = findViewById(R.id.osdTimeTotal)
        osdProgress = findViewById(R.id.osdProgress)

        timelineScrubContainer.setOnFocusChangeListener { _, hasFocus ->
            val density = resources.displayMetrics.density
            val lp = osdProgress.layoutParams
            lp.height = ((if (hasFocus) 7f else 4f) * density).toInt()
            osdProgress.layoutParams = lp
            osdScrubThumb.visibility = if (hasFocus && isVodMode) View.VISIBLE else View.INVISIBLE
            if (hasFocus && isVodMode) {
                val curPos = player?.currentPosition?.coerceAtLeast(0L) ?: 0L
                if (!isTimelineScrubbing) {
                    scrubOriginMs = curPos
                    scrubTargetMs = curPos
                }
                positionTimelineThumbAndPreview(scrubTargetMs, showPreview = true)
                scheduleOsdHide()
            } else {
                if (isTimelineScrubbing) applyLiveScrubSeek(endScrub = true)
                scrubPreviewBox.visibility = View.GONE
            }
        }
        timelineScrubContainer.setOnClickListener {
            if (isTimelineScrubbing) {
                applyLiveScrubSeek(endScrub = true)
            } else {
                togglePlayPause()
            }
            scheduleOsdHide()
        }

        vodControlsGroup = findViewById(R.id.vodControlsGroup)
        liveControlsGroup = findViewById(R.id.liveControlsGroup)
        btnOsdPlayPause = findViewById(R.id.btnOsdPlayPause)
        btnTrailerWatchPersistent = findViewById(R.id.btnTrailerWatchPersistent)
        btnOsdAudioSubs = findViewById(R.id.btnOsdAudioSubs)
        btnOsdSwitchSource = findViewById(R.id.btnOsdSwitchSource)
        btnOsdPrev = findViewById(R.id.btnOsdPrev)
        btnOsdNext = findViewById(R.id.btnOsdNext)
        btnOsdFav = findViewById(R.id.btnOsdFav)
        btnOsdGuide = findViewById(R.id.btnOsdGuide)

        listOf(
            btnOsdPlayPause, btnTrailerWatchPersistent, btnOsdAudioSubs, btnOsdSwitchSource,
            btnOsdPrev, btnOsdNext, btnOsdFav, btnOsdGuide,
            btnRetryStream, btnNextOnError, btnBackOnError, btnCamContinue, btnCamCancel,
            btnNextEpPlay, btnNextEpDismiss, btnUpNextReplay, btnUpNextBack
        ).forEach {
            FocusAnimator.attach(it, 1.06f)
        }
        btnTrailerWatchPersistent.setOnClickListener { switchFromTrailerToFullContent() }

        btnBackOnError.setOnClickListener { finish() }
        btnCamCancel.setOnClickListener { finish() }
        btnCamContinue.setOnClickListener {
            camWarningAccepted = true
            camAlertOverlay.visibility = View.GONE
            showLoadingSplash()
            playCurrentVodStream(transitionGuard.sessionToken)
        }

        if (isVodMode) {
            vodControlsGroup.visibility = View.VISIBLE
            liveControlsGroup.visibility = View.GONE
            osdLiveBadge.visibility = View.GONE
            osdChannelLogo.visibility = View.GONE
            timelineScrubContainer.isFocusable = true
            if (isTrailerMode) {
                btnTrailerWatchPersistent.visibility = View.VISIBLE
                btnOsdAudioSubs.visibility = View.GONE
                btnOsdSwitchSource.visibility = View.GONE
            } else {
                btnTrailerWatchPersistent.visibility = View.GONE
                btnOsdAudioSubs.visibility = View.VISIBLE
            }
            btnOsdSwitchSource.visibility = if (vodStreams.size > 1) View.VISIBLE else View.GONE

            btnOsdPlayPause.setOnClickListener {
                togglePlayPause()
                scheduleOsdHide()
            }
            btnOsdAudioSubs.setOnClickListener { openAudioSubsModal() }
            btnOsdSwitchSource.setOnClickListener {
                if (vodStreams.size > 1) {
                    captureCurrentPositionForResume()
                    val nextIdx = (currentVodStreamIndex + 1) % vodStreams.size
                    currentVodStreamIndex = nextIdx
                    transitionGuard.onSourceSwitching()
                    showLoadingSplash()
                    loadingStatusLog.text = "Alternando para fonte ${nextIdx + 1}/${vodStreams.size} mantendo o tempo (${formatDuration(activeResumePositionMs)})..."
                    playCurrentVodStream(transitionGuard.sessionToken)
                }
            }
            btnRetryStream.setOnClickListener {
                currentVodStreamIndex = 0
                camWarningAccepted = false
                vodStreams = emptyList()
                vodRequest?.let { req ->
                    val token = transitionGuard.onInitialLoadStarted()
                    startVodSplashAndPlay(req, token)
                }
            }
            btnNextOnError.visibility = View.GONE
        } else {
            vodControlsGroup.visibility = View.GONE
            liveControlsGroup.visibility = View.VISIBLE
            osdLiveBadge.visibility = View.VISIBLE
            osdChannelLogo.visibility = View.VISIBLE
            timelineScrubContainer.isFocusable = false
            btnOsdAudioSubs.visibility = View.GONE
            btnOsdSwitchSource.visibility = View.GONE
            playerView.alpha = 1f

            btnOsdPrev.setOnClickListener { stepChannel(-1) }
            btnOsdNext.setOnClickListener { stepChannel(+1) }
            btnOsdFav.setOnClickListener { toggleCurrentFavorite() }
            btnOsdGuide.setOnClickListener {
                startActivity(Intent(this, LiveGuideActivity::class.java))
                finish()
            }
            btnRetryStream.setOnClickListener { playChannelAt(currentIndex) }
            btnNextOnError.text = "Próximo canal"
            btnNextOnError.setOnClickListener { stepChannel(+1) }
        }
    }

    private fun createPlaybackDataSourceFactory(
        extraHeaders: Map<String, String> = emptyMap(),
        isTrailer: Boolean = false
    ): DataSource.Factory {
        if (isTrailer) {
            return TrailerCache.createDataSourceFactory(
                context = applicationContext,
                userAgent = STREAM_USER_AGENT,
                headers = extraHeaders,
                connectTimeoutMs = 10_000,
                readTimeoutMs = 14_000
            )
        }
        return OkHttpStreamDataSource.Factory(
            callFactory = NetworkModule.playbackClient,
            userAgent = STREAM_USER_AGENT
        ).apply {
            if (extraHeaders.isNotEmpty()) setDefaultRequestProperties(extraHeaders)
        }
    }

    private fun initPlayer() {
        if (player != null) return

        val appCtx = applicationContext
        val caps = deviceCaps ?: DeviceCodecCapabilities.inspect(appCtx).also { deviceCaps = it }
        val isLowRam = caps.isLowRam

        val targetBytes = when {
            isTrailerMode -> 8 * 1024 * 1024
            isLowRam -> 24 * 1024 * 1024
            else -> 48 * 1024 * 1024
        }

        val bufPolicy = StreamProbeUtils.computeBufferPolicy(isTrailer = isTrailerMode, isLowRam = isLowRam)
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                bufPolicy.minBufferMs,
                bufPolicy.maxBufferMs,
                bufPolicy.bufferForPlaybackMs,
                bufPolicy.bufferForPlaybackAfterRebufferMs
            )
            .setTargetBufferBytes(targetBytes)
            .setBackBuffer(if (isTrailerMode) 0 else 5_000, false)
            .build()

        val extraHeaders = vodRequest?.httpHeaders.orEmpty()
        val dataSourceFactory = createPlaybackDataSourceFactory(
            extraHeaders = extraHeaders,
            isTrailer = isTrailerMode
        )

        // Never force heavy software video decoding on 1 GB low-RAM TVs (avoids ANR/LMK).
        val renderersFactory = DefaultRenderersFactory(appCtx)
            .setEnableDecoderFallback(!isLowRam)

        val trackSelector = DefaultTrackSelector(appCtx)
        val paramsBuilder = trackSelector.buildUponParameters()
            .setPreferredAudioLanguages("pt-BR", "pt", "por", "pob", "und")
            .setPreferredTextLanguages("pt-BR", "pt", "por", "pob")
        if (!caps.supports4kVideo || isLowRam) {
            val maxW = caps.maxVideoWidth.coerceIn(1280, 1920)
            val maxH = caps.maxVideoHeight.coerceIn(720, 1088)
            paramsBuilder
                .setMaxVideoSize(maxW, maxH)
                .setMaxVideoBitrate(if (isLowRam) 12_000_000 else 16_000_000)
                .setViewportSizeToPhysicalDisplaySize(appCtx, true)
                .setAllowVideoMixedMimeTypeAdaptiveness(false)
                .setAllowVideoNonSeamlessAdaptiveness(false)
        }
        trackSelector.parameters = paramsBuilder.build()

        val exo = ExoPlayer.Builder(appCtx, renderersFactory)
            .setTrackSelector(trackSelector)
            .setLoadControl(loadControl)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
            .build()

        attachPlayerListener(exo)
        playbackTracker?.let { exo.addAnalyticsListener(it) }
        player = exo
        playerView.player = exo
    }

    /**
     * Instantly adopts a LIVE, already-playing ExoPlayer handed off from an inline poster card
     * so fullscreen trailer opens on frame 0 with ZERO splash, ZERO reload, and ZERO buffering!
     */
    private fun adoptHandoffTrailerPlayer(handoff: ExoPlayer, req: VodPlayRequest) {
        // Respect device hardware/RAM limits on low-RAM or non-4K TVs while lifting preview cap on 4K TVs
        val caps = deviceCaps ?: DeviceCodecCapabilities.inspect(applicationContext).also { deviceCaps = it }
        val paramsBuilder = handoff.trackSelectionParameters.buildUpon()
        if (!caps.supports4kVideo || caps.isLowRam) {
            val maxW = caps.maxVideoWidth.coerceIn(1280, 1920)
            val maxH = caps.maxVideoHeight.coerceIn(720, 1088)
            paramsBuilder
                .setMaxVideoSize(maxW, maxH)
                .setMaxVideoBitrate(if (caps.isLowRam) 12_000_000 else 16_000_000)
        } else {
            paramsBuilder
                .clearVideoSizeConstraints()
                .setMaxVideoBitrate(Int.MAX_VALUE)
        }
        handoff.trackSelectionParameters = paramsBuilder.build()

        player = handoff
        attachPlayerListener(handoff)
        playbackTracker?.let { handoff.addAnalyticsListener(it) }
        playerView.player = handoff

        loadingSplashLayer.visibility = View.GONE
        spinner.visibility = View.GONE
        errorOverlay.visibility = View.GONE
        camAlertOverlay.visibility = View.GONE
        osdOverlay.visibility = View.GONE
        playerView.alpha = 1f
        val handoffToken = transitionGuard.onInitialLoadStarted()
        activePlaybackSessionToken = handoffToken
        transitionGuard.onVideoRevealed(handoffToken)

        osdTitle.text = req.title
        osdSubtitle.text = req.subtitle
        osdQualityBadge.text = if (req.isDubbedTrailer) "TRAILER DUBLADO" else "TRAILER"
        osdQualityBadge.visibility = View.VISIBLE
        btnOsdSwitchSource.visibility = View.GONE
        btnOsdAudioSubs.visibility = View.GONE

        btnTrailerWatchPersistent.visibility = View.VISIBLE
        btnTrailerWatchPersistent.post { btnTrailerWatchPersistent.requestFocus() }

        handoff.volume = 1f
        handoff.playWhenReady = true
        btnOsdPlayPause.setImageResource(
            if (handoff.isPlaying) R.drawable.ic_player_pause else R.drawable.ic_player_play
        )
        updateVodOsdProgress()
        mainHandler.removeCallbacks(vodProgressTicker)
        mainHandler.postDelayed(vodProgressTicker, 1_000L)
    }

    private fun attachPlayerListener(exo: ExoPlayer) {
        activePlayerListener?.let { exo.removeListener(it) }
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() {
                if (isVodMode && !hasRevealedVideo && pendingSeekMs == 0L &&
                    transitionGuard.isCurrentSession(activePlaybackSessionToken)
                ) {
                    revealVideoAfterLoad(activePlaybackSessionToken)
                } else if (!isVodMode && !hasRevealedLiveChannel) {
                    hasRevealedLiveChannel = true
                    cancelLiveLoadTimeout()
                    cancelStallWatchdog()
                    playlist.getOrNull(currentIndex)?.channel?.let { ch ->
                        val curUrl = ch.allStreamUrls().getOrNull(currentLiveUrlIndex) ?: ch.streamUrl
                        TelemetryReporter.recordSourceHealth(
                            kind = "iptv_channel",
                            rawTargetHost = curUrl,
                            ok = true,
                            isUserCustomHost = TelemetryReporter.isCustomPlaylistUrl(ch.sourcePlaylistUrl)
                        )
                    }
                }
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!playWhenReady) {
                    cancelStallWatchdog()
                } else {
                    armStallWatchdogIfNeeded()
                }
            }

            override fun onPlaybackStateChanged(state: Int) {
                playbackTracker?.metrics?.onPlaybackStateChanged(state, exo.playWhenReady)
                if (isVodMode) {
                    if (state == Player.STATE_READY) {
                        cancelStallWatchdog()
                        if (!transitionGuard.isCurrentSession(activePlaybackSessionToken)) {
                            return
                        }
                        // Safe resume seek: ONLY seek AFTER stream headers/duration are ready,
                        // AND renew the load timeout so seeking to minute 35+ NEVER times out!
                        if (pendingSeekMs > 3_000L) {
                            val target = pendingSeekMs
                            pendingSeekMs = 0L
                            val dur = exo.duration
                            val canSeek = exo.isCurrentMediaItemSeekable &&
                                (dur == C.TIME_UNSET || dur <= 0L || target < dur - 2_000L)
                            if (canSeek) {
                                justAppliedResumeSeek = true
                                playbackTracker?.metrics?.markUserSeek()
                                loadingStatusLog.text = "Retomando em ${formatDuration(target)}..."
                                mainHandler.removeCallbacks(vodLoadTimeoutRunnable)
                                mainHandler.postDelayed(vodLoadTimeoutRunnable, 20_000L)
                                exo.seekTo(target)
                                return
                            }
                        }
                        justAppliedResumeSeek = false
                        vodStreams.getOrNull(currentVodStreamIndex)?.let { active ->
                            val srvKey = ResolvedStream.extractServerKey(active.title, active.directHttpUrl)
                            if (srvKey.isNotEmpty()) SessionHolder.clearServerFailure(srvKey)
                        }
                        if (!hasRevealedVideo) {
                            revealVideoAfterLoad(activePlaybackSessionToken)
                        }
                        spinner.visibility = View.GONE
                        errorOverlay.visibility = View.GONE
                        updateVodOsdProgress()
                    } else if (state == Player.STATE_BUFFERING) {
                        spinner.visibility = if (hasRevealedVideo) View.VISIBLE else View.GONE
                        armStallWatchdogIfNeeded()
                    } else if (state == Player.STATE_ENDED) {
                        cancelStallWatchdog()
                        spinner.visibility = View.GONE
                        if (isTrailerMode) {
                            showOsd(focusButtons = false)
                            mainHandler.removeCallbacks(hideOsdRunnable)
                            btnTrailerWatchPersistent.visibility = View.VISIBLE
                            btnTrailerWatchPersistent.requestFocus()
                        } else {
                            if (!transitionGuard.shouldHandlePlayerEnded()) {
                                Log.d(TAG, "Ignorando STATE_ENDED durante transição/antes do reveal (token=${transitionGuard.sessionToken})")
                                return
                            }
                            playbackTracker?.metrics?.completed = true
                            saveVodProgress(forceCompleted = true)
                            if (getNextEpisode() != null) {
                                playNextEpisode(fromEnded = true)
                            } else {
                                flushPlaybackTracker()
                                showUpNextRecommendations()
                            }
                        }
                    } else {
                        cancelStallWatchdog()
                    }
                } else {
                    spinner.visibility = if (state == Player.STATE_BUFFERING) View.VISIBLE else View.GONE
                    if (state == Player.STATE_READY) {
                        cancelLiveLoadTimeout()
                        cancelStallWatchdog()
                        errorOverlay.visibility = View.GONE
                    } else if (state == Player.STATE_BUFFERING) {
                        armStallWatchdogIfNeeded()
                    } else {
                        cancelStallWatchdog()
                    }
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                btnOsdPlayPause.setImageResource(
                    if (isPlaying) R.drawable.ic_player_pause else R.drawable.ic_player_play
                )
            }

            override fun onPlayerError(error: PlaybackException) {
                spinner.visibility = View.GONE
                val modeTag = if (isVodMode) "VOD" else "LIVE"
                val activeIdx = if (isVodMode) currentVodStreamIndex else currentIndex
                Log.e(TAG, "PlaybackException mode=$modeTag idx=$activeIdx code=${error.errorCodeName}(${error.errorCode}) msg=${error.message}", error)

                if (isVodMode) {
                    if (transitionGuard.shouldIgnoreLateError(vodStreams.isEmpty())) {
                        Log.w(TAG, "Ignorando onPlayerError tardio durante transição/resolução (${error.errorCodeName})")
                        return
                    }
                    val errorSessionToken = transitionGuard.sessionToken
                    if (isTrailerMode && isHttpAuthError(error)) {
                        val failedUrl = vodStreams.getOrNull(currentVodStreamIndex)?.directHttpUrl.orEmpty()
                        TrailerCache.evictUrl(failedUrl)
                        vodRequest?.trailerMediaItem?.id?.let { TrailerRepository.invalidate(it) }
                    }
                    if (justAppliedResumeSeek) {
                        justAppliedResumeSeek = false
                        if (!currentSourceSeekRetried) {
                            // Transient hiccup during resume seek -> retry this SAME healthy source once!
                            currentSourceSeekRetried = true
                            loadingStatusLog.text = "Oscilação ao retomar tempo · tentando novamente..."
                            mainHandler.postDelayed({
                                if (transitionGuard.isCurrentSession(errorSessionToken)) {
                                    playCurrentVodStream(errorSessionToken)
                                }
                            }, 900L)
                            return
                        }
                        // Server genuinely rejected Range seek -> try next source preserving resume position,
                        // or fall back to playing this working source from 0 if no others remain.
                        if (currentVodStreamIndex + 1 < vodStreams.size) {
                            tryNextVodSource("Fonte ${currentVodStreamIndex + 1} não suportou retomar tempo")
                        } else {
                            activeResumePositionMs = 0L
                            pendingSeekMs = 0L
                            loadingStatusLog.text = "Este servidor não suporta retomar tempo · iniciando do começo..."
                            playCurrentVodStream(errorSessionToken)
                        }
                        return
                    }

                    // 1) Fallback finalUrl -> rawUrl when redirect/single-use token returned 401/403/404/410
                    val fallbackRaw = currentSourceFallbackRawUrl
                    if (fallbackRaw != null && !currentSourceRetriedRawUrl && isHttpNotFoundOrAuthError(error)) {
                        currentSourceRetriedRawUrl = true
                        Log.w(TAG, "Redirect finalUrl falhou (${error.errorCodeName}); tentando rawUrl direto")
                        captureCurrentPositionForResume()
                        startVodMediaDirect(fallbackRaw, activeVodEffectiveMimeType, currentEffectiveVodHeaders(), errorSessionToken)
                        return
                    }

                    // 2) Fallback Progressive -> HLS when opaque proxy URL fails container detection
                    if (isParsingContainerUnsupported(error) &&
                        activeVodEffectiveMimeType == null &&
                        !currentSourceRetriedAsHls &&
                        currentVodActiveUrl.isNotBlank()
                    ) {
                        currentSourceRetriedAsHls = true
                        Log.w(TAG, "Container não reconhecido; retentando fonte como HLS")
                        captureCurrentPositionForResume()
                        startVodMediaDirect(currentVodActiveUrl, MimeTypes.APPLICATION_M3U8, currentEffectiveVodHeaders(), errorSessionToken)
                        return
                    }

                    // 3) Transient network/overload hiccup -> retry same source once before skipping!
                    val isTransientNetwork = error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                        error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
                        error.errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED ||
                        error.errorCode == PlaybackException.ERROR_CODE_TIMEOUT
                    if (isTransientNetwork && currentSourceRetryCount == 0) {
                        currentSourceRetryCount = 1
                        captureCurrentPositionForResume()
                        loadingStatusLog.text = "Fonte ${currentVodStreamIndex + 1} oscilou · reconectando..."
                        mainHandler.removeCallbacks(vodLoadTimeoutRunnable)
                        mainHandler.postDelayed({
                            if (transitionGuard.isCurrentSession(errorSessionToken)) {
                                playCurrentVodStream(errorSessionToken)
                            }
                        }, 1_200L)
                        return
                    }

                    captureCurrentPositionForResume()
                    val decoderErr = isDecoderError(error)
                    val attemptElapsedMs = if (currentSourceAttemptStartMs > 0L) {
                        (SystemClock.elapsedRealtime() - currentSourceAttemptStartMs).coerceIn(0L, 180_000L).toInt()
                    } else null
                    val failedStreamObj = vodStreams.getOrNull(currentVodStreamIndex)
                    val failedSrvKey = failedStreamObj?.let {
                        ResolvedStream.extractServerKey(it.title, it.directHttpUrl)
                    }.orEmpty()
                    if (!decoderErr) {
                        lastFailureWasDecoderError = false
                        if (failedStreamObj != null) {
                            if (failedSrvKey.isNotEmpty()) {
                                SessionHolder.recordServerFailure(failedSrvKey, hardConfirmed = false)
                            }
                            if (!isTrailerMode) {
                                TelemetryReporter.recordSourceHealth(
                                    kind = "stream_mirror",
                                    rawTargetHost = failedSrvKey.ifEmpty { failedStreamObj.directHttpUrl.orEmpty() },
                                    ok = false,
                                    latencyMs = attemptElapsedMs,
                                    errorKind = error.errorCodeName
                                )
                            }
                        }
                    } else {
                        lastFailureWasDecoderError = true
                        Log.e(TAG, "Erro fatal de decoder (${error.errorCodeName}); recriando ExoPlayer", error)
                        playbackTracker?.metrics?.decoderError = true
                        if (!isTrailerMode) {
                            playbackTracker?.recordDecoderFailureDetail(
                                errorCode = error.errorCodeName,
                                rawMirrorHost = failedSrvKey.ifEmpty { currentVodActiveUrl }
                            )
                        }
                        releasePlayer()
                        initPlayer()
                    }
                    tryNextVodSource(
                        "Erro na fonte ${currentVodStreamIndex + 1} (${error.errorCodeName})",
                        skipIncompatible4k = decoderErr,
                        lastErrorCode = error.errorCodeName
                    )
                } else {
                    cancelLiveLoadTimeout()
                    cancelStallWatchdog()
                    val ch = playlist[currentIndex].channel
                    val urls = ch.allStreamUrls()
                    val decoderErr = isDecoderError(error)
                    if (decoderErr) {
                        Log.e(TAG, "Live TV erro de decoder (${error.errorCodeName}); recriando ExoPlayer", error)
                        playbackTracker?.metrics?.decoderError = true
                        releasePlayer()
                        initPlayer()
                    }
                    val activeLiveUrl = urls.getOrNull(currentLiveUrlIndex) ?: ch.streamUrl
                    val isCustomLive = TelemetryReporter.isCustomPlaylistUrl(ch.sourcePlaylistUrl)
                    TelemetryReporter.recordSourceHealth(
                        kind = "iptv_channel",
                        rawTargetHost = activeLiveUrl,
                        ok = false,
                        errorKind = error.errorCodeName,
                        isUserCustomHost = isCustomLive
                    )
                    if (isParsingContainerUnsupported(error) && !currentLiveRetriedAsHls && activeLiveUrl.isNotBlank()) {
                        currentLiveRetriedAsHls = true
                        Log.w(TAG, "Live TV container não reconhecido; retentando ${ch.name} como HLS")
                        spinner.visibility = View.VISIBLE
                        playbackTracker?.metrics?.markPlayerPrepareStart(activeLiveUrl, customHost = isCustomLive)
                        mainHandler.postDelayed(liveLoadTimeoutRunnable, LIVE_LOAD_TIMEOUT_MS)
                        player?.apply {
                            stop()
                            clearMediaItems()
                            setMediaSource(buildLiveMediaSource(activeLiveUrl, ch.headersForUrl(activeLiveUrl), forcedMimeType = MimeTypes.APPLICATION_M3U8))
                            prepare()
                            playWhenReady = true
                        }
                        return
                    }
                    advanceLiveBackupOrShowError(
                        reason = "Não foi possível reproduzir ${ch.name} (${error.errorCodeName}).",
                        errorCode = error.errorCodeName,
                        isDecoder = decoderErr
                    )
                }
            }
        }
        activePlayerListener = listener
        exo.addListener(listener)
    }

    private fun isHttpAuthError(error: PlaybackException): Boolean {
        var cause: Throwable? = error.cause
        while (cause != null) {
            if (cause is HttpDataSource.InvalidResponseCodeException &&
                (cause.responseCode == 401 || cause.responseCode == 403)
            ) {
                return true
            }
            cause = cause.cause
        }
        return false
    }

    private fun isHttpNotFoundOrAuthError(error: PlaybackException): Boolean {
        var cause: Throwable? = error.cause
        while (cause != null) {
            if (cause is HttpDataSource.InvalidResponseCodeException &&
                StreamProbeUtils.shouldFallbackFromRedirectUrl(cause.responseCode)
            ) {
                return true
            }
            cause = cause.cause
        }
        return false
    }

    private fun isParsingContainerUnsupported(error: PlaybackException): Boolean {
        if (error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
            error.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED
        ) {
            return true
        }
        var cause: Throwable? = error.cause
        while (cause != null) {
            if (cause is UnrecognizedInputFormatException) return true
            cause = cause.cause
        }
        return false
    }

    private fun isDecoderError(error: PlaybackException): Boolean {
        return when (error.errorCode) {
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
            PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED -> true
            else -> false
        }
    }

    private fun releasePlayer() {
        cancelStallWatchdog()
        cancelLiveLoadTimeout()
        playerView.player = null
        activePlayerListener?.let { listener -> player?.removeListener(listener) }
        activePlayerListener = null
        playbackTracker?.let { tracker -> player?.removeAnalyticsListener(tracker) }
        player?.release()
        player = null
    }

    private fun startVodSplashAndPlay(req: VodPlayRequest, sessionToken: Long) {
        if (!transitionGuard.isCurrentSession(sessionToken)) return
        vodFetchJob?.cancel()
        vodFetchJob = null
        streamResolveJob?.cancel()
        streamResolveJob = null
        subtitlesFetchJob?.cancel()
        subtitlesFetchJob = null
        creditsFetchJob?.cancel()
        creditsFetchJob = null
        activeCreditsStartMs = null
        activePlaybackSessionToken = 0L

        errorOverlay.visibility = View.GONE
        camAlertOverlay.visibility = View.GONE
        osdOverlay.visibility = View.GONE
        playerView.alpha = 0f

        osdTitle.text = req.title
        osdSubtitle.text = req.subtitle
        loadingTitle.text = req.title
        loadingTitle.visibility = View.VISIBLE
        loadingLogo.visibility = View.GONE

        val optBackdrop = ImageUrlOptimizer.optimizeBackdropUrl(req.backdropUrl)
        if (optBackdrop.isNotBlank()) {
            loadingBackdrop.load(optBackdrop) {
                crossfade(false)
                bitmapConfig(Bitmap.Config.RGB_565)
                size(1280, 720)
            }
        } else {
            loadingBackdrop.dispose()
            loadingBackdrop.setImageDrawable(null)
        }
        loadSplashLogo(activeLogoUrl)
        showLoadingSplash()

        if (req.isTrailer) {
            osdQualityBadge.text = if (req.isDubbedTrailer) "TRAILER DUBLADO" else "TRAILER"
            osdQualityBadge.visibility = View.VISIBLE
            loadingQualityInfo.text = if (req.isDubbedTrailer) "TRAILER DUBLADO" else "TRAILER OFICIAL"
            loadingStatusLog.text = "Carregando trailer..."
            btnOsdSwitchSource.visibility = View.GONE
            btnOsdAudioSubs.visibility = View.GONE
            btnTrailerWatchPersistent.visibility = View.VISIBLE
            currentVodStreamIndex = 0
            playCurrentVodStream(sessionToken)
            return
        }

        // Start a fresh VOD QoE session strictly at Play intent (uncontaminated by detail browsing time)
        val capsNow = deviceCaps ?: DeviceCodecCapabilities.inspect(applicationContext).also { deviceCaps = it }
        val isCustomAddon = TelemetryReporter.isCustomAddonUrl(req.sourceManifestUrl)
        startNewPlaybackTracker(
            PlaybackSessionMetrics(
                mode = "vod",
                contentId = req.contentId,
                title = req.title,
                mediaType = req.mediaType,
                originSurface = req.originSurface,
                isLowRam = capsNow.isLowRam,
                isUserCustomAddon = isCustomAddon
            ).apply {
                addonId = req.sourceManifestUrl
            }
        )

        // Fetch credits start timestamp in parallel (best-effort, non-blocking)
        startCreditsFetch(req, sessionToken)

        // Fetch external PT-BR subtitles in background (non-blocking)
        subtitlesFetchJob = uiScope.launch {
            val subs = addonClient.fetchExternalSubtitles(req.mediaType, req.contentId)
            if (transitionGuard.isCurrentSession(sessionToken)) {
                externalSubtitles = subs
            }
        }

        // If resumed from Continue Watching or opened directly from an episode card without preloaded streams,
        // resolve ALL fresh HTTP sources first and rank the last-used server/profile first!
        if (vodStreams.isEmpty() || (!req.streamsPreloaded && vodStreams.size <= 1)) {
            loadingStatusLog.text = "Carregando fontes disponíveis..."
            vodFetchJob = uiScope.launch {
                val baseId = req.contentId.substringBefore(":")
                val effectiveSourceManifest = req.sourceManifestUrl.ifBlank {
                    CatalogCacheManager.getCachedMeta(req.mediaType, baseId)?.sourceManifestUrl.orEmpty()
                }
                val needLogo = activeLogoUrl.isBlank()
                val needEpisodes = req.mediaType == "series" && seriesEpisodes.isEmpty()
                if (needLogo || needEpisodes) {
                    val meta = addonClient.fetchMeta(
                        req.mediaType,
                        baseId,
                        effectiveSourceManifest.ifBlank { AddonCatalogClient.FENIXFLIX_MANIFEST }
                    )
                    if (!transitionGuard.isCurrentSession(sessionToken)) return@launch
                    if (meta != null) {
                        val foundLogo = meta.summary.logoUrl
                        if (needLogo && foundLogo.isNotBlank()) {
                            activeLogoUrl = foundLogo
                            loadSplashLogo(foundLogo)
                        }
                        if (needEpisodes && meta.episodes.isNotEmpty()) {
                            seriesEpisodes = meta.episodes
                            currentEpisodeIndex = meta.episodes.indexOfFirst { it.id == req.contentId }
                        }
                    }
                }
                val addons = withContext(Dispatchers.IO) { configStore.load().addons }
                if (!transitionGuard.isCurrentSession(sessionToken)) return@launch
                playbackTracker?.metrics?.markSourceResolveStart()
                val fetched = addonClient.fetchStreamsFromAddons(
                    addons = addons,
                    type = req.mediaType,
                    mediaId = req.contentId,
                    preferredSourceManifestUrl = effectiveSourceManifest
                )
                playbackTracker?.metrics?.markSourceResolveEnd()
                if (!transitionGuard.isCurrentSession(sessionToken)) return@launch
                val caps = deviceCaps ?: DeviceCodecCapabilities.inspect(applicationContext).also { deviceCaps = it }
                val rules = RemoteRulesHolder.get()
                val prioritized = ResolvedStream.prioritizeStreams(
                    streams = fetched,
                    preferredUrl = null, // Never lock onto an expired Continue Watching token URL
                    preferredTitleHint = req.streamLabel.takeIf { it.isNotBlank() },
                    failedServerKeys = SessionHolder.failedServersSnapshot(),
                    supports4k = caps.supports4kVideo,
                    supportsDts = caps.supportsDtsAudio,
                    supportsTrueHd = caps.supportsTrueHdAudio,
                    demotedStreamHosts = rules.demotedStreamHosts.toSet(),
                    blockedStreamHosts = rules.blockedStreamHosts.toSet()
                )
                vodStreams = if (prioritized.isNotEmpty()) {
                    prioritized
                } else if (req.streamUrl.isNotBlank()) {
                    listOf(
                        ResolvedStream(
                            addonName = "Última fonte",
                            title = req.streamLabel.ifBlank { "HD · PT-BR" },
                            directHttpUrl = req.streamUrl,
                            infoHash = null,
                            httpHeaders = req.httpHeaders
                        )
                    )
                } else {
                    emptyList()
                }
                currentVodStreamIndex = 0
                btnOsdSwitchSource.visibility = if (vodStreams.size > 1) View.VISIBLE else View.GONE
                startPlaybackOrCamAlert(sessionToken)
            }
        } else {
            startPlaybackOrCamAlert(sessionToken)
        }
    }

    private fun startCreditsFetch(req: VodPlayRequest, sessionToken: Long) {
        creditsFetchJob?.cancel()
        activeCreditsStartMs = null
        if (req.isTrailer) return
        creditsFetchJob = uiScope.launch {
            val startMs = CreditsSegmentsClient.fetchCreditsStartMs(req.mediaType, req.contentId)
            if (transitionGuard.isCurrentSession(sessionToken)) {
                activeCreditsStartMs = startMs
            }
        }
    }

    private fun loadSplashLogo(logoUrl: String) {
        if (logoUrl.isBlank()) return
        loadingLogo.load(logoUrl) {
            crossfade(false)
            bitmapConfig(Bitmap.Config.ARGB_8888)
            size(480, 140)
            listener(
                onSuccess = { _, _ ->
                    loadingLogo.visibility = View.VISIBLE
                    loadingTitle.visibility = View.GONE
                },
                onError = { _, _ ->
                    loadingLogo.visibility = View.GONE
                    loadingTitle.visibility = View.VISIBLE
                }
            )
        }
    }

    private fun startPlaybackOrCamAlert(sessionToken: Long = transitionGuard.sessionToken) {
        if (!transitionGuard.isCurrentSession(sessionToken)) return
        val current = vodStreams.getOrNull(currentVodStreamIndex)
        if (current == null) {
            showAllSourcesFailed(sessionToken)
            return
        }
        val onlyCamRemaining = vodStreams.drop(currentVodStreamIndex).all { it.isCam }
        if (!camWarningAccepted && current.isCam && onlyCamRemaining) {
            mainHandler.removeCallbacks(vodLoadTimeoutRunnable)
            stopLogoPulse()
            transitionGuard.onTransitionFailedOrPrompted(sessionToken)
            loadingQualityInfo.text = extractQualityAndAudio(current.title)
            loadingStatusLog.text = "Somente gravações de cinema (CAM) encontradas."
            showPlayerModalWithBlur(camAlertOverlay, R.id.camAlertCard, btnCamContinue)
            return
        }
        loadingStatusLog.text = "Conectando à fonte ${currentVodStreamIndex + 1}/${vodStreams.size}..."
        playCurrentVodStream(sessionToken)
    }

    private data class ProbedStream(
        val playUrl: String,
        val fallbackRawUrl: String? = null,
        val mimeType: String?,
        val failureReason: String? = null,
        val hardMirrorFailure: Boolean = false
    )

    private fun safeHostPath(url: String): String {
        val parsed = runCatching { Uri.parse(url) }.getOrNull() ?: return url.take(48)
        val host = parsed.host.orEmpty()
        val path = parsed.encodedPath.orEmpty().take(48)
        return "$host$path"
    }

    private fun currentEffectiveVodHeaders(): Map<String, String> {
        val base = vodRequest?.httpHeaders.orEmpty()
        val streamHdrs = vodStreams.getOrNull(currentVodStreamIndex)?.httpHeaders.orEmpty()
        return if (base.isEmpty()) streamHdrs else if (streamHdrs.isEmpty()) base else base + streamHdrs
    }

    private suspend fun probePlayableStream(rawUrl: String, extraHeaders: Map<String, String> = emptyMap()): ProbedStream {
        if (StreamProbeUtils.shouldSkipPreProbe(rawUrl)) {
            return ProbedStream(
                playUrl = rawUrl,
                mimeType = StreamProbeUtils.detectMimeType(rawUrl, "", "")
            )
        }
        return try {
            val reqBuilder = Request.Builder()
                .url(rawUrl)
                .header("Accept", "*/*")
                .header("Range", StreamProbeUtils.PROBE_RANGE_HEADER)
            val hasCustomUa = extraHeaders.keys.any { it.equals("User-Agent", ignoreCase = true) }
            if (!hasCustomUa) {
                reqBuilder.header("User-Agent", STREAM_USER_AGENT)
            }
            extraHeaders.forEach { (k, v) -> reqBuilder.header(k, v) }
            val req = reqBuilder.build()
            NetworkModule.probeClient.awaitCall(req).use { resp ->
                val finalUrl = resp.request.url.toString()
                val code = resp.code
                val ct = resp.header("Content-Type").orEmpty()
                if (code == 416) {
                    Log.w(TAG, "Probe HTTP 416 para ${safeHostPath(rawUrl)}; usando direto no ExoPlayer")
                    if (StreamProbeUtils.isDashUrlOrCt(finalUrl, ct, "") && !StreamProbeUtils.isDashModuleAvailable()) {
                        return@use ProbedStream(finalUrl, null, null, failureReason = "Formato DASH não suportado", hardMirrorFailure = false)
                    }
                    return@use ProbedStream(
                        playUrl = rawUrl,
                        mimeType = StreamProbeUtils.detectMimeType(finalUrl, ct, "")
                    )
                }
                if (!StreamProbeUtils.isAcceptedProbeStatus(code)) {
                    Log.w(TAG, "Probe HTTP $code para ${safeHostPath(rawUrl)}; tentando direto no ExoPlayer")
                    return@use ProbedStream(
                        playUrl = rawUrl,
                        mimeType = StreamProbeUtils.detectMimeType(rawUrl, "", "")
                    )
                }
                val head = withContext(Dispatchers.IO) {
                    val stream = resp.body?.byteStream()
                    val buf = ByteArray(512)
                    var total = 0
                    if (stream != null) {
                        while (total < buf.size) {
                            val read = stream.read(buf, total, buf.size - total)
                            if (read <= 0) break
                            total += read
                        }
                    }
                    if (total > 0) StreamProbeUtils.stripBomAndWhitespace(String(buf, 0, total, Charsets.UTF_8)) else ""
                }
                if (StreamProbeUtils.isNonMediaPayload(ct, head)) {
                    Log.w(TAG, "Probe payload não-mídia (${ct.ifBlank { "sem CT" }}) em ${safeHostPath(finalUrl)}")
                    return@use ProbedStream(
                        playUrl = finalUrl,
                        mimeType = null,
                        failureReason = "Servidor retornou payload não-mídia",
                        hardMirrorFailure = true
                    )
                }
                if (StreamProbeUtils.isDashUrlOrCt(finalUrl, ct, head) && !StreamProbeUtils.isDashModuleAvailable()) {
                    Log.w(TAG, "Probe DASH não suportado em ${safeHostPath(finalUrl)}")
                    return@use ProbedStream(
                        playUrl = finalUrl,
                        mimeType = null,
                        failureReason = "Formato DASH não suportado",
                        hardMirrorFailure = false
                    )
                }
                val mime = StreamProbeUtils.detectMimeType(finalUrl, ct, head)
                val fallbackRaw = rawUrl.takeIf { it != finalUrl }
                ProbedStream(playUrl = finalUrl, fallbackRawUrl = fallbackRaw, mimeType = mime)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.w(TAG, "Probe exceção para ${safeHostPath(rawUrl)}: ${t.javaClass.simpleName}: ${t.message}")
            ProbedStream(rawUrl, mimeType = StreamProbeUtils.detectMimeType(rawUrl, "", ""))
        }
    }

    private fun startVodMediaDirect(
        url: String,
        mimeType: String?,
        extraHeaders: Map<String, String>,
        sessionToken: Long = transitionGuard.sessionToken
    ) {
        if (!transitionGuard.isCurrentSession(sessionToken)) return
        activePlaybackSessionToken = sessionToken
        currentVodActiveUrl = url
        activeVodEffectiveMimeType = mimeType
        val streamLabel = vodStreams.getOrNull(currentVodStreamIndex)?.title?.take(60).orEmpty()
        Log.i(
            TAG,
            "Abrindo VOD idx=${currentVodStreamIndex + 1}/${vodStreams.size} mime=${mimeType ?: "auto"} " +
                "fallbackRaw=$currentSourceRetriedRawUrl hlsRetry=$currentSourceRetriedAsHls label=$streamLabel"
        )

        mainHandler.removeCallbacks(vodLoadTimeoutRunnable)
        mainHandler.postDelayed(vodLoadTimeoutRunnable, 24_000L)

        val itemBuilder = MediaItem.Builder().setUri(url)
        mimeType?.let { itemBuilder.setMimeType(it) }
        selectedExternalSubtitle?.let { sub ->
            val subMime = PlaybackSessionMetrics.resolveSubtitleMimeType(sub.url)
            val subConfig = MediaItem.SubtitleConfiguration.Builder(Uri.parse(sub.url))
                .setMimeType(subMime)
                .setLanguage(sub.lang)
                .setLabel(sub.label)
                .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                .build()
            itemBuilder.setSubtitleConfigurations(listOf(subConfig))
            playbackTracker?.metrics?.subtitleMode = PlaybackSessionMetrics.SUBTITLE_EXTERNAL
        }

        // Defer seekTo until STATE_READY so redirected proxy servers don't reject premature Range requests
        pendingSeekMs = if (activeResumePositionMs > 3_000L) activeResumePositionMs else 0L
        justAppliedResumeSeek = false

        val activeStreamObj = vodStreams.getOrNull(currentVodStreamIndex)
        val mirrorHost = activeStreamObj?.let { ResolvedStream.extractServerKey(it.title, it.directHttpUrl) }.orEmpty()
        playbackTracker?.metrics?.apply {
            audioProfile = activeStreamObj?.audioProfile?.name?.lowercase().orEmpty()
            markPlayerPrepareStart(mirrorHost.ifEmpty { url })
        }

        val mediaItem = itemBuilder.build()
        val dataSourceFactory = createPlaybackDataSourceFactory(
            extraHeaders = extraHeaders,
            isTrailer = isTrailerMode
        )
        val mediaSource = DefaultMediaSourceFactory(dataSourceFactory).createMediaSource(mediaItem)
        player?.apply {
            stop()
            clearMediaItems()
            setMediaSource(mediaSource)
            prepare()
            playWhenReady = true
        }
    }

    private fun playCurrentVodStream(sessionToken: Long = transitionGuard.sessionToken) {
        if (!transitionGuard.isCurrentSession(sessionToken)) return
        val stream = vodStreams.getOrNull(currentVodStreamIndex) ?: return
        val url = stream.directHttpUrl ?: return
        val expectedIdx = currentVodStreamIndex

        currentVodActiveUrl = url
        currentSourceFallbackRawUrl = null
        currentSourceRetriedRawUrl = false
        currentSourceRetriedAsHls = false
        activeVodEffectiveMimeType = null
        currentSourceAttemptStartMs = SystemClock.elapsedRealtime()
        lastFailureWasDecoderError = false

        val qualityLabel = if (isTrailerMode) {
            if (vodRequest?.isDubbedTrailer == true) "TRAILER DUBLADO" else "TRAILER OFICIAL"
        } else {
            extractQualityAndAudio(stream.title)
        }
        loadingQualityInfo.text = qualityLabel
        osdQualityBadge.text = if (isTrailerMode) {
            if (vodRequest?.isDubbedTrailer == true) "TRAILER DUBLADO" else "TRAILER"
        } else {
            qualityLabel
        }
        osdQualityBadge.visibility = View.VISIBLE

        mainHandler.removeCallbacks(vodLoadTimeoutRunnable)

        val extraHdrs = currentEffectiveVodHeaders()
        val trailerModeNow = isTrailerMode
        streamResolveJob?.cancel()
        streamResolveJob = uiScope.launch {
            val probeStartedElapsed = SystemClock.elapsedRealtime()
            val probed = if (trailerModeNow) {
                ProbedStream(playUrl = url, mimeType = StreamProbeUtils.detectMimeType(url, "", ""))
            } else {
                playbackTracker?.metrics?.markProbeStart()
                probePlayableStream(url, extraHdrs).also {
                    playbackTracker?.metrics?.markProbeEnd()
                }
            }
            val probeElapsedMs = (SystemClock.elapsedRealtime() - probeStartedElapsed).coerceIn(0L, 60_000L).toInt()
            if (!transitionGuard.isCurrentSession(sessionToken) || expectedIdx != currentVodStreamIndex) {
                return@launch
            }
            if (probed.failureReason != null) {
                val srvKey = ResolvedStream.extractServerKey(stream.title, stream.directHttpUrl)
                if (probed.hardMirrorFailure && srvKey.isNotEmpty()) {
                    SessionHolder.recordServerFailure(srvKey, hardConfirmed = true)
                }
                if (!trailerModeNow) {
                    TelemetryReporter.recordSourceHealth(
                        kind = "stream_mirror",
                        rawTargetHost = srvKey.ifEmpty { url },
                        ok = false,
                        latencyMs = probeElapsedMs,
                        errorKind = if (probed.hardMirrorFailure) "non_media" else "probe_rejected"
                    )
                }
                tryNextVodSource("Fonte ${expectedIdx + 1} indisponível (${probed.failureReason})")
                return@launch
            }
            currentSourceFallbackRawUrl = probed.fallbackRawUrl
            startVodMediaDirect(probed.playUrl, probed.mimeType, extraHdrs, sessionToken)
        }
    }

    private fun tryNextVodSource(
        reason: String,
        skipIncompatible4k: Boolean = false,
        lastErrorCode: String? = null
    ) {
        val sessionToken = transitionGuard.sessionToken
        mainHandler.removeCallbacks(vodLoadTimeoutRunnable)
        cancelStallWatchdog()
        streamResolveJob?.cancel()
        currentSourceRetryCount = 0
        currentSourceSeekRetried = false
        currentSourceFallbackRawUrl = null
        currentSourceRetriedRawUrl = false
        currentSourceRetriedAsHls = false
        activeVodEffectiveMimeType = null

        var nextIndex = currentVodStreamIndex + 1
        if (skipIncompatible4k && deviceCaps?.supports4kVideo == false && nextIndex < vodStreams.size) {
            val hasCompatibleAhead = vodStreams.drop(nextIndex).any { !it.is4k }
            if (hasCompatibleAhead) {
                while (nextIndex < vodStreams.size && vodStreams[nextIndex].is4k) {
                    nextIndex++
                }
            }
        }
        Log.w(TAG, "Failover VOD -> nextIdx=$nextIndex/${vodStreams.size} reason=$reason skip4k=$skipIncompatible4k")

        if (nextIndex < vodStreams.size) {
            playbackTracker?.metrics?.recordFailover()
            currentVodStreamIndex = nextIndex
            val nextStream = vodStreams[nextIndex]
            val nextLabel = extractQualityAndAudio(nextStream.title)
            if (hasRevealedVideo) {
                transitionGuard.onSourceSwitching()
                showLoadingSplash()
            }
            // If all remaining streams are CAM and user hasn't accepted CAM yet, alert before playing
            val onlyCamLeft = vodStreams.drop(nextIndex).all { it.isCam }
            if (!camWarningAccepted && nextStream.isCam && onlyCamLeft) {
                stopLogoPulse()
                transitionGuard.onTransitionFailedOrPrompted(sessionToken)
                loadingQualityInfo.text = nextLabel
                loadingStatusLog.text = "$reason · Apenas versão CAM restante."
                showPlayerModalWithBlur(camAlertOverlay, R.id.camAlertCard, btnCamContinue)
                return
            }
            loadingQualityInfo.text = nextLabel
            loadingStatusLog.text = "$reason · Trocando automaticamente para fonte ${nextIndex + 1}/${vodStreams.size} ($nextLabel)..."
            playCurrentVodStream(sessionToken)
        } else {
            playbackTracker?.metrics?.recordFatalError(lastErrorCode ?: "ALL_SOURCES_FAILED", isDecoder = skipIncompatible4k)
            showAllSourcesFailed(sessionToken)
        }
    }

    private fun showAllSourcesFailed(sessionToken: Long = transitionGuard.sessionToken) {
        transitionGuard.onTransitionFailedOrPrompted(sessionToken)
        cancelStallWatchdog()
        stopLogoPulse()
        val req = vodRequest
        if (req != null && !req.isTrailer) {
            val addonsTried = PlaybackSessionMetrics.buildSanitizedAddonsTried(
                sourceManifestUrl = req.sourceManifestUrl,
                addonNames = vodStreams.map { it.addonName },
                mirrorFallbackKeys = vodStreams.map { ResolvedStream.extractServerKey(it.title, it.directHttpUrl) }
            )
            TelemetryReporter.recordMissingSource(
                contentId = req.contentId,
                title = req.title,
                mediaType = req.mediaType,
                reason = if (vodStreams.isEmpty()) MissingSourceReason.ZERO_SOURCES.wireValue
                else MissingSourceReason.ALL_SOURCES_FAILED.wireValue,
                addonsTried = addonsTried,
                sourcesCount = vodStreams.size
            )
            flushPlaybackTracker()
        }
        val titleSafe = vodRequest?.title.orEmpty()
        if (lastFailureWasDecoderError && vodStreams.isNotEmpty()) {
            loadingStatusLog.text = "Formato de vídeo incompatível com esta TV."
            errorDetail.text =
                "O vídeo de $titleSafe usa um formato/codec não suportado pelo decodificador desta TV. Tente outra fonte ou qualidade menor."
        } else {
            loadingStatusLog.text = "Todas as ${vodStreams.size} fontes falharam."
            errorDetail.text = "Nenhuma das ${vodStreams.size} fontes disponíveis para $titleSafe respondeu agora."
        }
        showPlayerModalWithBlur(errorOverlay, R.id.errorModalCard, btnRetryStream)
    }

    /**
     * Captures the real backdrop (or live SurfaceView video frame via PixelCopy when playing)
     * behind player modals (error, CAM alert, audio/subs) so the acrylic glass always blurs
     * the actual movie backdrop/frame instead of stale wallpaper pixels from the Home screen.
     */
    private fun showPlayerModalWithBlur(overlay: View, cardId: Int, focusView: View) {
        val card = findViewById<View>(cardId)
        val excluded = listOf(errorOverlay, camAlertOverlay, audioSubsModalOverlay)
        if (!hasRevealedVideo) {
            AcrylicBackdrop.captureWindowBlurOffMain(window.decorView, excludeViews = excluded) {
                if (!isFinishing && !isDestroyed) {
                    overlay.visibility = View.VISIBLE
                    card.invalidate()
                    focusView.requestFocus()
                }
            }
        } else {
            AcrylicBackdrop.captureWindowBlurAsync(window) {
                if (!isFinishing && !isDestroyed) {
                    overlay.visibility = View.VISIBLE
                    card.invalidate()
                    focusView.requestFocus()
                }
            }
        }
    }

    private fun captureCurrentPositionForResume() {
        val cur = player?.currentPosition ?: 0L
        if (cur > 3_000L) {
            activeResumePositionMs = cur
        }
    }

    // -----------------------------------------------------------------------
    // MODAL AUDIO & LEGENDAS (faixas embutidas + troca de fonte com resume!)
    // -----------------------------------------------------------------------
    private fun openAudioSubsModal() {
        mainHandler.removeCallbacks(hideOsdRunnable)
        captureCurrentPositionForResume()
        val exo = player ?: return

        val audioItems = mutableListOf<PlayerOptionItem>()
        val subItems = mutableListOf<PlayerOptionItem>()

        // 1. Embedded audio tracks in current stream (instant 0ms switch)
        val audioGroups = exo.currentTracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
        if (audioGroups.size > 1) {
            audioGroups.forEachIndexed { idx, group ->
                val fmt = group.getTrackFormat(0)
                val langLabel = friendlyLangLabel(fmt.language, fmt.label, idx + 1)
                val selected = group.isSelected
                audioItems.add(
                    PlayerOptionItem(
                        title = langLabel,
                        subtitle = "Faixa embutida (troca instantânea)",
                        isSelected = selected
                    ) {
                        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
                            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, 0))
                            .build()
                        Toast.makeText(this, "Áudio: $langLabel", Toast.LENGTH_SHORT).show()
                        closeAudioSubsModal()
                    }
                )
            }
        }

        // 2. Source audio profiles (switches stream preserving exact position + failover)
        val currentProfile = vodStreams.getOrNull(currentVodStreamIndex)?.audioProfile
        val groupedProfiles = vodStreams
            .groupBy { it.audioProfile }
            .entries
            .sortedBy { it.key.ordinal }

        groupedProfiles.forEach { (profile, list) ->
            val countLabel = if (list.size == 1) "1 fonte disponível" else "${list.size} fontes disponíveis"
            val isCurrent = profile == currentProfile
            audioItems.add(
                PlayerOptionItem(
                    title = profile.labelPt,
                    subtitle = if (isCurrent) "$countLabel · Em uso" else "$countLabel · Troca mantendo tempo",
                    isSelected = isCurrent && audioGroups.size <= 1
                ) {
                    closeAudioSubsModal()
                    switchToAudioProfile(profile)
                }
            )
        }

        if (audioItems.isEmpty()) {
            audioItems.add(
                PlayerOptionItem("Áudio padrão", "Única faixa disponível", true) { closeAudioSubsModal() }
            )
        }

        // 3. Subtitles column: Disabled + Embedded + OpenSubtitles PT-BR
        val textGroups = exo.currentTracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
        val textDisabled = exo.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT) ||
            (selectedExternalSubtitle == null && textGroups.none { it.isSelected })

        subItems.add(
            PlayerOptionItem(
                title = "Desativadas",
                subtitle = "Sem legendas na tela",
                isSelected = textDisabled
            ) {
                selectedExternalSubtitle = null
                playbackTracker?.metrics?.subtitleMode = PlaybackSessionMetrics.SUBTITLE_NONE
                exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                    .build()
                Toast.makeText(this, "Legendas desativadas", Toast.LENGTH_SHORT).show()
                closeAudioSubsModal()
            }
        )

        textGroups.forEachIndexed { idx, group ->
            val fmt = group.getTrackFormat(0)
            val langLabel = friendlyLangLabel(fmt.language, fmt.label, idx + 1)
            subItems.add(
                PlayerOptionItem(
                    title = langLabel,
                    subtitle = "Legenda embutida",
                    isSelected = !textDisabled && selectedExternalSubtitle == null && group.isSelected
                ) {
                    selectedExternalSubtitle = null
                    playbackTracker?.metrics?.subtitleMode = PlaybackSessionMetrics.SUBTITLE_EMBEDDED
                    exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                        .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, 0))
                        .build()
                    Toast.makeText(this, "Legenda: $langLabel", Toast.LENGTH_SHORT).show()
                    closeAudioSubsModal()
                }
            )
        }

        externalSubtitles.forEach { ext ->
            val isActive = selectedExternalSubtitle?.url == ext.url && !textDisabled
            subItems.add(
                PlayerOptionItem(
                    title = ext.label,
                    subtitle = "OpenSubtitles · Mantém o tempo atual",
                    isSelected = isActive
                ) {
                    closeAudioSubsModal()
                    applyExternalSubtitle(ext)
                }
            )
        }

        audioOptionsRecycler.adapter = PlayerOptionsAdapter(audioItems)
        subtitleOptionsRecycler.adapter = PlayerOptionsAdapter(subItems)

        val modalCard = findViewById<View>(R.id.audioSubsModalCard)
        if (hasRevealedVideo) {
            // Capture real live SurfaceView video frame via PixelCopy before revealing modal
            AcrylicBackdrop.captureWindowBlurAsync(window) {
                if (!isFinishing && !isDestroyed) {
                    FocusAnimator.showOverlayElastic(
                        overlay = audioSubsModalOverlay,
                        content = modalCard,
                        anchorView = btnOsdAudioSubs,
                        skipBlurCapture = true
                    )
                    audioOptionsRecycler.post {
                        audioOptionsRecycler.getChildAt(0)?.requestFocus()
                    }
                }
            }
        } else {
            FocusAnimator.showOverlayElastic(
                overlay = audioSubsModalOverlay,
                content = modalCard,
                anchorView = btnOsdAudioSubs
            )
            audioOptionsRecycler.post {
                audioOptionsRecycler.getChildAt(0)?.requestFocus()
            }
        }
    }

    private fun closeAudioSubsModal() {
        FocusAnimator.hideOverlayElastic(
            overlay = audioSubsModalOverlay,
            content = findViewById(R.id.audioSubsModalCard),
            anchorView = btnOsdAudioSubs
        )
        btnOsdAudioSubs.requestFocus()
        scheduleOsdHide()
    }

    private fun switchToAudioProfile(profile: StreamAudioProfile) {
        captureCurrentPositionForResume()
        val caps = deviceCaps ?: DeviceCodecCapabilities.inspect(applicationContext).also { deviceCaps = it }
        val rules = RemoteRulesHolder.get()
        val reordered = ResolvedStream.prioritizeStreams(
            streams = vodStreams,
            preferredProfile = profile,
            failedServerKeys = SessionHolder.failedServersSnapshot(),
            supports4k = caps.supports4kVideo,
            supportsDts = caps.supportsDtsAudio,
            supportsTrueHd = caps.supportsTrueHdAudio,
            demotedStreamHosts = rules.demotedStreamHosts.toSet(),
            blockedStreamHosts = rules.blockedStreamHosts.toSet()
        )
        if (reordered.isEmpty()) return
        vodStreams = reordered
        currentVodStreamIndex = 0
        currentSourceRetryCount = 0
        currentSourceSeekRetried = false
        transitionGuard.onSourceSwitching()
        showLoadingSplash()
        loadingStatusLog.text = "Alterando para ${profile.labelPt} em ${formatDuration(activeResumePositionMs)} (fonte 1/${vodStreams.size})..."
        playCurrentVodStream(transitionGuard.sessionToken)
    }

    private fun applyExternalSubtitle(sub: ExternalSubtitle) {
        captureCurrentPositionForResume()
        selectedExternalSubtitle = sub
        player?.let { exo ->
            exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                .build()
        }
        transitionGuard.onSourceSwitching()
        showLoadingSplash()
        loadingStatusLog.text = "Carregando legenda ${sub.label} em ${formatDuration(activeResumePositionMs)}..."
        playCurrentVodStream(transitionGuard.sessionToken)
    }

    private fun friendlyLangLabel(langCode: String?, rawLabel: String?, index: Int): String {
        if (!rawLabel.isNullOrBlank()) return rawLabel
        return when (langCode?.lowercase()) {
            "pt", "por", "pob", "pt-br" -> "Português"
            "en", "eng" -> "Inglês"
            "es", "spa" -> "Espanhol"
            "fr", "fra" -> "Francês"
            "ja", "jpn" -> "Japonês"
            null, "", "und" -> "Faixa $index"
            else -> Locale(langCode).getDisplayLanguage(Locale("pt", "BR"))
                .replaceFirstChar { it.uppercase() }
        }
    }

    private fun revealVideoAfterLoad(sessionToken: Long = activePlaybackSessionToken) {
        if (!transitionGuard.isCurrentSession(sessionToken) || hasRevealedVideo) return
        transitionGuard.onVideoRevealed(sessionToken)
        mainHandler.removeCallbacks(vodLoadTimeoutRunnable)
        stopLogoPulse()
        vodStreams.getOrNull(currentVodStreamIndex)?.let { active ->
            val srvKey = ResolvedStream.extractServerKey(active.title, active.directHttpUrl)
            if (srvKey.isNotEmpty()) SessionHolder.clearServerFailure(srvKey)
            if (!isTrailerMode) {
                val mirrorLatencyMs = if (currentSourceAttemptStartMs > 0L) {
                    (SystemClock.elapsedRealtime() - currentSourceAttemptStartMs).coerceIn(0L, 180_000L).toInt()
                } else playbackTracker?.metrics?.ttffMs
                TelemetryReporter.recordSourceHealth(
                    kind = "stream_mirror",
                    rawTargetHost = srvKey.ifEmpty { active.directHttpUrl.orEmpty() },
                    ok = true,
                    latencyMs = mirrorLatencyMs
                )
            }
        }

        val req = vodRequest
        if (req != null && !req.isTrailer && activeCreditsStartMs == null && creditsFetchJob?.isActive != true) {
            startCreditsFetch(req, sessionToken)
        }

        playerView.animate().alpha(1f).setDuration(360L).start()
        loadingSplashLayer.animate()
            .alpha(0f)
            .setDuration(420L)
            .withEndAction {
                loadingSplashLayer.visibility = View.GONE
            }
            .start()

        updateVodOsdProgress()
        mainHandler.removeCallbacks(vodProgressTicker)
        mainHandler.postDelayed(vodProgressTicker, 4_000L)
        if (isTrailerMode) {
            btnTrailerWatchPersistent.visibility = View.VISIBLE
            btnTrailerWatchPersistent.post { btnTrailerWatchPersistent.requestFocus() }
        }
    }

    private fun showLoadingSplash() {
        osdOverlay.visibility = View.GONE
        errorOverlay.visibility = View.GONE
        loadingSplashLayer.animate().cancel()
        loadingSplashLayer.alpha = 1f
        loadingSplashLayer.visibility = View.VISIBLE
        startLogoPulse()
    }

    private fun startLogoPulse() {
        stopLogoPulse()
        val sx = ObjectAnimator.ofFloat(loadingPulseContainer, View.SCALE_X, 0.95f, 1.05f).apply {
            duration = 1400L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = AccelerateDecelerateInterpolator()
        }
        val sy = ObjectAnimator.ofFloat(loadingPulseContainer, View.SCALE_Y, 0.95f, 1.05f).apply {
            duration = 1400L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = AccelerateDecelerateInterpolator()
        }
        pulseAnimator = AnimatorSet().apply {
            playTogether(sx, sy)
            start()
        }
    }

    private fun stopLogoPulse() {
        pulseAnimator?.cancel()
        pulseAnimator = null
        loadingPulseContainer.scaleX = 1f
        loadingPulseContainer.scaleY = 1f
    }

    private fun stepTimelineScrub(direction: Int) {
        val exo = player ?: return
        val dur = exo.duration.coerceAtLeast(0L)
        if (dur <= 0L) return

        val now = System.currentTimeMillis()
        if (!isTimelineScrubbing) {
            isTimelineScrubbing = true
            scrubOriginMs = exo.currentPosition.coerceIn(0L, dur)
            scrubTargetMs = scrubOriginMs
            scrubRepeatStreak = 0
        }
        if (now - lastScrubKeyTimeMs < 480L) {
            scrubRepeatStreak = (scrubRepeatStreak + 1).coerceAtMost(20)
        } else {
            scrubRepeatStreak = 0
        }
        lastScrubKeyTimeMs = now

        val stepMs = when {
            scrubRepeatStreak >= 10 -> 60_000L
            scrubRepeatStreak >= 5 -> 30_000L
            scrubRepeatStreak >= 2 -> 15_000L
            else -> 10_000L
        }
        scrubTargetMs = (scrubTargetMs + direction * stepMs).coerceIn(0L, (dur - 1_000L).coerceAtLeast(0L))
        positionTimelineThumbAndPreview(scrubTargetMs, showPreview = true)

        // Debounced live-seek shows the exact video frame at that moment without freezing HTTP streams
        mainHandler.removeCallbacks(commitScrubRunnable)
        mainHandler.postDelayed(commitScrubRunnable, 550L)
    }

    private fun applyLiveScrubSeek(endScrub: Boolean) {
        mainHandler.removeCallbacks(commitScrubRunnable)
        val exo = player ?: return
        val dur = exo.duration.coerceAtLeast(0L)
        val target = scrubTargetMs.coerceIn(0L, if (dur > 0L) dur else Long.MAX_VALUE)
        cancelStallWatchdog()
        playbackTracker?.metrics?.markUserSeek()
        exo.seekTo(target)
        if (endScrub) {
            isTimelineScrubbing = false
            scrubRepeatStreak = 0
            scrubPreviewDelta.visibility = View.GONE
            if (!timelineScrubContainer.hasFocus()) {
                scrubPreviewBox.visibility = View.GONE
            }
        }
        updateVodOsdProgress()
    }

    private fun positionTimelineThumbAndPreview(positionMs: Long, showPreview: Boolean) {
        val dur = player?.duration?.coerceAtLeast(0L) ?: 0L
        val fraction = if (dur > 0L) (positionMs.toFloat() / dur.toFloat()).coerceIn(0f, 1f) else 0f
        osdProgress.progress = (fraction * 1000f).toInt().coerceIn(0, 1000)
        osdTimeCurrent.text = formatDuration(positionMs)

        val barW = timelineScrubContainer.width
        if (barW > 0) {
            val thumbW = osdScrubThumb.width.takeIf { it > 0 } ?: (14 * resources.displayMetrics.density).toInt()
            val maxThumbX = (barW - thumbW).coerceAtLeast(0).toFloat()
            osdScrubThumb.translationX = maxThumbX * fraction
        }

        if (showPreview) {
            scrubPreviewTime.text = formatDuration(positionMs)
            val deltaSec = ((positionMs - scrubOriginMs) / 1000L).toInt()
            if (isTimelineScrubbing && deltaSec != 0) {
                val sign = if (deltaSec > 0) "+" else "-"
                scrubPreviewDelta.text = "$sign${formatDuration(kotlin.math.abs(deltaSec) * 1000L)}"
                scrubPreviewDelta.visibility = View.VISIBLE
            } else {
                scrubPreviewDelta.visibility = View.GONE
            }
            scrubPreviewBox.visibility = View.VISIBLE
            val trackW = scrubPreviewTrack.width
            val boxW = scrubPreviewBox.width.takeIf { it > 0 } ?: (136 * resources.displayMetrics.density).toInt()
            if (trackW > 0) {
                val centerX = trackW * fraction
                val clampedX = (centerX - boxW / 2f).coerceIn(0f, (trackW - boxW).coerceAtLeast(0).toFloat())
                scrubPreviewBox.translationX = clampedX
            }
        }
    }

    private fun showUpNextRecommendations() {
        mainHandler.removeCallbacks(vodProgressTicker)
        mainHandler.removeCallbacks(hideOsdRunnable)
        osdOverlay.visibility = View.GONE
        nextEpisodeCard.visibility = View.GONE

        val req = vodRequest
        val isSeries = req?.mediaType == "series"
        val currentBaseId = req?.contentId?.substringBefore(":").orEmpty()

        upNextSubtitle.text = if (isSeries) {
            "ÚLTIMO EPISÓDIO CONCLUÍDO  •  POPULARES NO WIHUB"
        } else {
            "FIM DA REPRODUÇÃO  •  POPULARES NO WIHUB"
        }
        upNextTitle.text = if (isSeries) "Próximas séries para assistir" else "Próximos filmes para assistir"

        val candidates: List<MediaItemSummary> = buildList {
            if (isSeries) {
                CatalogCacheManager.homeFlow.value?.popularSeries?.let { addAll(it) }
                CatalogCacheManager.seriesFlow.value?.shelves?.firstOrNull()?.items?.let { addAll(it) }
            } else {
                CatalogCacheManager.homeFlow.value?.popularMovies?.let { addAll(it) }
                CatalogCacheManager.moviesFlow.value?.shelves?.firstOrNull()?.items?.let { addAll(it) }
            }
        }.filter { it.id != currentBaseId && it.name != req?.title }
            .distinctBy { it.id }
            .take(12)

        if (candidates.isEmpty()) {
            finish()
            return
        }

        upNextAdapter.submit(candidates)
        upNextOverlay.alpha = 0f
        upNextOverlay.visibility = View.VISIBLE
        upNextOverlay.animate().alpha(1f).setDuration(300L).start()
        upNextRecycler.post {
            upNextRecycler.getChildAt(0)?.requestFocus() ?: btnUpNextReplay.requestFocus()
        }
    }

    private fun togglePlayPause() {
        player?.let {
            if (it.isPlaying) it.pause() else it.play()
        }
        updateVodOsdProgress()
    }

    private fun getNextEpisode(): EpisodeItem? {
        if (currentEpisodeIndex < 0) return null
        return seriesEpisodes.getOrNull(currentEpisodeIndex + 1)
    }

    private fun checkAndUpdateNextEpisodeSuggestion(): Boolean {
        val nextEp = getNextEpisode() ?: return false
        val exo = player ?: return false
        val dur = exo.duration
        val pos = exo.currentPosition
        if (dur <= 60_000L || pos <= 0L) return false

        val promptWindowMs = PlaybackCreditsPolicy.resolveNextEpisodePromptMs(dur, activeCreditsStartMs)
        val remainingMs = (dur - pos).coerceAtLeast(0L)
        if (remainingMs <= promptWindowMs && !nextEpisodeDismissed) {
            if (osdOverlay.visibility == View.VISIBLE) {
                nextEpisodeCard.visibility = View.GONE
            } else {
                showOrUpdateNextEpisodeCard(nextEp, remainingMs)
            }
            return true
        } else if (nextEpisodeCard.visibility == View.VISIBLE && remainingMs > promptWindowMs + 2_000L) {
            nextEpisodeCard.visibility = View.GONE
        }
        return remainingMs <= promptWindowMs + 10_000L
    }

    private fun showOrUpdateNextEpisodeCard(nextEp: EpisodeItem, remainingMs: Long) {
        val sec = ((remainingMs + 999L) / 1000L).toInt().coerceAtLeast(1)
        nextEpCountdown.text = "Iniciando em ${sec}s"
        if (nextEpisodeCardBoundId != nextEp.id) {
            nextEpisodeCardBoundId = nextEp.id
            nextEpHeader.text = "Próximo episódio · T${nextEp.season} E${nextEp.episode}"
            nextEpTitle.text = nextEp.title.ifBlank { "Episódio ${nextEp.episode}" }
            val thumb = nextEp.thumbnailUrl.ifBlank { vodRequest?.backdropUrl.orEmpty() }
            if (thumb.isNotBlank()) {
                nextEpThumb.load(thumb) {
                    crossfade(false)
                    bitmapConfig(Bitmap.Config.RGB_565)
                    size(320, 180)
                }
            }
        }
        if (nextEpisodeCard.visibility != View.VISIBLE) {
            nextEpisodeCard.alpha = 0f
            nextEpisodeCard.translationY = 18f * resources.displayMetrics.density
            nextEpisodeCard.visibility = View.VISIBLE
            nextEpisodeCard.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(260L)
                .start()
            btnNextEpPlay.requestFocus()
        }
    }

    private fun dismissNextEpisodeCard() {
        nextEpisodeDismissed = true
        nextEpisodeCard.animate().cancel()
        nextEpisodeCard.visibility = View.GONE
    }

    private fun playNextEpisode(fromEnded: Boolean = false) {
        val nextEp = getNextEpisode() ?: return
        val oldReq = vodRequest ?: return
        val wasRevealed = hasRevealedVideo
        val newToken = transitionGuard.tryBeginNextEpisode(fromEnded) ?: return
        if (!fromEnded && wasRevealed) {
            saveVodProgress(forceCompleted = true)
        }

        vodFetchJob?.cancel()
        vodFetchJob = null
        streamResolveJob?.cancel()
        streamResolveJob = null
        creditsFetchJob?.cancel()
        creditsFetchJob = null
        subtitlesFetchJob?.cancel()
        subtitlesFetchJob = null
        activeCreditsStartMs = null
        mainHandler.removeCallbacks(vodProgressTicker)
        mainHandler.removeCallbacks(vodLoadTimeoutRunnable)
        cancelStallWatchdog()
        flushPlaybackTracker()
        nextEpisodeCard.visibility = View.GONE

        activePlaybackSessionToken = 0L
        player?.apply {
            playWhenReady = false
            stop()
            clearMediaItems()
        }

        currentEpisodeIndex += 1
        activeResumePositionMs = 0L
        pendingSeekMs = 0L
        justAppliedResumeSeek = false
        nextEpisodeDismissed = false
        nextEpisodeCardBoundId = null
        camWarningAccepted = false
        selectedExternalSubtitle = null
        externalSubtitles = emptyList()

        val updatedReq = oldReq.copy(
            contentId = nextEp.id,
            subtitle = "T${nextEp.season} E${nextEp.episode} · ${nextEp.title}",
            backdropUrl = nextEp.thumbnailUrl.ifBlank { oldReq.backdropUrl },
            streamUrl = "",
            streamLabel = "",
            candidateStreams = emptyList(),
            initialStreamIndex = 0,
            startPositionMs = 0L,
            seriesEpisodes = seriesEpisodes,
            currentEpisodeIndex = currentEpisodeIndex,
            streamsPreloaded = false
        )
        vodRequest = updatedReq
        SessionHolder.vodRequest = updatedReq
        vodStreams = emptyList()
        currentVodStreamIndex = 0
        startVodSplashAndPlay(updatedReq, newToken)
    }

    private fun saveVodProgress(forceCompleted: Boolean = false) {
        if (isTrailerMode) return
        val req = vodRequest ?: return
        val exo = player ?: return
        val activeStream = vodStreams.getOrNull(currentVodStreamIndex)
        val activeUrl = activeStream?.directHttpUrl ?: req.streamUrl
        val activeLabel = activeStream?.title?.ifBlank { req.streamLabel } ?: req.streamLabel
        val pos = exo.currentPosition.coerceAtLeast(0L)
        val dur = exo.duration.coerceAtLeast(0L)
        // Ignore brief/accidental opens (< 30s) unless explicitly completed (e.g. next-episode skip or STATE_ENDED)
        if (!forceCompleted && pos < 30_000L && (dur <= 0L || (pos * 100L / dur) < 3L)) return
        val completed = forceCompleted || PlaybackCreditsPolicy.isReachedCreditsOrCompleted(
            mediaType = req.mediaType,
            positionMs = pos,
            durationMs = dur,
            creditsStartMs = activeCreditsStartMs
        )
        val wpItem = WatchProgressItem(
            contentId = req.contentId,
            mediaType = req.mediaType,
            title = req.title,
            subtitle = req.subtitle,
            backdropUrl = req.backdropUrl,
            streamUrl = activeUrl,
            externalDeepLink = "",
            positionMs = if (completed && dur > 0L) dur else pos,
            durationMs = dur,
            updatedAt = System.currentTimeMillis(),
            logoUrl = activeLogoUrl,
            streamLabel = activeLabel,
            completed = completed,
            sourceManifestUrl = req.sourceManifestUrl
        )
        val appCtx = applicationContext
        val episodesSnapshot = seriesEpisodes.filter { !it.isUpcoming() }
        WatchProgressDatabase.ioScope.launch {
            runCatching {
                val db = WatchProgressDatabase.getInstance(appCtx)
                db.upsert(wpItem)
                if (completed && req.mediaType == "series" && episodesSnapshot.isNotEmpty()) {
                    db.syncSeriesCompletionFromEpisodes(wpItem.toMediaSummary(), episodesSnapshot)
                }
            }.onFailure { err ->
                Log.e(TAG, "Falha ao salvar progresso SQLite para ${req.contentId}", err)
                TelemetryReporter.recordSqliteErrorThrottled("watch_progress", "saveVodProgress", err)
            }
        }
    }

    private fun updateVodOsdProgress() {
        val exo = player ?: return
        val dur = exo.duration.coerceAtLeast(0L)
        if (dur > 0L) {
            osdTimeTotal.text = formatDuration(dur)
        } else {
            osdTimeTotal.text = "--:--"
        }
        if (isTimelineScrubbing) return
        val pos = exo.currentPosition.coerceAtLeast(0L)
        positionTimelineThumbAndPreview(pos, showPreview = timelineScrubContainer.hasFocus())
    }

    private fun formatDuration(ms: Long): String {
        val totalSec = (ms / 1000L).toInt().coerceAtLeast(0)
        val h = totalSec / 3600
        val m = (totalSec % 3600) / 60
        val s = totalSec % 60
        return if (h > 0) String.format("%d:%02d:%02d", h, m, s) else String.format("%02d:%02d", m, s)
    }

    private fun stepChannel(delta: Int) {
        if (playlist.isEmpty()) return
        currentIndex = (currentIndex + delta + playlist.size) % playlist.size
        playChannelAt(currentIndex)
    }

    private fun buildLiveMediaSource(
        url: String,
        headers: Map<String, String>,
        forcedMimeType: String? = null
    ): androidx.media3.exoplayer.source.MediaSource {
        val mime = forcedMimeType ?: StreamProbeUtils.detectMimeType(url, "", "", dashSupported = false)
        val item = MediaItem.Builder()
            .setUri(url)
            .apply { mime?.let(::setMimeType) }
            .build()
        return DefaultMediaSourceFactory(createPlaybackDataSourceFactory(headers, isTrailer = false))
            .createMediaSource(item)
    }

    private fun advanceLiveBackupOrShowError(
        reason: String,
        errorCode: String = "LIVE_STREAM_ERROR",
        isDecoder: Boolean = false
    ) {
        cancelLiveLoadTimeout()
        cancelStallWatchdog()
        val ch = playlist.getOrNull(currentIndex)?.channel ?: return
        val urls = ch.allStreamUrls()
        val isCustomLive = TelemetryReporter.isCustomPlaylistUrl(ch.sourcePlaylistUrl)
        if (currentLiveUrlIndex + 1 < urls.size) {
            currentLiveUrlIndex++
            currentLiveRetriedAsHls = false
            hasRevealedLiveChannel = false
            val nextUrl = urls[currentLiveUrlIndex]
            playbackTracker?.metrics?.recordFailover()
            playbackTracker?.metrics?.markPlayerPrepareStart(nextUrl, customHost = isCustomLive)
            spinner.visibility = View.VISIBLE
            osdSubtitle.text = "${ch.groupTitle} · Backup ${currentLiveUrlIndex + 1}/${urls.size}"
            mainHandler.postDelayed(liveLoadTimeoutRunnable, LIVE_LOAD_TIMEOUT_MS)
            player?.apply {
                stop()
                clearMediaItems()
                setMediaSource(buildLiveMediaSource(nextUrl, ch.headersForUrl(nextUrl)))
                prepare()
                playWhenReady = true
            }
        } else {
            playbackTracker?.metrics?.recordFatalError(errorCode, isDecoder = isDecoder)
            flushPlaybackTracker()
            TelemetryReporter.recordMissingSource(
                contentId = ch.id,
                title = ch.name,
                mediaType = "live",
                reason = "live_all_failed",
                addonsTried = listOf(
                    TelemetryReporter.sanitizeHost(
                        ch.sourcePlaylistUrl.ifBlank { ch.playlistName },
                        isUserCustom = isCustomLive
                    )
                ).filter { it.isNotEmpty() },
                sourcesCount = urls.size
            )
            errorDetail.text = reason
            showPlayerModalWithBlur(errorOverlay, R.id.errorModalCard, btnNextOnError)
        }
    }

    private fun playChannelAt(index: Int) {
        cancelLiveLoadTimeout()
        cancelStallWatchdog()
        val entry = playlist[index]
        val ch = entry.channel
        val prog = entry.currentProgram
        currentLiveUrlIndex = 0
        currentLiveRetriedAsHls = false
        hasRevealedLiveChannel = false
        val urls = ch.allStreamUrls()
        val firstUrl = urls.firstOrNull() ?: ch.streamUrl
        val isCustomLive = TelemetryReporter.isCustomPlaylistUrl(ch.sourcePlaylistUrl)
        val capsNow = deviceCaps ?: DeviceCodecCapabilities.inspect(applicationContext).also { deviceCaps = it }

        startNewPlaybackTracker(
            PlaybackSessionMetrics(
                mode = "live",
                contentId = ch.id,
                title = ch.name,
                mediaType = "live",
                originSurface = "live_tv",
                isLowRam = capsNow.isLowRam,
                isUserCustomHost = isCustomLive,
                isUserCustomAddon = isCustomLive
            ).apply {
                addonId = ch.sourcePlaylistUrl.ifBlank { ch.playlistName }
                markPlayerPrepareStart(firstUrl, customHost = isCustomLive)
            }
        )

        errorOverlay.visibility = View.GONE
        loadingSplashLayer.visibility = View.GONE
        spinner.visibility = View.VISIBLE

        osdTitle.text = ch.name
        if (prog != null) {
            osdSubtitle.text = prog.title
            val parts = prog.timeRangeLabel().split("-")
            osdTimeCurrent.text = parts.getOrNull(0)?.trim().orEmpty()
            osdTimeTotal.text = parts.getOrNull(1)?.trim().orEmpty()
            osdProgress.progress = (prog.progressPercent() * 10).coerceIn(0, 1000)
            timelineRow.visibility = View.VISIBLE
        } else {
            osdSubtitle.text = "${ch.groupTitle} · ${ch.playlistName}"
            timelineRow.visibility = View.GONE
        }
        updateFavButton(ch.isFavorite)

        if (ch.logoUrl.isNotBlank()) {
            osdChannelLogo.load(ch.logoUrl) {
                crossfade(false)
                bitmapConfig(Bitmap.Config.ARGB_8888)
                size(112, 112)
                placeholder(R.drawable.ic_nav_tv)
                error(R.drawable.ic_nav_tv)
            }
        } else {
            osdChannelLogo.dispose()
            osdChannelLogo.setImageResource(R.drawable.ic_nav_tv)
        }

        showOsd(focusButtons = false)

        val headers = ch.headersForUrl(firstUrl)
        Log.i(TAG, "Abrindo LiveTV canal=${ch.name} headers=${headers.size}")
        mainHandler.postDelayed(liveLoadTimeoutRunnable, LIVE_LOAD_TIMEOUT_MS)
        player?.apply {
            stop()
            clearMediaItems()
            setMediaSource(buildLiveMediaSource(firstUrl, headers))
            prepare()
            playWhenReady = true
        }
    }

    private fun toggleCurrentFavorite() {
        val entry = playlist[currentIndex]
        uiScope.launch {
            val nowFav = iptvRepo.toggleFavorite(entry.channel.id)
            playlist[currentIndex] = entry.copy(channel = entry.channel.copy(isFavorite = nowFav))
            updateFavButton(nowFav)
            Toast.makeText(
                this@PlayerActivity,
                if (nowFav) "Adicionado aos favoritos" else "Removido dos favoritos",
                Toast.LENGTH_SHORT
            ).show()
            scheduleOsdHide()
        }
    }

    private fun updateFavButton(isFav: Boolean) {
        btnOsdFav.setImageResource(
            if (isFav) R.drawable.ic_player_star_filled else R.drawable.ic_player_star
        )
    }

    private fun switchFromTrailerToFullContent() {
        val summary = vodRequest?.trailerMediaItem ?: return
        mainHandler.removeCallbacks(hideOsdRunnable)
        mainHandler.removeCallbacks(vodProgressTicker)
        mainHandler.removeCallbacks(vodLoadTimeoutRunnable)
        releasePlayer()

        if (summary.type != "series") {
            launchVod(
                context = this,
                contentId = summary.id,
                mediaType = summary.type,
                title = summary.name,
                subtitle = summary.releaseInfo,
                backdropUrl = summary.bestBackdrop(),
                logoUrl = summary.logoUrl,
                streamUrl = "",
                startPositionMs = 0L,
                sourceManifestUrl = summary.sourceManifestUrl
            )
            finish()
            return
        }

        // For series: resume last watched episode if present, or jump straight to Episode 1
        osdOverlay.visibility = View.GONE
        loadingStatusLog.text = "Preparando episódio..."
        showLoadingSplash()
        uiScope.launch {
            val baseId = summary.id.substringBefore(":")
            val recent = withContext(Dispatchers.IO) { watchDb.listRecent(24) }
            if (isFinishing || isDestroyed) return@launch
            val resumeEp = recent.firstOrNull {
                it.mediaType == "series" && it.contentId.substringBefore(":").equals(baseId, ignoreCase = true)
            }
            if (resumeEp != null) {
                launchVod(
                    context = this@PlayerActivity,
                    contentId = resumeEp.contentId,
                    mediaType = "series",
                    title = resumeEp.title,
                    subtitle = resumeEp.subtitle,
                    backdropUrl = resumeEp.backdropUrl.ifBlank { summary.bestBackdrop() },
                    logoUrl = resumeEp.logoUrl.ifBlank { summary.logoUrl },
                    streamUrl = resumeEp.streamUrl,
                    streamLabel = resumeEp.streamLabel,
                    startPositionMs = resumeEp.positionMs,
                    sourceManifestUrl = resumeEp.sourceManifestUrl.ifBlank { summary.sourceManifestUrl }
                )
                finish()
                return@launch
            }
            val meta = addonClient.fetchMeta(
                "series",
                summary.id,
                summary.sourceManifestUrl.ifBlank { AddonCatalogClient.FENIXFLIX_MANIFEST }
            )
            if (isFinishing || isDestroyed) return@launch
            val episodes = meta?.episodes.orEmpty()
            val firstEp = episodes.firstOrNull { it.season >= 1 } ?: episodes.firstOrNull()
            if (firstEp != null) {
                val epIdx = episodes.indexOf(firstEp)
                launchVod(
                    context = this@PlayerActivity,
                    contentId = firstEp.id,
                    mediaType = "series",
                    title = summary.name,
                    subtitle = "T${firstEp.season} E${firstEp.episode} · ${firstEp.title}",
                    backdropUrl = firstEp.thumbnailUrl.ifBlank { summary.bestBackdrop() },
                    logoUrl = meta?.summary?.logoUrl?.ifBlank { summary.logoUrl } ?: summary.logoUrl,
                    streamUrl = "",
                    startPositionMs = 0L,
                    seriesEpisodes = episodes,
                    currentEpisodeIndex = epIdx,
                    sourceManifestUrl = summary.sourceManifestUrl
                )
            } else {
                MediaDetailActivity.launch(this@PlayerActivity, summary)
            }
            finish()
        }
    }

    private fun showOsd(focusButtons: Boolean) {
        if (nextEpisodeCard.visibility == View.VISIBLE) {
            nextEpisodeCard.visibility = View.GONE
        }
        osdOverlay.animate().cancel()
        osdOverlay.alpha = 1f
        osdOverlay.visibility = View.VISIBLE
        if (isVodMode) {
            updateVodOsdProgress()
        }
        if (focusButtons) {
            if (isVodMode) btnOsdPlayPause.requestFocus() else btnOsdNext.requestFocus()
        }
        scheduleOsdHide()
    }

    private fun hideOsdNow() {
        mainHandler.removeCallbacks(hideOsdRunnable)
        osdOverlay.visibility = View.GONE
        if (isTrailerMode) {
            btnTrailerWatchPersistent.visibility = View.VISIBLE
            btnTrailerWatchPersistent.requestFocus()
        }
    }

    private fun scheduleOsdHide() {
        mainHandler.removeCallbacks(hideOsdRunnable)
        mainHandler.postDelayed(hideOsdRunnable, 4500L)
    }

    private data class PlayerOptionItem(
        val title: String,
        val subtitle: String,
        val isSelected: Boolean,
        val onClick: () -> Unit
    )

    private class PlayerOptionsAdapter(
        private val items: List<PlayerOptionItem>
    ) : RecyclerView.Adapter<PlayerOptionsAdapter.Holder>() {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val v = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_player_option, parent, false)
            FocusAnimator.attach(v, 1.02f)
            return Holder(v)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val opt = items[position]
            holder.title.text = opt.title
            if (opt.subtitle.isNotBlank()) {
                holder.subtitle.text = opt.subtitle
                holder.subtitle.visibility = View.VISIBLE
            } else {
                holder.subtitle.visibility = View.GONE
            }
            holder.activeDot.visibility = if (opt.isSelected) View.VISIBLE else View.GONE
            holder.itemView.setOnClickListener { opt.onClick() }
        }

        override fun getItemCount(): Int = items.size

        class Holder(v: View) : RecyclerView.ViewHolder(v) {
            val title: TextView = v.findViewById(R.id.optionTitle)
            val subtitle: TextView = v.findViewById(R.id.optionSubtitle)
            val activeDot: View = v.findViewById(R.id.optionActiveDot)
        }
    }

    object SessionHolder {
        private const val FAILED_SERVER_TTL_MS = 5 * 60_000L
        private const val MIN_FAILURES_TO_DEMOTE = 2

        private data class ServerFailureState(
            val count: Int,
            val lastFailedAtMs: Long
        )

        var channels: List<LiveChannelWithNow> = emptyList()
        var vodRequest: VodPlayRequest? = null
        var handoffTrailerPlayer: ExoPlayer? = null
        private val failedServers = java.util.concurrent.ConcurrentHashMap<String, ServerFailureState>()

        fun recordServerFailure(
            serverKey: String,
            hardConfirmed: Boolean = false,
            nowMs: Long = System.currentTimeMillis()
        ) {
            if (serverKey.isBlank()) return
            failedServers.compute(serverKey) { _, prev ->
                val activePrev = prev?.takeIf { nowMs - it.lastFailedAtMs <= FAILED_SERVER_TTL_MS }
                val increment = if (hardConfirmed) MIN_FAILURES_TO_DEMOTE else 1
                ServerFailureState((activePrev?.count ?: 0) + increment, nowMs)
            }
        }

        fun clearServerFailure(serverKey: String) {
            if (serverKey.isNotBlank()) failedServers.remove(serverKey)
        }

        fun clearAllServerFailures() {
            failedServers.clear()
        }

        fun failedServersSnapshot(nowMs: Long = System.currentTimeMillis()): Set<String> {
            val result = HashSet<String>()
            val it = failedServers.entries.iterator()
            while (it.hasNext()) {
                val (key, state) = it.next()
                if (nowMs - state.lastFailedAtMs > FAILED_SERVER_TTL_MS) {
                    it.remove()
                } else if (state.count >= MIN_FAILURES_TO_DEMOTE) {
                    result.add(key)
                }
            }
            return result
        }

        fun takeHandoffTrailerPlayer(): ExoPlayer? {
            val p = handoffTrailerPlayer
            handoffTrailerPlayer = null
            return p
        }
    }

    companion object {
        private const val TAG = "WiHubPlayer"
        private const val EXTRA_INDEX = "channel_index"
        private const val EXTRA_IS_VOD = "is_vod"
        private const val STALL_WATCHDOG_TIMEOUT_MS = 22_000L
        private const val LIVE_LOAD_TIMEOUT_MS = 18_000L
        private const val STREAM_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

        fun extractQualityAndAudio(streamTitle: String): String {
            val lower = streamTitle.lowercase()
            val quality = when {
                ResolvedStream.isCamLabel(streamTitle) -> "CAM (Cinema)"
                lower.contains("4k") || lower.contains("2160") -> "4K Ultra HD"
                lower.contains("1080") -> "1080p Full HD"
                lower.contains("720") -> "720p HD"
                lower.contains("480") -> "480p SD"
                else -> "HD"
            }
            val audio = when {
                lower.contains("dual") -> "Dual Áudio"
                lower.contains("dublado") || lower.contains("dub") -> "Dublado PT-BR"
                lower.contains("legendado") || lower.contains("leg") -> "Legendado"
                else -> "PT-BR"
            }
            return "$quality  •  $audio"
        }

        fun launch(context: Context, list: List<LiveChannelWithNow>, startIndex: Int) {
            SessionHolder.channels = list
            SessionHolder.vodRequest = null
            val intent = Intent(context, PlayerActivity::class.java).apply {
                putExtra(EXTRA_IS_VOD, false)
                putExtra(EXTRA_INDEX, startIndex)
            }
            context.startActivity(intent)
        }

        fun launchVod(
            context: Context,
            contentId: String,
            mediaType: String,
            title: String,
            subtitle: String,
            backdropUrl: String,
            streamUrl: String,
            startPositionMs: Long,
            logoUrl: String = "",
            streamLabel: String = "",
            candidateStreams: List<ResolvedStream> = emptyList(),
            initialStreamIndex: Int = 0,
            seriesEpisodes: List<EpisodeItem> = emptyList(),
            currentEpisodeIndex: Int = -1,
            streamsPreloaded: Boolean = false,
            httpHeaders: Map<String, String> = emptyMap(),
            sourceManifestUrl: String = "",
            originSurface: String = ""
        ) {
            SessionHolder.vodRequest = VodPlayRequest(
                contentId = contentId,
                mediaType = mediaType,
                title = title,
                subtitle = subtitle,
                backdropUrl = backdropUrl,
                logoUrl = logoUrl,
                streamUrl = streamUrl,
                streamLabel = streamLabel,
                candidateStreams = candidateStreams,
                initialStreamIndex = initialStreamIndex,
                startPositionMs = startPositionMs,
                seriesEpisodes = seriesEpisodes,
                currentEpisodeIndex = currentEpisodeIndex,
                httpHeaders = httpHeaders,
                streamsPreloaded = streamsPreloaded,
                sourceManifestUrl = sourceManifestUrl,
                originSurface = originSurface
            )
            val intent = Intent(context, PlayerActivity::class.java).apply {
                putExtra(EXTRA_IS_VOD, true)
            }
            context.startActivity(intent)
        }

        fun launchTrailer(
            context: Context,
            summary: MediaItemSummary,
            trailer: ResolvedTrailer,
            startPositionMs: Long = 0L,
            handoffPlayer: ExoPlayer? = null
        ) {
            SessionHolder.handoffTrailerPlayer?.takeIf { it !== handoffPlayer }?.release()
            SessionHolder.handoffTrailerPlayer = handoffPlayer

            val candidates = buildList {
                if (trailer.fullUrl.isNotBlank()) {
                    add(
                        ResolvedStream(
                            addonName = "Trailer",
                            title = if (trailer.isDubbedPtBr) "TRAILER DUBLADO" else "TRAILER · 1080p",
                            directHttpUrl = trailer.fullUrl,
                            infoHash = null
                        )
                    )
                }
                if (trailer.previewUrl.isNotBlank() && trailer.previewUrl != trailer.fullUrl) {
                    add(
                        ResolvedStream(
                            addonName = "Trailer",
                            title = "TRAILER · 720p",
                            directHttpUrl = trailer.previewUrl,
                            infoHash = null
                        )
                    )
                }
            }
            SessionHolder.vodRequest = VodPlayRequest(
                contentId = "trailer:${summary.id}",
                mediaType = summary.type,
                title = summary.name,
                subtitle = if (trailer.isDubbedPtBr) "Trailer oficial · Dublado PT-BR" else "Trailer oficial",
                backdropUrl = summary.bestBackdrop(),
                logoUrl = summary.logoUrl,
                streamUrl = candidates.firstOrNull()?.directHttpUrl ?: trailer.fullUrl,
                streamLabel = if (trailer.isDubbedPtBr) "TRAILER DUBLADO" else "TRAILER",
                candidateStreams = candidates,
                initialStreamIndex = 0,
                startPositionMs = startPositionMs,
                isTrailer = true,
                trailerMediaItem = summary,
                httpHeaders = trailer.httpHeaders,
                isDubbedTrailer = trailer.isDubbedPtBr
            )
            val intent = Intent(context, PlayerActivity::class.java).apply {
                putExtra(EXTRA_IS_VOD, true)
            }
            context.startActivity(intent)
        }
    }
}
