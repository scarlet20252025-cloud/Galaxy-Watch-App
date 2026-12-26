package com.scarlet.watchagent.ui

import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * "Liquid Chrome" tokens — brushed-silver canvas, ink-black type and 2dp ink
 * outlines, holographic (violet / cyan / pink) accents for state and decoration.
 * Ink on silver is ~16:1, so the bold type stays readable on the round OLED.
 */
internal object WatchColors {
    val Background = Color(0xFFEDEDF2)
    val BackgroundEnd = Color(0xFFC9C9D3)

    val Surface = Color(0xFFF7F7FA)
    val SurfaceRaised = Color(0xFFDDDDE6)
    val SurfaceBorder = Color(0xFF0C0C10)

    val Ink = Color(0xFF0C0C10)
    val Accent = Ink
    val AccentStrong = Ink
    val AccentDim = Color(0xFFE2DBFF)

    val Green = Color(0xFF0B7A68)
    val Amber = Color(0xFF8A4F00)
    val AmberContainer = Color(0xFFFFE7A8)
    val AmberBorder = Color(0xFF0C0C10)
    val Danger = Color(0xFFB81D2C)

    val TextPrimary = Color(0xFF0C0C10)
    val TextSecondary = Color(0xFF37373F)
    val TextMuted = Color(0xFF65656E)
    val SystemBubble = Color(0xFFE2E2EA)

    // Holographic trio — Y2K liquid-metal accents.
    val HoloViolet = Color(0xFF7B61FF)
    val HoloCyan = Color(0xFF2FE6D6)
    val HoloPink = Color(0xFFFF6FD8)
    val HoloAmber = Color(0xFFFFC24B)

    val holoBrush: Brush = Brush.linearGradient(
        listOf(HoloViolet, HoloCyan, HoloPink, HoloViolet),
    )

    /** Pale holo fill that keeps ink text readable on top (~8:1+). */
    val holoSoftBrush: Brush = Brush.linearGradient(
        listOf(Color(0xFFC9BCFF), Color(0xFFA9F4EA), Color(0xFFFFBFEF)),
    )

    fun backgroundBrush(): Brush = Brush.linearGradient(
        listOf(Color(0xFFF3F3F7), Color(0xFFE4E4EB), Color(0xFFC8C8D2)),
    )
}

/** Type scale for small round screens. */
internal object WatchType {
    val screenTitle = 24.dp
    val title = 17.dp
    val body = 14.dp
    val caption = 12.dp
    val micro = 11.dp
}
