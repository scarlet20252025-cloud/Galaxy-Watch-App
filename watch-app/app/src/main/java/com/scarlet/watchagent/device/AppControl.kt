package com.scarlet.watchagent.device

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Direct/semantic control for the third-party watch apps NetEase Cloud Music
 * and Amap Watch.
 *
 * - NetEase exposes an exported orpheus:// deep link; we open its search page
 *   via that intent, set the search text through AccessibilityNodeInfo, submit
 *   with ACTION_IME_ENTER and click the first result row (id a2c).
 * - Amap Watch has no exported deep links/services (only the launcher Activity),
 *   so we drive its own view tree through accessibility node actions:
 *   searchInput ACTION_SET_TEXT -> IME_ENTER -> poiName row -> foot/ride ETA
 *   -> first route plan -> first-run agreement (if any) -> navigation HUD.
 *
 * No coordinate taps, no raw input events, no Google Play services/location.
 * The flow is a bounded state machine (single command at a time) with short
 * polling only while an action is running.
 */
object AppControl {
    private const val TAG = "AppControl"
    @Volatile private var controller: ThirdPartyAppController? = null

    fun isConnected(): Boolean = controller != null

    fun isBusy(): Boolean = controller?.isBusy() == true

    internal fun attach(svc: AssistantVolumeAccessibilityService) {
        controller = ThirdPartyAppController(svc)
        Log.i(TAG, "third-party app control attached")
    }

    internal fun detach(svc: AssistantVolumeAccessibilityService) {
        controller?.cancelAll()
        controller = null
        Log.i(TAG, "third-party app control detached")
    }

    /** mode: walk (default) or ride. Callback is invoked on the main thread. */
    fun amapNavigate(destination: String, mode: String = "walk", callback: ((Boolean, String) -> Unit)? = null): Boolean {
        val c = controller
        if (c == null) {
            callback?.invoke(false, "小腕的辅助功能没开启，没法控制高德地图")
            return false
        }
        return c.amapNavigate(destination, mode, callback)
    }

    /** Search Amap for up to 5 POI names near the current (phone-shared) location without navigating. */
    fun amapSearchOptions(query: String, mode: String = "walk", callback: ((Boolean, String, List<String>) -> Unit)? = null): Boolean {
        val c = controller
        if (c == null) {
            callback?.invoke(false, "小腕的辅助功能没开启，没法控制高德地图", emptyList())
            return false
        }
        return c.amapSearchOptions(query, mode, callback)
    }

    fun neteasePlay(query: String, callback: ((Boolean, String) -> Unit)? = null): Boolean {
        val c = controller
        if (c == null) {
            callback?.invoke(false, "小腕的辅助功能没开启，没法控制网易云音乐")
            return false
        }
        return c.neteasePlay(query, callback)
    }
}

internal class ThirdPartyAppController(private val svc: AccessibilityService) {
    companion object {
        private const val TAG = "AppControl"
        private const val PKG_AMAP = "com.autonavi.minimap.watch"
        private const val PKG_MUSIC = "com.netease.cloudmusic.watch"
        private const val AMAP_ACTIVITY = "com.amap.bundle.main.MainActivity"
        private const val MUSIC_SEARCH_URI = "orpheus://nm/search"
        private const val POLL_MS = 280L
        private const val AMAP_RESULT_TIMEOUT_MS = 22_000L
        private const val NET_RESULT_TIMEOUT_MS = 9_000L
    }

    private val handler = Handler(Looper.getMainLooper())
    private var busy = false
    private var currentMode = ""
    private var searchCb: ((Boolean, String, List<String>) -> Unit)? = null
    private var searchCollectPending = false

    fun isBusy(): Boolean = busy

    private fun amapOnSettingsPage(r: AccessibilityNodeInfo?): Boolean {
        return byId(r, PKG_AMAP, "btnAbout") != null || byId(r, PKG_AMAP, "btnService") != null || byId(r, PKG_AMAP, "btnPrivacy") != null
    }

    fun cancelAll() {
        handler.removeCallbacksAndMessages(null)
        busy = false
        currentMode = ""
        searchCb = null
        searchCollectPending = false
    }

    // ------------------------------------------------------------ public entry

