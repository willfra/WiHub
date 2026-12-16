package com.wihub.tv.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.animation.PathInterpolator
import androidx.recyclerview.widget.RecyclerView
import com.wihub.tv.R
import java.util.WeakHashMap
import kotlin.math.roundToInt

/**
 * Controls the "shelf spine" (sideways Blu-ray/book card) state for watched movies and
 * 100%-watched series across all poster shelves:
 * - Collapsed width: [SPINE_WIDTH_DP] (48dp) showing cropped poster art + vertical logo/title.
 * - Quick D-Pad pass-over: keeps the card at 48dp (zero row jumping while browsing!).
 * - Focused dwell >= [SPINE_EXPAND_DWELL_MS] (2.0s): smoothly animates open to [PORTRAIT_WIDTH_DP]
 *   (140dp) revealing the full cover art, then smoothly collapses back to 48dp when focus leaves.
 */
object WatchedSpineController {

    const val SPINE_WIDTH_DP = 48f
    const val PORTRAIT_WIDTH_DP = 140f
    const val SPINE_EXPAND_DWELL_MS = 2_000L
    private const val ANIM_DURATION_MS = 280L

    private val mainHandler = Handler(Looper.getMainLooper())
    private val ease = PathInterpolator(0.22f, 1f, 0.36f, 1f)
    private val activeAnimators = WeakHashMap<View, ValueAnimator>()
    private val pendingExpandRunnables = WeakHashMap<View, Runnable>()

    fun isWatchedSpineCard(cardView: View): Boolean =
        cardView.getTag(R.id.tag_is_watched_spine) == true

    fun isSpineExpanded(cardView: View): Boolean =
        cardView.getTag(R.id.tag_spine_expanded) == true

    fun spineWidthPx(view: View): Int =
        (SPINE_WIDTH_DP * view.resources.displayMetrics.density).roundToInt()

    fun portraitWidthPx(view: View): Int =
        (PORTRAIT_WIDTH_DP * view.resources.displayMetrics.density).roundToInt()

    fun applyImmediateState(cardView: View, isWatchedSpine: Boolean, expanded: Boolean = false) {
        cancelPendingAndAnim(cardView)
        cardView.setTag(R.id.tag_is_watched_spine, isWatchedSpine)
        cardView.setTag(R.id.tag_spine_expanded, isWatchedSpine && expanded)

        val showSpineLook = isWatchedSpine && !expanded
        val targetW = if (showSpineLook) spineWidthPx(cardView) else portraitWidthPx(cardView)
        cardView.layoutParams?.let { lp ->
            if (lp.width != targetW) {
                lp.width = targetW
                cardView.layoutParams = lp
            }
        }

        val spineOverlay = cardView.findViewById<View>(R.id.posterSpineOverlay)
        val bottomGrad = cardView.findViewById<View>(R.id.posterBottomGradient)
        val title = cardView.findViewById<View>(R.id.posterTitle)
        val startBadges = cardView.findViewById<View>(R.id.posterBadgesStartGroup)
        val imdb = cardView.findViewById<View>(R.id.posterImdbBadge)
        val release = cardView.findViewById<View>(R.id.posterReleaseBadge)

        if (showSpineLook) {
            spineOverlay?.visibility = View.VISIBLE
            spineOverlay?.alpha = 1f
            bottomGrad?.alpha = 0f
            title?.alpha = 0f
            startBadges?.alpha = 0f
            imdb?.alpha = 0f
            release?.alpha = 0f
        } else {
            spineOverlay?.alpha = 0f
            spineOverlay?.visibility = View.GONE
            bottomGrad?.alpha = 1f
            title?.alpha = 1f
            startBadges?.alpha = 1f
            imdb?.alpha = 1f
            release?.alpha = 1f
        }
    }

