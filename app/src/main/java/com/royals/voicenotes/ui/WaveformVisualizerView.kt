package com.royals.voicenotes.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import com.royals.voicenotes.R
import java.util.LinkedList

/**
 * A custom view that renders smooth, dynamic audio waveform bars in real-time
 * based on microphone amplitude input.
 */
class WaveformVisualizerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val amplitudes = LinkedList<Float>()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.primary_500)
        style = Paint.Style.FILL
    }

    private val barRect = RectF()
    private val barWidth = 10f // Width of each waveform bar in pixels
    private val barSpace = 6f  // Spacing between bars in pixels
    private val minBarHeight = 12f
    private val cornerRadius = 6f

    /**
     * Accepts a raw amplitude value (typically 0 to 32767 from MediaRecorder)
     * normalizes it and pushes it to the waveform queue.
     */
    fun addAmplitude(rawAmplitude: Int) {
        val maxAmp = 32767f
        val clamped = rawAmplitude.coerceIn(0, 32767)
        // Apply log-like curve for better visual dynamics
        val normalized = (clamped / maxAmp).coerceIn(0.05f, 1.0f)

        amplitudes.add(normalized)

        // Calculate max bars visible
        val maxBars = if (width > 0) (width / (barWidth + barSpace)).toInt() else 60
        while (amplitudes.size > maxBars) {
            amplitudes.removeFirst()
        }

        invalidate()
    }

    fun clear() {
        amplitudes.clear()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val viewHeight = height.toFloat()
        val viewWidth = width.toFloat()

        if (viewHeight <= 0 || viewWidth <= 0) return

        val centerY = viewHeight / 2f
        val maxHeight = viewHeight * 0.85f

        // Draw bars from right to left (newest on the right)
        var currentRight = viewWidth - barSpace

        for (i in amplitudes.indices.reversed()) {
            if (currentRight < 0) break

            val normAmp = amplitudes[i]
            val barHeight = (normAmp * maxHeight).coerceAtLeast(minBarHeight)

            val left = currentRight - barWidth
            val top = centerY - (barHeight / 2f)
            val right = currentRight
            val bottom = centerY + (barHeight / 2f)

            barRect.set(left, top, right, bottom)
            canvas.drawRoundRect(barRect, cornerRadius, cornerRadius, paint)

            currentRight -= (barWidth + barSpace)
        }
    }
}
