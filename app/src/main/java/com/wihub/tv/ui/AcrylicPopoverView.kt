package com.wihub.tv.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.widget.LinearLayout

/**
 * Global WiHub Real Acrylic Glass Popover/Modal surface.
 * Renders a soft, translucent real-screen blur ([AcrylicBackdrop.cachedWindowBlurBitmap])
 * aligned pixel-accurately to the actual content behind this modal — with zero artificial
 * top brightening sheen and clean subtle border.
 */
class AcrylicPopoverView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : LinearLayout(context, attrs, defStyleAttr) {

    private val clipPath = Path()
    private val boundsF = RectF()
    private val srcRect = Rect()
    private val dstRect = Rect()
    private val location = IntArray(2)

    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val tintPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.parseColor("#2EF7F5EA")
    }

    private var cornerRadiusPx: Float = 16f * resources.displayMetrics.density

    init {
        setWillNotDraw(false)
        borderPaint.strokeWidth = 1f * resources.displayMetrics.density
        RoundedOutline.apply(this, 16f)
    }

    fun setCornerRadiusDp(dp: Float) {
        cornerRadiusPx = dp * resources.displayMetrics.density
        RoundedOutline.apply(this, dp)
        rebuildGradients(width, height)
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildGradients(w, h)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (changed) {
            invalidate()
        }
    }

    private fun rebuildGradients(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        boundsF.set(0f, 0f, w.toFloat(), h.toFloat())
        clipPath.reset()
        clipPath.addRoundRect(boundsF, cornerRadiusPx, cornerRadiusPx, Path.Direction.CW)

        // Subtle, uniform dark acrylic veil (more transparent, zero artificial white highlight at top)
        tintPaint.shader = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            Color.parseColor("#76091013"),
            Color.parseColor("#8C060B0E"),
            Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        val w = width
        val h = height
        if (w > 0 && h > 0) {
            val save = canvas.save()
            canvas.clipPath(clipPath)

            // 1. Prefer live window blur capturing real cards/content behind this modal
            val blurBmp = AcrylicBackdrop.cachedWindowBlurBitmap?.takeIf { !it.isRecycled }
                ?: AcrylicBackdrop.cachedAcrylicBitmap?.takeIf { !it.isRecycled }
            val root = rootView
            val rootW = root?.width ?: 0
            val rootH = root?.height ?: 0
            if (blurBmp != null && rootW > 0 && rootH > 0) {
                resolveUnscaledLocationInRoot(root, location)
                val bw = blurBmp.width
                val bh = blurBmp.height
                val left = ((location[0].toFloat() / rootW) * bw).toInt().coerceIn(0, bw - 1)
                val top = ((location[1].toFloat() / rootH) * bh).toInt().coerceIn(0, bh - 1)
                val right = (((location[0] + w).toFloat() / rootW) * bw).toInt().coerceIn(left + 1, bw)
                val bottom = (((location[1] + h).toFloat() / rootH) * bh).toInt().coerceIn(top + 1, bh)
                srcRect.set(left, top, right, bottom)
                dstRect.set(0, 0, w, h)
                canvas.drawBitmap(blurBmp, srcRect, dstRect, bitmapPaint)
            } else {
                canvas.drawColor(Color.parseColor("#B8091013"))
            }

            // 2. Clean translucent acrylic dark tint (no fake white sheen)
            canvas.drawRect(boundsF, tintPaint)
            canvas.restoreToCount(save)

            // 3. Subtle hairline border
            val halfStroke = borderPaint.strokeWidth / 2f
            canvas.drawRoundRect(
                halfStroke,
                halfStroke,
                w - halfStroke,
                h - halfStroke,
                cornerRadiusPx,
                cornerRadiusPx,
                borderPaint
            )
        }
        super.onDraw(canvas)
    }

    /**
     * Walks up parent views to [root] summing unscaled layout + translation offsets so the
     * cropped region of [AcrylicBackdrop.cachedWindowBlurBitmap] matches 1:1 with the real pixels
     * behind this popover even while spring scaleX/scaleY animations are running.
     */
    private fun resolveUnscaledLocationInRoot(root: android.view.View?, out: IntArray) {
        var x = 0f
        var y = 0f
        var cur: android.view.View? = this
        while (cur != null && cur !== root) {
            x += cur.left + cur.translationX
            y += cur.top + cur.translationY
            val p = cur.parent as? android.view.View
            if (p != null) {
                x -= p.scrollX
                y -= p.scrollY
            }
            cur = p
        }
        out[0] = x.toInt()
        out[1] = y.toInt()
    }
}
