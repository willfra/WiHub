package com.wihub.tv.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.core.view.OneShotPreDrawListener
import androidx.core.view.doOnPreDraw
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.recyclerview.widget.RecyclerView
import com.wihub.tv.R
import com.wihub.tv.catalog.MediaItemSummary
import com.wihub.tv.catalog.ResolvedTrailer
import com.wihub.tv.catalog.TrailerRepository
import com.wihub.tv.player.TrailerCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

data class ActiveTrailerHandoff(
    val item: MediaItemSummary,
    val trailer: ResolvedTrailer,
    val livePlayer: ExoPlayer?,
    val positionMs: Long
)

/**
 * Single-decoder inline trailer preview controller for Android TV (939 MB RAM safe):
 * - Manages Hero Banner ambient trailer AND focused Poster Card horizontal expansion across
 *   Home, Filmes, Séries, Busca, and Minha Área using at most ONE lightweight ExoPlayer.
 * - Strict Load-Before-Reveal: silently resolves + buffers the trailer in the background while
 *   the card/hero stays untouched, and ONLY expands/crossfades AFTER BOTH the dwell timer AND
 *   onRenderedFirstFrame() are ready (zero spinner, zero blank wait, priority to instant movie click).
 * - Zero-Relayout Edge-Aware Expansion: mutates layout width ONCE and animates clipBounds +
 *   translationX in GPU/RenderNode without per-frame requestLayout() cascades.
 * - Zero-Reload Fullscreen Handoff: detaches preview listener cleanly and transfers the live
 *   ExoPlayer directly into PlayerActivity.
 */
