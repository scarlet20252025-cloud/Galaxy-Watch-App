package com.scarlet.watchagent.ui

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Round-display metrics translated from DSH Watch's WatchLayout.
 *
 * Fixed controls (top buttons, composer, model row) must have their entire
 * painted circle/rectangle inside the circular display; scrolling content may
 * enter the curved edges. Using plain screen-edge padding puts the back button
 * and composer corners under the physical bezel (and makes them untappable).
 */
data class WatchMetrics(
    val isRound: Boolean,
    val button: Dp,
    val headerButton: Dp,
    val headerInset: Dp,
    val headerTop: Dp,
    val composerWidth: Dp,
    val modelWidth: Dp,
    val composerHeight: Dp,
    val composerBottomGap: Dp,
    val pageSide: Dp,
    val pageTop: Dp,
    val pageBottom: Dp,
)

@Composable
fun watchMetrics(): WatchMetrics {
    val cfg = LocalConfiguration.current
    val w = cfg.screenWidthDp.toFloat().takeIf { it > 0f } ?: 240f
    val h = cfg.screenHeightDp.toFloat().takeIf { it > 0f } ?: 240f
    val round = (cfg.screenLayout and Configuration.SCREENLAYOUT_ROUND_MASK) == Configuration.SCREENLAYOUT_ROUND_YES
    val scale = (w / 240f).coerceIn(0.8f, 1.3f)
    fun sz(dp: Float): Float = dp * scale
    val button = max(sz(36f), 36f)
    // Larger, well-inset top buttons: easier to tap and not squeezed against the bezel.
    val headerButton = max(sz(40f), 40f)
    val radius = min(w, h) / 2f - 4f
    val headerHalf = headerButton + sz(52f) / 2f
    val headerTop = if (round) {
        max(sz(24f), (h / 2f - sqrt((radius * radius - headerHalf * headerHalf).coerceAtLeast(0f))).roundToInt().toFloat())
    } else {
        sz(18f)
    }
    fun insetForBand(y1: Float, y2: Float): Float {
        if (!round) return sz(20f)
        val dy = max(abs(y1 - h / 2f), abs(y2 - h / 2f))
        return (w / 2f - sqrt((radius * radius - dy * dy).coerceAtLeast(0f))).coerceAtLeast(0f)
    }
    val r2 = headerButton / 2f
    val circleInset = if (round) {
        w / 2f - sqrt(
            ((radius - r2) * (radius - r2) - (headerTop + r2 - h / 2f) * (headerTop + r2 - h / 2f)).coerceAtLeast(0f),
        ) - r2
    } else {
        sz(24f)
    }
    val headerInset = max(circleInset, insetForBand(headerTop, headerTop + headerButton) - sz(10f))
    // Dynamic multi-line composer: collapsed height is the minimum (one line of
    // text + a compact button row); it stretches upward as text wraps to 4 lines.
    val composerPad = sz(8f)
    val composerFieldMin = sz(22f)
    val composerBarH = sz(32f)
    val composerInternalGap = sz(6f)
    val composerCollapsedH = composerPad * 2f + composerFieldMin + composerInternalGap + composerBarH
    // The composer must sit above the curved bottom bezel; keep enough bottom
    // room for the chord width to stay comfortable and for the bezel not to clip.
    val bottomGap = sz(38f)
    val inputBottom = h - bottomGap
    val composerWidth = min(sz(180f), w - 2f * insetForBand(inputBottom - composerCollapsedH, inputBottom))
    val modelWidth = sz(80f)
    return WatchMetrics(
        isRound = round,
        button = button.dp,
        headerButton = headerButton.dp,
        headerInset = headerInset.dp,
        headerTop = headerTop.dp,
        composerWidth = composerWidth.dp,
        modelWidth = modelWidth.dp,
        composerHeight = (composerCollapsedH + bottomGap).dp,
        composerBottomGap = bottomGap.dp,
        pageSide = sz(24f).dp,
        pageTop = headerTop.dp,
        pageBottom = sz(24f).dp,
    )
}
