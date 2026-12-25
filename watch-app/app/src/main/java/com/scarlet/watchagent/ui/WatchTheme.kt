package com.scarlet.watchagent.ui

import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

/**
 * Visual tokens for WatchAgent, inspired by DSHgo's "sea salt blue" palette but
 * tuned for a 480x480 round AMOLED watch: near-black background, restrained
 * cyan accent, and semantic status colors.
 */
internal object WatchColors {
    val Background = Color(0xFF040D18)
    val BackgroundEnd = Color(0xFF081A2B)
    val Surface = Color(0xCC12263A)
    val SurfaceRaised = Color(0xDD17314A)
    val SurfaceBorder = Color(0x664A7D9E)

    val Accent = Color(0xFF5BC8F5)
    val AccentDim = Color(0xFF12384A)
    val Green = Color(0xFF34D8B4)
    val Amber = Color(0xFFF6B64B)
    val AmberContainer = Color(0xFF2E230F)
    val AmberBorder = Color(0xFF6B4A16)
    val Danger = Color(0xFFEF5B5B)

    val TextPrimary = Color(0xFFEAF2F8)
    val TextSecondary = Color(0xFFA7B8C8)
    val TextMuted = Color(0xFF718394)
    val SystemBubble = Color(0xFF1C2836)

    fun backgroundBrush(): Brush = Brush.verticalGradient(
        listOf(Color(0xFF030B15), Color(0xFF0A2236), Color(0xFF040A12)),
    )
}
