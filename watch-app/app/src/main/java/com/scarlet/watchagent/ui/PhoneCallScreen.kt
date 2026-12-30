package com.scarlet.watchagent.ui

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material.Text
import com.scarlet.watchagent.voice.VoicePhase
import com.scarlet.watchagent.voice.VoiceRuntime
import com.scarlet.watchagent.voice.VoiceUiState
import kotlinx.coroutines.delay

private val PhoneBgTop = Color(0xFF0B0B12)
private val PhoneBgBottom = Color(0xFF1B1432)
private val PhoneLavender = Color(0xFFD8CEFF)
private val PhoneMint = Color(0xFF7FE9E0)
private val PhoneHang = Color(0xFFE5484D)
private val PhoneHangDark = Color(0xFF9F2630)

/**
 * Full-screen "电话模式" call UI: a call-like continuous voice conversation with
 * the standalone voice model. It shows live ASR partials / streaming reply
 * captions, a pulsing call orb, call duration, mute and hang-up controls.
 */
@Composable
fun PhoneCallScreen(
    state: VoiceUiState,
    muted: Boolean,
    proactive: Boolean,
    taskProgress: String? = null,
    onToggleMute: () -> Unit,
    onToggleProactive: () -> Unit,
    onHangUp: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    BackHandler { onHangUp() }

    val startedAt = remember { SystemClock.elapsedRealtime() }
    var elapsed by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        while (true) {
            elapsed = (SystemClock.elapsedRealtime() - startedAt) / 1000L
            delay(500L)
        }
    }
    val timer = "%02d:%02d".format(elapsed / 60L, elapsed % 60L)
    val failed = state.phase == VoicePhase.ERROR

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(PhoneBgTop, PhoneBgBottom, PhoneBgTop))),
        contentAlignment = Alignment.Center,
    ) {
        // Soft iridescent ambience in the corners; kept subtle so captions stay readable.
        Canvas(Modifier.fillMaxSize()) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(WatchColors.HoloViolet.copy(alpha = 0.34f), Color.Transparent),
                    center = Offset(size.width * 0.86f, size.height * 0.16f),
                    radius = size.minDimension * 0.52f,
                ),
                radius = size.minDimension * 0.52f,
                center = Offset(size.width * 0.86f, size.height * 0.16f),
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(WatchColors.HoloCyan.copy(alpha = 0.20f), Color.Transparent),
                    center = Offset(size.width * 0.12f, size.height * 0.80f),
                    radius = size.minDimension * 0.46f,
                ),
                radius = size.minDimension * 0.46f,
                center = Offset(size.width * 0.12f, size.height * 0.80f),
            )
        }

        Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(19.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(5.dp).clip(CircleShape)
                        .background(if (failed) PhoneHang else PhoneMint),
                )
                Spacer(Modifier.width(5.dp))
                Text(
                    text = "电话模式 · $timer",
                    color = Color(0xFFECEAFF),
                    fontSize = 10.5.sp,
                    lineHeight = 12.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.3.sp,
                    maxLines = 1,
                )
            }
            Spacer(Modifier.height(1.dp))
            CallOrb(state = state, failed = failed, modifier = Modifier.size(44.dp))
            Spacer(Modifier.height(1.dp))
            Text(
                text = "小腕",
                color = Color.White,
                fontSize = 15.sp,
                lineHeight = 18.sp,
                fontWeight = FontWeight.ExtraBold,
            )
            Text(
                text = callStatus(state, muted),
                color = if (failed) Color(0xFFFFB4B4) else Color(0xFFD6D2EA),
                fontSize = 10.sp,
                lineHeight = 12.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!taskProgress.isNullOrBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "✦ $taskProgress",
                    color = Color(0xFFFFE7A8),
                    fontSize = 9.sp,
                    lineHeight = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
            }
            Spacer(Modifier.height(4.dp))
            CallCaptionCard(state = state, modifier = Modifier.fillMaxWidth().height(48.dp))
            Spacer(Modifier.weight(1f))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (!failed) {
                    CallControlButton(
                        glyph = "auto",
                        label = if (proactive) "主动开" else "主动关",
                        background = if (proactive) PhoneMint else Color(0xFF2B2745),
                        tint = if (proactive) WatchColors.Ink else Color(0xFFB9B3D6),
                        onClick = onToggleProactive,
                    )
                }
                if (failed) {
                    CallControlButton(
                        glyph = "refresh",
                        label = "重试",
                        background = Color.White,
                        tint = WatchColors.Ink,
                        onClick = onRetry,
                    )
                } else {
                    CallControlButton(
                        glyph = if (muted) "mic_off" else "mic",
                        label = if (muted) "已静音" else "静音",
                        background = if (muted) Color(0xFFFFD166) else Color.White,
                        tint = WatchColors.Ink,
                        onClick = onToggleMute,
                    )
                }
                CallControlButton(
                    glyph = "call_end",
                    label = "挂断",
                    background = PhoneHang,
                    tint = Color.White,
                    onClick = onHangUp,
                )
            }
            Spacer(Modifier.height(6.dp))
        }
    }
}

