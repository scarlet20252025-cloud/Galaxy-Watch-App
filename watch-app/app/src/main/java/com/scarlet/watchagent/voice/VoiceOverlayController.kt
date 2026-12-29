package com.scarlet.watchagent.voice

import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator

/**
 * Always-on-top circular assistant orb using WindowManager overlay
 * (TYPE_APPLICATION_OVERLAY, requires SYSTEM_ALERT_WINDOW app-op).
 * When the overlay permission is not granted, AgentApp shows the same
 * VoiceOrbView in-process instead (only visible while the app is visible).
 */
object VoiceOverlayController {
    private const val TAG = "VoiceOverlay"
    private val main = Handler(Looper.getMainLooper())
    private var appContext: Context? = null
    private var wm: WindowManager? = null
    private var orbView: VoiceOrbView? = null
    private var wakeLock: PowerManager.WakeLock? = null
    @Volatile private var currentPhase: VoicePhase = VoicePhase.IDLE
    @Volatile var systemOverlayShowing: Boolean = false
        private set

    fun ensure(context: Context) {
        if (appContext == null) appContext = context.applicationContext
    }

    fun onVoiceState(state: VoiceUiState) {
        main.post { handle(state) }
    }

    private fun handle(state: VoiceUiState) {
        val ctx = appContext ?: return
        if (state.conversation || state.phone) {
            // Conversation voice input is an inline composer module and phone mode
            // owns its own full-screen call UI; neither shows the assistant orb.
            // Hide any leftover assistant overlay.
            currentPhase = VoicePhase.IDLE
            if (orbView != null) hideAnimated()
            return
        }
        currentPhase = state.phase
        if (!Settings.canDrawOverlays(ctx)) {
            // In-app Compose orb fallback will handle it while app is visible.
            return
        }
        if (state.phase == VoicePhase.IDLE) {
            hideAnimated()
        } else {
            showOrUpdate(ctx, state)
        }
    }

    private fun showOrUpdate(ctx: Context, state: VoiceUiState) {
        val existing = orbView
        if (existing == null) {
            val manager = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            wm = manager
            val view = VoiceOrbView(ctx).apply {
                setOnCancelListener { VoiceRuntime.cancel() }
                setOnFinishInputListener { VoiceRuntime.finishInput() }
            }
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                    WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                PixelFormat.TRANSLUCENT,
            )
            lp.gravity = Gravity.CENTER
            view.alpha = 0f
            // Wake the display if the watch was asleep; the overlay is otherwise
            // invisible until the user touches the watch.
            try {
                @Suppress("DEPRECATION")
                val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
                wakeLock?.let { if (it.isHeld) it.release() }
                wakeLock = pm.newWakeLock(
                    PowerManager.SCREEN_BRIGHT_WAKE_LOCK or
                        PowerManager.ACQUIRE_CAUSES_WAKEUP or
                        PowerManager.ON_AFTER_RELEASE,
                    "watchagent:voice-orb",
                ).apply {
                    setReferenceCounted(false)
                    acquire(30_000L)
                }
            } catch (t: Throwable) {
                Log.w(TAG, "wake lock failed: ${t.message}")
            }
            try {
                manager.addView(view, lp)
                view.animate().cancel()
                view.animate()
                    .alpha(1f)
                    .setDuration(220)
                    .setInterpolator(DecelerateInterpolator(2.2f))
                    .start()
                orbView = view
                systemOverlayShowing = true
                Log.i(TAG, "system overlay shown")
            } catch (t: Throwable) {
                Log.w(TAG, "overlay add failed: ${t.message}")
                return
            }
        } else {
            existing.cancelDismiss()
            existing.animate().cancel()
            existing.alpha = 1f
        }
        orbView?.setState(state)
    }

    private fun hideAnimated() {
        val view = orbView ?: return
        view.startDismiss()
        view.animate().cancel()
        view.animate()
            .alpha(0f)
            .setDuration(280)
            .setInterpolator(AccelerateInterpolator(1.6f))
            .withEndAction {
                main.postDelayed({
                    if (currentPhase == VoicePhase.IDLE) removeOverlay()
                }, 20)
            }
            .start()
    }

    private fun removeOverlay() {
        val view = orbView ?: return
        try {
            wm?.removeView(view)
        } catch (_: Throwable) {
        }
        orbView = null
        systemOverlayShowing = false
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Throwable) {
        }
        Log.i(TAG, "system overlay removed")
    }
}
