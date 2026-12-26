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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.unit.Dp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Unarchive
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.wear.compose.material.Icon
import androidx.wear.compose.material.TimeText
import androidx.wear.compose.material.TimeTextDefaults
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
 * Liquid-Chrome backdrop: brushed silver wash with holographic blobs peeking
 * from the corners, kept away from the central text column. Static and cheap
 * (no bitmaps, no animation).
 */
@Composable
fun LiquidChromeBackground(modifier: Modifier = Modifier) {
    Canvas(modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        drawRect(
            Brush.linearGradient(
                0f to Color(0xFFF7F7FA),
                0.42f to Color(0xFFE7E7EE),
                1f to Color(0xFFC4C4CF),
                start = Offset(0f, 0f),
                end = Offset(w, h),
            ),
        )
        // Holographic liquid blobs — corners only, so ink type stays readable.
        drawCircle(
            Brush.radialGradient(
                listOf(Color(0x997B61FF), Color(0x55FF6FD8), Color(0x002FE6D6)),
                center = Offset(w * 0.90f, h * 0.08f),
                radius = w * 0.60f,
            ),
            radius = w * 0.60f,
            center = Offset(w * 0.90f, h * 0.08f),
        )
        drawCircle(
            Brush.radialGradient(
                listOf(Color(0x882FE6D6), Color(0x337B61FF), Color(0x00FFFFFF)),
                center = Offset(w * 0.08f, h * 0.94f),
                radius = w * 0.58f,
            ),
            radius = w * 0.58f,
            center = Offset(w * 0.08f, h * 0.94f),
        )
        drawCircle(
            Brush.radialGradient(
                listOf(Color(0x55FFC24B), Color(0x00FFC24B)),
                center = Offset(w * 0.50f, h * 0.00f),
                radius = w * 0.34f,
            ),
            radius = w * 0.34f,
            center = Offset(w * 0.50f, h * 0.00f),
        )
        // Brushed-metal highlight streaks.
        drawLine(
            color = Color(0x66FFFFFF),
            start = Offset(w * 0.10f, h * 0.74f),
            end = Offset(w * 0.94f, h * 0.30f),
            strokeWidth = w * 0.040f,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = Color(0x33FFFFFF),
            start = Offset(w * 0.20f, h * 0.88f),
            end = Offset(w * 0.98f, h * 0.44f),
            strokeWidth = w * 0.013f,
            cap = StrokeCap.Round,
        )
        // Fine rim to keep the round silhouette crisp on OLED.
        drawCircle(
            color = Color(0x220C0C10),
            radius = min(w, h) * 0.492f,
            center = Offset(w * 0.5f, h * 0.5f),
            style = Stroke(width = 1.5f * density),
        )
    }
}

/** Ink-black hard shadow (2dp right, 3dp down) used by the Liquid-Chrome cards. */
fun Modifier.hardShadow(radius: Dp, dx: Dp = 2.dp, dy: Dp = 3.dp): Modifier =
    this.drawBehind {
        drawRoundRect(
            color = WatchColors.Ink,
            topLeft = Offset(dx.toPx(), dy.toPx()),
            size = size,
            cornerRadius = CornerRadius(radius.toPx(), radius.toPx()),
        )
    }

/** Time text tuned for the bright silver canvas: ink colour, no dark plate. */
@Composable
fun WatchTimeText(modifier: Modifier = Modifier) {
    TimeText(
        modifier = modifier,
        timeTextStyle = TimeTextDefaults.timeTextStyle(
            background = Color.Transparent,
            color = WatchColors.TextPrimary,
        ),
    )
}

/**
 * Silver fade under the status time. Scrolling screens use it so cards sliding
 * beneath the clock read as defocused rather than colliding with the digits.
 * Draw it before [WatchTimeText] and after the scrolling content.
 */
@Composable
fun TopFadeScrim(
    modifier: Modifier = Modifier,
    height: Dp = 46.dp,
    topAlpha: Float = 0.97f,
    midAlpha: Float = 0.80f,
) {
    Box(
        modifier
            .fillMaxWidth()
            .height(height)
            .background(
                Brush.verticalGradient(
                    0f to WatchColors.Background.copy(alpha = topAlpha),
                    0.55f to WatchColors.Background.copy(alpha = midAlpha),
                    1f to Color.Transparent,
                ),
            ),
    )
}

/** Ink-outlined round button on the silver canvas. */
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
            .drawBehind {
                drawCircle(
                    color = WatchColors.Ink,
                    radius = size.minDimension / 2f,
                    center = Offset(size.width / 2f + 1.6.dp.toPx(), size.height / 2f + 2.2.dp.toPx()),
                )
            }
            .clip(CircleShape)
            .background(if (enabled) WatchColors.Surface else WatchColors.SurfaceRaised)
            .border(2.dp, WatchColors.Ink, CircleShape)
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

/**
 * Icon dispatch backed by Material Icons (Rounded). Keeps the historical
 * string names used across the screens so call sites stay compact.
 */
@Composable
fun GlyphIcon(
    name: String,
    tint: Color,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
) {
    val icon: ImageVector = when (name) {
        "menu" -> Icons.Rounded.Menu
        "add" -> Icons.Rounded.Add
        "back" -> Icons.Rounded.ArrowBack
        "forward", "chevron_right" -> Icons.Rounded.ChevronRight
        "refresh" -> Icons.Rounded.Refresh
        "gear" -> Icons.Rounded.Settings
        "send" -> Icons.Rounded.Send
        "orb" -> Icons.Rounded.AutoAwesome
        "down" -> Icons.Rounded.ExpandMore
        "up" -> Icons.Rounded.ExpandLess
        "stop" -> Icons.Rounded.Stop
        "mic" -> Icons.Rounded.Mic
        "check" -> Icons.Rounded.Check
        "model" -> Icons.Rounded.Memory
        "copy" -> Icons.Rounded.ContentCopy
        "edit" -> Icons.Rounded.Edit
        "close" -> Icons.Rounded.Close
        "pin" -> Icons.Rounded.PushPin
        "pin_off" -> Icons.Rounded.PushPin
        "archive" -> Icons.Rounded.Archive
        "unarchive" -> Icons.Rounded.Unarchive
        else -> Icons.Rounded.Close
    }
    Icon(imageVector = icon, contentDescription = contentDescription, modifier = modifier, tint = tint)
}

/** Legacy hand-drawn glyphs kept as reference; no longer referenced by the UI. */
@Composable
private fun HandDrawnGlyphIcon(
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

/** Outlined round mic button used in the composer. */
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
            .background(WatchColors.Surface)
            .border(2.dp, WatchColors.Ink, CircleShape)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        MicGlyph(Modifier.size(20.dp), WatchColors.TextPrimary)
    }
}