    fun amapNavigate(destRaw: String, modeRaw: String, cb: ((Boolean, String) -> Unit)?): Boolean {
        val dest = destRaw.trim()
        if (dest.isEmpty()) { cb?.invoke(false, "要导航去哪里呀？"); return false }
        val m = modeRaw.trim().lowercase()
        val mode: String
        if (m == "ride" || m == "bike" || m == "cycling" || m == "骑行" || m == "骑车" || m == "自行车") {
            mode = "ride"
        } else {
            mode = "walk"
        }
        if (busy) { cb?.invoke(false, "上一个操作还没完成，稍等一下呀"); return false }
        busy = true; currentMode = "amap"
        finishCb = cb
        Log.i(TAG, "amapNavigate start dest=$dest mode=$mode")
        launchAmap()
        handler.postDelayed({ ensureAmapHome(0, dest, mode) }, 1100L)
        return true
    }

    fun amapSearchOptions(queryRaw: String, modeRaw: String, cb: ((Boolean, String, List<String>) -> Unit)?): Boolean {
        val query = queryRaw.trim()
        if (query.isEmpty()) { cb?.invoke(false, "要找附近什么呀？", emptyList()); return false }
        if (busy) { cb?.invoke(false, "上一个操作还没完成，稍等一下呀", emptyList()); return false }
        busy = true; currentMode = "amap_search"
        searchCb = cb
        searchCollectPending = false
        Log.i(TAG, "amapSearchOptions start query=$query")
        launchAmap()
        handler.postDelayed({ ensureAmapSearchHome(0, query) }, 1100L)
        return true
    }

    private fun finishSearch(ok: Boolean, msg: String, names: List<String>) {
        val cb = searchCb
        searchCb = null
        searchCollectPending = false
        busy = false
        currentMode = ""
        Log.i(TAG, "finishSearch ok=$ok msg=$msg names=${names.size}")
        cb?.invoke(ok, msg, names)
    }

    private fun collectPoiNames(root: AccessibilityNodeInfo?): List<String> {
        if (root == null) return emptyList()
        val list = runCatching { root.findAccessibilityNodeInfosByViewId("$PKG_AMAP:id/poiName") }.getOrNull() ?: return emptyList()
        return list.mapNotNull { it.text?.toString()?.trim()?.takeIf { t -> t.isNotEmpty() } }.distinct().take(6)
    }

