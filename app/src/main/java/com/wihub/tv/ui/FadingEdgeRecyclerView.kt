package com.wihub.tv.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import android.util.AttributeSet
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.roundToInt

/**
 * Horizontal RecyclerView that applies a true alpha transparency smoke/feather fade
 * on its left edge whenever scrolled past position 0, and optionally on its right edge
 * when [enableRightFade] is true and content overflows to the right (e.g. behind "Assista agora").
 *
 * Optimized for low-RAM TVs:
 * - Zero permanent LAYER_TYPE_HARDWARE FBO when edges are not active.
 * - Isolates Canvas.saveLayer() strictly to the narrow 56dp left/right fade strips.
 * - Invalidates on scroll only when fade visibility state changes.
 */
class FadingEdgeRecyclerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : RecyclerView(context, attrs, defStyleAttr) {

    var enableRightFade: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    private val fadeWidthPx: Float = 56f * resources.displayMetrics.density
    private val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
    }
    private var leftFadeShader: LinearGradient? = null
    private var rightFadeShader: LinearGradient? = null
    private var effectiveFadePx: Float = 0f
    private var lastCanLeft: Boolean = false
    private var lastCanRight: Boolean = false

    init {
        addOnScrollListener(object : OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                val canL = canScrollHorizontally(-1)
                val canR = enableRightFade && canScrollHorizontally(1)
                if (canL != lastCanLeft || canR != lastCanRight) {
                    invalidate()
                }
            }
        })
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        val fadeW = fadeWidthPx.coerceAtMost(w * 0.35f).roundToInt().toFloat().coerceAtLeast(1f)
        effectiveFadePx = fadeW
        leftFadeShader = LinearGradient(
            0f, 0f, fadeW, 0f,
            intArrayOf(
                Color.TRANSPARENT,
                Color.argb(60, 255, 255, 255),
                Color.argb(190, 255, 255, 255),
                Color.WHITE
            ),
            floatArrayOf(0f, 0.28f, 0.65f, 1f),
            Shader.TileMode.CLAMP
        )
        rightFadeShader = LinearGradient(
            w.toFloat() - fadeW, 0f, w.toFloat(), 0f,
            intArrayOf(
                Color.WHITE,
                Color.argb(190, 255, 255, 255),
                Color.argb(60, 255, 255, 255),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.35f, 0.72f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    override fun dispatchDraw(canvas: Canvas) {
        val needLeft = canScrollHorizontally(-1)
        val needRight = enableRightFade && canScrollHorizontally(1)
        lastCanLeft = needLeft
        lastCanRight = needRight

        if (!canvas.isHardwareAccelerated || width <= 0 || height <= 0 || (!needLeft && !needRight)) {
            super.dispatchDraw(canvas)
            return
        }

        val fadeW = if (effectiveFadePx > 0f) effectiveFadePx else fadeWidthPx.coerceAtMost(width * 0.35f)
        val w = width.toFloat()
        val h = height.toFloat()
        val leftCut = if (needLeft) fadeW else 0f
        val rightCut = if (needRight) (w - fadeW).coerceAtLeast(leftCut) else w

        if (rightCut > leftCut) {
            val midSave = canvas.save()
            canvas.clipRect(leftCut, 0f, rightCut, h)
            super.dispatchDraw(canvas)
            canvas.restoreToCount(midSave)
        }

        if (needLeft && leftCut > 0f) {
            @Suppress("DEPRECATION")
            val sc = canvas.saveLayer(0f, 0f, leftCut, h, null)
            super.dispatchDraw(canvas)
            leftFadeShader?.let {
                maskPaint.shader = it
                canvas.drawRect(0f, 0f, leftCut, h, maskPaint)
                maskPaint.shader = null
            }
            canvas.restoreToCount(sc)
        }

        if (needRight && rightCut < w) {
            @Suppress("DEPRECATION")
            val sc = canvas.saveLayer(rightCut, 0f, w, h, null)
            super.dispatchDraw(canvas)
            rightFadeShader?.let {
                maskPaint.shader = it
                canvas.drawRect(rightCut, 0f, w, h, maskPaint)
                maskPaint.shader = null
            }
            canvas.restoreToCount(sc)
        }
    }
}
