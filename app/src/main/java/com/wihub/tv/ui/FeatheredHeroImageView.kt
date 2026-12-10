package com.wihub.tv.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.util.AttributeSet
import android.view.View
import android.widget.FrameLayout
import androidx.appcompat.widget.AppCompatImageView

/**
 * Netflix-style feathered hero backdrop:
 * - Left text area (0%..30%) fades completely to transparent so the dark background
 *   takes over behind the title/synopsis and there is zero harsh edge next to the sidebar.
 * - Right visual area stays 100% crisp with zero darkening shadow.
 * - Bottom melts softly into the background with no cutoff line.
 * - Hardware layer is kept ONLY while visible and attached to window, freeing GPU FBOs when hidden.
 */
class FeatheredHeroImageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : AppCompatImageView(context, attrs, defStyleAttr) {

    private val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
    }
    private var topShader: LinearGradient? = null
    private var bottomShader: LinearGradient? = null
    private var leftShader: LinearGradient? = null

    var fadeTop: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var fadeBottom: Boolean = true
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var bottomFadeStartFraction: Float = 0.56f
        set(value) {
            val clamped = value.coerceIn(0.30f, 0.85f)
            if (field != clamped) {
                field = clamped
                rebuildShaders(width, height)
                invalidate()
            }
        }

    init {
        updateHardwareLayer(visibility == VISIBLE && isAttachedToWindow)
    }

    override fun setVisibility(visibility: Int) {
        super.setVisibility(visibility)
        updateHardwareLayer(visibility == VISIBLE && isAttachedToWindow)
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        updateHardwareLayer(isShown && isAttachedToWindow)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateHardwareLayer(isShown)
    }

    override fun onDetachedFromWindow() {
        updateHardwareLayer(false)
        super.onDetachedFromWindow()
    }

    private fun updateHardwareLayer(active: Boolean) {
        val desired = if (active) LAYER_TYPE_HARDWARE else LAYER_TYPE_NONE
        if (layerType != desired) {
            setLayerType(desired, null)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildShaders(w, h)
    }

    private fun rebuildShaders(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return

        // Gentle top fade (disabled by default; kept only if explicitly requested)
        topShader = LinearGradient(
            0f, 0f, 0f, h * 0.20f,
            intArrayOf(
                Color.TRANSPARENT,
                Color.argb(120, 255, 255, 255),
                Color.WHITE
            ),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP
        )

        // Smooth misty bottom fade positioned proportionally to bottomFadeStartFraction
        val s0 = h * bottomFadeStartFraction
        bottomShader = LinearGradient(
            0f, s0, 0f, h.toFloat(),
            intArrayOf(
                Color.WHITE,
                Color.argb(190, 255, 255, 255),
                Color.argb(55, 255, 255, 255),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.45f, 0.80f, 1f),
            Shader.TileMode.CLAMP
        )

        // Deep Netflix-style left fade: completely hidden behind sidebar & text, clear on the right
        leftShader = LinearGradient(
            0f, 0f, w * 0.64f, 0f,
            intArrayOf(
                Color.TRANSPARENT,
                Color.TRANSPARENT,
                Color.argb(40, 255, 255, 255),
                Color.argb(185, 255, 255, 255),
                Color.WHITE
            ),
            floatArrayOf(0f, 0.42f, 0.58f, 0.78f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        if (fadeTop) {
            topShader?.let {
                maskPaint.shader = it
                canvas.drawRect(0f, 0f, w, h * 0.20f, maskPaint)
            }
        }
        if (fadeBottom) {
            bottomShader?.let {
                maskPaint.shader = it
                canvas.drawRect(0f, h * bottomFadeStartFraction, w, h, maskPaint)
            }
        }
        leftShader?.let {
            maskPaint.shader = it
            canvas.drawRect(0f, 0f, w * 0.64f, h, maskPaint)
        }
        maskPaint.shader = null
    }
}

/**
 * Container version of [FeatheredHeroImageView] that applies the exact same Netflix-style
 * left + bottom feathered alpha mask over child views (e.g. a TextureView playing an ambient
 * Hero trailer seamlessly in the exact same position and opacity shape as the hero backdrop!).
 * Hardware layer is kept ONLY while visible and attached to window.
 */
class FeatheredVideoContainer @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    private val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
    }
    private var bottomShader: LinearGradient? = null
    private var leftShader: LinearGradient? = null

    var fadeBottom: Boolean = true
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var bottomFadeStartFraction: Float = 0.68f
        set(value) {
            val clamped = value.coerceIn(0.30f, 0.85f)
            if (field != clamped) {
                field = clamped
                rebuildShaders(width, height)
                invalidate()
            }
        }

    init {
        setWillNotDraw(false)
        updateHardwareLayer(visibility == VISIBLE && isAttachedToWindow)
    }

    override fun setVisibility(visibility: Int) {
        super.setVisibility(visibility)
        updateHardwareLayer(visibility == VISIBLE && isAttachedToWindow)
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        updateHardwareLayer(isShown && isAttachedToWindow)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateHardwareLayer(isShown)
    }

    override fun onDetachedFromWindow() {
        updateHardwareLayer(false)
        super.onDetachedFromWindow()
    }

    private fun updateHardwareLayer(active: Boolean) {
        val desired = if (active) LAYER_TYPE_HARDWARE else LAYER_TYPE_NONE
        if (layerType != desired) {
            setLayerType(desired, null)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildShaders(w, h)
    }

    private fun rebuildShaders(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        val s0 = h * bottomFadeStartFraction
        bottomShader = LinearGradient(
            0f, s0, 0f, h.toFloat(),
            intArrayOf(
                Color.WHITE,
                Color.argb(190, 255, 255, 255),
                Color.argb(55, 255, 255, 255),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.45f, 0.80f, 1f),
            Shader.TileMode.CLAMP
        )
        leftShader = LinearGradient(
            0f, 0f, w * 0.64f, 0f,
            intArrayOf(
                Color.TRANSPARENT,
                Color.TRANSPARENT,
                Color.argb(40, 255, 255, 255),
                Color.argb(185, 255, 255, 255),
                Color.WHITE
            ),
            floatArrayOf(0f, 0.42f, 0.58f, 0.78f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        if (fadeBottom) {
            bottomShader?.let {
                maskPaint.shader = it
                canvas.drawRect(0f, h * bottomFadeStartFraction, w, h, maskPaint)
            }
        }
        leftShader?.let {
            maskPaint.shader = it
            canvas.drawRect(0f, 0f, w * 0.64f, h, maskPaint)
        }
        maskPaint.shader = null
    }
}
