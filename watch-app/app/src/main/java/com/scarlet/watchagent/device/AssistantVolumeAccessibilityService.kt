package com.scarlet.watchagent.device

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.scarlet.watchagent.voice.AnnouncementManager

/**
 * Drives the system "AI assistant" volume slider on the watch.
 *
 * A third-party app cannot call AudioManager.setStreamVolume(STREAM_ASSISTANT, ...):
 * AudioService rejects it unless the caller holds the signature permission
 * MODIFY_AUDIO_ROUTING.  The system Settings app does hold it, so this service
 * opens Settings' volume list, clicks the "人工智能语音助手" row, then moves the
 * circular slider with accessibility scroll actions until STREAM_ASSISTANT
 * reaches the requested index.  It is only active when the user enables this
 * service in Settings > Accessibility.
 */
class AssistantVolumeAccessibilityService : AccessibilityService() {
    private val handler = Handler(Looper.getMainLooper())
    private var busy = false
    private var pendingTarget: Int? = null
    private var target = 0
    private var openedSettings = false
    private var scrollCount = 0
    private var noProgressCount = 0
    private var lastSeen = -1
    private var hudPolling = false
    @Volatile private var lastSettingsBackAt = 0L
    private val amapPkg = "com.autonavi.minimap.watch"
    private val hudPollRunnable = object : Runnable {
        override fun run() {
            if (!hudPolling) return
            runCatching { readNavigationHud() }.onFailure { Log.w(TAG, "hud read failed: ${it.message}") }
            handler.postDelayed(this, 900L)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        AssistantSystemVolume.attach(this)
        AppControl.attach(this)
        // Keep polling independently of AccessibilityEvent delivery: Amap's
        // navigation HUD often updates its TextViews without emitting a
        // content-changed event our service can rely on.
        startHudPolling()
        Log.i(TAG, "accessibility service connected; HUD polling started")
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        AssistantSystemVolume.detach(this)
        AppControl.detach(this)
        runCatching { PhoneLocationBridge.stopNow(applicationContext) }
        stopHudPolling()
        runCatching { NavigationAnnouncer.reset() }
        busy = false
        Log.i(TAG, "accessibility service destroyed")
        super.onDestroy()
    }

    override fun onInterrupt() {
        Log.w(TAG, "interrupted")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Volume automation is polling-driven (adjust()); events are only used to
        // know whether Amap Watch is in the foreground so PhoneLocationBridge can
        // feed the phone's location into the system network provider.
        val pkg = event?.packageName?.toString() ?: return
        runCatching {
            if (pkg == amapPkg || pkg == "com.samsung.android.watch.weather") {
                PhoneLocationBridge.onLocationAppForeground(applicationContext, pkg)
            } else if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
                PhoneLocationBridge.onOtherForeground(pkg)
            }
            if (pkg == amapPkg) {
                startHudPolling()
            } else if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
                val lower = pkg.lowercase()
                val isIme = lower.contains("inputmethod") || lower.contains("honeyboard") || lower.contains("gboard") || lower.contains("sogou")
                if (!isIme) {
                    NavigationSession.onLeftAmap()
                    NavigationAnnouncer.reset()
                }
            }
        }.onFailure { Log.w(TAG, "foreground event hook failed: ${it.message}") }
    }

    private fun startHudPolling() {
        if (hudPolling) return
        hudPolling = true
        handler.postDelayed(hudPollRunnable, 300L)
    }

    private fun stopHudPolling() {
        hudPolling = false
        handler.removeCallbacks(hudPollRunnable)
    }

    private fun isTransientPackage(pkg: String): Boolean {
        val lower = pkg.lowercase()
        return lower.contains("inputmethod") || lower.contains("honeyboard") || lower.contains("gboard") ||
            lower.contains("sogou") || lower.contains("permissioncontroller") || lower == "android"
    }

    private fun readNavigationHud() {
        val root = rootInActiveWindow ?: return
        val pkg = root.packageName?.toString() ?: return
        if (pkg != amapPkg) {
            // Home/watch-face (SysUI) really is "left Amap": mark it so the
            // wake lock is released and the next Amap open restores navigation.
            // Only keyboard/permission/system sheets are transient.
            if (!isTransientPackage(pkg)) {
                NavigationSession.onLeftAmap()
                NavigationAnnouncer.reset()
            }
            return
        }
        fun nodeText(id: String): String? {
            val list = root.findAccessibilityNodeInfosByViewId("$amapPkg:id/$id") ?: return null
            return list.firstOrNull { !it.text.isNullOrBlank() }?.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        }
        // Map view navigation shows mapModeTitle; HUD view shows hudModeDetail
        // (older builds used hudModeTitle). hudModeFirstDes/SecondDes are the
        // remaining distance/ETA, not turn instructions, so they are not read.
        val title = nodeText("hudModeDetail") ?: nodeText("mapModeTitle") ?: nodeText("hudModeTitle")
        if (title == null) {
            NavigationAnnouncer.reset()
            val settings = nodeText("btnAbout") != null || nodeText("btnService") != null || nodeText("btnPrivacy") != null
            NavigationSession.onReturnedNoHud(applicationContext, settings)
            if (settings && !AppControl.isBusy() && NavigationSession.shouldAutoBackFromSettings()) {
                val now = android.os.SystemClock.elapsedRealtime()
                if (now - lastSettingsBackAt > 2200L) {
                    lastSettingsBackAt = now
                    Log.i(TAG, "amap stuck on Settings page (no recoverable navigation); pressing back")
                    runCatching { performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK) }
                }
            }
            return
        }
        NavigationSession.onHudVisible()
        NavigationAnnouncer.onHud(applicationContext, title, null)
    }

    /** Called on the main thread. Returns false when another request is running. */
    fun adjust(targetIndex: Int): Boolean {
        if (busy) {
            pendingTarget = targetIndex
            Log.i(TAG, "adjust queued target=$targetIndex (busy with $target)")
            return true
        }
        begin(targetIndex)
        return true
    }

    private fun audioManager(): AudioManager? = getSystemService(AudioManager::class.java)

    private fun currentVolume(): Int {
        val am = audioManager() ?: return -1
        return runCatching { am.getStreamVolume(STREAM_ASSISTANT) }.getOrDefault(-1)
    }

    private fun begin(index: Int) {
        busy = true
        target = index.coerceIn(0, 15)
        openedSettings = false
        scrollCount = 0
        noProgressCount = 0
        lastSeen = -1
        val now = currentVolume()
        if (now == target) {
            Log.i(TAG, "adjust target=$target already at $now")
            complete(true, "already-at-target")
            return
        }
        Log.i(TAG, "adjust start current=$now target=$target")
        openedSettings = true
        val intent = Intent(SHOW_VOLUME_LIST)
            .setPackage(SETTINGS_PKG)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val ok = runCatching { startActivity(intent) }.isSuccess
        Log.i(TAG, "open volume list ok=$ok")
        handler.postDelayed({ pollRow(0) }, if (ok) 500L else 200L)
    }

    private fun pollRow(attempt: Int) {
        if (!busy) return
        val root = rootInActiveWindow
        val row = findByText(root, ASSISTANT_LABEL)
        if (row != null) {
            val clickable = clickableAncestor(row)
            val clicked = clickable?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
            Log.i(TAG, "assistant row found at attempt=$attempt clickable=$clicked")
            if (clicked) {
                handler.postDelayed({ waitSlider(0) }, 500L)
                return
            }
        }
        // Scroll the list down a bit after a few failed scans; the assistant row
        // is the last entry and may be outside the viewport.
        if (attempt > 0 && attempt % 4 == 0 && scrollCount < 4) {
            scrollCount++
            val scrolled = scrollList(root)
            Log.i(TAG, "volume list scroll #$scrollCount ok=$scrolled")
        }
        if (attempt >= 30) {
            Log.w(TAG, "assistant volume row not found; aborting")
            complete(false, "row-not-found")
            return
        }
        handler.postDelayed({ pollRow(attempt + 1) }, 200L)
    }

    private fun waitSlider(attempt: Int) {
        if (!busy) return
        val root = rootInActiveWindow
        val slider = findSlider(root)
        if (slider != null) {
            Log.i(TAG, "volume slider found at attempt=$attempt current=${currentVolume()}")
            adjustLoop(0)
            return
        }
        if (attempt >= 25) {
            Log.w(TAG, "volume slider not found; aborting")
            complete(false, "slider-not-found")
            return
        }
        handler.postDelayed({ waitSlider(attempt + 1) }, 200L)
    }

    private fun adjustLoop(step: Int) {
        if (!busy) return
        val current = currentVolume()
        if (current == target) {
            Log.i(TAG, "system assistant volume reached target=$target after steps=$step")
            complete(true, "reached")
            return
        }
        if (current < 0 || step >= 40) {
            Log.w(TAG, "volume adjust stopped current=$current target=$target steps=$step")
            complete(current >= 0 && current == target, "stopped")
            return
        }
        val slider = findSlider(rootInActiveWindow)
        if (slider == null) {
            handler.postDelayed({ adjustLoop(step + 1) }, 150L)
            return
        }
        val action = if (target > current) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        } else {
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        }
        val ok = slider.performAction(action)
        if (step == 0 || step % 5 == 0 || !ok) {
            Log.i(TAG, "slider action=$action from=$current target=$target step=$step ok=$ok")
        }
        if (current == lastSeen) {
            noProgressCount++
        } else {
            lastSeen = current
            noProgressCount = 0
        }
        if (!ok || noProgressCount >= 6) {
            Log.w(TAG, "slider not responding; current=$current target=$target")
            complete(false, "slider-stuck")
            return
        }
        handler.postDelayed({ adjustLoop(step + 1) }, 120L)
    }

    private fun complete(success: Boolean, reason: String) {
        Log.i(TAG, "adjust complete success=$success reason=$reason target=$target current=${currentVolume()} opened=$openedSettings")
        if (openedSettings) {
            backOut(3)
        } else {
            finishAndContinue()
        }
    }

    private fun backOut(remaining: Int) {
        val root = rootInActiveWindow
        val pkg = root?.packageName?.toString()
        if (remaining > 0 && pkg == SETTINGS_PKG) {
            performGlobalAction(GLOBAL_ACTION_BACK)
            handler.postDelayed({ backOut(remaining - 1) }, 280L)
            return
        }
        finishAndContinue()
    }

    private fun finishAndContinue() {
        val next = pendingTarget
        pendingTarget = null
        busy = false
        if (next != null) {
            handler.postDelayed({ begin(next) }, 200L)
        }
    }

    private fun findByText(root: AccessibilityNodeInfo?, text: String): AccessibilityNodeInfo? {
        if (root == null) return null
        val matches = runCatching { root.findAccessibilityNodeInfosByText(text) }.getOrNull()
        if (!matches.isNullOrEmpty()) {
            return matches.firstOrNull { !it.text.isNullOrEmpty() } ?: matches.first()
        }
        return null
    }

    private fun clickableAncestor(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        var cur = node
        var depth = 0
        while (cur != null && depth < 8) {
            if (cur.isClickable) return cur
            cur = cur.parent
            depth++
        }
        return node
    }

    private fun findSlider(root: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (root == null) return null
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < 600) {
            val node = queue.removeFirst()
            visited++
            val cls = node.className?.toString() ?: ""
            val res = node.viewIdResourceName ?: ""
            if (cls.contains("SeekBar") || res.endsWith("circleSlider")) {
                return node
            }
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                queue.add(child)
            }
        }
        return null
    }

    private fun scrollList(root: AccessibilityNodeInfo?): Boolean {
        val scrollable = findScrollable(root)
        if (scrollable != null) {
            val moved = scrollable.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
            if (moved) return true
        }
        val path = Path().apply {
            moveTo(240f, 430f)
            lineTo(240f, 140f)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 280L))
            .build()
        return runCatching { dispatchGesture(gesture, null, null) }.getOrDefault(false)
    }

    private fun findScrollable(root: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (root == null) return null
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < 400) {
            val node = queue.removeFirst()
            visited++
            if (node.isScrollable) return node
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                queue.add(child)
            }
        }
        return null
    }

    companion object {
        private const val TAG = "AssistantVolumeA11y"
        private const val STREAM_ASSISTANT = 11
        private const val SETTINGS_PKG = "com.google.android.apps.wearable.settings"
        private const val SHOW_VOLUME_LIST =
            "com.samsung.android.clockwork.settings.action.SHOW_VOLUME_LIST"
        private const val ASSISTANT_LABEL = "人工智能语音助手"
    }
}

/** Process-wide bridge between DeviceController and the accessibility service. */
object AssistantSystemVolume {
    private const val TAG = "AssistantSystemVolume"
    @Volatile private var service: AssistantVolumeAccessibilityService? = null

    fun isConnected(): Boolean = service != null

    internal fun attach(svc: AssistantVolumeAccessibilityService) {
        service = svc
    }

    internal fun detach(svc: AssistantVolumeAccessibilityService) {
        if (service === svc) service = null
    }

    /** Returns true when the request was handed to the accessibility service. */
    fun request(targetIndex: Int): Boolean {
        val svc = service ?: return false
        Log.i(TAG, "request system assistant volume -> $targetIndex")
        return svc.adjust(targetIndex)
    }
}
