package com.scarlet.watchagent.ui

import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * Deep-sea design tokens tuned for a 480x480 round OLED (225.9dp wide @ 340dpi).
 * Contrast: primary text ~15:1, secondary ~8.5:1, muted ~5.2:1 on Surface.
 */
internal object WatchColors {
    val Background = Color(0xFF040B12)
    val BackgroundEnd = Color(0xFF071822)

    val Surface = Color(0xFF0F1F2C)
    val SurfaceRaised = Color(0xFF163044)
    val SurfaceBorder = Color(0xFF23445A)

    val Accent = Color(0xFF7FD4FF)
    val AccentDim = Color(0xFF0F3A4E)
    val Green = Color(0xFF57D9B4)
    val Amber = Color(0xFFFFC66D)
    val AmberContainer = Color(0xFF2E2412)
    val AmberBorder = Color(0xFF6B4E1C)
    val Danger = Color(0xFFFF7B72)

    val TextPrimary = Color(0xFFF2F8FC)
    val TextSecondary = Color(0xFFB8CAD8)
    val TextMuted = Color(0xFF8AA0B2)
    val SystemBubble = Color(0xFF13293A)

    fun backgroundBrush(): Brush = Brush.verticalGradient(
        listOf(Color(0xFF040B12), Color(0xFF071822), Color(0xFF040B12)),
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
