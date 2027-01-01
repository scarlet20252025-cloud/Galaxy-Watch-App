package com.scarlet.watchagent.device

import android.content.Context
import android.os.PowerManager
import android.util.Log
import android.os.SystemClock

/**
 * Remembers the active Amap navigation so leaving Amap and coming back can
 * restore the navigation HUD.  High德 Watch sometimes resumes on its Settings
 * page (or home) without any visible back button; when that happens after the
 * user left a running navigation, this object automatically starts navigation
 * to the same destination again via AppControl (which also escapes Settings).
 *
 * In-memory only; cleared when the user ends navigation while Amap stays in
 * the foreground for a few seconds.
 */
object NavigationSession {
    private const val TAG = "NavigationSession"
    private const val MAX_ATTEMPTS = 2
    private const val RESTORE_MIN_INTERVAL_MS = 4_000L
    private const val ENDED_GRACE_MS = 2_500L

    @Volatile var active: Boolean = false; private set
    @Volatile var dest: String = ""; private set
    @Volatile var mode: String = "walk"; private set
    @Volatile var leftWhileNavigating: Boolean = false; private set
    @Volatile var restoring: Boolean = false; private set
    @Volatile var restoreAttempts: Int = 0; private set
    @Volatile var noHudSince: Long = 0L; private set
    @Volatile private var lastRestoreAt: Long = 0L
    @Volatile private var appContext: Context? = null
    private var wakeLock: PowerManager.WakeLock? = null

    fun start(context: Context, destination: String, walkOrRide: String) {
        if (destination.isBlank()) return
        appContext = context.applicationContext
        active = true
        dest = destination.trim()
        mode = walkOrRide.trim().ifBlank { "walk" }
        leftWhileNavigating = false
        restoring = false
        restoreAttempts = 0
        noHudSince = 0L
        acquireScreenWake()
        Log.i(TAG, "navigation session started dest='$dest' mode=$mode; screen kept on")
    }

    /** Keep the display awake while the navigation HUD/map is actually in front. */
    private fun acquireScreenWake() {
        val ctx = appContext ?: return
        synchronized(this) {
            if (wakeLock?.isHeld == true) return
            runCatching {
                val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
                val wl = pm.newWakeLock(
                    PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE,
                    "WatchAgent:navigation"
                )
                wl.setReferenceCounted(false)
                wl.acquire(6 * 60 * 60 * 1000L)
                wakeLock = wl
                Log.i(TAG, "navigation screen wake lock acquired")
            }.onFailure { Log.w(TAG, "navigation wake lock failed: ${it.message}") }
        }
    }

    private fun releaseScreenWake() {
        synchronized(this) {
            runCatching {
                val wl = wakeLock
                wakeLock = null
                if (wl != null && wl.isHeld) {
                    wl.release()
                    Log.i(TAG, "navigation screen wake lock released")
                }
            }.onFailure { Log.w(TAG, "navigation wake lock release failed: ${it.message}") }
        }
    }

    fun onHudVisible() {
        if (!active) return
        leftWhileNavigating = false
        restoring = false
        restoreAttempts = 0
        noHudSince = 0L
        acquireScreenWake()
    }

    /** Another app (or HOME/SysUI) came to the foreground: remember we left a live navigation. */
    fun onLeftAmap() {
        if (active && !restoring && !leftWhileNavigating) {
            leftWhileNavigating = true
            noHudSince = 0L
            releaseScreenWake()
            Log.i(TAG, "left Amap while navigating dest='$dest'; will restore on return")
        }
    }

    /** True when the service should auto-press Back on Amap's Settings page. */
    fun shouldAutoBackFromSettings(): Boolean = !active || restoreAttempts >= MAX_ATTEMPTS

    /**
     * Called while Amap is foreground but no navigation HUD node exists.
     * @param settingsPage true when About/Terms/Privacy rows are visible.
     */
    fun onReturnedNoHud(context: Context, settingsPage: Boolean) {
        if (!active || dest.isBlank()) return
        if (restoring) return
        val now = SystemClock.elapsedRealtime()
        if (!leftWhileNavigating) {
            if (!settingsPage) {
                if (AppControl.isBusy()) { noHudSince = 0L; return }
                if (noHudSince == 0L) {
                    noHudSince = now
                    return
                }
                if (now - noHudSince >= ENDED_GRACE_MS) {
                    Log.i(TAG, "Amap foreground without HUD for a while; treating navigation as ended")
                    clear()
                }
                return
            }
            // User opened Amap Settings while navigation was active: recover.
            leftWhileNavigating = true
        }
        if (restoreAttempts >= MAX_ATTEMPTS) return
        if (now - lastRestoreAt < RESTORE_MIN_INTERVAL_MS) return
        lastRestoreAt = now
        restoreAttempts += 1
        restoring = true
        leftWhileNavigating = false
        noHudSince = 0L
        appContext = context.applicationContext
        acquireScreenWake()
        Log.i(TAG, "Amap returned without navigation HUD (settings=$settingsPage); restoring '$dest' ($mode) attempt=$restoreAttempts")
        val started = AppControl.amapNavigate(dest, mode) { ok, msg ->
            restoring = false
            Log.i(TAG, "restore navigation finished ok=$ok msg=$msg")
            if (ok) {
                restoreAttempts = 0
                leftWhileNavigating = false
            }
        }
        if (!started) {
            restoring = false
            Log.w(TAG, "restore navigation could not start (another action is busy)")
        }
    }

    fun clear() {
        if (active || leftWhileNavigating) Log.i(TAG, "navigation session cleared")
        active = false
        dest = ""
        mode = "walk"
        leftWhileNavigating = false
        restoring = false
        restoreAttempts = 0
        noHudSince = 0L
        lastRestoreAt = 0L
        releaseScreenWake()
    }
}
