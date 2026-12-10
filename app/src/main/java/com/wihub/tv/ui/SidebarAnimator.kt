package com.wihub.tv.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Rect
import android.view.View
import android.view.animation.PathInterpolator
import kotlin.math.roundToInt

/**
 * Shared zero-relayout Sidebar expand/collapse animator used across all 6 TV Activities.
 * Uses [View.setClipBounds] + [View.setTranslationX] during animation so the root layout hierarchy
 * never re-measures at 60fps, restoring exact collapsed [layoutParams.width] on end for FocusFinder.
 */
object SidebarAnimator {

    private val ease = PathInterpolator(0.22f, 1f, 0.36f, 1f)

    fun animate(
        sidebar: View,
        contentToShift: View,
        expanded: Boolean,
        collapsedDp: Float,
        expandedDp: Float,
        previousAnimator: ValueAnimator?
    ): ValueAnimator {
        previousAnimator?.cancel()

        val density = sidebar.resources.displayMetrics.density
        val collapsedPx = (collapsedDp * density).roundToInt()
        val expandedPx = (expandedDp * density).roundToInt()
        val currentVisualW = (
            sidebar.clipBounds?.width()?.takeIf { it > 0 }
                ?: sidebar.width.takeIf { it > 0 }
                ?: sidebar.layoutParams.width.takeIf { it > 0 }
                ?: collapsedPx
            ).coerceIn(collapsedPx, expandedPx)
        val targetW = if (expanded) expandedPx else collapsedPx

        // Keep layoutParams at expandedPx while animating so labels inside have full room without per-frame relayout
        val lp = sidebar.layoutParams
        if (lp.width != expandedPx) {
            lp.width = expandedPx
            sidebar.layoutParams = lp
        }

        val clipH = sidebar.height.takeIf { it > 0 }
            ?: sidebar.rootView?.height?.takeIf { it > 0 }
            ?: 2160
        val clipRect = Rect(0, 0, currentVisualW, clipH)
        sidebar.clipBounds = clipRect

        var canceled = false
        return ValueAnimator.ofInt(currentVisualW, targetW).apply {
            duration = 250L
            interpolator = ease
            addUpdateListener { anim ->
                val curW = anim.animatedValue as Int
                val hNow = sidebar.height.takeIf { it > 0 } ?: clipH
                clipRect.set(0, 0, curW, hNow)
                sidebar.clipBounds = clipRect
                contentToShift.translationX = (curW - collapsedPx).toFloat().coerceAtLeast(0f)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationCancel(animation: Animator) {
                    canceled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (canceled) return
                    sidebar.clipBounds = null
                    if (!expanded) {
                        val endLp = sidebar.layoutParams
                        if (endLp.width != collapsedPx) {
                            endLp.width = collapsedPx
                            sidebar.layoutParams = endLp
                        }
                        contentToShift.translationX = 0f
                    }
                }
            })
            start()
        }
    }
}