@Composable
private fun CallOrb(state: VoiceUiState, failed: Boolean, modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "callOrb")
    val pulse by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1500, easing = LinearEasing), RepeatMode.Restart),
        label = "pulse",
    )
    val level by produceState(0f, state.phase) {
        while (true) {
            value = VoiceRuntime.audioLevel
            delay(60L)
        }
    }
    val active = state.phase == VoicePhase.RECORDING || state.phase == VoicePhase.PLAYING
    val orbColors = if (failed) {
        listOf(Color(0xFF6B2530), PhoneHang, Color(0xFF2B0E12))
    } else {
        listOf(Color(0xFFF7F4FF), WatchColors.HoloViolet, WatchColors.HoloCyan)
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val base = size.minDimension * 0.27f
            val p = if (active) pulse else 0f
            val wave = if (active) level.coerceIn(0f, 1f) * size.minDimension * 0.10f else 0f
            val ringColor = if (failed) PhoneHang else WatchColors.HoloViolet
            drawCircle(
                color = ringColor.copy(alpha = 0.10f + (1f - p) * 0.36f),
                radius = base * 1.15f + p * size.minDimension * 0.21f + wave,
                center = center,
                style = Stroke(width = 1.5.dp.toPx(), cap = StrokeCap.Round),
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = orbColors,
                    center = center + Offset(-base * 0.3f, -base * 0.35f),
                    radius = base * 1.9f,
                ),
                radius = base * (1f + level.coerceIn(0f, 1f) * 0.10f + if (active) 0.03f * p else 0f),
                center = center,
            )
        }
        GlyphIcon("call", Color.White, Modifier.size(19.dp), "电话")
    }
}

@Composable
private fun CallCaptionCard(state: VoiceUiState, modifier: Modifier = Modifier) {
    val scroll = rememberScrollState()
    val reply = state.reply?.trim().orEmpty()
    val transcript = state.transcript?.trim().orEmpty()
    val hint = when (state.phase) {
        VoicePhase.CONNECTING, VoicePhase.ACKNOWLEDGING -> "正在接通小腕…"
        VoicePhase.WAITING -> "小腕正在想怎么回答…"
        VoicePhase.RECORDING -> "说点什么吧，我在听。"
        VoicePhase.PLAYING -> "小腕正在说…"
        VoicePhase.ERROR -> "通话已断开"
        else -> "电话模式"
    }
    val userSpeaking = (state.phase == VoicePhase.RECORDING || state.phase == VoicePhase.WAITING) &&
        transcript.isNotBlank()
    val primary = when {
        userSpeaking -> "你：$transcript"
        reply.isNotBlank() -> reply
        transcript.isNotBlank() -> "你：$transcript"
        else -> ""
    }
    val density = LocalDensity.current
    val speedPxPerSec = with(density) { 20.dp.toPx() }
    var lastText by remember { mutableStateOf("") }
    val maxScroll = scroll.maxValue
    LaunchedEffect(primary, maxScroll) {
        val max = scroll.maxValue
        if (primary != lastText) {
            // New message (not an extension of the previous partial/reply): start
            // from the top, then auto-scroll downward at a readable pace so the
            // whole text is seen instead of jumping straight to its tail.
            val extension = lastText.isNotEmpty() && primary.startsWith(lastText)
            lastText = primary
            if (!extension) {
                scroll.scrollTo(0)
                if (max > 0) delay(300L)
            }
        }
        if (max <= 0) {
            scroll.scrollTo(0)
            return@LaunchedEffect
        }
        if (scroll.value > max) scroll.scrollTo(max)
        val remaining = max - scroll.value
        if (remaining > 0) {
            val durationMs = ((remaining / speedPxPerSec) * 1000f).toInt().coerceIn(220, 15000)
            scroll.animateScrollTo(max, animationSpec = tween(durationMillis = durationMs, easing = LinearEasing))
        }
    }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(13.dp))
            .background(Color(0x33FFFFFF))
            .border(1.dp, Color(0x45FFFFFF), RoundedCornerShape(13.dp))
            .padding(horizontal = 10.dp, vertical = 4.dp),
        contentAlignment = if (primary.isBlank()) Alignment.Center else Alignment.CenterStart,
    ) {
        if (primary.isBlank()) {
            Text(
                text = hint,
                color = Color(0xFFBEB8D8),
                fontSize = 10.5.sp,
                lineHeight = 13.sp,
                textAlign = TextAlign.Center,
                maxLines = 2,
            )
        } else {
            Column(Modifier.fillMaxWidth().verticalScroll(scroll)) {
                Text(
                    text = primary,
                    color = if (userSpeaking) PhoneLavender else Color.White,
                    fontSize = 11.5.sp,
                    lineHeight = 14.5.sp,
                    fontWeight = if (userSpeaking) FontWeight.Medium else FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
private fun CallControlButton(
    glyph: String,
    label: String,
    background: Color,
    tint: Color,
    onClick: () -> Unit,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(background)
                .border(1.5.dp, if (background == PhoneHang) PhoneHangDark else WatchColors.Ink.copy(alpha = 0.85f), CircleShape)
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            GlyphIcon(glyph, tint, Modifier.size(18.dp), label)
        }
        Spacer(Modifier.height(1.dp))
        Text(
            text = label,
            color = Color(0xFFE6E2F5),
            fontSize = 9.sp,
            lineHeight = 10.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

private fun callStatus(state: VoiceUiState, muted: Boolean): String = when (state.phase) {
    VoicePhase.CONNECTING, VoicePhase.ACKNOWLEDGING -> "正在接通…"
    VoicePhase.RECORDING -> when {
        muted -> "已静音"
        !state.transcript.isNullOrBlank() -> "正在听你说…"
        else -> "我在听…"
    }
    VoicePhase.WAITING -> "小腕正在想…"
    VoicePhase.PLAYING -> "小腕正在说…"
    VoicePhase.ERROR -> state.label.ifBlank { "通话已断开，点重试" }
    VoicePhase.IDLE -> "正在结束…"
}
