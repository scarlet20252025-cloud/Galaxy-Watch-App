package com.scarlet.watchagent.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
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
import androidx.compose.ui.graphics.graphicsLayer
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
        // Obsidian wash: near-black OLED base, slightly lifted centre.
        drawRect(
            Brush.verticalGradient(
                0f to Color(0xFF05070A),
                0.45f to Color(0xFF0B1118),
                1f to Color(0xFF040609),
            ),
        )
        // One restrained glacier glow — the single atmospheric accent.
        val glow = Offset(w * 0.78f, h * 0.12f)
        drawCircle(
            Brush.radialGradient(
                colors = listOf(Color(0x3367C7F5), Color(0x121E6E96), Color.Transparent),
                center = glow,
                radius = w * 0.70f,
            ),
            radius = w * 0.70f,
            center = glow,
        )
        // Faint bottom-left warmth keeps the lower half from feeling flat.
        drawCircle(
            Brush.radialGradient(
                colors = listOf(Color(0x1A3AA7B8), Color.Transparent),
                center = Offset(w * 0.16f, h * 0.94f),
                radius = w * 0.42f,
            ),
            radius = w * 0.42f,
            center = Offset(w * 0.16f, h * 0.94f),
        )
        // Calm central pool for text and cards.
        drawCircle(
            Brush.radialGradient(
                colors = listOf(Color(0x240D1A28), Color(0x00050608)),
                center = Offset(w * 0.5f, h * 0.52f),
                radius = w * 0.46f,
            ),
            radius = w * 0.46f,
            center = Offset(w * 0.5f, h * 0.52f),
        )
        // Hairline bezel ring + sparse ticks (dial cue, much quieter than before).
        val radius = min(w, h) * 0.5f
        drawCircle(
            color = Color(0x1A7DD3FC),
            radius = radius * 0.955f,
            center = Offset(w * 0.5f, h * 0.5f),
            style = Stroke(width = 1.dp.toPx()),
        )
        for (tick in 0 until 60) {
            if (tick % 5 != 0) continue
            val quarter = tick % 15 == 0
            val angle = tick * Math.PI / 30.0
            val x = sin(angle).toFloat()
            val y = -cos(angle).toFloat()
            val rim = radius * 0.955f
            val len = radius * if (quarter) 0.030f else 0.018f
            drawLine(
                color = if (quarter) Color(0x55F7C56B) else Color(0x337DD3FC),
                start = Offset(w * 0.5f + x * rim, h * 0.5f + y * rim),
                end = Offset(w * 0.5f + x * (rim - len), h * 0.5f + y * (rim - len)),
                strokeWidth = 1.dp.toPx(),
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
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.88f else 1f, tween(120), label = "roundBtnScale")
    Box(
        modifier = modifier
            .size(44.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(CircleShape)
            .background(WatchColors.SurfaceRaised.copy(alpha = 0.92f))
            .border(1.dp, WatchColors.SurfaceBorder.copy(alpha = 0.85f), CircleShape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                onClick = onClick,
            ),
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
                "orb" -> {
                    drawCircle(tint, 0.22f * w, Offset(0.5f * w, 0.5f * h), style = stroke)
                    drawCircle(tint, 0.10f * w, Offset(0.5f * w, 0.5f * h))
                    drawCircle(tint.copy(alpha = 0.55f), 0.34f * w, Offset(0.5f * w, 0.5f * h), style = Stroke(width = sw * 0.55f))
                }
                "down" -> {
                    line(0.24f, 0.40f, 0.50f, 0.66f)
                    line(0.50f, 0.66f, 0.76f, 0.40f)
                }
                "up" -> {
                    line(0.24f, 0.62f, 0.50f, 0.36f)
                    line(0.50f, 0.36f, 0.76f, 0.62f)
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
                "check" -> {
                    line(0.22f, 0.52f, 0.42f, 0.72f)
                    line(0.42f, 0.72f, 0.78f, 0.28f)
                }
                "model" -> {
                    drawRoundRect(
                        tint, Offset(0.28f * w, 0.28f * h), Size(0.44f * w, 0.44f * h),
                        CornerRadius(w * 0.08f, w * 0.08f), style = stroke,
                    )
                    drawRoundRect(
                        tint, Offset(0.40f * w, 0.40f * h), Size(0.20f * w, 0.20f * h),
                        CornerRadius(w * 0.04f, w * 0.04f),
                    )
                    line(0.38f, 0.16f, 0.38f, 0.28f); line(0.62f, 0.16f, 0.62f, 0.28f)
                    line(0.38f, 0.72f, 0.38f, 0.84f); line(0.62f, 0.72f, 0.62f, 0.84f)
                    line(0.16f, 0.38f, 0.28f, 0.38f); line(0.16f, 0.62f, 0.28f, 0.62f)
                    line(0.72f, 0.38f, 0.84f, 0.38f); line(0.72f, 0.62f, 0.84f, 0.62f)
                }
                "copy" -> {
                    drawRoundRect(
                        tint, Offset(0.20f * w, 0.30f * h), Size(0.44f * w, 0.48f * h),
                        CornerRadius(w * 0.07f, w * 0.07f), style = stroke,
                    )
                    drawRoundRect(
                        tint.copy(alpha = 0.65f), Offset(0.36f * w, 0.18f * h), Size(0.44f * w, 0.48f * h),
                        CornerRadius(w * 0.07f, w * 0.07f), style = stroke,
                    )
                }
                "edit" -> {
                    line(0.24f, 0.76f, 0.72f, 0.28f)
                    line(0.62f, 0.18f, 0.82f, 0.38f)
                    line(0.24f, 0.76f, 0.20f, 0.86f)
                    line(0.20f, 0.86f, 0.30f, 0.82f)
                }
                "close" -> {
                    line(0.26f, 0.26f, 0.74f, 0.74f)
                    line(0.74f, 0.26f, 0.26f, 0.74f)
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
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.88f else 1f, tween(120), label = "micBtnScale")
    Box(
        modifier = modifier
            .size(44.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(CircleShape)
            .background(WatchColors.SurfaceRaised.copy(alpha = 0.95f))
            .border(1.dp, WatchColors.Accent.copy(alpha = 0.35f), CircleShape)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        MicGlyph(Modifier.size(20.dp), WatchColors.TextPrimary)
    }
}
