package com.scarlet.watchagent.voice

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.SweepGradient
import android.util.AttributeSet
import android.view.MotionEvent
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
    private var transcript: String = ""
    private var replyText: String = ""
    private var startNanos: Long = 0L
    private var highlightStart: Int = 0
    private var highlightAtNanos: Long = 0L
    private var lastShownText: String = ""
    private var cancelListener: (() -> Unit)? = null

    fun setOnCancelListener(listener: () -> Unit) {
        cancelListener = listener
    }

    private fun cancelCx(): Float = width * 0.745f
    private fun cancelCy(): Float = height * 0.205f
    private fun cancelR(): Float = 17f * density

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_DOWN) {
            val dx = event.x - cancelCx()
            val dy = event.y - cancelCy()
            val hit = 30f * density
            if (dx * dx + dy * dy <= hit * hit || phase == VoicePhase.ERROR) {
                cancelListener?.invoke()
            }
        }
        // The overlay is modal while visible: consume taps so they never fall
        // through to the watch face / app underneath.
        return true
    }
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#EAF2F8")
        textAlign = Paint.Align.CENTER
        textSize = 13f * density
        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
    }
    private val detailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#CFE7F7")
        textAlign = Paint.Align.CENTER
        textSize = 11f * density
        typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.NORMAL)
    }

    fun setState(state: VoiceUiState) {
        // Keep the last active frame while the host fades the overlay out.
        if (state.phase == VoicePhase.IDLE) return
        phase = state.phase
        label = labelFor(state.phase, state.label)
        // Real-time ASR text while listening / thinking; during reply playback show
        // the full reply (auto-fitted, never ellipsized). For an immediate follow-up
        // turn, keep the assistant's question visible until the user's partial arrives.
        val rawTranscript = state.transcript?.trim().orEmpty()
        val rawReply = state.reply?.trim().orEmpty()
        when (state.phase) {
            VoicePhase.ACKNOWLEDGING -> {
                transcript = ""
                replyText = ""
            }
            VoicePhase.PLAYING -> {
                transcript = ""
                replyText = rawReply
            }
            else -> {
                transcript = rawTranscript
                replyText = if (rawTranscript.isEmpty()) rawReply else ""
            }
        }
        // Track the incremental/corrected suffix so new or corrected characters
        // glow briefly (dynamic incremental display + dynamic self-correction)
        // without blanking or blinking the whole subtitle.
        val shownText = when {
            transcript.isNotEmpty() &&
                (phase == VoicePhase.RECORDING || phase == VoicePhase.CONNECTING || phase == VoicePhase.WAITING) -> transcript
            replyText.isNotEmpty() &&
                (phase == VoicePhase.PLAYING || phase == VoicePhase.CONNECTING ||
                    phase == VoicePhase.RECORDING || phase == VoicePhase.WAITING) -> replyText
            else -> ""
        }
        if (shownText != lastShownText) {
            var common = 0
            while (common < lastShownText.length && common < shownText.length &&
                lastShownText[common] == shownText[common]) {
                common++
            }
            highlightStart = common
            highlightAtNanos = System.nanoTime()
            lastShownText = shownText
        }
        if (startNanos == 0L) startNanos = System.nanoTime()
        postInvalidateOnAnimation()
    }

    private fun labelFor(p: VoicePhase, raw: String): String = when (p) {
        VoicePhase.ACKNOWLEDGING -> "已唤醒"
        VoicePhase.CONNECTING -> if (raw.contains("继续")) "请继续说…" else "正在连接…"
        VoicePhase.RECORDING -> if (raw.contains("继续")) "请继续说…" else "请说指令…"
        VoicePhase.WAITING -> "思考中…"
        VoicePhase.PLAYING -> "正在回答…"
        VoicePhase.ERROR -> "出错了 · 点此退出"
        VoicePhase.IDLE -> ""
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val cx = w / 2f
        // Leave the lower third as a dedicated subtitle band (video-subtitle style).
        val cy = h * 0.34f
        val baseR = min(w, h) * 0.105f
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

        val labelBaseline = cy + radius * 2.05f
        if (label.isNotEmpty()) {
            paint.shader = null
            paint.color = Color.parseColor("#B6C8D8")
            textPaint.color = Color.parseColor("#EAF2F8")
            canvas.drawText(label, cx, labelBaseline, textPaint)
        }
        val subtitle = when {
            transcript.isNotEmpty() &&
                (phase == VoicePhase.RECORDING || phase == VoicePhase.CONNECTING || phase == VoicePhase.WAITING) -> transcript
            replyText.isNotEmpty() &&
                (phase == VoicePhase.PLAYING || phase == VoicePhase.CONNECTING ||
                    phase == VoicePhase.RECORDING || phase == VoicePhase.WAITING) -> replyText
            else -> ""
        }
        if (subtitle.isNotEmpty()) {
            // Dedicated bottom subtitle plate: rounded dark background with padding,
            // drawn after the orb so the pulsing halo never covers the text.
            val bandLeft = w * 0.055f
            val bandRight = w * 0.945f
            val bandTop = h * 0.625f
            val bandBottom = h - 10f * density
            paint.shader = null
            paint.style = Paint.Style.FILL
            paint.color = Color.parseColor("#C2000000")
            canvas.drawRoundRect(
                bandLeft, bandTop, bandRight, bandBottom,
                16f * density, 16f * density, paint,
            )
            val padX = 12f * density
            val padY = 8f * density
            drawFittedText(
                canvas, subtitle, cx,
                top = bandTop + padY,
                maxWidth = (bandRight - bandLeft) - padX * 2f,
                availHeight = (bandBottom - bandTop) - padY * 2f,
                baseSizeSp = 13f, minSizeSp = 7f,
                color = Color.parseColor("#FFFFFFFF"),
                highlightStart = highlightStart,
                highlightAtNanos = highlightAtNanos,
                highlightColor = accent,
            )
        }
        if (phase != VoicePhase.IDLE) {
            drawCancelButton(canvas)
            postInvalidateOnAnimation()
        }
    }

    private fun drawCancelButton(canvas: Canvas) {
        val ccx = cancelCx()
        val ccy = cancelCy()
        val cr = cancelR()
        paint.shader = null
        paint.style = Paint.Style.FILL
        paint.color = Color.parseColor("#D9142230")
        canvas.drawCircle(ccx, ccy, cr, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = density * 1.4f
        paint.color = Color.parseColor("#5BC8F5")
        canvas.drawCircle(ccx, ccy, cr, paint)
        paint.strokeWidth = density * 2.2f
        paint.strokeCap = Paint.Cap.ROUND
        paint.color = Color.WHITE
        val arm = cr * 0.36f
        canvas.drawLine(ccx - arm, ccy - arm, ccx + arm, ccy + arm, paint)
        canvas.drawLine(ccx + arm, ccy - arm, ccx - arm, ccy + arm, paint)
        paint.style = Paint.Style.FILL
    }

    /**
     * Draw all of [text] below the orb, shrinking the font until the wrapped
     * lines fit the available height. No ellipsis / truncation is applied.
     */
    private fun drawFittedText(
        canvas: Canvas,
        text: String,
        cx: Float,
        top: Float,
        maxWidth: Float,
        availHeight: Float,
        baseSizeSp: Float,
        minSizeSp: Float,
        color: Int,
        highlightStart: Int = -1,
        highlightAtNanos: Long = 0L,
        highlightColor: Int = color,
    ) {
        if (availHeight <= 0f) return
        var lines: List<WrappedLine>? = null
        var size = baseSizeSp
        while (size >= minSizeSp) {
            detailPaint.textSize = size * density
            val candidate = wrapLines(text, maxWidth, detailPaint)
            val lineHeight = detailPaint.textSize * 1.22f
            if (candidate.size * lineHeight <= availHeight) {
                lines = candidate
                break
            }
            size -= 0.5f
        }
        if (lines == null) {
            detailPaint.textSize = minSizeSp * density
            lines = wrapLines(text, maxWidth, detailPaint)
        }
        if (lines.isEmpty()) return
        val natural = detailPaint.textSize * 1.22f
        val lineHeight = if (lines.size * natural > availHeight) {
            (availHeight / lines.size).coerceAtLeast(detailPaint.textSize * 0.75f)
        } else {
            natural
        }
        val elapsed = if (highlightAtNanos == 0L) Long.MAX_VALUE else System.nanoTime() - highlightAtNanos
        val highlightAlpha = if (highlightStart >= 0 && elapsed < 450_000_000L) {
            ((1f - elapsed / 450_000_000f).coerceIn(0f, 1f) * 255f).toInt()
        } else {
            0
        }
        detailPaint.textAlign = Paint.Align.LEFT
        var baseline = top + detailPaint.textSize
        for (line in lines) {
            val lineWidth = detailPaint.measureText(line.text)
            val startX = cx - lineWidth / 2f
            val lineStart = line.start
            val lineEnd = lineStart + line.text.length
            if (highlightAlpha > 0 && highlightStart < lineEnd) {
                if (highlightStart <= lineStart) {
                    detailPaint.color = Color.argb(
                        highlightAlpha,
                        Color.red(highlightColor), Color.green(highlightColor), Color.blue(highlightColor),
                    )
                    canvas.drawText(line.text, startX, baseline, detailPaint)
                } else {
                    val split = (highlightStart - lineStart).coerceIn(0, line.text.length)
                    val prefix = line.text.substring(0, split)
                    val suffix = line.text.substring(split)
                    detailPaint.color = color
                    canvas.drawText(prefix, startX, baseline, detailPaint)
                    detailPaint.color = Color.argb(
                        highlightAlpha,
                        Color.red(highlightColor), Color.green(highlightColor), Color.blue(highlightColor),
                    )
                    canvas.drawText(suffix, startX + detailPaint.measureText(prefix), baseline, detailPaint)
                }
            } else {
                detailPaint.color = color
                canvas.drawText(line.text, startX, baseline, detailPaint)
            }
            baseline += lineHeight
        }
        detailPaint.textAlign = Paint.Align.CENTER
    }

    private data class WrappedLine(val text: String, val start: Int)

    private fun wrapLines(text: String, maxWidth: Float, paint: Paint): List<WrappedLine> {
        val lines = ArrayList<WrappedLine>()
        val line = StringBuilder()
        var lineStart = 0
        val noStart = "。，、？！；：）》」』】”’,.!?;:"
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            if (ch == '\n') {
                if (line.isNotEmpty()) lines.add(WrappedLine(line.toString(), lineStart))
                line.setLength(0)
                i++
                lineStart = i
                continue
            }
            line.append(ch)
            if (line.length > 1 && paint.measureText(line.toString()) > maxWidth) {
                if (ch in noStart) {
                    // Closing punctuation stays on the previous line; subtitles should
                    // never start a line with "，。？" etc.
                    i++
                    continue
                }
                line.setLength(line.length - 1)
                lines.add(WrappedLine(line.toString(), lineStart))
                lineStart = i
                line.setLength(0)
                continue
            }
            i++
        }
        if (line.isNotEmpty()) lines.add(WrappedLine(line.toString(), lineStart))
        return lines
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
