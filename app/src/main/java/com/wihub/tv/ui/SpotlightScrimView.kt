package com.wihub.tv.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

/**
 * Full-screen dim scrim for popovers/modals that leaves the triggering anchor view
 * (button, app card, poster, or continue-watching card) completely UN-DIMMED
 * via an EVEN_ODD rounded-rect cutout, just like tvOS / iOS context menus.
 */
class SpotlightScrimView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#66040A09")
        style = Paint.Style.FILL
    }
    private val path = Path()
    private val holeRect = RectF()
    private var holeRadiusPx: Float = 0f
    private var hasHole: Boolean = false

    private val selfLoc = IntArray(2)
    private val anchorLoc = IntArray(2)

    fun setSpotlightAnchor(anchor: View?, cornerRadiusDp: Float? = null) {
        if (anchor == null || !anchor.isShown || anchor.width <= 0 || anchor.height <= 0) {
            hasHole = false
            invalidate()
            return
        }
        getLocationInWindow(selfLoc)
        anchor.getLocationInWindow(anchorLoc)

        // Account for current focus scale on the anchor so the cutout matches its visible bounds
        val scaledW = anchor.width * anchor.scaleX
        val scaledH = anchor.height * anchor.scaleY
        val cx = (anchorLoc[0] - selfLoc[0]) + scaledW / 2f
        val cy = (anchorLoc[1] - selfLoc[1]) + scaledH / 2f
        val pad = 2f * resources.displayMetrics.density
        holeRect.set(
            cx - scaledW / 2f - pad,
            cy - scaledH / 2f - pad,
            cx + scaledW / 2f + pad,
            cy + scaledH / 2f + pad
        )

        val density = resources.displayMetrics.density
        holeRadiusPx = when {
            cornerRadiusDp != null -> cornerRadiusDp * density
            // Circular buttons (e.g. 38x38 Settings button) -> full circle cutout
            kotlin.math.abs(anchor.width - anchor.height) <= (4 * density) && anchor.width <= (64 * density) ->
                minOf(holeRect.width(), holeRect.height()) / 2f
            // Sharp 2:3 movie/series posters (height > width) -> 0dp square cutout
            anchor.height > anchor.width -> 2f * density
            // Rounded horizontal cards (apps / quick access / continue watching)
            else -> 14f * density
        }
        hasHole = true
        invalidate()
    }

    fun clearSpotlight() {
        hasHole = false
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0) return
        if (!hasHole) {
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), scrimPaint)
            return
        }
        path.reset()
        path.fillType = Path.FillType.EVEN_ODD
        path.addRect(0f, 0f, width.toFloat(), height.toFloat(), Path.Direction.CW)
        path.addRoundRect(holeRect, holeRadiusPx, holeRadiusPx, Path.Direction.CW)
        canvas.drawPath(path, scrimPaint)
    }
}
