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
import java.util.Locale
import kotlin.math.cos
import kotlin.math.max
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
        val clamped = pct.coerceIn(0f, 100f)
        val sameText = (label == title && subText == subtitle && accentColor == colorHex)
        label = title
        subText = subtitle
        accentColor = colorHex
        // Prevent flicker: skip animation & redraw if metric has not meaningfully changed
        if (sameText && kotlin.math.abs(clamped - targetPct) < 1.0f) {
            return
        }
        if (kotlin.math.abs(clamped - targetPct) < 1.0f) {
            targetPct = clamped
            animatedPct = clamped
            invalidate()
            return
        }
        targetPct = clamped
        animator?.cancel()
        animator = ValueAnimator.ofFloat(animatedPct, clamped).apply {
            duration = 380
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
 * Real data-driven multi-channel live telemetry oscilloscope plotting actual incoming
 * Download (KB/s), Upload (KB/s), and CPU (%) samples over time with dynamic scaling and legend.
 */
class SciFiPulseWaveView(context: Context) : View(context) {
    private val maxSamples = 36
    private val dlSamples = ArrayDeque<Float>()
    private val ulSamples = ArrayDeque<Float>()
    private val cpuSamples = ArrayDeque<Float>()
    private var online = false

    private val dlPath = Path()
    private val ulPath = Path()
    private val cpuPath = Path()

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f
        color = Color.parseColor("#1E293B")
    }
    private val dlPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3.5f
        color = Color.parseColor("#10B981")
    }
    private val ulPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3.2f
        color = Color.parseColor("#F59E0B")
    }
    private val cpuPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.6f
        color = Color.parseColor("#38BDF8")
    }
    private val legendPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 24f
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }

    fun pushSample(isOnline: Boolean, dlKbps: Double, ulKbps: Double, cpuPct: Double) {
        online = isOnline
        dlSamples.addLast(dlKbps.toFloat().coerceAtLeast(0f))
        ulSamples.addLast(ulKbps.toFloat().coerceAtLeast(0f))
        cpuSamples.addLast(cpuPct.toFloat().coerceIn(0f, 100f))
        while (dlSamples.size > maxSamples) dlSamples.removeFirst()
        while (ulSamples.size > maxSamples) ulSamples.removeFirst()
        while (cpuSamples.size > maxSamples) cpuSamples.removeFirst()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val topPad = 34f
        val botPad = 10f
        val chartH = max(20f, h - topPad - botPad)

        // Grid
        for (i in 0..3) {
            val y = topPad + (chartH * i / 3f)
            canvas.drawLine(0f, y, w, y, gridPaint)
        }
        for (i in 1..6) {
            val x = (w * i / 7f)
            canvas.drawLine(x, topPad, x, topPad + chartH, gridPaint)
        }

        // Dynamic throughput peak for accurate scaling
        val peakNet = max(
            10f,
            max(dlSamples.maxOrNull() ?: 0f, ulSamples.maxOrNull() ?: 0f) * 1.15f
        )

        fun drawTrace(data: ArrayDeque<Float>, maxVal: Float, path: Path, paint: Paint) {
            if (data.size < 2) return
            path.reset()
            val n = data.size
            data.forEachIndexed { idx, v ->
                val x = (idx.toFloat() / (maxSamples - 1)) * w
                val norm = (v / maxVal).coerceIn(0f, 1f)
                val y = topPad + chartH - (norm * chartH)
                if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            canvas.drawPath(path, paint)
        }

        drawTrace(cpuSamples, 100f, cpuPath, cpuPaint)
        drawTrace(dlSamples, peakNet, dlPath, dlPaint)
        drawTrace(ulSamples, peakNet, ulPath, ulPaint)

        // Data-driven legend bar at top
        val curDl = dlSamples.lastOrNull() ?: 0f
        val curUl = ulSamples.lastOrNull() ?: 0f
        val curCpu = cpuSamples.lastOrNull() ?: 0f
        legendPaint.textSize = (w * 0.029f).coerceIn(19f, 28f)

        legendPaint.color = Color.parseColor("#10B981")
        canvas.drawText(String.format(Locale.US, "● DL %.1f KB/s", curDl), 8f, 24f, legendPaint)

        legendPaint.color = Color.parseColor("#F59E0B")
        canvas.drawText(String.format(Locale.US, "● UL %.1f KB/s", curUl), w * 0.36f, 24f, legendPaint)

        legendPaint.color = Color.parseColor("#38BDF8")
        canvas.drawText(String.format(Locale.US, "● CPU %d%%", curCpu.toInt()), w * 0.72f, 24f, legendPaint)
    }
}
