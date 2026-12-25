package com.scarlet.watchagent.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Full-bleed ocean backdrop in the spirit of DSH Watch's DialBackdrop:
 * deep navy wash, a quiet central area for text, bezel minute ticks with gold
 * quarter marks, faint whale-tail arcs and slow wave lines. Static and cheap
 * to draw (no bitmaps, no per-frame animation).
 */
@Composable
fun DeepSeaBackground(modifier: Modifier = Modifier) {
    Canvas(modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        // deep ocean wash: darker edges, slightly lifted center for readability
        drawRect(
            Brush.verticalGradient(
                0f to Color(0xFF030A14),
                0.42f to Color(0xFF0A2136),
                0.72f to Color(0xFF071827),
                1f to Color(0xFF03080F),
            ),
        )
        // top-right cyan current
        val glow = Offset(w * 0.80f, h * 0.14f)
        drawCircle(
            Brush.radialGradient(
                colors = listOf(Color(0x5557C8F0), Color(0x1F2A7FA8), Color.Transparent),
                center = glow,
                radius = w * 0.62f,
            ),
            radius = w * 0.62f,
            center = glow,
        )
        // soft central vignette so message cards and composer sit on calm water
        drawCircle(
            Brush.radialGradient(
                colors = listOf(Color(0x260C2C44), Color(0x0003080F)),
                center = Offset(w * 0.5f, h * 0.52f),
                radius = w * 0.46f,
            ),
            radius = w * 0.46f,
            center = Offset(w * 0.5f, h * 0.52f),
        )
        // faint whale-tail arcs around lower center
        val cx = w * 0.5f
        val cy = h * 0.70f
        for ((k, alpha) in listOf(0 to 0x1F8ACDFF, 1 to 0x146EC5FF)) {
            val tail = Path().apply {
                val r = w * (0.16f + k * 0.09f)
                moveTo(cx, cy + r * 0.12f)
                cubicTo(cx - r * 0.15f, cy - r * 0.45f, cx - r * 0.95f, cy - r * 0.55f, cx - r * 1.05f, cy - r * 0.20f)
                cubicTo(cx - r * 0.62f, cy - r * 0.28f, cx - r * 0.24f, cy - r * 0.05f, cx, cy + r * 0.55f)
                cubicTo(cx + r * 0.24f, cy - r * 0.05f, cx + r * 0.62f, cy - r * 0.28f, cx + r * 1.05f, cy - r * 0.20f)
                cubicTo(cx + r * 0.95f, cy - r * 0.55f, cx + r * 0.15f, cy - r * 0.45f, cx, cy + r * 0.12f)
                close()
            }
            drawPath(tail, color = Color(alpha), style = Stroke(width = 1.2.dp.toPx()))
        }
        // wave lines near the bottom
        for (k in 0..2) {
            val yBase = h * (0.86f + k * 0.04f)
            val path = Path().apply {
                moveTo(-w * 0.1f, yBase)
                cubicTo(w * 0.2f, yBase - 18 * density, w * 0.36f, yBase + 14 * density, w * 0.55f, yBase)
                cubicTo(w * 0.72f, yBase - 12 * density, w * 0.88f, yBase + 10 * density, w * 1.1f, yBase)
            }
            drawPath(path, color = Color(0x225BC8F5), style = Stroke(width = 1.dp.toPx()))
        }
        // bezel ticks: 60 marks, every 5th longer, 4 quarters gold (reads as a dial)
        val radius = min(w, h) * 0.5f
        val rim = radius * 0.955f
        for (tick in 0 until 60) {
            val long = tick % 5 == 0
            val quarter = tick % 15 == 0
            val angle = tick * Math.PI / 30.0
            val x = sin(angle).toFloat()
            val y = -cos(angle).toFloat()
            val len = radius * when {
                quarter -> 0.040f
                long -> 0.028f
                else -> 0.014f
            }
            drawLine(
                color = when {
                    quarter -> Color(0xCCF0BD72)
                    long -> Color(0x806EC5FF)
                    else -> Color(0x3D6EC5FF)
                },
                start = Offset(w * 0.5f + x * rim, h * 0.5f + y * rim),
                end = Offset(w * 0.5f + x * (rim - len), h * 0.5f + y * (rim - len)),
                strokeWidth = if (quarter) 1.5.dp.toPx() else 1.dp.toPx(),
                cap = StrokeCap.Round,
            )
        }
    }
}