    fun onCardFocusChanged(cardView: View, parentRv: RecyclerView?, hasFocus: Boolean) {
        if (!isWatchedSpineCard(cardView)) {
            cancelPendingAndAnim(cardView)
            return
        }
        if (hasFocus) {
            cancelPendingOnly(cardView)
            if (isSpineExpanded(cardView)) return
            val runnable = Runnable {
                pendingExpandRunnables.remove(cardView)
                if (cardView.isAttachedToWindow && cardView.hasFocus() && isWatchedSpineCard(cardView)) {
                    animateWidth(cardView, parentRv, expand = true)
                }
            }
            pendingExpandRunnables[cardView] = runnable
            mainHandler.postDelayed(runnable, SPINE_EXPAND_DWELL_MS)
        } else {
            cancelPendingOnly(cardView)
            val currentW = cardView.layoutParams?.width ?: spineWidthPx(cardView)
            val collapsedW = spineWidthPx(cardView)
            if (isSpineExpanded(cardView) || currentW > collapsedW) {
                animateWidth(cardView, parentRv, expand = false)
            }
        }
    }

    fun cancelPendingAndAnim(cardView: View) {
        cancelPendingOnly(cardView)
        activeAnimators.remove(cardView)?.cancel()
    }

    private fun cancelPendingOnly(cardView: View) {
        pendingExpandRunnables.remove(cardView)?.let { mainHandler.removeCallbacks(it) }
    }

    private fun animateWidth(cardView: View, parentRv: RecyclerView?, expand: Boolean) {
        activeAnimators.remove(cardView)?.cancel()
        val spineW = spineWidthPx(cardView)
        val fullW = portraitWidthPx(cardView)
        val startW = (cardView.layoutParams?.width ?: if (expand) spineW else fullW)
            .coerceIn(spineW, fullW)
        val targetW = if (expand) fullW else spineW
        if (startW == targetW) {
            applyImmediateState(cardView, isWatchedSpine = true, expanded = expand)
            return
        }

        cardView.setTag(R.id.tag_spine_expanded, expand)
        val spineOverlay = cardView.findViewById<View>(R.id.posterSpineOverlay)
        val bottomGrad = cardView.findViewById<View>(R.id.posterBottomGradient)
        val title = cardView.findViewById<View>(R.id.posterTitle)
        val startBadges = cardView.findViewById<View>(R.id.posterBadgesStartGroup)
        val imdb = cardView.findViewById<View>(R.id.posterImdbBadge)
        val release = cardView.findViewById<View>(R.id.posterReleaseBadge)

        if (expand) {
            spineOverlay?.visibility = View.VISIBLE
        } else {
            spineOverlay?.visibility = View.VISIBLE
        }

        val anim = ValueAnimator.ofInt(startW, targetW).apply {
            duration = ANIM_DURATION_MS
            interpolator = ease
            addUpdateListener { va ->
                val w = va.animatedValue as Int
                val lp = cardView.layoutParams
                if (lp != null && lp.width != w) {
                    lp.width = w
                    cardView.layoutParams = lp
                }
                val span = (fullW - spineW).coerceAtLeast(1).toFloat()
                val openFrac = ((w - spineW) / span).coerceIn(0f, 1f)
                // Crossfade spine overlay out during first 55% of opening, cover details in during last 55%
                val spineAlpha = (1f - (openFrac / 0.55f)).coerceIn(0f, 1f)
                val coverAlpha = ((openFrac - 0.45f) / 0.55f).coerceIn(0f, 1f)
                spineOverlay?.alpha = spineAlpha
                bottomGrad?.alpha = coverAlpha
                title?.alpha = coverAlpha
                startBadges?.alpha = coverAlpha
                imdb?.alpha = coverAlpha
                release?.alpha = coverAlpha

                // Keep right edge comfortably visible if expanding near the right boundary
                if (expand && parentRv != null && parentRv.width > 0) {
                    val visibleRight = parentRv.width - parentRv.paddingRight
                    val overflowRight = (cardView.left + w) - visibleRight
                    if (overflowRight > 0) {
                        parentRv.scrollBy(overflowRight, 0)
                    }
                }
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    activeAnimators.remove(cardView)
                    if (expand) {
                        spineOverlay?.visibility = View.GONE
                    } else {
                        spineOverlay?.visibility = View.VISIBLE
                        spineOverlay?.alpha = 1f
                    }
                }
            })
        }
        activeAnimators[cardView] = anim
        anim.start()
    }
}