    private fun ensureAmapSearchHome(attempt: Int, query: String) {
        if (!busy || currentMode != "amap_search") return
        val r = root()
        if (r == null || r.packageName?.toString() != PKG_AMAP) {
            if (attempt >= 4) { finishSearch(false, "高德地图没回到首页，暂时没法控制", emptyList()); return }
            Log.i(TAG, "amap not foreground (attempt=$attempt), relaunching")
            launchAmap()
            handler.postDelayed({ ensureAmapSearchHome(attempt + 1, query) }, 900L); return
        }
        if (byId(r, PKG_AMAP, "searchInput") != null) { beginAmapSearchOptions(query); return }
        if (amapOnSettingsPage(r)) {
            Log.i(TAG, "amap on Settings page, pressing back")
            runCatching { svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK) }
            handler.postDelayed({ ensureAmapSearchHome(attempt + 1, query) }, 550L); return
        }
        val close = byId(r, PKG_AMAP, "closeBtn")
        if (close != null) {
            click(close)
            handler.postDelayed({ ensureAmapSearchHome(attempt, query) }, 700L); return
        }
        val pos = byId(r, PKG_AMAP, "btnPositive")
        if (pos != null) { click(pos); handler.postDelayed({ ensureAmapSearchHome(attempt, query) }, 600L); return }
        if (attempt >= 8) { finishSearch(false, "高德地图没回到首页，暂时没法控制", emptyList()); return }
        runCatching { svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK) }
        handler.postDelayed({ ensureAmapSearchHome(attempt + 1, query) }, 520L)
    }

    private fun beginAmapSearchOptions(query: String) {
        if (!busy || currentMode != "amap_search") return
        val edit = byId(root(), PKG_AMAP, "searchInput")
        if (edit == null) { finishSearch(false, "没找到高德搜索框", emptyList()); return }
        click(edit)
        handler.postDelayed({
            if (!busy || currentMode != "amap_search") return@postDelayed
            val edit2 = byId(root(), PKG_AMAP, "searchInput") ?: run {
                finishSearch(false, "没找到高德搜索框", emptyList()); return@postDelayed
            }
            if (!setText(edit2, query)) { finishSearch(false, "高德搜索框写入失败", emptyList()); return@postDelayed }
            handler.postDelayed({
                if (!busy || currentMode != "amap_search") return@postDelayed
                imeEnter(byId(root(), PKG_AMAP, "searchInput"))
                waitAmapSearchOptions(System.currentTimeMillis() + AMAP_RESULT_TIMEOUT_MS, query, 0)
            }, 320L)
        }, 420L)
    }

    private fun waitAmapSearchOptions(deadline: Long, query: String, ticks: Int) {
        if (!busy || currentMode != "amap_search" || searchCollectPending) return
        val r = root()
        val names = collectPoiNames(r)
        if (names.isNotEmpty()) {
            // Let the list settle for ~0.9s so all visible rows are collected.
            searchCollectPending = true
            Log.i(TAG, "amap search candidates ticks=$ticks first=${names.size}: ${names.take(3)}")
            handler.postDelayed({
                searchCollectPending = false
                if (!busy || currentMode != "amap_search") return@postDelayed
                val finalNames = collectPoiNames(root()).ifEmpty { names }
                finishSearch(true, "找到${finalNames.size}个地点", finalNames.take(5))
            }, 900L)
            return
        }
        val empty = byId(r, PKG_AMAP, "tv_empty") ?: byText(r, "暂无信息")
        if (empty != null && ticks >= 18) {
            finishSearch(false, "没搜到“$query”，换个说法再试试呀。", emptyList())
            return
        }
        if (System.currentTimeMillis() >= deadline) {
            finishSearch(false, "高德搜索暂时没响应，可能是搜索服务忙，稍后再试一次呀。", emptyList())
            return
        }
        handler.postDelayed({ waitAmapSearchOptions(deadline, query, ticks + 1) }, POLL_MS)
    }

    fun neteasePlay(queryRaw: String, cb: ((Boolean, String) -> Unit)?): Boolean {
        val query = queryRaw.trim()
        if (query.isEmpty()) { cb?.invoke(false, "要听哪首歌呀？"); return false }
        if (busy) { cb?.invoke(false, "上一个操作还没完成，稍等一下呀"); return false }
        busy = true; currentMode = "music"
        finishCb = cb
        Log.i(TAG, "neteasePlay start query=$query")
        launchMusicSearch()
        handler.postDelayed({ waitMusicSearchField(0, query) }, 900L)
        return true
    }

    private var finishCb: ((Boolean, String) -> Unit)? = null

    private fun finish(ok: Boolean, msg: String) {
        val cb = finishCb
        finishCb = null
        busy = false
        currentMode = ""
        Log.i(TAG, "finish ok=$ok msg=$msg")
        cb?.invoke(ok, msg)
    }

    // ------------------------------------------------------------ helpers

    private fun root(): AccessibilityNodeInfo? = runCatching { svc.rootInActiveWindow }.getOrNull()

    private fun byId(root: AccessibilityNodeInfo?, pkg: String, id: String): AccessibilityNodeInfo? {
        if (root == null) return null
        val full = if (id.contains(":")) id else "$pkg:id/$id"
        val list = runCatching { root.findAccessibilityNodeInfosByViewId(full) }.getOrNull()
        return list?.firstOrNull()
    }

    private fun byText(root: AccessibilityNodeInfo?, contains: String): AccessibilityNodeInfo? {
        if (root == null) return null
        val list = runCatching { root.findAccessibilityNodeInfosByText(contains) }.getOrNull()
        return list?.firstOrNull { !it.text.isNullOrEmpty() } ?: list?.firstOrNull()
    }

    private fun clickable(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        var cur = node
        var depth = 0
        while (cur != null && depth < 9) {
            if (cur.isClickable) return cur
            cur = runCatching { cur.parent }.getOrNull()
            depth++
        }
        return null
    }

    private fun click(node: AccessibilityNodeInfo?): Boolean {
        if (node == null) return false
        val target = if (node.isClickable) node else clickable(node)
        val acted = runCatching { target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) ?: false }.getOrDefault(false)
        if (!acted) runCatching { node.performAction(AccessibilityNodeInfo.ACTION_CLICK) }
        Log.i(TAG, "click id=${(target ?: node).viewIdResourceName} text=${(target ?: node).text} ok=$acted")
        return acted
    }

    private fun setText(node: AccessibilityNodeInfo, text: String): Boolean {
        runCatching { node.performAction(AccessibilityNodeInfo.ACTION_FOCUS) }
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        val ok = runCatching { node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) }.getOrDefault(false)
        Log.i(TAG, "setText len=${text.length} ok=$ok")
        return ok
    }

    private fun imeEnter(node: AccessibilityNodeInfo?): Boolean {
        if (node == null) return false
        val ok = runCatching {
            node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        }.getOrDefault(false)
        Log.i(TAG, "imeEnter ok=$ok")
        return ok
    }

    private fun nodesBy(pkg: String, id: String): List<AccessibilityNodeInfo> {
        val r = root() ?: return emptyList()
        return runCatching { r.findAccessibilityNodeInfosByViewId("$pkg:id/$id") }.getOrNull() ?: emptyList()
    }

    private fun collectText(node: AccessibilityNodeInfo?, depth: Int = 0, out: MutableList<String> = mutableListOf()): List<String> {
        if (node == null || depth > 6) return out
        val t = node.text?.toString()?.trim().orEmpty()
        if (t.isNotEmpty()) out.add(t)
        for (i in 0 until node.childCount) collectText(node.getChild(i), depth + 1, out)
        return out
    }

    private fun launchAmap() {
        runCatching {
            val i = Intent().setClassName(PKG_AMAP, AMAP_ACTIVITY)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            svc.startActivity(i)
        }.onFailure { Log.w(TAG, "launch amap failed: ${it.message}") }
    }

    private fun launchMusicSearch() {
        runCatching {
            val i = Intent(Intent.ACTION_VIEW, Uri.parse(MUSIC_SEARCH_URI))
                .setPackage(PKG_MUSIC)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            svc.startActivity(i)
        }.onFailure { Log.w(TAG, "launch music search failed: ${it.message}") }
    }

    // ------------------------------------------------------------ AMAP flow

    private fun ensureAmapHome(attempt: Int, dest: String, mode: String) {
        if (!busy || currentMode != "amap") return
        val r = root()
        if (r == null || r.packageName?.toString() != PKG_AMAP) {
            if (attempt >= 4) { finish(false, "高德地图没回到首页，暂时没法控制"); return }
            Log.i(TAG, "amap not foreground (attempt=$attempt), relaunching")
            launchAmap()
            handler.postDelayed({ ensureAmapHome(attempt + 1, dest, mode) }, 900L); return
        }
        if (byId(r, PKG_AMAP, "searchInput") != null) { beginAmapSearch(dest, mode); return }
        // The Settings page (About / Terms / Privacy) has no visible back button;
        // press system back so the state machine never gets trapped there.
        if (amapOnSettingsPage(r)) {
            Log.i(TAG, "amap on Settings page, pressing back")
            runCatching { svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK) }
            handler.postDelayed({ ensureAmapHome(attempt + 1, dest, mode) }, 550L); return
        }
        // A navigation HUD has an explicit close button; leave it first.
        val close = byId(r, PKG_AMAP, "closeBtn")
        if (close != null) {
            click(close)
            handler.postDelayed({ ensureAmapHome(attempt, dest, mode) }, 700L); return
        }
        // A first-run agreement / confirm dialog should not block leaving.
        val pos = byId(r, PKG_AMAP, "btnPositive")
        if (pos != null) { click(pos); handler.postDelayed({ ensureAmapHome(attempt, dest, mode) }, 600L); return }
        if (attempt >= 8) { finish(false, "高德地图没回到首页，暂时没法控制"); return }
        runCatching { svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK) }
        handler.postDelayed({ ensureAmapHome(attempt + 1, dest, mode) }, 520L)
    }

    private fun beginAmapSearch(dest: String, mode: String) {
        if (!busy || currentMode != "amap") return
        val edit = byId(root(), PKG_AMAP, "searchInput")
        if (edit == null) { finish(false, "没找到高德搜索框"); return }
        click(edit)
        handler.postDelayed({
            if (!busy || currentMode != "amap") return@postDelayed
            val edit2 = byId(root(), PKG_AMAP, "searchInput") ?: run {
                finish(false, "没找到高德搜索框"); return@postDelayed
            }
            val ok = setText(edit2, dest)
            if (!ok) { finish(false, "高德搜索框写入失败"); return@postDelayed }
            handler.postDelayed({
                if (!busy || currentMode != "amap") return@postDelayed
                val edit3 = byId(root(), PKG_AMAP, "searchInput")
                imeEnter(edit3)
                waitAmapResults(System.currentTimeMillis() + AMAP_RESULT_TIMEOUT_MS, dest, mode, 0)
            }, 320L)
        }, 420L)
    }

    private fun waitAmapResults(deadline: Long, dest: String, mode: String, ticks: Int) {
        if (!busy || currentMode != "amap") return
        val r = root()
        val poi = byId(r, PKG_AMAP, "poiName")
        if (poi != null) {
            val row = clickable(poi)
            Log.i(TAG, "amap results found ticks=$ticks row=${row != null}")
            if (!click(poi)) { finish(false, "高德搜索结果点不开"); return }
            handler.postDelayed({ waitAmapRoute(dest, mode, System.currentTimeMillis() + 9000L, 0) }, 900L)
            return
        }
        val empty = byId(r, PKG_AMAP, "tv_empty") ?: byText(r, "暂无信息")
        // Give PhoneLocationBridge time to deliver the phone location while
        // Amap is waiting; only treat the empty view as final after ~5 s.
        if (empty != null && ticks >= 18) {
            finish(false, "高德没拿到定位或没搜到“$dest”，请确认定位已开启并在有信号的地方再试")
            return
        }
        if (System.currentTimeMillis() >= deadline) {
            finish(false, "等不到高德搜索结果，可能定位失败或网络不通")
            return
        }
        handler.postDelayed({ waitAmapResults(deadline, dest, mode, ticks + 1) }, POLL_MS)
    }

    private fun waitAmapRoute(dest: String, mode: String, deadline: Long, ticks: Int) {
        if (!busy || currentMode != "amap") return
        val r = root()
        val id = if (mode == "ride") "rideNaviEtaBg" else "footNaviEtaBg"
        val eta = byId(r, PKG_AMAP, id)
        if (eta != null) {
            Log.i(TAG, "amap route page mode=$mode")
            if (!click(eta)) { finish(false, "高德路线方式点不开"); return }
            handler.postDelayed({ waitAmapPlan(dest, dest, mode, System.currentTimeMillis() + 9000L, false, 0) }, 900L)
            return
        }
        // Some plans jump straight into HUD after choosing mode; handle that too.
        if (amapNavigationStarted(r)) {
            finishAmapNaviInMapMode(dest, mode, 0); return
        }
        if (System.currentTimeMillis() >= deadline) { finish(false, "高德没有打开路线方案页"); return }
        handler.postDelayed({ waitAmapRoute(dest, mode, deadline, ticks + 1) }, POLL_MS)
    }

    private fun waitAmapPlan(dest: String, unused: String, mode: String, deadline: Long, agreed: Boolean, ticks: Int) {
        if (!busy || currentMode != "amap") return
        val r = root()
        if (amapNavigationStarted(r)) {
            finishAmapNaviInMapMode(dest, mode, 0); return
        }
        val pos = byId(r, PKG_AMAP, "btnPositive")
        if (pos != null && !agreed) {
            Log.i(TAG, "amap first-run dialog: agree")
            click(pos)
            handler.postDelayed({ waitAmapPlan(dest, unused, mode, System.currentTimeMillis() + 7000L, true, 0) }, 650L)
            return
        }
        if (!agreed) {
            val plan = byId(r, PKG_AMAP, "routeType")
            if (plan != null) {
                Log.i(TAG, "amap plan page: click first plan")
                if (!click(plan)) {
                    val cost = byId(r, PKG_AMAP, "routeCost")
                    if (!click(cost)) { finish(false, "高德路线方案点不开"); return }
                }
                handler.postDelayed({ waitAmapPlan(dest, unused, mode, System.currentTimeMillis() + 7000L, false, 0) }, 850L)
                return
            }
        }
        if (System.currentTimeMillis() >= deadline) { finish(false, "高德没有开始导航（可能卡在路线页）"); return }
        handler.postDelayed({ waitAmapPlan(dest, unused, mode, deadline, agreed, ticks + 1) }, POLL_MS)
    }

    private fun amapNavigationStarted(r: Any?): Boolean {
        val root = r as? android.view.accessibility.AccessibilityNodeInfo ?: return false
        return byId(root, PKG_AMAP, "hudModeTitle") != null ||
            byId(root, PKG_AMAP, "hudModeDetail") != null ||
            byId(root, PKG_AMAP, "closeBtn") != null ||
            byId(root, PKG_AMAP, "mapModeTitle") != null ||
            byId(root, PKG_AMAP, "mapModeBtn") != null ||
            byId(root, PKG_AMAP, "switchModeBtn") != null
    }

    /**
     * Amap Watch opens navigation in its text-HUD view where switchModeBtn is
     * visible.  Tap it once so the route map view (mapModeView/mapView) is shown
     * by default; the user can still tap mapModeBtn to switch back to the HUD.
     */
    private fun finishAmapNaviInMapMode(dest: String, mode: String, attempt: Int) {
        if (!busy || currentMode != "amap") return
        val r = root()
        val switch = byId(r, PKG_AMAP, "switchModeBtn")
        if (switch != null && attempt < 2) {
            Log.i(TAG, "amap nav started in HUD mode: switching to route map view")
            click(switch)
            handler.postDelayed({ finishAmapNaviInMapMode(dest, mode, attempt + 1) }, 850L)
            return
        }
        finish(true, "已用高德开始${modeLabel(mode)}导航去$dest，地图模式已打开")
    }

    private fun modeLabel(mode: String): String = if (mode == "ride") "骑行" else "步行"

    // ------------------------------------------------------------ NETEASE flow

    private fun waitMusicSearchField(attempt: Int, query: String) {
        if (!busy || currentMode != "music") return
        val r = root()
        val tt = byId(r, PKG_MUSIC, "tt")
        if (tt != null) {
            click(tt)
            handler.postDelayed({
                if (!busy || currentMode != "music") return@postDelayed
                val tt2 = byId(root(), PKG_MUSIC, "tt")
                if (tt2 == null) { finish(false, "网易云搜索框不见了"); return@postDelayed }
                val ok = setText(tt2, query)
                if (!ok) { finish(false, "网易云搜索框写入失败"); return@postDelayed }
                handler.postDelayed({
                    if (!busy || currentMode != "music") return@postDelayed
                    imeEnter(byId(root(), PKG_MUSIC, "tt"))
                    waitMusicResults(System.currentTimeMillis() + NET_RESULT_TIMEOUT_MS, query, 0)
                }, 260L)
            }, 380L)
            return
        }
        if (attempt >= 2) {
            // A previous search-result page may be on top; re-open the search deep link.
            launchMusicSearch()
            handler.postDelayed({ waitMusicSearchField(attempt + 1, query) }, 900L)
            return
        }
        handler.postDelayed({ waitMusicSearchField(attempt + 1, query) }, 500L)
    }

    private fun waitMusicResults(deadline: Long, query: String, ticks: Int) {
        if (!busy || currentMode != "music") return
        val r = root()
        val rows = nodesBy(PKG_MUSIC, "a2c")
        if (rows.isNotEmpty()) {
            // NetEase's own relevance ranking is the best guide; always take the top result.
            val best = rows.first()
            val preview = collectText(best).joinToString(" / ")
            Log.i(TAG, "netease results=${rows.size} click first preview=$preview")
            if (!click(best)) { finish(false, "网易云搜索结果点不开"); return }
            handler.postDelayed({ waitMusicPlayer(query, System.currentTimeMillis() + 3500L) }, 450L)
            return
        }
        if (byId(r, PKG_MUSIC, "a1y") != null && ticks >= 3) {
            finish(false, "网易云没搜到“$query”"); return
        }
        if (System.currentTimeMillis() >= deadline) { finish(false, "网易云搜索超时，没有搜到“$query”"); return }
        handler.postDelayed({ waitMusicResults(deadline, query, ticks + 1) }, POLL_MS)
    }

    private fun waitMusicPlayer(query: String, deadline: Long) {
        if (!busy || currentMode != "music") return
        val r = root()
        val player = byId(r, PKG_MUSIC, "a1p") != null || byId(r, PKG_MUSIC, "pi") != null
        if (player) { finish(true, "已经在网易云播放“$query”"); return }
        if (System.currentTimeMillis() >= deadline) {
            // Click was accepted; even if the player view id differs, report success rather than retrying blindly.
            finish(true, "已经点了网易云的“$query”")
            return
        }
        handler.postDelayed({ waitMusicPlayer(query, deadline) }, POLL_MS)
    }
}
