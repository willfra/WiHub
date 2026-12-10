package com.wihub.tv.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.util.AttributeSet
import android.view.View
import com.wihub.tv.iptv.EpgProgram
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class EpgTimeWindow(
    val startMs: Long,
    val endMs: Long,
    val nowMs: Long
) {
    val durationMs: Long get() = (endMs - startMs).coerceAtLeast(1L)

    fun fractionFor(timeMs: Long): Float {
        return ((timeMs - startMs).toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    }

    fun slotTimestamps(stepMinutes: Int = 30): List<Long> {
        val stepMs = stepMinutes * 60_000L
        val slots = mutableListOf<Long>()
        var t = startMs
        while (t < endMs) {
            slots.add(t)
            t += stepMs
        }
        return slots
    }

    companion object {
        /**
         * Creates a classic TV guide time window floored to the current 30-minute boundary
         * spanning [hours] hours ahead (default 3 hours = 6 slots of 30 min).
         */
        fun current(nowMs: Long = System.currentTimeMillis(), hours: Int = 3): EpgTimeWindow {
            val thirtyMin = 30 * 60_000L
            val flooredStart = (nowMs / thirtyMin) * thirtyMin
            val end = flooredStart + hours * 60 * 60_000L
            return EpgTimeWindow(flooredStart, end, nowMs)
        }
    }
}

/**
 * Time ruler header aligned pixel-for-pixel with [EpgTimelineRowView].
 * Displays 30-minute marks (e.g. 19:00, 19:30, 20:00...) and a Lime indicator at current time.
 */
class EpgTimeHeaderView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val density = resources.displayMetrics.density
    private val sp = resources.displayMetrics.scaledDensity
    private val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())

    private var window: EpgTimeWindow = EpgTimeWindow.current()

    private val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#B8F7F5EA")
        textSize = 11.5f * sp
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#24F7F5EA")
        strokeWidth = 1f * density
    }

    private val nowPillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#DDF477")
        style = Paint.Style.FILL
    }

    private val nowTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#102927")
        textSize = 10.5f * sp
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }

    private val pillRect = RectF()

    fun setTimeWindow(newWindow: EpgTimeWindow) {
        window = newWindow
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val slots = window.slotTimestamps(30)
        val baseline = h - 8f * density
        val nowX = window.fractionFor(window.nowMs) * w

        for (slotMs in slots) {
            val x = window.fractionFor(slotMs) * w
            canvas.drawLine(x, h - 7f * density, x, h, tickPaint)
            // Avoid overlapping the current-time lime pill
            if (kotlin.math.abs(x - nowX) > 46f * density || x == 0f) {
                val label = timeFmt.format(Date(slotMs))
                canvas.drawText(label, x + 5f * density, baseline, labelPaint)
            }
        }

        // Current-time Lime badge + vertical marker tick
        val nowLabel = timeFmt.format(Date(window.nowMs))
        val textW = nowTextPaint.measureText(nowLabel)
        val padH = 6f * density
        val pillW = textW + padH * 2f
        val pillH = 18f * density
        val left = (nowX - pillW / 2f).coerceIn(0f, (w - pillW).coerceAtLeast(0f))
        val top = (h - pillH) / 2f
        pillRect.set(left, top, left + pillW, top + pillH)
        canvas.drawRoundRect(pillRect, 4f * density, 4f * density, nowPillPaint)

        val fm = nowTextPaint.fontMetrics
        val textY = pillRect.centerY() - (fm.ascent + fm.descent) / 2f
        canvas.drawText(nowLabel, left + padH, textY, nowTextPaint)
    }
}

/**
 * High-performance single-channel EPG timeline row showing current and upcoming programs
 * proportionally across [EpgTimeWindow], with a Lime progress bar and current-time line.
 */
