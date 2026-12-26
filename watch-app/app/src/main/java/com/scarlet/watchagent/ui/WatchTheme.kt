package com.scarlet.watchagent.ui

import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * Deep-sea design tokens tuned for a 480x480 round OLED (225.9dp wide @ 340dpi).
 * Contrast: primary text ~15:1, secondary ~8.5:1, muted ~5.2:1 on Surface.
 */
internal object WatchColors {
    // "Obsidian / Glacier" — pitch-black OLED canvas, layered graphite surfaces,
    // one crisp icy-blue action accent, warm amber reserved for approvals.
    val Background = Color(0xFF05070A)
    val BackgroundEnd = Color(0xFF0B1118)

    val Surface = Color(0xFF11161D)
    val SurfaceRaised = Color(0xFF1A222D)
    val SurfaceBorder = Color(0xFF2A3542)

    val Accent = Color(0xFF7DD3FC)
    val AccentStrong = Color(0xFF38BDF8)
    val AccentDim = Color(0xFF0E3247)
    val Green = Color(0xFF4FE0B5)
    val Amber = Color(0xFFF7C56B)
    val AmberContainer = Color(0xFF2B2112)
    val AmberBorder = Color(0xFF6C5220)
    val Danger = Color(0xFFFF8580)

    val TextPrimary = Color(0xFFF6FAFD)
    val TextSecondary = Color(0xFFBECAD6)
    val TextMuted = Color(0xFF8D9CAB)
    val SystemBubble = Color(0xFF18212C)

    fun backgroundBrush(): Brush = Brush.verticalGradient(
        listOf(Color(0xFF05070A), Color(0xFF0B1118), Color(0xFF05070A)),
    )
}

/** Type scale for small round screens (Wear OS guidance: body >= 12sp, labels >= 10sp). */
internal object WatchType {
    val screenTitle = 20.dp
    val title = 15.dp
    val body = 13.dp
    val caption = 11.dp
    val micro = 10.dp
}