/** Circular glass glyph button matching DSH Watch's top bar. */
@Composable
fun RoundIconButton(
    glyph: String,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = WatchColors.TextPrimary,
) {
    Box(
        modifier = modifier
            .size(40.dp)
            .clip(CircleShape)
            .background(Color(0xAA12283A))
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        GlyphIcon(glyph, if (enabled) tint else WatchColors.TextMuted, Modifier.size(20.dp), contentDescription)
    }
}

/** Hand-drawn line glyphs (no icon-library dependency): menu, add, refresh, gear, back, send, stop, mic. */
@Composable
fun GlyphIcon(
    name: String,
    tint: Color,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
) {
    androidx.compose.foundation.layout.Box(modifier) {
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val sw = w * 0.085f
            val stroke = Stroke(width = sw, cap = StrokeCap.Round)
            fun line(x1: Float, y1: Float, x2: Float, y2: Float) =
                drawLine(tint, Offset(x1 * w, y1 * h), Offset(x2 * w, y2 * h), sw, StrokeCap.Round)

            when (name) {
                "menu" -> {
                    line(0.20f, 0.30f, 0.80f, 0.30f)
                    line(0.20f, 0.50f, 0.80f, 0.50f)
                    line(0.20f, 0.70f, 0.80f, 0.70f)
                }
                "add" -> {
                    line(0.50f, 0.20f, 0.50f, 0.80f)
                    line(0.20f, 0.50f, 0.80f, 0.50f)
                }
                "back" -> {
                    line(0.56f, 0.22f, 0.28f, 0.50f)
                    line(0.28f, 0.50f, 0.56f, 0.78f)
                    line(0.28f, 0.50f, 0.84f, 0.50f)
                }
                "refresh" -> {
                    drawArc(tint, -70f, 280f, false, Offset(0.18f * w, 0.18f * h), Size(0.64f * w, 0.64f * h), style = stroke)
                    line(0.76f, 0.22f, 0.74f, 0.42f)
                    line(0.74f, 0.42f, 0.54f, 0.42f)
                }
                "gear" -> {
                    drawCircle(tint, 0.20f * w, Offset(0.5f * w, 0.5f * h), style = stroke)
                    drawCircle(tint, 0.07f * w, Offset(0.5f * w, 0.5f * h), style = stroke)
                    for (i in 0 until 8) {
                        val a = i * Math.PI / 4.0
                        val x1 = 0.5f + (cos(a) * 0.27).toFloat()
                        val y1 = 0.5f + (sin(a) * 0.27).toFloat()
                        val x2 = 0.5f + (cos(a) * 0.38).toFloat()
                        val y2 = 0.5f + (sin(a) * 0.38).toFloat()
                        line(x1, y1, x2, y2)
                    }
                }
                "send" -> {
                    val path = Path().apply {
                        moveTo(0.16f * w, 0.48f * h)
                        lineTo(0.86f * w, 0.18f * h)
                        lineTo(0.56f * w, 0.84f * h)
                        lineTo(0.45f * w, 0.56f * h)
                        close()
                    }
                    drawPath(path, tint, style = Stroke(width = sw, cap = StrokeCap.Round))
                    line(0.45f, 0.56f, 0.86f, 0.18f)
                }
                "stop" -> {
                    drawRoundRect(tint, Offset(0.28f * w, 0.28f * h), Size(0.44f * w, 0.44f * h), CornerRadius(w * 0.06f, w * 0.06f))
                }
                "mic" -> {
                    drawRoundRect(tint, Offset(0.34f * w, 0.10f * h), Size(0.32f * w, 0.50f * h), CornerRadius(w * 0.16f, w * 0.16f))
                    drawArc(tint, 0f, 180f, false, Offset(0.20f * w, 0.28f * h), Size(0.60f * w, 0.52f * h), style = stroke)
                    line(0.50f, 0.76f, 0.50f, 0.90f)
                    line(0.32f, 0.90f, 0.68f, 0.90f)
                }
                else -> drawCircle(tint, 0.12f * w, Offset(0.5f * w, 0.5f * h), style = stroke)
            }
        }
    }
}

/** Hand-drawn microphone glyph (kept for existing call sites). */
@Composable
fun MicGlyph(modifier: Modifier = Modifier, tint: Color = WatchColors.TextPrimary) {
    GlyphIcon("mic", tint, modifier)
}

/** Circular glass mic button used in the composer. */
@Composable
fun RoundMicButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(40.dp)
            .clip(CircleShape)
            .background(Color(0x9912263A))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        MicGlyph(Modifier.size(20.dp), WatchColors.TextPrimary)
    }
}
