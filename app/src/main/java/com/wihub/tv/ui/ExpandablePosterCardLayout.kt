package com.wihub.tv.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.util.AttributeSet
import android.widget.FrameLayout

/**
 * Poster card root container that supports zero-relayout horizontal expansion/collapse
 * via [clipBounds] and dynamic foreground focus-border clipping without calling [requestLayout] per frame.
 */
class ExpandablePosterCardLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    private val animClipRect = Rect()
    private var hasAnimClip: Boolean = false

    fun setAnimatedHorizontalClip(left: Int, right: Int) {
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return
        val clampedL = left.coerceIn(0, w)
        val clampedR = right.coerceIn(clampedL, w)
        animClipRect.set(clampedL, 0, clampedR, h)
        hasAnimClip = true
        clipBounds = animClipRect
        pivotX = (clampedL + clampedR) * 0.5f
        pivotY = h * 0.5f
        invalidate()
    }

    fun clearAnimatedHorizontalClip() {
        if (!hasAnimClip && clipBounds == null) return
        hasAnimClip = false
        clipBounds = null
        if (width > 0 && height > 0) {
            foreground?.setBounds(0, 0, width, height)
            pivotX = width * 0.5f
            pivotY = height * 0.5f
        }
        invalidate()
    }

    override fun onDrawForeground(canvas: Canvas) {
        if (hasAnimClip) {
            val fg = foreground
            if (fg != null) {
                fg.setBounds(animClipRect.left, 0, animClipRect.right, height)
                fg.draw(canvas)
            }
            return
        }
        super.onDrawForeground(canvas)
    }
}