class EpgTimelineRowView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val density = resources.displayMetrics.density
    private val sp = resources.displayMetrics.scaledDensity
    private val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())

    private var window: EpgTimeWindow = EpgTimeWindow.current()
    private var programs: List<EpgProgram> = emptyList()
    private var fallbackTitle: String = ""
    private var fallbackSubtitle: String = ""
    private var rowFocused: Boolean = false

    private val cellBgCurrent = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#1EF7F5EA")
        style = Paint.Style.FILL
    }

    private val cellBgCurrentFocused = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2CF7F5EA")
        style = Paint.Style.FILL
    }

    private val cellBgUpcoming = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#0EF7F5EA")
        style = Paint.Style.FILL
    }

    private val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#20F7F5EA")
        strokeWidth = 1f * density
    }

    private val progressTrackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#24F7F5EA")
        style = Paint.Style.FILL
    }

    private val progressLimePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#DDF477")
        style = Paint.Style.FILL
    }

    private val nowLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#66DDF477")
        strokeWidth = 1.5f * density
    }

    private val titleCurrentPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F7F5EA")
        textSize = 12.5f * sp
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private val titleUpcomingPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#B8F7F5EA")
        textSize = 12f * sp
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    }

    private val subtitlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#88F7F5EA")
        textSize = 10.5f * sp
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    }

    private class PreparedProgram(
        val program: EpgProgram,
        val timeLabel: String
    ) {
        var cachedAvailW: Float = -1f
        var cachedIsCurrent: Boolean = false
        var ellipsizedTitle: String = ""
        var ellipsizedTime: String = ""
    }

    private var preparedPrograms: List<PreparedProgram> = emptyList()
    private var cachedFallbackAvailW: Float = -1f
    private var cachedFallbackTitle: String = ""
    private var cachedFallbackSub: String = ""
    private val cellRect = RectF()

    fun bind(
        timeWindow: EpgTimeWindow,
        channelPrograms: List<EpgProgram>,
        emptyTitle: String,
        emptySubtitle: String
    ) {
        window = timeWindow
        programs = channelPrograms
        preparedPrograms = channelPrograms.map { prog ->
            PreparedProgram(
                program = prog,
                timeLabel = "${timeFmt.format(Date(prog.startUtcMs))} - ${timeFmt.format(Date(prog.endUtcMs))}"
            )
        }
        fallbackTitle = emptyTitle
        fallbackSubtitle = emptySubtitle
        cachedFallbackAvailW = -1f
        invalidate()
    }

    fun setRowFocused(focused: Boolean) {
        if (rowFocused != focused) {
            rowFocused = focused
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val gap = 2f * density
        val padX = 10f * density

        if (preparedPrograms.isEmpty()) {
            // Clean single cell across window when channel has no XMLTV schedule
            cellRect.set(0f, 0f, w, h)
            canvas.drawRect(cellRect, if (rowFocused) cellBgCurrentFocused else cellBgUpcoming)
            drawFallbackCellText(
                canvas = canvas,
                right = w,
                h = h,
                padX = padX
            )
        } else {
            for (prep in preparedPrograms) {
                val prog = prep.program
                val startFrac = window.fractionFor(prog.startUtcMs)
                val endFrac = window.fractionFor(prog.endUtcMs)
                val left = startFrac * w
                val right = (endFrac * w - gap).coerceAtLeast(left + 2f * density)
                val cellW = right - left
                if (cellW < 4f * density) continue

                val isCurrent = prog.startUtcMs <= window.nowMs && prog.endUtcMs > window.nowMs
                val bgPaint = when {
                    isCurrent && rowFocused -> cellBgCurrentFocused
                    isCurrent -> cellBgCurrent
                    else -> cellBgUpcoming
                }

                cellRect.set(left, 0f, right, h)
                canvas.drawRect(cellRect, bgPaint)

                // Subtle vertical grid divider on the right of each program block
                canvas.drawLine(right, 0f, right, h, dividerPaint)

                if (cellW >= 34f * density) {
                    drawProgramCellText(
                        canvas = canvas,
                        left = left,
                        right = right,
                        h = h,
                        padX = padX,
                        prep = prep,
                        isCurrent = isCurrent
                    )
                }

                // Lime progress bar along the bottom edge of the currently airing program
                if (isCurrent) {
                    val barH = 2.5f * density
                    canvas.drawRect(left, h - barH, right, h, progressTrackPaint)
                    val pct = prog.progressPercent(window.nowMs) / 100f
                    canvas.drawRect(left, h - barH, left + cellW * pct, h, progressLimePaint)
                }
            }
        }

        // Continuous vertical Lime "now" indicator across every channel row
        val nowX = window.fractionFor(window.nowMs) * w
        canvas.drawLine(nowX, 0f, nowX, h, nowLinePaint)
    }

    private fun drawFallbackCellText(
        canvas: Canvas,
        right: Float,
        h: Float,
        padX: Float
    ) {
        val availW = (right - padX * 2f).coerceAtLeast(0f)
        if (availW <= 8f * density) return
        if (cachedFallbackAvailW != availW) {
            cachedFallbackTitle = TextUtils.ellipsize(fallbackTitle, titleUpcomingPaint, availW, TextUtils.TruncateAt.END).toString()
            cachedFallbackSub = TextUtils.ellipsize(fallbackSubtitle, subtitlePaint, availW, TextUtils.TruncateAt.END).toString()
            cachedFallbackAvailW = availW
        }
        canvas.drawText(cachedFallbackTitle, padX, h * 0.44f, titleUpcomingPaint)
        if (availW >= 54f * density) {
            canvas.drawText(cachedFallbackSub, padX, h * 0.74f, subtitlePaint)
        }
    }

    private fun drawProgramCellText(
        canvas: Canvas,
        left: Float,
        right: Float,
        h: Float,
        padX: Float,
        prep: PreparedProgram,
        isCurrent: Boolean
    ) {
        val availW = (right - left - padX * 2f).coerceAtLeast(0f)
        if (availW <= 8f * density) return

        val tPaint = if (isCurrent) titleCurrentPaint else titleUpcomingPaint
        if (prep.cachedAvailW != availW || prep.cachedIsCurrent != isCurrent) {
            prep.ellipsizedTitle = TextUtils.ellipsize(prep.program.title, tPaint, availW, TextUtils.TruncateAt.END).toString()
            prep.ellipsizedTime = TextUtils.ellipsize(prep.timeLabel, subtitlePaint, availW, TextUtils.TruncateAt.END).toString()
            prep.cachedAvailW = availW
            prep.cachedIsCurrent = isCurrent
        }

        canvas.drawText(prep.ellipsizedTitle, left + padX, h * 0.44f, tPaint)
        if (availW >= 54f * density) {
            canvas.drawText(prep.ellipsizedTime, left + padX, h * 0.74f, subtitlePaint)
        }
    }
}
