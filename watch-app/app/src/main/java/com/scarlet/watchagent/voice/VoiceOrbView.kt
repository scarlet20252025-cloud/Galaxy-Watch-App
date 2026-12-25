package com.scarlet.watchagent.voice

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.SweepGradient
import android.util.AttributeSet
import android.view.View
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.min

/**
 * A Siri/Assistant-like circular orb, drawn with plain Canvas so it can be
 * shown both in a system overlay window and inside the Compose app.
 */
class VoiceOrbView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {
    private var phase: VoicePhase = VoicePhase.IDLE
    private var label: String = ""
    private var startNanos: Long = 0L
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#EAF2F8")
        textAlign = Paint.Align.CENTER
        textSize = 13f * density
        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
    }

    fun setState(state: VoiceUiState) {
        // Keep the last active frame while the host fades the overlay out.
        if (state.phase == VoicePhase.IDLE) return
        phase = state.phase
        label = labelFor(state.phase, state.label)
        if (startNanos == 0L) startNanos = System.nanoTime()
        postInvalidateOnAnimation()
    }

    private fun labelFor(p: VoicePhase, raw: String): String = when (p) {
        VoicePhase.ACKNOWLEDGING -> "已唤醒"
        VoicePhase.CONNECTING -> "正在连接…"
        VoicePhase.RECORDING -> "请说指令…"
        VoicePhase.WAITING -> "思考中…"
        VoicePhase.PLAYING -> "正在回答…"
        VoicePhase.ERROR -> if (raw.isNotBlank()) raw.take(16) else "语音出错了"
        VoicePhase.IDLE -> ""
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val cx = w / 2f
        val cy = h * 0.44f
        val baseR = min(w, h) * 0.125f
        val now = System.nanoTime()
        val t = if (startNanos == 0L) 0f else ((now - startNanos) / 1_000_000_000.0).toFloat()

        // Nearly opaque blue-black backdrop: professional assistant feel and
        // no competing watch-face text behind the orb.
        paint.shader = RadialGradient(
            cx, cy, maxOf(w, h) * 0.78f,
            intArrayOf(0xF2070C12.toInt(), 0xF60A1420.toInt(), 0xFB000000.toInt()),
            floatArrayOf(0f, 0.6f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, w, h, paint)

        val accent = when (phase) {
            VoicePhase.WAITING -> Color.parseColor("#F6B64B")
            VoicePhase.PLAYING -> Color.parseColor("#34D8B4")
            VoicePhase.ERROR -> Color.parseColor("#EF5B5B")
            else -> Color.parseColor("#5BC8F5")
        }
        val accentSoft = Color.argb(80, Color.red(accent), Color.green(accent), Color.blue(accent))
        val breathing = 1f + 0.055f * sin(t * (if (phase == VoicePhase.RECORDING) 5.2f else 2.2f))
        val radius = baseR * breathing

        // Outer glow.
        paint.shader = RadialGradient(
            cx, cy, radius * 2.6f,
            intArrayOf(Color.argb(90, Color.red(accent), Color.green(accent), Color.blue(accent)), 0x00000000),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx, cy, radius * 2.6f, paint)

        // Rotating gradient rings (different speeds/directions give a lively, non-static look).
        drawRing(canvas, cx, cy, radius * 1.48f, density * 3.2f, accent, t * 110f, 0.85f)
        drawRing(canvas, cx, cy, radius * 1.24f, density * 1.6f, accentSoft, -t * 70f, 0.8f)

        // Soft pulsing halos for listening / speaking states.
        if (phase == VoicePhase.RECORDING || phase == VoicePhase.PLAYING) {
            val frac = (t * 0.85f) % 1f
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = density * 1.5f
            paint.shader = null
            paint.color = Color.argb((150 * (1f - frac)).toInt(), Color.red(accent), Color.green(accent), Color.blue(accent))
            canvas.drawCircle(cx, cy, radius * (1.55f + frac * 1.05f), paint)
            paint.style = Paint.Style.FILL
        }

        // Core sphere.
        paint.shader = RadialGradient(
            cx - radius * 0.25f, cy - radius * 0.3f, radius * 1.7f,
            intArrayOf(
                Color.parseColor("#F4FBFF"),
                Color.parseColor("#9FE3FF"),
                accent,
                Color.parseColor("#12384A"),
            ),
            floatArrayOf(0f, 0.28f, 0.62f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx, cy, radius, paint)

        // A small orbiting spark for the "thinking" stage.
        if (phase == VoicePhase.WAITING || phase == VoicePhase.ACKNOWLEDGING) {
            val angle = t * 2.4f
            val ox = cx + cos(angle) * radius * 1.48f
            val oy = cy + sin(angle) * radius * 1.48f
            paint.shader = null
            paint.color = Color.WHITE
            canvas.drawCircle(ox, oy, density * 3.2f, paint)
        }

        // Recording: tiny voice level bars around the lower arc.
        if (phase == VoicePhase.RECORDING) {
            paint.shader = null
            paint.color = Color.argb(210, 159, 227, 255)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = density * 2.2f
            paint.strokeCap = Paint.Cap.ROUND
            for (i in 0 until 7) {
                val angle = (-70f + i * 23.3f) * Math.PI.toFloat() / 180f + t * 0.25f
                val level = 0.3f + 0.7f * ((sin(t * 7.5f + i * 1.7f) + 1f) * 0.5f)
                val r1 = radius * 1.72f
                val r2 = radius * (1.72f + 0.28f * level)
                val x1 = cx + cos(angle) * r1
                val y1 = cy + sin(angle) * r1
                val x2 = cx + cos(angle) * r2
                val y2 = cy + sin(angle) * r2
                canvas.drawLine(x1, y1, x2, y2, paint)
            }
            paint.style = Paint.Style.FILL
        }

        if (label.isNotEmpty()) {
            paint.shader = null
            paint.color = Color.parseColor("#B6C8D8")
            textPaint.color = Color.parseColor("#EAF2F8")
            canvas.drawText(label, cx, cy + radius * 2.35f, textPaint)
        }
        if (phase != VoicePhase.IDLE) postInvalidateOnAnimation()
    }

    private fun drawRing(
        canvas: Canvas, cx: Float, cy: Float, radius: Float, strokeWidth: Float,
        color: Int, rotation: Float, alpha: Float,
    ) {
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = strokeWidth
        paint.strokeCap = Paint.Cap.ROUND
        paint.shader = SweepGradient(
            cx, cy,
            intArrayOf(
                0x00000000,
                Color.argb((255 * alpha).toInt(), Color.red(color), Color.green(color), Color.blue(color)),
                0x00000000,
            ),
            floatArrayOf(0f, 0.35f, 0.72f),
        )
        canvas.save()
        canvas.rotate(rotation, cx, cy)
        canvas.drawCircle(cx, cy, radius, paint)
        canvas.restore()
        paint.shader = null
        paint.style = Paint.Style.FILL
    }
}
