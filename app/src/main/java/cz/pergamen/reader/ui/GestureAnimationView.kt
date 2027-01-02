package cz.pergamen.reader.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import cz.pergamen.reader.data.DarkPergamenPalette
import cz.pergamen.reader.data.GestureInput
import kotlin.math.PI
import kotlin.math.sin

class GestureAnimationView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var currentGesture: GestureInput? = null
    private var darkMode: Boolean = false
    private var progress: Float = 0f

    private val phoneFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val phoneStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val accentFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val phoneRect = RectF()

    private var animator: ValueAnimator? = null

    init {
        updateColors()
    }

    fun setTheme(dark: Boolean) {
        darkMode = dark
        updateColors()
        invalidate()
    }

    fun setGesture(gesture: GestureInput?) {
        currentGesture = gesture
        if (gesture == null) {
            stopAnimation()
            invalidate()
        } else {
            startAnimation()
        }
    }

    private fun updateColors() {
        val d = resources.displayMetrics.density
        val accent = if (darkMode) Color.parseColor(DarkPergamenPalette.ACCENT_HEX) else 0xFF6B2737.toInt()
        phoneFillPaint.color = if (darkMode) Color.parseColor(DarkPergamenPalette.BG_HEX) else 0xFFF3E8D2.toInt()
        phoneStrokePaint.color = if (darkMode) Color.parseColor(DarkPergamenPalette.TEXT_MUTED_HEX) else 0xFF683E23.toInt()
        phoneStrokePaint.strokeWidth = 1.8f * d

        linePaint.color = if (darkMode) 0x55DFD3C1 else 0x44683E23
        linePaint.strokeWidth = 1.4f * d

        accentFillPaint.color = accent
        ripplePaint.color = accent
        ripplePaint.strokeWidth = 1.8f * d
        trailPaint.color = accent
        trailPaint.strokeWidth = 3f * d
    }

    private fun startAnimation() {
        animator?.cancel()
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1650L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                progress = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    fun stopAnimation() {
        animator?.cancel()
        animator = null
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (currentGesture != null && animator == null) {
            startAnimation()
        }
    }

    override fun onDetachedFromWindow() {
        stopAnimation()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val gesture = currentGesture ?: return
        val d = resources.displayMetrics.density
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val phoneW = w * 0.62f
        val phoneH = h * 0.80f
        val left = (w - phoneW) / 2f
        val top = (h - phoneH) / 2f
        phoneRect.set(left, top, left + phoneW, top + phoneH)
        val corner = 6f * d

        canvas.save()
        if (gesture == GestureInput.SHAKE) {
            val angle = (sin(progress * 4.0 * PI) * 14.0).toFloat() *
                if (progress < 0.72f) 1f else (1f - (progress - 0.72f) / 0.28f)
            canvas.rotate(angle, w / 2f, h / 2f)
        }

        // Mini phone silhouette
        canvas.drawRoundRect(phoneRect, corner, corner, phoneFillPaint)
        canvas.drawRoundRect(phoneRect, corner, corner, phoneStrokePaint)

        // Subtle miniature book text lines inside phone
        val lineLeft = left + 5f * d
        val lineRight = left + phoneW - 5f * d
        for (i in 0..4) {
            val ly = top + 11f * d + i * 7.5f * d
            if (ly < top + phoneH - 8f * d) {
                val endX = if (i == 4) lineLeft + (lineRight - lineLeft) * 0.6f else lineRight
                canvas.drawLine(lineLeft, ly, endX, ly, linePaint)
            }
        }

        // Side volume buttons indicator
        val volX = left + phoneW + 1.4f * d
        val volTopY = top + phoneH * 0.26f
        val volBotY = top + phoneH * 0.46f
        linePaint.strokeWidth = 2.2f * d
        canvas.drawLine(volX, volTopY, volX, volTopY + 7f * d, linePaint)
        canvas.drawLine(volX, volBotY, volX, volBotY + 7f * d, linePaint)
        linePaint.strokeWidth = 1.4f * d

        canvas.restore()

        val cx = w / 2f
        val cy = h / 2f

        when (gesture) {
            GestureInput.TAP_RIGHT -> drawTap(canvas, left + phoneW * 0.80f, cy, d)
            GestureInput.TAP_LEFT -> drawTap(canvas, left + phoneW * 0.20f, cy, d)
            GestureInput.TAP_CENTER -> drawTap(canvas, cx, cy, d)
            GestureInput.SWIPE_UP -> drawSwipe(canvas, cx, top + phoneH * 0.84f, cx, top + phoneH * 0.20f, d)
            GestureInput.SWIPE_DOWN -> drawSwipe(canvas, cx, top + phoneH * 0.20f, cx, top + phoneH * 0.84f, d)
            GestureInput.SWIPE_LEFT -> drawSwipe(canvas, left + phoneW * 0.82f, cy, left + phoneW * 0.18f, cy, d)
            GestureInput.SWIPE_RIGHT -> drawSwipe(canvas, left + phoneW * 0.18f, cy, left + phoneW * 0.82f, cy, d)
            GestureInput.PINCH -> drawPinch(canvas, cx, cy, phoneW * 0.30f, d)
            GestureInput.SHAKE -> drawShakeArcs(canvas, left, left + phoneW, cy, d)
            GestureInput.VOLUME_UP -> drawTap(canvas, volX + 1.5f * d, volTopY + 3.5f * d, d)
            GestureInput.VOLUME_DOWN -> drawTap(canvas, volX + 1.5f * d, volBotY + 3.5f * d, d)
        }
    }

    private fun drawTap(canvas: Canvas, x: Float, y: Float, d: Float) {
        val phase = (progress / 0.78f).coerceIn(0f, 1f)
        val rippleRadius = (4f + phase * 11f) * d
        val rippleAlpha = ((1f - phase) * 230f).toInt().coerceIn(0, 255)
        ripplePaint.alpha = rippleAlpha
        canvas.drawCircle(x, y, rippleRadius, ripplePaint)

        val dotScale = if (phase < 0.25f) 1f - phase * 0.6f else 0.85f + (phase - 0.25f) * 0.2f
        accentFillPaint.alpha = 235
        canvas.drawCircle(x, y, 4.5f * d * dotScale, accentFillPaint)
    }

    private fun drawSwipe(canvas: Canvas, x1: Float, y1: Float, x2: Float, y2: Float, d: Float) {
        val move = (progress / 0.72f).coerceIn(0f, 1f)
        val eased = 1f - (1f - move) * (1f - move)
        val fade = if (progress > 0.72f) (1f - (progress - 0.72f) / 0.28f).coerceIn(0f, 1f) else 1f

        val curX = x1 + (x2 - x1) * eased
        val curY = y1 + (y2 - y1) * eased

        trailPaint.alpha = (130f * fade).toInt().coerceIn(0, 255)
        canvas.drawLine(x1, y1, curX, curY, trailPaint)

        accentFillPaint.alpha = (240f * fade).toInt().coerceIn(0, 255)
        canvas.drawCircle(curX, curY, 4.8f * d, accentFillPaint)
    }

    private fun drawPinch(canvas: Canvas, cx: Float, cy: Float, maxSpan: Float, d: Float) {
        val wave = (sin(progress * 2.0 * PI - PI / 2.0).toFloat() + 1f) / 2f
        val offset = (4f * d) + wave * maxSpan

        trailPaint.alpha = 110
        canvas.drawLine(cx - offset, cy + offset * 0.5f, cx + offset, cy - offset * 0.5f, trailPaint)

        accentFillPaint.alpha = 235
        canvas.drawCircle(cx - offset, cy + offset * 0.5f, 4.2f * d, accentFillPaint)
        canvas.drawCircle(cx + offset, cy - offset * 0.5f, 4.2f * d, accentFillPaint)
    }

    private fun drawShakeArcs(canvas: Canvas, phoneLeft: Float, phoneRight: Float, cy: Float, d: Float) {
        val alpha = if (progress < 0.75f) 210 else ((1f - (progress - 0.75f) / 0.25f) * 210f).toInt().coerceIn(0, 255)
        ripplePaint.alpha = alpha
        val rLeft = RectF(phoneLeft - 10f * d, cy - 11f * d, phoneLeft - 2f * d, cy + 11f * d)
        val rRight = RectF(phoneRight + 2f * d, cy - 11f * d, phoneRight + 10f * d, cy + 11f * d)
        canvas.drawArc(rLeft, 130f, 100f, false, ripplePaint)
        canvas.drawArc(rRight, -50f, 100f, false, ripplePaint)
    }
}
