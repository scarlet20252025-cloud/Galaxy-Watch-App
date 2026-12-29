package com.scarlet.watchagent.voice

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Flagship circular voice-assistant overlay inspired by Apple Intelligence / watchOS Siri
 * and Samsung One UI Watch (Galaxy AI / Bixby Liquid Orb).
 *
 * Uses an Android 13+ AGSL [RuntimeShader] (60fps GPU-accelerated) to render:
 * - Deep OLED vignette + circular bezel-hugging iridescent aurora
 * - Wake ignition light wave sweeping inward from the circular watch rim
 * - 3D refracted liquid-glass orb with layered silk plasma ribbons, Fresnel rim,
 *   specular highlight, and real-time voice-amplitude surface tension
 * - Smooth spring physics for enter/exit, vertical orb glide, and phase color morphing
 * - Frosted status capsule with live micro-equalizer & circular-safe live subtitles
 */
class VoiceOrbView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private data class Palette(
        val pR: Float, val pG: Float, val pB: Float,
        val sR: Float, val sG: Float, val sB: Float,
        val hR: Float, val hG: Float, val hB: Float,
        val accentColor: Int,
        val energy: Float,
        val bezel: Float,
        val thinking: Float,
        val speaking: Float,
    )

    private var phase: VoicePhase = VoicePhase.IDLE
    private var label: String = ""
    private var transcript: String = ""
    private var replyText: String = ""
    private enum class CaptionKind { NONE, REPLY, TRANSCRIPT }
    private var captionKind: CaptionKind = CaptionKind.NONE
    private var captionPages: List<List<String>> = emptyList()
    private var captionLayoutKey: String = ""
    private var replyPage: Int = 0
    private var pendingPageTap: Runnable? = null
    private var pendingFinishTap: Runnable? = null
    private var cancelListener: (() -> Unit)? = null
    private var finishInputListener: (() -> Unit)? = null

    fun setOnCancelListener(listener: () -> Unit) {
        cancelListener = listener
    }

    /** Single tap while the input is open (ACKNOWLEDGING / CONNECTING / RECORDING). */
    fun setOnFinishInputListener(listener: () -> Unit) {
        finishInputListener = listener
    }

    // Double-tap anywhere on the overlay to force-exit (no on-screen X button).
    private var lastTapUpAt: Long = 0L
    private var lastTapX: Float = 0f
    private var lastTapY: Float = 0f
    private val doubleTapSlop: Float get() = 60f * density

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_UP -> {
                val now = android.os.SystemClock.uptimeMillis()
                val dx = event.x - lastTapX
                val dy = event.y - lastTapY
                if (lastTapUpAt > 0L && now - lastTapUpAt <= 380L &&
                    dx * dx + dy * dy <= doubleTapSlop * doubleTapSlop
                ) {
                    lastTapUpAt = 0L
                    cancelPendingPageTap()
                    cancelPendingFinishTap()
                    cancelListener?.invoke()
                } else {
                    lastTapUpAt = now
                    lastTapX = event.x
                    lastTapY = event.y
                    if (captionKind == CaptionKind.REPLY && captionPages.size > 1) {
                        val delta = if (event.x > width * 0.5f) 1 else -1
                        cancelPendingPageTap()
                        val action = Runnable {
                            pendingPageTap = null
                            if (captionPages.size > 1) {
                                replyPage = (replyPage + delta).coerceIn(0, captionPages.size - 1)
                                postInvalidateOnAnimation()
                            }
                        }
                        pendingPageTap = action
                        postDelayed(action, 300L)
                    } else if (isFinishablePhase(phase)) {
                        // Single tap = finish the current input early. Wait out the
                        // 380 ms double-tap window so the second tap of a double-tap
                        // (force exit) never also fires this. Re-check the phase when
                        // the timer fires; the controller also validates it.
                        cancelPendingFinishTap()
                        val action = Runnable {
                            pendingFinishTap = null
                            if (isFinishablePhase(phase)) finishInputListener?.invoke()
                        }
                        pendingFinishTap = action
                        postDelayed(action, SINGLE_TAP_FINISH_DELAY_MS)
                    }
                }
            }
        }
        // Modal while visible: consume taps so they never leak to the app underneath.
        return true
    }

    private fun isFinishablePhase(p: VoicePhase): Boolean =
        p == VoicePhase.ACKNOWLEDGING || p == VoicePhase.CONNECTING || p == VoicePhase.RECORDING

    private fun cancelPendingFinishTap() {
        pendingFinishTap?.let { removeCallbacks(it) }
        pendingFinishTap = null
    }

    // Timing & continuous physics state
    private var startNanos: Long = 0L
    private var lastFrameNanos: Long = 0L
    private var phaseTime: Float = 0f
    private var dismissing: Boolean = false
    private var dismissProgress: Float = 0f
    private var wakeProgress: Float = 0f

    // Underdamped spring for orb scale (pop-in & audio bounce)
    private var orbScale: Float = 0.52f
    private var orbScaleVel: Float = 0f

    // Critically-damped spring for orb vertical center (glides up smoothly when subtitles appear)
    private var orbCenterYFrac: Float = 0.43f
    private var orbCenterYVel: Float = 0f

    // Smoothed real-time audio level (fast attack, organic release)
    private var smoothAudio: Float = 0f
    private val eqBars = FloatArray(4)

    // Smoothly morphed palette & behavior uniforms
    private var curPR = 0.24f; private var curPG = 0.78f; private var curPB = 0.98f
    private var curSR = 0.42f; private var curSG = 0.34f; private var curSB = 0.98f
    private var curHR = 0.92f; private var curHG = 0.98f; private var curHB = 1.00f
    private var curEnergy = 0.55f
    private var curBezel = 0.72f
    private var curThinking = 0f
    private var curSpeaking = 0f
    private var curSubtitleScrim = 0f

    private val density = resources.displayMetrics.density
    private val shaderPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fallbackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val uiPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val pillRect = RectF()

    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F6FAFD")
        textAlign = Paint.Align.LEFT
        textSize = 12f * density
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private val subtitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F6FAFD")
        textAlign = Paint.Align.LEFT
        textSize = 12.5f * density
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    }

    private val runtimeShader: RuntimeShader? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        try {
            RuntimeShader(ORB_AGSL).also { shaderPaint.shader = it }
        } catch (_: Throwable) {
            null
        }
    } else {
        null
    }

    fun setState(state: VoiceUiState) {
        // Preserve the last active frame while the host fades the overlay out.
        if (state.phase == VoicePhase.IDLE) {
            cancelPendingFinishTap()
            return
        }
        if (dismissing) cancelDismiss()

        val wasIdle = (phase == VoicePhase.IDLE)
        phase = state.phase
        if (!isFinishablePhase(phase)) cancelPendingFinishTap()
        label = labelFor(state.phase, state.label)

        val rawTranscript = state.transcript?.trim().orEmpty()
        val rawReply = state.reply?.trim().orEmpty()
        val wasPlaying = phase == VoicePhase.PLAYING
        val previousReply = replyText
        when (state.phase) {
            VoicePhase.ACKNOWLEDGING -> {
                transcript = ""
                replyText = ""
                cancelPendingPageTap()
            }
            else -> {
                transcript = rawTranscript
                replyText = rawReply
            }
        }
        if ((state.phase == VoicePhase.PLAYING && !wasPlaying) ||
            (rawReply.isNotEmpty() && rawReply != previousReply)
        ) {
            replyPage = 0
            cancelPendingPageTap()
        }

        val now = System.nanoTime()
        if (startNanos == 0L || wasIdle) {
            startNanos = now
            lastFrameNanos = now
            wakeProgress = 0f
            orbScale = 0.48f
            orbScaleVel = 2.8f
            // Seed palette immediately on first wake so there is no cold flash.
            val p = paletteFor(phase)
            curPR = p.pR; curPG = p.pG; curPB = p.pB
            curSR = p.sR; curSG = p.sG; curSB = p.sB
            curHR = p.hR; curHG = p.hG; curHB = p.hB
            curEnergy = p.energy
            curBezel = p.bezel
            curThinking = p.thinking
            curSpeaking = p.speaking
        }
        postInvalidateOnAnimation()
    }

    fun startDismiss() {
        cancelPendingPageTap()
        cancelPendingFinishTap()
        if (!dismissing) {
            dismissing = true
            postInvalidateOnAnimation()
        }
    }

    fun cancelDismiss() {
        dismissing = false
        dismissProgress = 0f
        postInvalidateOnAnimation()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        cancelPendingPageTap()
        cancelPendingFinishTap()
        lastFrameNanos = 0L
    }

    private fun activeCaption(): Pair<CaptionKind, String> = when (phase) {
        VoicePhase.ACKNOWLEDGING -> CaptionKind.NONE to ""
        VoicePhase.PLAYING -> when {
            replyText.isNotEmpty() -> CaptionKind.REPLY to replyText
            transcript.isNotEmpty() -> CaptionKind.TRANSCRIPT to transcript
            else -> CaptionKind.NONE to ""
        }
        VoicePhase.RECORDING, VoicePhase.CONNECTING, VoicePhase.WAITING ->
            if (transcript.isNotEmpty()) CaptionKind.TRANSCRIPT to transcript else CaptionKind.NONE to ""
        else -> when {
            transcript.isNotEmpty() -> CaptionKind.TRANSCRIPT to transcript
            replyText.isNotEmpty() -> CaptionKind.REPLY to replyText
            else -> CaptionKind.NONE to ""
        }
    }

    private fun labelFor(p: VoicePhase, raw: String): String = when (p) {
        VoicePhase.ACKNOWLEDGING -> "已唤醒"
        VoicePhase.CONNECTING -> if (raw.contains("继续")) "请继续说…" else "正在连接…"
        VoicePhase.RECORDING -> if (raw.contains("继续")) "请继续说…" else "请说指令…"
        VoicePhase.WAITING -> "思考中…"
        VoicePhase.PLAYING -> "正在回答…"
        VoicePhase.ERROR -> raw.trim().ifBlank { "出错了 · 双击退出" }.let {
            if (it.length > 18) it.take(18) + "…" else it
        }
        VoicePhase.IDLE -> ""
    }

    private fun paletteFor(p: VoicePhase): Palette = when (p) {
        // Crisp pearlescent cyan + electric sapphire ignition
        VoicePhase.ACKNOWLEDGING -> Palette(
            0.22f, 0.84f, 1.00f,
            0.38f, 0.42f, 1.00f,
            0.94f, 0.99f, 1.00f,
            Color.parseColor("#7DD3FC"),
            energy = 0.85f, bezel = 0.95f, thinking = 0f, speaking = 0f,
        )
        // Calm sea-salt blue + deep indigo
        VoicePhase.CONNECTING -> Palette(
            0.28f, 0.74f, 0.96f,
            0.24f, 0.40f, 0.92f,
            0.85f, 0.95f, 1.00f,
            Color.parseColor("#38BDF8"),
            energy = 0.48f, bezel = 0.62f, thinking = 0.25f, speaking = 0f,
        )
        // Apple Intelligence / Galaxy AI iridescent spectrum: sea-salt cyan + royal violet + magenta sheen
        VoicePhase.RECORDING -> Palette(
            0.24f, 0.82f, 0.99f,
            0.66f, 0.32f, 0.98f,
            0.96f, 0.72f, 0.98f,
            Color.parseColor("#7DD3FC"),
            energy = 0.78f, bezel = 0.88f, thinking = 0f, speaking = 0f,
        )
        // Focused warm amber + rose-gold + soft violet convergence
        VoicePhase.WAITING -> Palette(
            0.98f, 0.72f, 0.28f,
            0.86f, 0.38f, 0.68f,
            1.00f, 0.93f, 0.78f,
            Color.parseColor("#F7C56B"),
            energy = 0.95f, bezel = 0.74f, thinking = 1f, speaking = 0f,
        )
        // Serene emerald-mint + aqua + sky resonance
        VoicePhase.PLAYING -> Palette(
            0.18f, 0.86f, 0.70f,
            0.24f, 0.66f, 0.98f,
            0.84f, 1.00f, 0.95f,
            Color.parseColor("#4FE0B5"),
            energy = 0.66f, bezel = 0.78f, thinking = 0f, speaking = 1f,
        )
        // Restrained coral-red + warm amber
        VoicePhase.ERROR -> Palette(
            0.95f, 0.34f, 0.36f,
            0.92f, 0.54f, 0.26f,
            1.00f, 0.84f, 0.82f,
            Color.parseColor("#FF8580"),
            energy = 0.30f, bezel = 0.52f, thinking = 0f, speaking = 0f,
        )
        VoicePhase.IDLE -> Palette(
            0.28f, 0.74f, 0.96f,
            0.38f, 0.42f, 0.96f,
            0.90f, 0.97f, 1.00f,
            Color.parseColor("#38BDF8"),
            energy = 0.4f, bezel = 0.5f, thinking = 0f, speaking = 0f,
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val now = System.nanoTime()
        if (startNanos == 0L) startNanos = now
        val dt = if (lastFrameNanos == 0L) {
            1f / 60f
        } else {
            ((now - lastFrameNanos) / 1_000_000_000.0).toFloat().coerceIn(0.001f, 0.05f)
        }
        lastFrameNanos = now

        val (activeKind, activeText) = activeCaption()
        val hasSubtitle = activeKind != CaptionKind.NONE && activeText.isNotEmpty()
        val targetPalette = paletteFor(phase)

        // Advance simulation & springs
        stepPhysics(dt, hasSubtitle, targetPalette)

        val cx = w * 0.5f
        val cy = h * orbCenterYFrac
        val minDim = min(w, h)
        // Larger, more confident floating orb when no subtitle; compactly elevated when subtitle shows.
        val baseRadiusFrac = lerp(0.168f, 0.126f, curSubtitleScrim)
        val breath = 1f + 0.028f * sin(phaseTime * 2.1f) + smoothAudio * 0.14f
        val radius = minDim * baseRadiusFrac * orbScale * breath * (1f - dismissProgress * 0.24f)

        // Layer 1 & 2: GPU AGSL Shader (OLED vignette + circular bezel aurora + 3D liquid-glass orb)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && runtimeShader != null) {
            runtimeShader.setFloatUniform("iResolution", w, h)
            runtimeShader.setFloatUniform("iTime", phaseTime)
            runtimeShader.setFloatUniform("iAudio", smoothAudio)
            runtimeShader.setFloatUniform("iWake", wakeProgress)
            runtimeShader.setFloatUniform("iDismiss", dismissProgress)
            runtimeShader.setFloatUniform("iOrbCenter", cx, cy)
            runtimeShader.setFloatUniform("iOrbRadius", max(radius, 1f))
            runtimeShader.setFloatUniform("iColPrimary", curPR, curPG, curPB)
            runtimeShader.setFloatUniform("iColSecondary", curSR, curSG, curSB)
            runtimeShader.setFloatUniform("iColHighlight", curHR, curHG, curHB)
            runtimeShader.setFloatUniform("iEnergy", curEnergy)
            runtimeShader.setFloatUniform("iBezelIntensity", curBezel)
            runtimeShader.setFloatUniform("iThinking", curThinking)
            runtimeShader.setFloatUniform("iSpeaking", curSpeaking)
            canvas.drawRect(0f, 0f, w, h, shaderPaint)
        } else {
            drawCanvasFallback(canvas, w, h, cx, cy, radius, targetPalette.accentColor)
        }

        // Layer 3: Soft bottom scrim for subtitle legibility (no harsh rectangular card!)
        if (curSubtitleScrim > 0.01f) {
            val scrimTop = h * 0.50f
            uiPaint.shader = LinearGradient(
                0f, scrimTop, 0f, h,
                intArrayOf(
                    0x00000000,
                    Color.argb((178 * curSubtitleScrim).toInt(), 5, 7, 10),
                    Color.argb((232 * curSubtitleScrim).toInt(), 5, 7, 10),
                ),
                floatArrayOf(0f, 0.42f, 1f),
                Shader.TileMode.CLAMP,
            )
            canvas.drawRect(0f, scrimTop, w, h, uiPaint)
            uiPaint.shader = null
        }

        // Layer 4: Frosted status capsule beneath the orb
        val pillCenterY = cy + radius * 1.48f + 14f * density
        if (label.isNotEmpty()) {
            drawStatusCapsule(canvas, cx, pillCenterY, targetPalette.accentColor)
        }

        // Layer 5: Stable caption. Fixed geometry, left-aligned lines, paged
        // replies and tail-paged transcripts; never auto-shrinks or re-centers
        // text while words arrive, so the caption cannot "jump".
        if (hasSubtitle) {
            val bandTop = h * 0.625f
            val bandBottom = h * 0.92f
            val layoutKey = activeKind.name + "|" + activeText.length + "|" +
                activeText.hashCode() + "|" + w.toInt() + "|" + h.toInt()
            if (layoutKey != captionLayoutKey) {
                captionLayoutKey = layoutKey
                captionPages = paginateCircular(activeText, bandTop, bandBottom, w, h, subtitlePaint)
                if (captionPages.isEmpty()) captionPages = listOf(listOf(""))
                replyPage = replyPage.coerceIn(0, (captionPages.size - 1).coerceAtLeast(0))
            }
            captionKind = activeKind
            val shownPage = if (activeKind == CaptionKind.REPLY) {
                replyPage.coerceIn(0, (captionPages.size - 1).coerceAtLeast(0))
            } else {
                (captionPages.size - 1).coerceAtLeast(0)
            }
            drawCaptionPage(canvas, captionPages.getOrElse(shownPage) { emptyList() }, bandTop, w, h)
            if (captionPages.size > 1) {
                drawPageIndicator(canvas, shownPage, captionPages.size, w, h, targetPalette.accentColor)
            }
        } else {
            captionKind = CaptionKind.NONE
            captionPages = emptyList()
            captionLayoutKey = ""
        }

        if (isAttachedToWindow && (phase != VoicePhase.IDLE || dismissing)) {
            postInvalidateOnAnimation()
        }
    }

    private fun stepPhysics(dt: Float, hasSubtitle: Boolean, target: Palette) {
        // Advance internal fluid clock faster when voice energy or thinking is high
        val speed = 0.85f + curEnergy * 0.65f + smoothAudio * 0.95f
        phaseTime += dt * speed

        // Wake ignition sweep (0 -> 1 over ~0.68s)
        if (wakeProgress < 1f) {
            wakeProgress = (wakeProgress + dt / 0.68f).coerceAtMost(1f)
        }
        if (dismissing) {
            dismissProgress = (dismissProgress + dt / 0.28f).coerceAtMost(1f)
        }

        // Real-time audio level during RECORDING; gentle organic speech cadence during PLAYING
        val rawAudio = when (phase) {
            VoicePhase.RECORDING -> VoiceRuntime.audioLevel
            VoicePhase.PLAYING -> {
                val cadence = 0.28f + 0.24f * sin(phaseTime * 5.2f) + 0.14f * sin(phaseTime * 8.7f + 1.1f)
                cadence.coerceIn(0.08f, 0.62f)
            }
            VoicePhase.ACKNOWLEDGING -> (1f - wakeProgress) * 0.45f
            else -> 0f
        }
        // Fast attack, silky damped release (Apple Siri envelope)
        val audioRate = if (rawAudio > smoothAudio) 18f else 6.5f
        smoothAudio = expLerp(smoothAudio, rawAudio, audioRate, dt)

        // 4-bar micro-equalizer inside status capsule
        for (i in 0 until 4) {
            val wave = 0.5f + 0.5f * sin(phaseTime * (6.2f + i * 1.45f) + i * 1.3f)
            val targetBar = if (phase == VoicePhase.RECORDING) {
                (0.22f + smoothAudio * (0.45f + 0.55f * wave) + 0.12f * wave).coerceIn(0.18f, 1f)
            } else {
                0.2f
            }
            eqBars[i] = expLerp(eqBars[i], targetBar, 14f, dt)
        }

        // Underdamped spring for orb scale (snappy Apple-style pop-in with slight settle)
        val targetScale = if (dismissing) 0.72f else 1f
        val stiffness = 190f
        val damping = 18.5f
        val force = (targetScale - orbScale) * stiffness - orbScaleVel * damping
        orbScaleVel += force * dt
        orbScale = (orbScale + orbScaleVel * dt).coerceIn(0.35f, 1.35f)

        // Critically-damped spring for vertical orb position (smooth glide up when subtitle appears)
        val targetY = if (hasSubtitle) 0.305f else 0.435f
        val yStiffness = 120f
        val yDamping = 22f
        val yForce = (targetY - orbCenterYFrac) * yStiffness - orbCenterYVel * yDamping
        orbCenterYVel += yForce * dt
        orbCenterYFrac = (orbCenterYFrac + orbCenterYVel * dt).coerceIn(0.24f, 0.52f)

        // Smooth exponential color & parameter morphing across phases (~380ms settle)
        val morph = 5.5f
        curPR = expLerp(curPR, target.pR, morph, dt)
        curPG = expLerp(curPG, target.pG, morph, dt)
        curPB = expLerp(curPB, target.pB, morph, dt)
        curSR = expLerp(curSR, target.sR, morph, dt)
        curSG = expLerp(curSG, target.sG, morph, dt)
        curSB = expLerp(curSB, target.sB, morph, dt)
        curHR = expLerp(curHR, target.hR, morph, dt)
        curHG = expLerp(curHG, target.hG, morph, dt)
        curHB = expLerp(curHB, target.hB, morph, dt)
        curEnergy = expLerp(curEnergy, target.energy, morph, dt)
        curBezel = expLerp(curBezel, target.bezel, morph, dt)
        curThinking = expLerp(curThinking, target.thinking, 4.8f, dt)
        curSpeaking = expLerp(curSpeaking, target.speaking, 4.8f, dt)
        curSubtitleScrim = expLerp(curSubtitleScrim, if (hasSubtitle) 1f else 0f, 7.5f, dt)
    }

    private fun drawStatusCapsule(canvas: Canvas, cx: Float, cy: Float, accentColor: Int) {
        val textW = labelPaint.measureText(label)
        val indicatorW = when (phase) {
            VoicePhase.RECORDING -> 16f * density
            VoicePhase.WAITING -> 15f * density
            else -> 9f * density
        }
        val gap = 6f * density
        val padH = 12f * density
        val pillH = 24f * density
        val contentW = indicatorW + gap + textW
        val pillW = contentW + padH * 2f

        pillRect.set(cx - pillW * 0.5f, cy - pillH * 0.5f, cx + pillW * 0.5f, cy + pillH * 0.5f)
        val r = pillH * 0.5f

        // Frosted dark glass fill
        uiPaint.shader = null
        uiPaint.style = Paint.Style.FILL
        uiPaint.color = Color.argb(158, 17, 22, 29)
        canvas.drawRoundRect(pillRect, r, r, uiPaint)

        // Subtle luminous rim tinted by current phase accent
        strokePaint.strokeWidth = 1f * density
        strokePaint.color = Color.argb(
            95,
            Color.red(accentColor),
            Color.green(accentColor),
            Color.blue(accentColor),
        )
        canvas.drawRoundRect(pillRect, r, r, strokePaint)

        val startX = cx - contentW * 0.5f
        // Left live indicator
        when (phase) {
            VoicePhase.RECORDING -> {
                val barW = 2.1f * density
                val barGap = 2.1f * density
                val maxH = 11f * density
                uiPaint.color = accentColor
                for (i in 0 until 4) {
                    val bh = max(3f * density, maxH * eqBars[i])
                    val bx = startX + i * (barW + barGap)
                    canvas.drawRoundRect(
                        bx,
                        cy - bh * 0.5f,
                        bx + barW,
                        cy + bh * 0.5f,
                        barW * 0.5f,
                        barW * 0.5f,
                        uiPaint,
                    )
                }
            }
            VoicePhase.WAITING -> {
                val dotR = 1.8f * density
                for (i in 0 until 3) {
                    val pulse = 0.35f + 0.65f * ((sin(phaseTime * 5.2f - i * 1.05f) + 1f) * 0.5f)
                    uiPaint.color = Color.argb(
                        (255 * pulse).toInt(),
                        Color.red(accentColor),
                        Color.green(accentColor),
                        Color.blue(accentColor),
                    )
                    canvas.drawCircle(startX + 2.5f * density + i * 5f * density, cy, dotR, uiPaint)
                }
            }
            else -> {
                val pulse = 0.65f + 0.35f * sin(phaseTime * 3.2f)
                uiPaint.color = Color.argb(
                    (240 * pulse).toInt(),
                    Color.red(accentColor),
                    Color.green(accentColor),
                    Color.blue(accentColor),
                )
                canvas.drawCircle(startX + 4f * density, cy, 3f * density, uiPaint)
            }
        }

        // Crisp label text vertically centered inside pill
        val fm = labelPaint.fontMetrics
        val baseline = cy - (fm.ascent + fm.descent) * 0.5f
        canvas.drawText(label, startX + indicatorW + gap, baseline, labelPaint)
    }

    private fun cancelPendingPageTap() {
        pendingPageTap?.let { removeCallbacks(it) }
        pendingPageTap = null
    }

    private fun chordWidthAt(y: Float, w: Float, h: Float): Float {
        val safeRadius = min(w, h) * 0.5f - 12f * density
        val dy = y - h * 0.5f
        val sq = safeRadius * safeRadius - dy * dy
        if (sq <= 0f) return w * 0.30f
        return (2f * sqrt(sq)).coerceIn(w * 0.28f, w * 0.90f)
    }

    /**
     * Wrap text into pages of fixed-height lines using the circular chord width
     * for each slot. A new page starts at slot 0, so every page uses the same
     * geometry; line breaks inside a page never depend on previous pages.
     */
    private fun paginateCircular(
        text: String,
        top: Float,
        bottom: Float,
        w: Float,
        h: Float,
        paint: Paint,
    ): List<List<String>> {
        val lineHeight = paint.textSize * 1.30f
        val maxLines = ((bottom - top) / lineHeight).toInt().coerceAtLeast(1)
        val result = ArrayList<List<String>>()
        var page = ArrayList<String>()
        var line = StringBuilder()
        var slot = 0
        val sidePad = 4f * density
        fun maxWidth(): Float {
            val cy = top + (slot + 0.5f) * lineHeight
            return (chordWidthAt(cy, w, h) - sidePad * 2f).coerceAtLeast(paint.textSize * 2.2f)
        }
        fun flushLine() {
            page.add(line.toString())
            line = StringBuilder()
            slot++
            if (slot >= maxLines) {
                result.add(page)
                page = ArrayList()
                slot = 0
            }
        }
        if (text.isBlank()) return listOf(listOf(""))
        val noStart = "。，、？！；：）》」』】”’,.!?;:"
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            if (ch == '\n') {
                flushLine()
                i++
                continue
            }
            line.append(ch)
            if (line.length > 1 && paint.measureText(line.toString()) > maxWidth()) {
                if (ch in noStart) {
                    i++
                    continue
                }
                line.deleteCharAt(line.length - 1)
                flushLine()
                line.append(ch)
                i++
                continue
            }
            i++
        }
        if (line.isNotEmpty() || page.isNotEmpty()) {
            if (line.isNotEmpty() || page.isEmpty()) page.add(line.toString())
        }
        if (page.isNotEmpty()) result.add(page)
        return if (result.isEmpty()) listOf(listOf("")) else result
    }

    private fun drawCaptionPage(canvas: Canvas, lines: List<String>, top: Float, w: Float, h: Float) {
        val lineHeight = subtitlePaint.textSize * 1.30f
        val fm = subtitlePaint.fontMetrics
        val sidePad = 4f * density
        val cx = w * 0.5f
        subtitlePaint.color = Color.parseColor("#F6FAFD")
        for (slot in lines.indices) {
            val lineY = top + slot * lineHeight
            val cy = lineY + lineHeight * 0.5f
            val chord = chordWidthAt(cy, w, h)
            val maxW = (chord - sidePad * 2f).coerceAtLeast(subtitlePaint.textSize * 2.2f)
            val x = cx - maxW * 0.5f
            val baseline = lineY + (lineHeight - (fm.descent - fm.ascent)) * 0.5f - fm.ascent
            canvas.drawText(lines[slot], x, baseline, subtitlePaint)
        }
    }

    private fun drawPageIndicator(
        canvas: Canvas,
        pageIndex: Int,
        pageCount: Int,
        w: Float,
        h: Float,
        accentColor: Int,
    ) {
        val y = h * 0.935f
        val cx = w * 0.5f
        if (pageCount <= 7) {
            val dotGap = 5f * density
            val radius = 1.6f * density
            val startX = cx - (pageCount - 1) * dotGap * 0.5f
            uiPaint.style = Paint.Style.FILL
            for (i in 0 until pageCount) {
                uiPaint.color = if (i == pageIndex) accentColor else Color.argb(110, 255, 255, 255)
                canvas.drawCircle(startX + i * dotGap, y, if (i == pageIndex) radius * 1.25f else radius, uiPaint)
            }
        } else {
            labelPaint.textAlign = Paint.Align.CENTER
            canvas.drawText("${pageIndex + 1}/$pageCount", cx, y + 3f * density, labelPaint)
            labelPaint.textAlign = Paint.Align.LEFT
        }
    }

    /** Clean multi-layer Canvas fallback if RuntimeShader is ever unavailable. */
    private fun drawCanvasFallback(
        canvas: Canvas,
        w: Float,
        h: Float,
        cx: Float,
        cy: Float,
        radius: Float,
        accentColor: Int,
    ) {
        fallbackPaint.shader = RadialGradient(
            w * 0.5f, h * 0.5f, max(w, h) * 0.65f,
            intArrayOf(0xDE060B14.toInt(), 0xEE03060C.toInt(), 0xF7010205.toInt()),
            floatArrayOf(0f, 0.65f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, w, h, fallbackPaint)

        // Soft outer bloom
        fallbackPaint.shader = RadialGradient(
            cx, cy, radius * 2.4f,
            intArrayOf(
                Color.argb(120, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor)),
                0x00000000,
            ),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx, cy, radius * 2.4f, fallbackPaint)

        // Core liquid glass sphere
        fallbackPaint.shader = RadialGradient(
            cx - radius * 0.25f, cy - radius * 0.30f, radius * 1.45f,
            intArrayOf(Color.WHITE, accentColor, Color.rgb((curSR * 255).toInt(), (curSG * 255).toInt(), (curSB * 255).toInt())),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx, cy, radius, fallbackPaint)
        fallbackPaint.shader = null
    }

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

    private fun expLerp(current: Float, target: Float, rate: Float, dt: Float): Float {
        val factor = 1f - exp((-rate * dt).toDouble()).toFloat()
        return current + (target - current) * factor
    }

    private fun blendColor(from: Int, to: Int, fraction: Float): Int {
        val f = fraction.coerceIn(0f, 1f)
        val r = (Color.red(from) + (Color.red(to) - Color.red(from)) * f).toInt()
        val g = (Color.green(from) + (Color.green(to) - Color.green(from)) * f).toInt()
        val b = (Color.blue(from) + (Color.blue(to) - Color.blue(from)) * f).toInt()
        return Color.rgb(r, g, b)
    }

    companion object {
        /** Double-tap window is 380 ms; a single tap finishes the input just after it. */
        private const val SINGLE_TAP_FINISH_DELAY_MS = 400L

        /**
         * AGSL shader combining:
         * 1. Deep AMOLED radial vignette
         * 2. Apple Intelligence / One UI Watch circular bezel-hugging iridescent aurora
         * 3. Wake ignition light ripple sweeping inward from the watch rim
         * 4. 3D spherical refracted liquid-glass orb with multi-layer flowing silk plasma,
         *    voice-reactive organic surface tension, Fresnel glass rim, top-left specular,
         *    thinking orbital comet arc, and speaking acoustic resonance rings.
         */
        private val ORB_AGSL = """
            uniform float2 iResolution;
            uniform float iTime;
            uniform float iAudio;
            uniform float iWake;
            uniform float iDismiss;
            uniform float2 iOrbCenter;
            uniform float iOrbRadius;
            uniform float3 iColPrimary;
            uniform float3 iColSecondary;
            uniform float3 iColHighlight;
            uniform float iEnergy;
            uniform float iBezelIntensity;
            uniform float iThinking;
            uniform float iSpeaking;

            float2 rot2(float2 p, float a) {
                float c = cos(a);
                float s = sin(a);
                return float2(p.x * c - p.y * s, p.x * s + p.y * c);
            }

            half4 main(float2 fragCoord) {
                float minDim = min(iResolution.x, iResolution.y);
                float2 screenCenter = iResolution * 0.5;
                float2 screenUv = (fragCoord - screenCenter) / (minDim * 0.5);
                float screenR = length(screenUv);
                float screenAngle = atan(screenUv.y, screenUv.x);

                // 1. Deep OLED vignette backdrop
                float bgAlpha = mix(0.84, 0.94, smoothstep(0.0, 0.95, screenR));
                float3 col = mix(float3(0.018, 0.032, 0.058), float3(0.006, 0.011, 0.022), smoothstep(0.0, 1.0, screenR));

                // 2. Circular bezel-hugging iridescent aurora (Apple Intelligence x One UI Watch)
                float bezelWave = clamp(0.5
                    + 0.24 * sin(screenAngle * 2.0 + iTime * 1.25)
                    + 0.16 * sin(screenAngle * 3.0 - iTime * 1.85)
                    + 0.10 * cos(screenAngle * 5.0 + iTime * 0.95), 0.0, 1.0);
                float bezelThickness = 0.16 + 0.06 * iAudio + 0.04 * bezelWave;
                float bezelOuter = smoothstep(1.0 - bezelThickness, 1.0, screenR);
                float bezelRim = smoothstep(0.91, 0.995, screenR) * smoothstep(1.04, 0.985, screenR);
                float3 bezelTint = mix(iColPrimary, iColSecondary, 0.5 + 0.5 * sin(screenAngle * 2.0 - iTime * 1.1));
                bezelTint = mix(bezelTint, iColHighlight, 0.28 * (bezelWave * bezelWave));
                float bezelVis = iBezelIntensity * (1.0 - iDismiss) * smoothstep(0.0, 0.35, iWake);
                col += bezelTint * (bezelOuter * 0.42 * (0.55 + 0.45 * bezelWave) + bezelRim * 0.58) * bezelVis * (0.85 + 0.55 * iAudio);

                // Wake ignition ripple sweeping smoothly inward from the bezel to the orb
                if (iWake < 0.99) {
                    float waveR = mix(1.02, 0.28, smoothstep(0.0, 1.0, iWake));
                    float dWave = (screenR - waveR) * 22.0;
                    float ring = exp(-dWave * dWave);
                    float fade = sin(iWake * 3.14159265);
                    col += mix(iColPrimary, iColHighlight, 0.60) * ring * fade * 0.48;
                }

                // 3. Orb local coordinates
                float2 dVec = fragCoord - iOrbCenter;
                float distPx = length(dVec);
                float nr = distPx / max(iOrbRadius, 1.0);
                float angle = atan(dVec.y, dVec.x);

                // Subtle liquid surface tension: keep the silhouette noble and spherical
                // (like Siri / Bixby) while internal silk plasma and bloom carry the energy.
                float wobbleAmp = (0.005 + 0.020 * iAudio + 0.008 * iSpeaking) * (1.0 - 0.6 * iThinking);
                float wobble = sin(angle * 3.0 + iTime * 2.7) * wobbleAmp
                             + cos(angle * 5.0 - iTime * 3.5) * (wobbleAmp * 0.45);
                float effR = 1.0 + wobble;
                float orbDist = nr / effR;

                // Soft multi-hue atmospheric bloom halo radiating around the orb
                float haloFalloff = exp(-max(orbDist - 0.82, 0.0) * 2.15);
                float haloSwirl = 0.5 + 0.5 * sin(angle * 2.0 + iTime * 1.35);
                float3 haloCol = mix(iColPrimary, iColSecondary, haloSwirl);
                col += haloCol * haloFalloff * (0.42 + 0.34 * iAudio + 0.14 * iSpeaking) * (1.0 - iDismiss);

                // Speaking: serene concentric acoustic resonance ripples
                if (iSpeaking > 0.01) {
                    float sp1 = fract(iTime * 0.52);
                    float sp2 = fract(iTime * 0.52 + 0.5);
                    float dr1 = (nr - (1.12 + sp1 * 1.25)) * 16.0;
                    float dr2 = (nr - (1.12 + sp2 * 1.25)) * 16.0;
                    float ring1 = exp(-dr1 * dr1) * (1.0 - sp1) * smoothstep(0.0, 0.15, sp1);
                    float ring2 = exp(-dr2 * dr2) * (1.0 - sp2) * smoothstep(0.0, 0.15, sp2);
                    col += mix(iColPrimary, iColHighlight, 0.45) * (ring1 + ring2) * 0.42 * iSpeaking * (1.0 - iDismiss);
                }

                // Thinking: silky tapered orbital comet arc gliding around the sphere
                if (iThinking > 0.01) {
                    float dOrb = (nr - 1.32) * 20.0;
                    float radialBand = exp(-dOrb * dOrb);
                    float cometHead = mod(iTime * 2.4, 6.2831853) - 3.14159265;
                    float diff = mod(cometHead - angle + 6.2831853, 6.2831853);
                    float tail = exp(-diff * 2.2) * smoothstep(0.0, 0.12, diff + 0.08);
                    float dh = min(diff, 6.2831853 - diff) * 5.0;
                    float headGlow = exp(-dh * dh);
                    float3 cometCol = mix(iColSecondary, iColHighlight, headGlow * 0.8 + 0.2);
                    col += cometCol * radialBand * (tail * 0.72 + headGlow * 0.95) * iThinking * (1.0 - iDismiss);
                }

                // 4. 3D Liquid-Glass Orb Interior
                float aa = 2.2 / max(iOrbRadius, 1.0);
                float sphereMask = smoothstep(1.0 + aa, 1.0 - aa, orbDist);
                if (sphereMask > 0.001) {
                    float2 uv = (dVec / max(iOrbRadius, 1.0)) / effR;
                    float r2 = clamp(dot(uv, uv), 0.0, 1.0);
                    float z = sqrt(max(0.0, 1.0 - r2));

                    // Spherical refraction lens distortion
                    float2 p = uv / (0.58 + 0.42 * z);

                    // Thinking vortex gently twists the inner plasma
                    float twist = iThinking * (1.4 - r2) * 1.5;
                    p = rot2(p, twist + iTime * 0.22);

                    // Three overlapping Siri-like luminous silk plasma ribbons
                    float2 q1 = rot2(p, iTime * 0.42);
                    float w1 = sin(q1.x * 3.1 + sin(q1.y * 2.4 + iTime * 1.45) * 1.15);
                    float ribbon1 = smoothstep(-0.35, 0.95, w1);

                    float2 q2 = rot2(p, -iTime * 0.56 + 1.4);
                    float w2 = cos(q2.y * 2.9 + sin(q2.x * 2.7 - iTime * 1.75) * 1.25);
                    float ribbon2 = smoothstep(-0.25, 0.95, w2);

                    float2 q3 = rot2(p, iTime * 0.34 - 0.8);
                    float w3 = sin((q3.x + q3.y) * 2.6 + cos((q3.x - q3.y) * 2.1 + iTime * 2.1) * 0.9);
                    float ribbon3 = smoothstep(0.05, 0.98, w3);

                    // Rich deep liquid base so the luminous ribbons glow with true depth
                    float3 orbCol = mix(iColPrimary * 0.22, iColSecondary * 0.28, 0.5 + 0.5 * uv.y);
                    orbCol += iColPrimary * ribbon1 * (0.68 + 0.22 * iAudio);
                    orbCol += iColSecondary * ribbon2 * (0.62 + 0.25 * iAudio);
                    orbCol += iColHighlight * ribbon3 * (0.36 + 0.22 * iAudio);

                    // Luminous living heart core
                    float core = exp(-r2 * (2.6 - 0.55 * iAudio));
                    orbCol += mix(iColPrimary, iColHighlight, 0.65) * core * (0.52 + 0.35 * iAudio);

                    // 3D Fresnel glass rim illumination
                    float fresnel = pow(max(1.0 - z, 0.0001), 2.35);
                    float3 rimCol = mix(iColPrimary, iColHighlight, 0.5 + 0.5 * sin(angle * 2.0 + iTime * 1.5));
                    orbCol += rimCol * fresnel * (0.85 + 0.25 * iAudio);

                    // Top-left Liquid Glass specular catchlight
                    float2 specVec = uv - float2(-0.30, -0.34);
                    float spec = exp(-dot(specVec, specVec) * 9.5);
                    orbCol += float3(1.0, 1.0, 1.0) * spec * 0.42;

                    // Soft tone-mapping so bright peaks stay silky and never clip harshly
                    orbCol = orbCol / (1.0 + orbCol * 0.32);

                    col = mix(col, orbCol, sphereMask);
                    bgAlpha = max(bgAlpha, sphereMask);
                }

                // Final premultiplied RGBA output
                float finalAlpha = clamp(bgAlpha * (1.0 - iDismiss * 0.15), 0.0, 1.0);
                return half4(clamp(col, 0.0, 1.0) * finalAlpha, finalAlpha);
            }
        """.trimIndent()
    }
}