@OptIn(UnstableApi::class)
class InlineTrailerController(
    private val context: Context,
    private val scope: CoroutineScope
) {
    private val appContext: Context = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val expandEase = PathInterpolator(0.22f, 1f, 0.36f, 1f)
    private val transformMatrix = Matrix()
    private var lastTransformViewW: Float = -1f
    private var lastTransformViewH: Float = -1f
    private var lastTransformVideoW: Int = -1
    private var lastTransformVideoH: Int = -1

    private var player: ExoPlayer? = null
    private var textureView: TextureView? = null
    private var videoWidth: Int = 0
    private var videoHeight: Int = 0
    private var volumeAnimator: ValueAnimator? = null
    private var currentPreviewUrl: String = ""
    private var currentPreviewItemId: String = ""

    private enum class PlaybackMode { NONE, HERO, CARD }
    private var mode: PlaybackMode = PlaybackMode.NONE

    // Hero banner state
    private var heroJob: Job? = null
    private var heroBackdropView: View? = null
    private var heroVideoContainer: ViewGroup? = null
    private var heroItem: MediaItemSummary? = null
    private var heroTrailer: ResolvedTrailer? = null
    private var heroDwellElapsed: Boolean = false
    private var heroFirstFrameReady: Boolean = false
    private var heroVideoRevealed: Boolean = false

    // Focused poster card state (pending pre-buffer + expanded playing)
    private var cardDwellJob: Job? = null
    private var pendingCard: PendingCardState? = null
    private var expandedCard: ExpandedCardState? = null
    private val collapsingEntries = HashMap<View, CollapsingEntry>()

    private data class PendingCardState(
        val cardView: View,
        val recyclerView: RecyclerView,
        val item: MediaItemSummary,
        val trailer: ResolvedTrailer,
        var dwellElapsed: Boolean = false,
        var firstFrameReady: Boolean = false
    )

    private data class ExpandedCardState(
        val cardView: View,
        val recyclerView: RecyclerView,
        val item: MediaItemSummary,
        val trailer: ResolvedTrailer,
        val startWidth: Int,
        val targetWidth: Int,
        var appliedRvScroll: Int = 0,
        var actualLeftGrow: Int = 0,
        var currentProgress: Float = 0f,
        var hasStartedPreDraw: Boolean = false,
        var preDrawListener: OneShotPreDrawListener? = null,
        var widthAnimator: ValueAnimator? = null
    )

    private val previewErrorThrottle = com.wihub.tv.telemetry.EventThrottleGuard(60_000L)

    private data class CollapsingEntry(
        val animator: ValueAnimator,
        val snapNow: () -> Unit
    )

    private val playerListener = object : Player.Listener {
        override fun onVideoSizeChanged(size: VideoSize) {
            if (size.width > 0 && size.height > 0) {
                videoWidth = size.width
                videoHeight = size.height
                textureView?.let { applyCenterCropTransform(it) }
            }
        }

        override fun onRenderedFirstFrame() {
            runOnMain { onFirstPreviewFrameReady() }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_ENDED) {
                runOnMain { onPreviewEndedOrFailed() }
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            runCatching {
                android.util.Log.w("InlineTrailer", "Preview player error: ${error.errorCodeName}")
            }
            if (previewErrorThrottle.tryAcquire(error.errorCodeName)) {
                com.wihub.tv.telemetry.TelemetryReporter.recordSourceHealth(
                    kind = "trailer",
                    rawTargetHost = "trailer_player",
                    ok = false,
                    errorKind = error.errorCodeName.take(80)
                )
            }
            if (isHttpAuthError(error)) {
                TrailerCache.evictUrl(currentPreviewUrl)
                if (currentPreviewItemId.isNotBlank()) {
                    TrailerRepository.invalidate(currentPreviewItemId)
                }
            }
            runOnMain { onPreviewEndedOrFailed() }
        }
    }

    private inline fun runOnMain(crossinline block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post { block() }
        }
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

    private fun portraitWidthPx(): Int = (PORTRAIT_WIDTH_DP * context.resources.displayMetrics.density).roundToInt()
    private fun expandedWidthPx(): Int = (EXPANDED_WIDTH_DP * context.resources.displayMetrics.density).roundToInt()

    // =========================================================================
    // 1. Hero Banner Ambient Trailer (Dwell 4.2s + First Frame Pre-Loaded)
    // =========================================================================

    fun scheduleHeroTrailer(
        item: MediaItemSummary,
        backdropView: View,
        videoContainer: ViewGroup
    ) {
        if (heroItem?.id == item.id && mode == PlaybackMode.HERO && player != null) {
            return
        }
        stopHeroTrailer(immediate = false)
        heroItem = item
        heroBackdropView = backdropView
        heroVideoContainer = videoContainer
        heroDwellElapsed = false
        heroFirstFrameReady = false
        heroVideoRevealed = false

        heroJob?.cancel()
        heroJob = scope.launch {
            delay(HERO_RESOLVE_DELAY_MS)
            val resolved = TrailerRepository.resolveTrailer(item) ?: return@launch
            if (heroItem?.id != item.id || expandedCard != null || pendingCard != null) return@launch
            heroTrailer = resolved

            // Begin silent pre-buffering hidden behind the Hero image before dwell completes
            val preBufferDelay = (HERO_PREBUFFER_DELAY_MS - HERO_RESOLVE_DELAY_MS).coerceAtLeast(0L)
            if (preBufferDelay > 0L) delay(preBufferDelay)
            if (heroItem?.id != item.id || expandedCard != null || pendingCard != null) return@launch

            startSilentHeroBuffer(item.id, resolved, backdropView, videoContainer)

            val remainingDwell = (HERO_DWELL_MS - HERO_PREBUFFER_DELAY_MS).coerceAtLeast(0L)
            if (remainingDwell > 0L) delay(remainingDwell)
            if (heroItem?.id != item.id || mode != PlaybackMode.HERO) return@launch

            heroDwellElapsed = true
            tryRevealHeroIfReady()
        }
    }

    private fun startSilentHeroBuffer(
        itemId: String,
        trailer: ResolvedTrailer,
        backdropView: View,
        videoContainer: ViewGroup
    ) {
        collapseActiveCard(animate = true)
        stopPlayerOnly()
        mode = PlaybackMode.HERO
        heroFirstFrameReady = false
        heroVideoRevealed = false

        videoContainer.animate().cancel()
        videoContainer.alpha = 0f
        videoContainer.visibility = View.VISIBLE
        backdropView.animate().cancel()
        backdropView.alpha = 1f

        val tv = attachTextureViewTo(videoContainer)
        preparePreviewMedia(tv, itemId, trailer, isHero = true)
    }

    private fun tryRevealHeroIfReady() {
        if (mode != PlaybackMode.HERO || heroVideoRevealed) return
        if (!heroDwellElapsed || !heroFirstFrameReady) return
        heroVideoRevealed = true

        textureView?.let { applyCenterCropTransform(it) }
        player?.playWhenReady = true
        fadeInPreviewVolume()

        heroBackdropView?.animate()?.cancel()
        heroBackdropView?.animate()?.alpha(0f)?.setDuration(550L)?.start()
        heroVideoContainer?.animate()?.cancel()
        heroVideoContainer?.animate()?.alpha(1f)?.setDuration(550L)?.start()
    }

    fun stopHeroTrailer(immediate: Boolean = false) {
        heroJob?.cancel()
        heroJob = null
        val backdrop = heroBackdropView
        val container = heroVideoContainer
        val wasHero = mode == PlaybackMode.HERO
        heroItem = null
        heroTrailer = null
        heroDwellElapsed = false
        heroFirstFrameReady = false
        heroVideoRevealed = false

        if (wasHero) {
            stopPlayerOnly()
            mode = PlaybackMode.NONE
        }
        if (backdrop != null) {
            backdrop.animate().cancel()
            if (immediate) {
                backdrop.alpha = 1f
            } else {
                backdrop.animate().alpha(1f).setDuration(300L).start()
            }
        }
        if (container != null) {
            container.animate().cancel()
            if (immediate) {
                container.alpha = 0f
                container.visibility = View.GONE
            } else {
                container.animate()
                    .alpha(0f)
                    .setDuration(260L)
                    .withEndAction {
                        if (mode != PlaybackMode.HERO) {
                            container.visibility = View.GONE
                        }
                    }
                    .start()
            }
        }
    }

    // =========================================================================
    // 2. Focused Poster Card (Dwell 3.2s + Pre-Loaded + Edge-Aware Expansion)
    // =========================================================================

    fun onPosterCardFocused(
        cardView: View,
        recyclerView: RecyclerView,
        item: MediaItemSummary
    ) {
        stopHeroTrailer(immediate = false)
        // Watched shelf-spine cards animate open to full cover after 2s via WatchedSpineController;
        // do not compete with a second trailer width expansion while in spine mode.
        if (WatchedSpineController.isWatchedSpineCard(cardView)) {
            cardDwellJob?.cancel()
            pendingCard = null
            collapseActiveCard(animate = true)
            return
        }

        if (expandedCard?.cardView === cardView && expandedCard?.item?.id == item.id) {
            return
        }
        if (pendingCard?.cardView === cardView && pendingCard?.item?.id == item.id) {
            return
        }
        cancelPendingCard()
        collapseActiveCard(animate = true)

        cardDwellJob = scope.launch {
            val focusedAtMs = System.currentTimeMillis()
            // Stage 1 (1.4s): Quick clicks to open the movie never hit the network at all!
            delay(CARD_RESOLVE_DELAY_MS)
            if (!cardView.hasFocus() || !cardView.isAttachedToWindow) return@launch

            val resolved = TrailerRepository.resolveTrailer(item) ?: return@launch
            if (!cardView.hasFocus() || !cardView.isAttachedToWindow) return@launch

            // Stage 2 (2.0s): Silently buffer the trailer hidden behind the portrait poster
            val preBufferWait = (CARD_PREBUFFER_DELAY_MS - (System.currentTimeMillis() - focusedAtMs)).coerceAtLeast(0L)
            if (preBufferWait > 0L) delay(preBufferWait)
            if (!cardView.hasFocus() || !cardView.isAttachedToWindow) return@launch

            val pending = PendingCardState(
                cardView = cardView,
                recyclerView = recyclerView,
                item = item,
                trailer = resolved
            )
            pendingCard = pending
            startSilentCardBuffer(pending)

            // Stage 3 (3.2s total): Wait until full dwell completes; reveal happens ONLY once
            // BOTH dwellElapsed AND firstFrameReady are true (tempo X + tempo de carregamento!)
            val expandWait = (CARD_EXPAND_DWELL_MS - (System.currentTimeMillis() - focusedAtMs)).coerceAtLeast(0L)
            if (expandWait > 0L) delay(expandWait)
            if (pendingCard !== pending || !cardView.hasFocus() || !cardView.isAttachedToWindow) return@launch

            pending.dwellElapsed = true
            tryExpandPendingCardIfReady()
        }
    }

    fun onPosterCardUnfocused(cardView: View) {
        if (pendingCard?.cardView === cardView) {
            cancelPendingCard()
        }
        if (expandedCard?.cardView === cardView) {
            collapseActiveCard(animate = true)
        }
    }

    private fun startSilentCardBuffer(pending: PendingCardState) {
        val trailerHost = pending.cardView.findViewById<FrameLayout>(R.id.posterTrailerHost) ?: return
        stopPlayerOnly()
        mode = PlaybackMode.CARD

        // Keep TextureView attached & invisible (alpha=0) behind the untouched portrait poster
        trailerHost.animate().cancel()
        trailerHost.alpha = 0f
        trailerHost.visibility = View.VISIBLE

        val tv = attachTextureViewTo(trailerHost)
        preparePreviewMedia(tv, pending.item.id, pending.trailer, isHero = false)
    }

    private fun tryExpandPendingCardIfReady() {
        val pending = pendingCard ?: return
        if (mode != PlaybackMode.CARD) return
        if (!pending.dwellElapsed || !pending.firstFrameReady) return
        if (!pending.cardView.hasFocus() || !pending.cardView.isAttachedToWindow) {
            cancelPendingCard()
            return
        }
        pendingCard = null
        expandLoadedCard(pending)
    }

    private fun expandLoadedCard(pending: PendingCardState) {
        val cardView = pending.cardView
        val rv = pending.recyclerView
        snapAllCollapsingCards()

        val startW = portraitWidthPx()
        val targetW = expandedWidthPx()
        val oldCardLeft = cardView.left
        val targetScrollShift = computeExpansionScrollShift(
            cardLeft = oldCardLeft,
            startWidth = startW,
            targetWidth = targetW,
            rvPaddingLeft = rv.paddingLeft,
            rvVisibleRight = (rv.width - rv.paddingRight).coerceAtLeast(rv.paddingLeft + targetW)
        )

        val state = ExpandedCardState(
            cardView = cardView,
            recyclerView = rv,
            item = pending.item,
            trailer = pending.trailer,
            startWidth = startW,
            targetWidth = targetW
        )
        expandedCard = state

        val posterImg = cardView.findViewById<View>(R.id.posterImage)
        val trailerHost = cardView.findViewById<View>(R.id.posterTrailerHost)

        // Single layout pass: keep portrait poster at portrait width while card widens once
        posterImg?.layoutParams?.let { pLp ->
            if (pLp.width != startW) {
                pLp.width = startW
                posterImg.layoutParams = pLp
            }
        }
        cardView.layoutParams?.let { lp ->
            if (lp.width != targetW) {
                lp.width = targetW
                cardView.layoutParams = lp
            }
        }

        // Video is ALREADY decoded on frame 0 -> make trailer visible behind crossfading poster
        textureView?.let { applyCenterCropTransform(it) }
        player?.playWhenReady = true
        fadeInPreviewVolume()

        trailerHost?.animate()?.cancel()
        trailerHost?.alpha = 1f
        trailerHost?.visibility = View.VISIBLE

        posterImg?.animate()?.cancel()
        posterImg?.animate()?.alpha(0f)?.setDuration(380L)?.start()

        state.preDrawListener = cardView.doOnPreDraw {
            state.preDrawListener = null
            if (expandedCard !== state || !cardView.isAttachedToWindow) return@doOnPreDraw
            state.hasStartedPreDraw = true

            val leftBeforeScroll = cardView.left
            if (targetScrollShift != 0) {
                rv.scrollBy(targetScrollShift, 0)
            }
            val rvScrollApplied = leftBeforeScroll - cardView.left
            val actualGrowLeft = (oldCardLeft - cardView.left).coerceIn(0, (targetW - startW).coerceAtLeast(0))
            state.appliedRvScroll = rvScrollApplied
            state.actualLeftGrow = actualGrowLeft

            applyCardFrame(cardView, rv, state, progress = 0f)

            state.widthAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 360L
                interpolator = expandEase
                addUpdateListener { anim ->
                    if (expandedCard !== state || !cardView.isAttachedToWindow) {
                        cancel()
                        return@addUpdateListener
                    }
                    val t = anim.animatedValue as Float
                    applyCardFrame(cardView, rv, state, progress = t)
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        if (expandedCard === state) {
                            state.currentProgress = 1f
                            clearExpandedVisualTransforms(cardView, rv)
                        }
                    }
                })
                start()
            }
        }
    }

    private fun applyCardFrame(
        cardView: View,
        rv: RecyclerView,
        state: ExpandedCardState,
        progress: Float
    ) {
        val clamped = progress.coerceIn(0f, 1f)
        state.currentProgress = clamped
        val frame = computeCardAnimationFrame(
            progress = clamped,
            startWidth = state.startWidth,
            targetWidth = state.targetWidth,
            actualLeftShift = state.actualLeftGrow
        )

        (cardView as? ExpandablePosterCardLayout)?.setAnimatedHorizontalClip(frame.clipLeft, frame.clipRight)

        val cardLeft = cardView.left
        for (i in 0 until rv.childCount) {
            val child = rv.getChildAt(i) ?: continue
            if (child === cardView) continue
            child.translationX = if (child.left < cardLeft) {
                frame.leftNeighborTranslationX
            } else {
                frame.rightNeighborTranslationX
            }
        }

        cardView.findViewById<View>(R.id.posterBadgesStartGroup)?.translationX = frame.startBadgesTranslationX
        cardView.findViewById<View>(R.id.posterImdbBadge)?.translationX = frame.endBadgeTranslationX
        cardView.findViewById<View>(R.id.posterTitle)?.translationX = frame.posterTranslationX
        cardView.findViewById<View>(R.id.posterImage)?.translationX = frame.posterTranslationX
    }

    private fun clearExpandedVisualTransforms(cardView: View, rv: RecyclerView) {
        (cardView as? ExpandablePosterCardLayout)?.clearAnimatedHorizontalClip()
        for (i in 0 until rv.childCount) {
            val child = rv.getChildAt(i) ?: continue
            if (child.translationX != 0f) child.translationX = 0f
        }
        cardView.findViewById<View>(R.id.posterBadgesStartGroup)?.translationX = 0f
        cardView.findViewById<View>(R.id.posterImdbBadge)?.translationX = 0f
        cardView.findViewById<View>(R.id.posterTitle)?.translationX = 0f
        cardView.findViewById<View>(R.id.posterImage)?.translationX = 0f
    }

    /**
     * If the clicked card is currently expanded playing its trailer, hands off the LIVE, ALREADY-PLAYING
     * ExoPlayer directly to PlayerActivity with ZERO reload / ZERO splash / ZERO buffering!
     */
    fun handOffActiveTrailerForFullscreen(cardView: View, item: MediaItemSummary): ActiveTrailerHandoff? {
        val active = expandedCard ?: return null
        if (active.cardView !== cardView || active.item.id != item.id) {
            return null
        }

        cardDwellJob?.cancel()
        cardDwellJob = null
        heroJob?.cancel()
        heroJob = null
        volumeAnimator?.cancel()
        volumeAnimator = null
        active.preDrawListener?.removeListener()
        active.preDrawListener = null
        active.widthAnimator?.cancel()
        active.widthAnimator = null
        mainHandler.removeCallbacksAndMessages(null)
        snapAllCollapsingCards()

        val liveExo = if (mode == PlaybackMode.CARD) player else null
        val pos = (liveExo?.currentPosition ?: 0L).coerceAtLeast(0L)

        // Detach preview TextureView & listener BEFORE handing off ExoPlayer to PlayerActivity!
        if (liveExo != null) {
            liveExo.removeListener(playerListener)
            liveExo.clearVideoTextureView(textureView)
            liveExo.volume = 1f
            player = null
        }
        detachTextureView()
        mode = PlaybackMode.NONE

        val handoff = ActiveTrailerHandoff(
            item = active.item,
            trailer = active.trailer,
            livePlayer = liveExo,
            positionMs = pos
        )

        // Reset card visually to portrait immediately behind the incoming fullscreen player
        expandedCard = null
        clearExpandedVisualTransforms(cardView, active.recyclerView)
        resetCardViewToPortrait(cardView)
        return handoff
    }

    private fun cancelPendingCard() {
        cardDwellJob?.cancel()
        cardDwellJob = null
        val pending = pendingCard ?: return
        pendingCard = null
        if (mode == PlaybackMode.CARD) {
            stopPlayerOnly()
            mode = PlaybackMode.NONE
        }
        pending.cardView.findViewById<View>(R.id.posterTrailerHost)?.apply {
            animate().cancel()
            alpha = 0f
            visibility = View.GONE
        }
    }

    fun collapseActiveCard(animate: Boolean = true) {
        cancelPendingCard()
        val active = expandedCard ?: return
        expandedCard = null

        active.preDrawListener?.removeListener()
        active.preDrawListener = null
        active.widthAnimator?.cancel()
        active.widthAnimator = null

        if (mode == PlaybackMode.CARD) {
            stopPlayerOnly()
            mode = PlaybackMode.NONE
        }

        val cardView = active.cardView
        val rv = active.recyclerView
        val posterImg = cardView.findViewById<View>(R.id.posterImage)
        val trailerHost = cardView.findViewById<View>(R.id.posterTrailerHost)

        trailerHost?.animate()?.cancel()
        trailerHost?.alpha = 0f
        trailerHost?.visibility = View.GONE

        val startW = active.startWidth
        if (!animate || !cardView.isAttachedToWindow || !active.hasStartedPreDraw) {
            clearExpandedVisualTransforms(cardView, rv)
            resetCardViewToPortrait(cardView)
            if (active.hasStartedPreDraw && active.appliedRvScroll != 0 && rv.isAttachedToWindow) {
                rv.scrollBy(-active.appliedRvScroll, 0)
            }
            return
        }

        // Restore poster image width to match card width during shrink crossfade
        posterImg?.layoutParams?.let { pLp ->
            if (pLp.width != ViewGroup.LayoutParams.MATCH_PARENT) {
                pLp.width = ViewGroup.LayoutParams.MATCH_PARENT
                posterImg.layoutParams = pLp
            }
        }
        posterImg?.translationX = 0f
        posterImg?.animate()?.cancel()
        posterImg?.animate()?.alpha(1f)?.setDuration(220L)?.start()

        val startProgress = active.currentProgress.coerceIn(0f, 1f)
        if (startProgress <= 0.01f) {
            clearExpandedVisualTransforms(cardView, rv)
            resetCardViewToPortrait(cardView)
            if (active.appliedRvScroll != 0 && rv.isAttachedToWindow) {
                rv.scrollBy(-active.appliedRvScroll, 0)
            }
            return
        }

        var finalized = false
        var userScrolled = false
        var animRef: ValueAnimator? = null
        lateinit var scrollWatcher: RecyclerView.OnScrollListener

        fun finishCollapse() {
            if (finalized) return
            finalized = true
            rv.removeOnScrollListener(scrollWatcher)
            collapsingEntries.remove(cardView)
            clearExpandedVisualTransforms(cardView, rv)
            resetCardViewToPortrait(cardView)
            if (!userScrolled && active.appliedRvScroll != 0 && rv.isAttachedToWindow) {
                rv.scrollBy(-active.appliedRvScroll, 0)
            }
        }

        scrollWatcher = object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (dx != 0) {
                    userScrolled = true
                    animRef?.cancel()
                    finishCollapse()
                }
            }
        }
        rv.addOnScrollListener(scrollWatcher)

        val anim = ValueAnimator.ofFloat(startProgress, 0f).apply {
            duration = (250L * startProgress).roundToInt().toLong().coerceAtLeast(80L)
            interpolator = expandEase
            addUpdateListener { a ->
                if (!cardView.isAttachedToWindow) {
                    cancel()
                    finishCollapse()
                    return@addUpdateListener
                }
                val t = a.animatedValue as Float
                val frame = computeCardAnimationFrame(
                    progress = t,
                    startWidth = startW,
                    targetWidth = active.targetWidth,
                    actualLeftShift = active.actualLeftGrow
                )
                (cardView as? ExpandablePosterCardLayout)?.setAnimatedHorizontalClip(frame.clipLeft, frame.clipRight)
                val cardLeft = cardView.left
                for (i in 0 until rv.childCount) {
                    val child = rv.getChildAt(i) ?: continue
                    if (child === cardView) continue
                    child.translationX = if (child.left < cardLeft) {
                        frame.leftNeighborTranslationX
                    } else {
                        frame.rightNeighborTranslationX
                    }
                }
                cardView.findViewById<View>(R.id.posterBadgesStartGroup)?.translationX = frame.startBadgesTranslationX
                cardView.findViewById<View>(R.id.posterImdbBadge)?.translationX = frame.endBadgeTranslationX
                cardView.findViewById<View>(R.id.posterTitle)?.translationX = frame.posterTranslationX
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    finishCollapse()
                }
            })
        }
        animRef = anim
        collapsingEntries[cardView] = CollapsingEntry(anim) {
            anim.cancel()
            finishCollapse()
        }
        anim.start()
    }

    private fun snapAllCollapsingCards() {
        if (collapsingEntries.isEmpty()) return
        val pendingSnaps = collapsingEntries.values.toList()
        collapsingEntries.clear()
        pendingSnaps.forEach { it.snapNow() }
    }

    fun cancelAllPreviews(immediate: Boolean = false) {
        stopHeroTrailer(immediate = immediate)
        collapseActiveCard(animate = !immediate)
        if (immediate) snapAllCollapsingCards()
    }

    fun releaseAll() {
        mainHandler.removeCallbacksAndMessages(null)
        heroJob?.cancel()
        heroJob = null
        cardDwellJob?.cancel()
        cardDwellJob = null
        volumeAnimator?.cancel()
        volumeAnimator = null

        stopHeroTrailer(immediate = true)
        collapseActiveCard(animate = false)
        snapAllCollapsingCards()

        detachTextureView()
        player?.removeListener(playerListener)
        player?.release()
        player = null
        mode = PlaybackMode.NONE
        currentPreviewUrl = ""
        currentPreviewItemId = ""
    }

    // =========================================================================
    // 3. Shared ExoPlayer + TextureView Center-Crop Engine (Supports Custom Headers & SimpleCache)
    // =========================================================================

    private fun preparePreviewMedia(
        tv: TextureView,
        itemId: String,
        trailer: ResolvedTrailer,
        isHero: Boolean
    ) {
        val exo = ensurePlayer()
        exo.setVideoTextureView(tv)
        exo.volume = 0f

        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
            .setMaxVideoSize(if (isHero) 1280 else 854, if (isHero) 720 else 480)
            .setMaxVideoBitrate(if (isHero) 2_500_000 else 1_200_000)
            .build()

        currentPreviewUrl = trailer.previewUrl
        currentPreviewItemId = itemId

        val dataSourceFactory = TrailerCache.createDataSourceFactory(
            context = appContext,
            userAgent = PREVIEW_UA,
            headers = trailer.httpHeaders,
            connectTimeoutMs = 6_000,
            readTimeoutMs = 8_000
        )
        val mediaItemBuilder = MediaItem.Builder().setUri(Uri.parse(trailer.previewUrl))
        if (trailer.previewUrl.contains(".m3u8", ignoreCase = true)) {
            mediaItemBuilder.setMimeType(MimeTypes.APPLICATION_M3U8)
        }
        val mediaSource = DefaultMediaSourceFactory(dataSourceFactory)
            .createMediaSource(mediaItemBuilder.build())

        exo.setMediaSource(mediaSource)
        exo.prepare()
        exo.playWhenReady = true
    }

    private fun ensurePlayer(): ExoPlayer {
        player?.let { return it }
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(2_000, 6_000, 500, 1_000)
            .setTargetBufferBytes(4 * 1024 * 1024)
            .setBackBuffer(0, false)
            .build()
        val renderersFactory = DefaultRenderersFactory(appContext)
            .setEnableDecoderFallback(true)
        val trackSelector = DefaultTrackSelector(appContext)
        val exo = ExoPlayer.Builder(appContext, renderersFactory)
            .setTrackSelector(trackSelector)
            .setLoadControl(loadControl)
            .build()
        exo.repeatMode = Player.REPEAT_MODE_OFF
        exo.addListener(playerListener)
        player = exo
        return exo
    }

    private fun onFirstPreviewFrameReady() {
        textureView?.let { applyCenterCropTransform(it) }
        when (mode) {
            PlaybackMode.HERO -> {
                heroFirstFrameReady = true
                if (!heroDwellElapsed) {
                    // Loaded ahead of dwell timer -> hold silently on frame 0 until full dwell completes
                    player?.playWhenReady = false
                } else {
                    tryRevealHeroIfReady()
                }
            }
            PlaybackMode.CARD -> {
                val pending = pendingCard ?: return
                pending.firstFrameReady = true
                if (!pending.dwellElapsed) {
                    // Loaded ahead of dwell timer -> hold silently on frame 0 so user sees the full opening!
                    player?.playWhenReady = false
                } else {
                    tryExpandPendingCardIfReady()
                }
            }
            PlaybackMode.NONE -> Unit
        }
    }

    private fun onPreviewEndedOrFailed() {
        when (mode) {
            PlaybackMode.HERO -> stopHeroTrailer(immediate = false)
            PlaybackMode.CARD -> {
                if (pendingCard != null) {
                    cancelPendingCard()
                } else if (expandedCard != null) {
                    collapseActiveCard(animate = true)
                } else {
                    stopPlayerOnly()
                    mode = PlaybackMode.NONE
                }
            }
            PlaybackMode.NONE -> Unit
        }
    }

    private fun fadeInPreviewVolume() {
        volumeAnimator?.cancel()
        val exo = player ?: return
        volumeAnimator = ValueAnimator.ofFloat(0f, PREVIEW_VOLUME).apply {
            duration = 550L
            addUpdateListener { a ->
                exo.volume = a.animatedValue as Float
            }
            start()
        }
    }

    private fun stopPlayerOnly() {
        volumeAnimator?.cancel()
        volumeAnimator = null
        player?.apply {
            playWhenReady = false
            stop()
            clearMediaItems()
            clearVideoTextureView(textureView)
        }
        detachTextureView()
    }

    private fun attachTextureViewTo(container: ViewGroup): TextureView {
        detachTextureView()
        val tv = textureView ?: TextureView(appContext).apply {
            isOpaque = false
            addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                applyCenterCropTransform(v as TextureView)
            }
            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                    applyCenterCropTransform(this@apply)
                }
                override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
                    applyCenterCropTransform(this@apply)
                }
                override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean = true
                override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
            }
        }.also { textureView = it }

        container.addView(
            tv,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        return tv
    }

    private fun detachTextureView() {
        val tv = textureView ?: return
        (tv.parent as? ViewGroup)?.removeView(tv)
    }

    private fun applyCenterCropTransform(tv: TextureView) {
        val viewW = tv.width.toFloat()
        val viewH = tv.height.toFloat()
        if (viewW <= 0f || viewH <= 0f || videoWidth <= 0 || videoHeight <= 0) return
        if (viewW == lastTransformViewW &&
            viewH == lastTransformViewH &&
            videoWidth == lastTransformVideoW &&
            videoHeight == lastTransformVideoH
        ) {
            return
        }
        lastTransformViewW = viewW
        lastTransformViewH = viewH
        lastTransformVideoW = videoWidth
        lastTransformVideoH = videoHeight

        val videoRatio = videoWidth.toFloat() / videoHeight.toFloat()
        val viewRatio = viewW / viewH
        var scaleX = 1f
        var scaleY = 1f
        if (videoRatio > viewRatio) {
            scaleX = videoRatio / viewRatio
        } else {
            scaleY = viewRatio / videoRatio
        }
        transformMatrix.reset()
        transformMatrix.setScale(scaleX, scaleY, viewW / 2f, viewH / 2f)
        tv.setTransform(transformMatrix)
    }

    data class CardAnimFrame(
        val clipLeft: Int,
        val clipRight: Int,
        val leftNeighborTranslationX: Float,
        val rightNeighborTranslationX: Float,
        val startBadgesTranslationX: Float,
        val endBadgeTranslationX: Float,
        val posterTranslationX: Float
    )

    companion object {
        const val PORTRAIT_WIDTH_DP = 140f
        const val EXPANDED_WIDTH_DP = 344f

        // Longer dwell times so clicking a card to start the movie is always #1 priority,
        // while still pre-buffering silently so the video appears ALREADY loaded!
        private const val HERO_RESOLVE_DELAY_MS = 1_000L
        private const val HERO_PREBUFFER_DELAY_MS = 1_600L
        private const val HERO_DWELL_MS = 2_600L

        private const val CARD_RESOLVE_DELAY_MS = 800L
        private const val CARD_PREBUFFER_DELAY_MS = 1_250L
        private const val CARD_EXPAND_DWELL_MS = 2_000L

        private const val PREVIEW_VOLUME = 0.72f
        private const val PREVIEW_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

        /**
         * Pure edge-aware scroll compensation formula (100% JVM unit-testable):
         * - Left edge / 1st card -> shift <= 0 (opens to the RIGHT, pushing right cards; zero left clip)
         * - Right edge / last card -> shift >= extra - spaceRight (opens to the LEFT, pushing left cards; zero right clip)
         * - Middle cards -> shift = extra / 2 (expands symmetrically pushing both sides)
         */
        fun computeExpansionScrollShift(
            cardLeft: Int,
            startWidth: Int,
            targetWidth: Int,
            rvPaddingLeft: Int,
            rvVisibleRight: Int
        ): Int {
            val extraWidth = (targetWidth - startWidth).coerceAtLeast(0)
            val minShift = cardLeft + targetWidth - rvVisibleRight
            val maxShift = cardLeft - rvPaddingLeft
            return if (minShift <= maxShift) {
                (extraWidth / 2).coerceIn(minShift, maxShift)
            } else {
                maxShift
            }
        }

        /**
         * Pure zero-relayout frame geometry calculator for expanding/collapsing poster cards.
         */
        fun computeCardAnimationFrame(
            progress: Float,
            startWidth: Int,
            targetWidth: Int,
            actualLeftShift: Int
        ): CardAnimFrame {
            val extra = (targetWidth - startWidth).coerceAtLeast(0)
            val leftGrow = actualLeftShift.coerceIn(0, extra)
            val rightGrow = (extra - leftGrow).coerceAtLeast(0)
            val inv = 1f - progress.coerceIn(0f, 1f)
            val clipL = (leftGrow * inv).roundToInt()
            val minWidth = startWidth.coerceAtMost(targetWidth)
            val clipR = (targetWidth - rightGrow * inv).roundToInt().coerceAtLeast(clipL + minWidth)
            return CardAnimFrame(
                clipLeft = clipL,
                clipRight = clipR,
                leftNeighborTranslationX = leftGrow * inv,
                rightNeighborTranslationX = -rightGrow * inv,
                startBadgesTranslationX = clipL.toFloat(),
                endBadgeTranslationX = (clipR - targetWidth).toFloat(),
                posterTranslationX = clipL.toFloat()
            )
        }

        fun resetCardViewToPortrait(cardView: View) {
            (cardView as? ExpandablePosterCardLayout)?.clearAnimatedHorizontalClip()
            val isSpine = WatchedSpineController.isWatchedSpineCard(cardView)
            val targetDp = if (isSpine && !WatchedSpineController.isSpineExpanded(cardView)) {
                WatchedSpineController.SPINE_WIDTH_DP
            } else {
                PORTRAIT_WIDTH_DP
            }
            val targetW = (targetDp * cardView.resources.displayMetrics.density).roundToInt()
            cardView.layoutParams?.let { lp ->
                if (lp.width != targetW) {
                    lp.width = targetW
                    cardView.layoutParams = lp
                }
            }
            cardView.translationX = 0f
            cardView.findViewById<View>(R.id.posterBadgesStartGroup)?.translationX = 0f
            cardView.findViewById<View>(R.id.posterImdbBadge)?.translationX = 0f
            cardView.findViewById<View>(R.id.posterTitle)?.translationX = 0f
            cardView.findViewById<View>(R.id.posterImage)?.apply {
                animate().cancel()
                alpha = 1f
                translationX = 0f
                layoutParams?.let { pLp ->
                    if (pLp.width != ViewGroup.LayoutParams.MATCH_PARENT) {
                        pLp.width = ViewGroup.LayoutParams.MATCH_PARENT
                        layoutParams = pLp
                    }
                }
            }
            cardView.findViewById<ViewGroup>(R.id.posterTrailerHost)?.apply {
                animate().cancel()
                alpha = 0f
                visibility = View.GONE
                removeAllViews()
            }
        }
    }
}
