package site.tslweb.aegis.client.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Animated Sci-Fi circular HUD telemetry gauge with holographic tick ring and smooth sweep interpolation.
 */
class SciFiGaugeView(context: Context) : View(context) {
    private var animatedPct = 0f
    private var targetPct = 0f
    private var label = "METRIC"
    private var subText = "—"
    private var accentColor = Color.parseColor("#38BDF8")
    private var animator: ValueAnimator? = null

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = Color.parseColor("#1E293B")
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
        color = Color.parseColor("#334155")
    }
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#94A3B8")
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }
    private val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#64748B")
        textAlign = Paint.Align.CENTER
        typeface = Typeface.MONOSPACE
    }
    private val arcRect = RectF()

    fun setMetric(title: String, pct: Float, subtitle: String, colorHex: Int) {
        label = title
        subText = subtitle
        accentColor = colorHex
        val clamped = pct.coerceIn(0f, 100f)
        if (kotlin.math.abs(clamped - targetPct) < 0.2f && animator == null) {
            animatedPct = clamped
            invalidate()
            return
        }
        targetPct = clamped
        animator?.cancel()
        animator = ValueAnimator.ofFloat(animatedPct, clamped).apply {
            duration = 550
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                animatedPct = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val size = min(w, h)
        val cx = w / 2f
        val cy = h / 2f
        val stroke = size * 0.085f
        val radius = (size / 2f) - stroke * 1.6f

        trackPaint.strokeWidth = stroke
        arcPaint.strokeWidth = stroke
        arcPaint.color = accentColor
        glowPaint.strokeWidth = stroke * 1.9f
        glowPaint.color = Color.argb(48, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor))

        // Outer tactical tick marks
        val outerR = radius + stroke * 0.95f
        val innerTickR = outerR - stroke * 0.45f
        for (i in 0 until 28) {
            val angleDeg = 135.0 + (270.0 * i / 27.0)
            val rad = Math.toRadians(angleDeg)
            val x1 = cx + (cos(rad) * innerTickR).toFloat()
            val y1 = cy + (sin(rad) * innerTickR).toFloat()
            val x2 = cx + (cos(rad) * outerR).toFloat()
            val y2 = cy + (sin(rad) * outerR).toFloat()
            tickPaint.color = if (i / 27f <= animatedPct / 100f) accentColor else Color.parseColor("#1E293B")
            canvas.drawLine(x1, y1, x2, y2, tickPaint)
        }

        arcRect.set(cx - radius, cy - radius, cx + radius, cy + radius)
        canvas.drawArc(arcRect, 135f, 270f, false, trackPaint)
        val sweep = (animatedPct / 100f) * 270f
        if (sweep > 0.5f) {
            canvas.drawArc(arcRect, 135f, sweep, false, glowPaint)
            canvas.drawArc(arcRect, 135f, sweep, false, arcPaint)
        }

        valuePaint.textSize = size * 0.20f
        labelPaint.textSize = size * 0.095f
        subPaint.textSize = size * 0.082f

        canvas.drawText("${animatedPct.toInt()}%", cx, cy + valuePaint.textSize * 0.15f, valuePaint)
        canvas.drawText(label, cx, cy - valuePaint.textSize * 0.85f, labelPaint)
        canvas.drawText(subText, cx, cy + radius * 0.78f, subPaint)
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        super.onDetachedFromWindow()
    }
}

/**
 * Animated Sci-Fi telemetry link waveform showing real-time connection heartbeat.
 */
class SciFiPulseWaveView(context: Context) : View(context) {
    private var phase = 0f
    private var online = false
    private val path = Path()
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 10f
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f
        color = Color.parseColor("#1E293B")
    }

    private val ticker = object : Runnable {
        override fun run() {
            phase = (phase + 0.14f) % (Math.PI.toFloat() * 2f)
            invalidate()
            postDelayed(this, 45L)
        }
    }

    fun setOnline(isOnline: Boolean) {
        online = isOnline
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        removeCallbacks(ticker)
        post(ticker)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(ticker)
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val midY = h / 2f

        // Subtle grid
        canvas.drawLine(0f, midY, w, midY, gridPaint)
        val stepX = w / 8f
        for (i in 1 until 8) {
            canvas.drawLine(stepX * i, 0f, stepX * i, h, gridPaint)
        }

        val color = if (online) Color.parseColor("#10B981") else Color.parseColor("#F59E0B")
        linePaint.color = color
        glowPaint.color = Color.argb(55, Color.red(color), Color.green(color), Color.blue(color))

        path.reset()
        val amp = if (online) h * 0.34f else h * 0.14f
        val samples = 64
        for (i in 0..samples) {
            val x = (i.toFloat() / samples) * w
            val t = (i.toFloat() / samples) * 12f - phase * 2f
            val env = sin(t.toDouble()).toFloat() * sin((t * 0.35f).toDouble()).toFloat()
            val y = midY + env * amp
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        canvas.drawPath(path, glowPaint)
        canvas.drawPath(path, linePaint)
    }
}
