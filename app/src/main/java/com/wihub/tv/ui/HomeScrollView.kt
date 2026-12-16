package com.wihub.tv.ui

import android.animation.ObjectAnimator
import android.content.Context
import android.graphics.Rect
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.ScrollView

/**
 * Custom ScrollView for TV D-pad navigation that completely delegates focus scrolling
 * to smooth, interruptible smooth acrylic-style scroll animations instead of framework jumps,
 * and never intercepts D-Pad directional keys or steals focus from its children.
 */
class HomeScrollView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.scrollViewStyle
) : ScrollView(context, attrs, defStyleAttr) {

    private var scrollAnimator: ObjectAnimator? = null
    private val smoothCurve = PathInterpolator(0.22f, 1f, 0.36f, 1f)

    init {
        isFocusable = false
        isFocusableInTouchMode = false
    }

    override fun executeKeyEvent(event: KeyEvent): Boolean {
        return when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT -> false
            else -> super.executeKeyEvent(event)
        }
    }

    override fun arrowScroll(direction: Int): Boolean {
        return false
    }

    override fun requestChildRectangleOnScreen(
        child: View,
        rectangle: Rect,
        immediate: Boolean
    ): Boolean {
        return true
    }

    override fun computeScrollDeltaToGetChildRectOnScreen(rect: Rect?): Int {
        return 0
    }

    fun animateScrollToY(targetY: Int, durationMs: Long = 400L) {
        val contentHeight = getChildAt(0)?.height ?: 0
        val maxScroll = (contentHeight - height).coerceAtLeast(0)
        val clamped = targetY.coerceIn(0, maxScroll)
        if (scrollY == clamped && scrollAnimator?.isRunning != true) return

        scrollAnimator?.cancel()
        scrollAnimator = ObjectAnimator.ofInt(this, "scrollY", scrollY, clamped).apply {
            duration = durationMs
            interpolator = smoothCurve
            start()
        }
    }

    fun cancelScrollAnimation() {
        scrollAnimator?.cancel()
    }
}
