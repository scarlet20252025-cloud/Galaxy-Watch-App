package com.scarlet.watchagent.device

import android.app.NotificationManager
import android.media.AudioManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.AlarmClock
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import com.scarlet.watchagent.MainActivity
import com.scarlet.watchagent.health.HealthManager
import com.scarlet.watchagent.health.HealthSetupActivity
import com.scarlet.watchagent.health.ReminderManager
import com.scarlet.watchagent.network.AgentRuntime
import com.scarlet.watchagent.voice.AnnouncementManager
import com.scarlet.watchagent.voice.ProactiveSpeaker
import com.scarlet.watchagent.voice.VoiceRuntime
import org.json.JSONObject

/**
 * Executes voice-issued device actions that do not depend on the Compose UI.
 *
 * Kept process-wide (called from VoiceRuntime) so commands like "打开天气"
 * work even when WatchAgent's Activity is not in the foreground.  Only the
 * fixed, safe action list in [DEVICE_ACTIONS] is accepted; there is no generic
 * intent/URI/component injection path here.
 */
object DeviceController {
    private const val TAG = "DeviceController"
    private const val ASSISTANT_STREAM = 11
    private val DEVICE_ACTIONS = setOf(
        "open_app", "open_system_settings", "media_control", "music_play", "amap_navigate",
        "amap_search_options", "amap_search_cancel",
        "volume_up", "volume_down", "volume_set",
        "dnd_on", "dnd_off",
        "brightness_set", "brightness_up", "brightness_down",
        "torch_on", "torch_off", "torch_toggle",
        "alarm_set", "alarm_show", "timer_set",
        "reconnect",
        "health_refresh", "health_monitor_on", "health_monitor_off",
        "health_rule_set", "reminder_set", "reminder_cancel", "sleep_log",
        "announce_on", "announce_off",
    )

    fun handles(action: String): Boolean = action in DEVICE_ACTIONS

    /** Speak the candidate list and remember it for the next "第几个" turn. */
    private fun completeAmapSearch(app: Context, query: String, ok: Boolean, msg: String, names: List<String>) {
        Log.i(TAG, "amap_search_options result ok=$ok msg=$msg names=${names.size}")
        if (ok && names.isNotEmpty()) {
            val choices = names.take(4)
            LocalNavigationCandidates.set(choices)
            val sb = StringBuilder("附近找到")
            choices.forEachIndexed { i, name ->
                if (i == 0) sb.append("第1个，$name") else sb.append("；第${i + 1}个，$name")
            }
            sb.append("。你要去第几个呀？")
            val speak = sb.toString()
            Log.i(TAG, "amap candidates speak: $speak")
            ProactiveSpeaker.speak(app, speak) { spoken ->
                Log.i(TAG, "amap candidates spoken ok=$spoken")
                VoiceRuntime.localActionCompleted()
            }
        } else {
            LocalNavigationCandidates.clear()
            val say = msg.ifBlank { "附近没搜到“$query”，换个说法再试试呀。" }
            toast(app, say)
            ProactiveSpeaker.speak(app, say) { spoken ->
                Log.i(TAG, "amap search failure spoken ok=$spoken")
                VoiceRuntime.localActionCompleted()
            }
        }
    }

    /** Build [startMs, endMs] for a manual sleep log from "HH:MM-HH:MM" and minutes. */
    private fun parseSleepSpan(span: String, minutes: Int): Pair<Long, Long> {
        val now = System.currentTimeMillis()
        val cal = java.util.Calendar.getInstance()
        val wake = runCatching {
            val m = Regex("""(\d{1,2}):(\d{2})-(\d{1,2}):(\d{2})""").find(span.trim())
            if (m != null) {
                cal.set(java.util.Calendar.HOUR_OF_DAY, m.groupValues[3].toInt())
                cal.set(java.util.Calendar.MINUTE, m.groupValues[4].toInt())
                cal.set(java.util.Calendar.SECOND, 0); cal.set(java.util.Calendar.MILLISECOND, 0)
                if (cal.timeInMillis > now + 3600_000L) cal.add(java.util.Calendar.DAY_OF_YEAR, -1)
                cal.timeInMillis
            } else null
        }.getOrNull()
        val end = wake ?: now
        val safeMinutes = minutes.coerceIn(30, 1440)
        return (end - safeMinutes * 60_000L) to end
    }

    /** Returns true when this action belongs to the device controller. */
    fun handle(context: Context, action: JSONObject): Boolean {
        val act = action.optString("action")
        if (!handles(act)) return false
        val app = context.applicationContext
        if (Looper.myLooper() != Looper.getMainLooper()) {
            Handler(Looper.getMainLooper()).post { handle(app, action) }
            return true
        }
        try {
            when (act) {
                "open_app" -> openApp(app, action.optString("target").trim())
                "open_system_settings" -> openSystemSettings(app, action.optString("target").trim())
                "media_control" -> mediaControl(app, action.optString("target").trim())
                "music_play" -> {
                    val q = action.optString("target").trim().ifBlank { action.optString("text").trim() }
                    if (q.isBlank()) {
                        toast(app, "要听哪首歌呀？")
                    } else {
                        toast(app, "正在用网易云找《$q》…")
                        AppControl.neteasePlay(q) { ok, msg ->
                            Log.i(TAG, "music_play result ok=$ok msg=$msg")
                            if (!ok) toast(app, msg)
                        }
                    }
                }
                "amap_navigate" -> {
                    val dest = action.optString("target").trim().ifBlank { action.optString("text").trim() }
                    val mode = action.optString("mode").trim().ifBlank { "walk" }
                    if (dest.isBlank()) {
                        toast(app, "要导航去哪里呀？")
                    } else {
                        toast(app, "正在用高德规划去${dest}的路线…")
                        AppControl.amapNavigate(dest, mode) { ok, msg ->
                            Log.i(TAG, "amap_navigate result ok=$ok msg=$msg")
                            if (ok) NavigationSession.start(app, dest, mode)
                            toast(app, msg)
                        }
                    }
                }
                "amap_search_options" -> {
                    val query = action.optString("target").trim()
                        .ifBlank { action.optString("text").trim() }
                        .ifBlank { action.optString("query").trim() }
                    val mode = action.optString("mode").trim().ifBlank { "walk" }
                    if (query.isBlank()) {
                        toast(app, "要找附近什么呀？")
                        VoiceRuntime.localActionCompleted()
                    } else {
                        toast(app, "正在帮你找附近的${query}…")
                        PoiSearch.searchNearby(app, query) { ok, msg, names ->
                            if (ok && names.isNotEmpty()) {
                                completeAmapSearch(app, query, ok, msg, names)
                            } else {
                                Log.i(TAG, "PoiSearch unavailable ($msg); falling back to Amap UI search")
                                AppControl.amapSearchOptions(query, mode) { ok2, msg2, names2 ->
                                    completeAmapSearch(app, query, ok2, msg2, names2)
                                }
                            }
                        }
                    }
                }
                "amap_search_cancel" -> {
                    LocalNavigationCandidates.clear()
                    Log.i(TAG, "amap search candidates cleared")
                }
                "volume_up", "volume_down", "volume_set" -> volume(app, act, action)
                "dnd_on" -> setDnd(app, true)
                "dnd_off" -> setDnd(app, false)
                "brightness_set" -> brightnessSet(app, action.optString("target").toIntOrNull() ?: 50)
                "brightness_up" -> brightnessStep(app, 20)
                "brightness_down" -> brightnessStep(app, -20)
                "torch_on" -> TorchOverlay.set(app, true)
                "torch_off" -> TorchOverlay.set(app, false)
                "torch_toggle" -> TorchOverlay.set(app, !TorchOverlay.isOn())
                "alarm_set" -> setAlarm(app, action.optString("target"), action.optString("text"))
                "alarm_show" -> showAlarms(app)
                "timer_set" -> setTimer(app, action.optString("target").toIntOrNull(), action.optString("text"))
                "reconnect" -> {
                    runCatching { AgentRuntime.ensureStarted(app); AgentRuntime.client.wakeOrReconnect() }
                    toast(app, "正在重新连接…")
                }
                "health_refresh" -> {
                    if (!HealthManager.hasAnyHealthPermission(app)) {
                        launchHealthSetup(app)
                    } else {
                        HealthManager.refreshAsync(app, force = true)
                        toast(app, "正在读取健康数据…")
                    }
                }
                "health_monitor_on" -> {
                    if (!HealthManager.hasAnyHealthPermission(app)) {
                        launchHealthSetup(app)
                    } else {
                        HealthManager.enableMonitor(app)
                        toast(app, "健康监测已开启")
                    }
                }
                "health_monitor_off" -> {
                    HealthManager.disableMonitor(app)
                    toast(app, "健康监测已关闭")
                }
                "health_rule_set" -> {
                    val ok = HealthManager.setRule(app, action.optString("rule"), action.optInt("value", -1))
                    toast(app, if (ok) "健康提醒规则已更新" else "规则参数不对")
                    if (ok) HealthManager.scheduleImmediateCheck(app)
                }
                "sleep_log" -> {
                    val minutes = action.optInt("minutes", -1)
                    val (startMs, endMs) = parseSleepSpan(action.optString("text", ""), minutes)
                    val ok = HealthManager.logManualSleep(app, minutes, startMs, endMs)
                    val h = minutes / 60; val m = minutes % 60
                    toast(app, if (ok) "记下啦，昨晚睡了${h}小时${m}分钟" else "睡眠时长不太对")
                }
                "reminder_set" -> {
                    val delay = action.optLong("delay_sec", 0L).takeIf { it > 0 }
                    val item = ReminderManager.add(
                        app,
                        action.optString("text", "提醒"),
                        action.optString("target", "").takeIf { it.isNotBlank() },
                        delay,
                        action.optString("repeat", "once")
                    )
                    toast(app, if (item != null) "已设置提醒：${item.optString("text")}" else "提醒设置失败")
                }
                "reminder_cancel" -> {
                    val n = ReminderManager.cancel(app, action.optString("target", ""))
                    toast(app, if (n > 0) "已取消 $n 个提醒" else "没有找到要取消的提醒")
                }
                "announce_on" -> {
                    AnnouncementManager.setEnabled(app, true)
                    if (!AnnouncementManager.hasNotificationAccess(app)) {
                        toast(app, "请允许小腕的通知使用权")
                        runCatching {
                            app.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }
                    } else {
                        toast(app, "语音播报已开启")
                    }
                }
                "announce_off" -> {
                    AnnouncementManager.setEnabled(app, false)
                    toast(app, "语音播报已关闭")
                }
            }
        } catch (e: Exception) {
            toast(app, "操作失败：${e.message?.take(40) ?: "未知错误"}")
        }
        return true
    }

    // ------------------------------------------------------------ open apps

    private val APP_PACKAGES = mapOf(
        "天气" to listOf("com.scarlet.pixelweather"),
        "网易云音乐" to listOf("com.netease.cloudmusic.watch"),
        "音乐" to listOf("com.netease.cloudmusic.watch"),
        "高德地图" to listOf("com.autonavi.minimap.watch"),
        "地图" to listOf("com.autonavi.minimap.watch"),
        "三星健康" to listOf("com.samsung.android.wear.shealth"),
        "健康监测" to listOf("com.samsung.android.shealthmonitors", "com.samsung.android.shealthmonitor"),
    )
    private val APP_LABELS = mapOf(
        "天气" to listOf("天气", "像素天气", "Weather", "Pixel Weather"),
        "音乐" to listOf("音乐", "Music", "网易云音乐", "QQ音乐", "Spotify"),
        "时钟" to listOf("时钟", "闹钟", "Clock", "Alarm", "Desk Clock"),
        "日历" to listOf("日历", "Calendar"),
        "计算器" to listOf("计算器", "Calculator"),
        "秒表" to listOf("秒表", "计时器", "Stopwatch", "Timer"),
        "三星健康" to listOf("三星健康", "Samsung Health", "Health"),
        "健康监测" to listOf("健康监测", "Health Monitor", "Samsung Health Monitor"),
        "指南针" to listOf("指南针", "Compass"),
        "地图" to listOf("地图", "Maps"),
        "心率" to listOf("心率", "Heart Rate"),
        "睡眠" to listOf("睡眠", "Sleep"),
        "录音机" to listOf("录音机", "Recorder"),
        "电话" to listOf("电话", "Phone"),
        "联系人" to listOf("联系人", "Contacts"),
        "信息" to listOf("信息", "短信", "Messages"),
    )

    private fun openApp(context: Context, target: String) {
        if (target.isBlank()) {
            toast(context, "要打开哪个应用？")
            return
        }
        val key = target.trim().lowercase()
        if (key in listOf("watchagent", "手表助手", "小腕", "助手")) {
            val i = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(i) }
            return
        }
        if (key in listOf("天气", "像素天气", "weather", "pixelweather")) {
            if (launchPackage(context, "com.scarlet.pixelweather")) return
        }
        // Normalise parser aliases (e.g. "weather") to the canonical Chinese key.
        if (key in listOf("网易云", "网易云音乐", "netease", "云音乐")) {
            if (launchPackage(context, "com.netease.cloudmusic.watch")) return
        }
        if (key in listOf("高德", "高德地图", "amap", "gaode")) {
            if (launchPackage(context, "com.autonavi.minimap.watch")) return
        }
        val canonical = when (key) {
            "weather", "像素天气", "天气预报" -> "天气"
            "music", "网易云音乐", "qq音乐", "spotify" -> "音乐"
            "高德", "高德地图", "amap", "gaode" -> "高德地图"
            "health", "samsunghealth" -> "三星健康"
            "shm", "healthmonitor" -> "健康监测"
            "clock", "alarm" -> "时钟"
            else -> target.trim()
        }
        for (pkg in APP_PACKAGES[canonical].orEmpty()) {
            if (launchPackage(context, pkg)) return
        }
        val labels = APP_LABELS[canonical].orEmpty() + listOf(target.trim())
        if (launchByLabel(context, labels)) return
        if (canonical == "时钟" || canonical == "秒表") {
            if (showAlarms(context, quiet = true)) return
        }
        toast(context, "没有找到“$target”")
    }

    private fun launchPackage(context: Context, pkg: String): Boolean {
        val intent = context.packageManager.getLaunchIntentForPackage(pkg)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) ?: return false
        return try {
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun launchByLabel(context: Context, labels: List<String>): Boolean {
        val q = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val infos = runCatching { context.packageManager.queryIntentActivities(q, 0) }.getOrDefault(emptyList())
        val wanted = labels.map { it.lowercase() }.filter { it.isNotBlank() }
        for (ri in infos) {
            val label = runCatching { ri.loadLabel(context.packageManager).toString() }.getOrDefault("")
            val pkg = ri.activityInfo.packageName
            val hay = (label + " " + pkg).lowercase()
            if (wanted.any { it.isNotBlank() && (hay == it || hay.contains(it)) }) {
                val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                    .setClassName(pkg, ri.activityInfo.name)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                return try {
                    context.startActivity(i)
                    true
                } catch (_: Exception) {
                    false
                }
            }
        }
        return false
    }

    // ------------------------------------------------------ system settings

    private fun openSystemSettings(context: Context, rawTarget: String) {
        val target = rawTarget.trim().lowercase().ifBlank { "root" }
        val intent = when (target) {
            "wifi" -> Intent(Settings.ACTION_WIFI_SETTINGS)
            "bluetooth" -> Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
            "sound", "dnd" -> Intent(Settings.ACTION_SOUND_SETTINGS)
            "display" -> Intent(Settings.ACTION_DISPLAY_SETTINGS)
            "location" -> Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
            "date" -> Intent(Settings.ACTION_DATE_SETTINGS)
            "apps" -> Intent(Settings.ACTION_APPLICATION_SETTINGS)
            "battery" -> Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS)
            "storage" -> Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS)
            "accessibility" -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            "airplane" -> Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS)
            "nfc" -> Intent(Settings.ACTION_NFC_SETTINGS)
            "security" -> Intent(Settings.ACTION_SECURITY_SETTINGS)
            "developer" -> Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
            "unknown_sources" -> Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:" + context.packageName),
            )
            "watchface" -> Intent(Settings.ACTION_DISPLAY_SETTINGS)
            "notification_access" -> Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
            "health_connect" -> Intent("androidx.health.ACTION_HEALTH_CONNECT_SETTINGS")
            else -> Intent(Settings.ACTION_SETTINGS)
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            try {
                context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                if (target != "root") toast(context, "手表上没有这个设置页，已打开设置")
            } catch (_: Exception) {
                toast(context, "无法打开系统设置")
            }
        }
    }

    // --------------------------------------------------------- media/volume

    private fun mediaControl(context: Context, target: String) {
        val code = when (target.lowercase()) {
            "play" -> KeyEvent.KEYCODE_MEDIA_PLAY
            "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
            "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
            "previous", "prev" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            "stop" -> KeyEvent.KEYCODE_MEDIA_STOP
            else -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
        }
        val am = context.getSystemService(AudioManager::class.java) ?: return
        val now = android.os.SystemClock.uptimeMillis()
        am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0))
        am.dispatchMediaKeyEvent(KeyEvent(now, now + 20, KeyEvent.ACTION_UP, code, 0))
    }

    private fun volume(context: Context, act: String, action: JSONObject) {
        val am = context.getSystemService(AudioManager::class.java) ?: return
        val rawStream = action.optString("stream").trim()
        val streamName = AudioSettings.normalizeStream(rawStream)
        if (streamName == "assistant") {
            // STREAM_ASSISTANT (11) is rejected for third-party apps unless the
            // caller holds MODIFY_AUDIO_ROUTING (AOSP AudioService setStreamVolume).
            // Route the change through Settings' own volume slider via the
            // AccessibilityService when it is enabled; otherwise fall back to the
            // in-app AudioTrack gain (audible, but does not move the system slider).
            val sysMin = runCatching { am.getStreamMinVolume(ASSISTANT_STREAM) }.getOrDefault(0)
            val sysMax = runCatching { am.getStreamMaxVolume(ASSISTANT_STREAM) }.getOrDefault(15)
            val sysBefore = runCatching { am.getStreamVolume(ASSISTANT_STREAM) }.getOrDefault(0)
            val pct = action.optString("target").toIntOrNull()?.coerceIn(0, 100)
                ?: AudioSettings.DEFAULT_ASSISTANT_PCT
            val sysTarget = when (act) {
                "volume_up" -> (sysBefore + 1).coerceAtMost(sysMax)
                "volume_down" -> (sysBefore - 1).coerceAtLeast(sysMin)
                else -> ((sysMax * pct + 50) / 100).coerceIn(sysMin, sysMax)
            }
            val systemRequested = AssistantSystemVolume.request(sysTarget)
            Log.i(TAG, "volume $act stream=assistant(system) before=$sysBefore target=$sysTarget min=$sysMin max=$sysMax requested=$systemRequested")
            if (systemRequested) return
            val before = AudioSettings.assistantGainPct(context)
            val target = when (act) {
                "volume_up" -> (before + AudioSettings.ASSISTANT_PCT_STEP).coerceAtMost(100)
                "volume_down" -> (before - AudioSettings.ASSISTANT_PCT_STEP).coerceAtLeast(0)
                else -> pct
            }
            val after = AudioSettings.setAssistantGain(context, target)
            toast(context, "系统语音助手音量需要开启小腕的辅助功能权限；已调整应用内音量")
            Log.i(TAG, "volume $act stream=assistant(app-fallback) before=$before after=$after target=$target")
            return
        }
        val stream = AudioSettings.streamIndex(streamName)
        if (stream == null) {
            Log.w(TAG, "volume skipped: unknown stream=$rawStream")
            return
        }
        try {
            val min = runCatching { am.getStreamMinVolume(stream) }.getOrDefault(0)
            val max = am.getStreamMaxVolume(stream)
            val before = am.getStreamVolume(stream)
            val target = when (act) {
                "volume_up" -> (before + 1).coerceAtMost(max)
                "volume_down" -> (before - 1).coerceAtLeast(min)
                else -> {
                    val pct = action.optString("target").toIntOrNull()?.coerceIn(0, 100) ?: 50
                    ((max * pct + 50) / 100).coerceIn(min, max)
                }
            }
            am.setStreamVolume(stream, target, 0)
            val after = runCatching { am.getStreamVolume(stream) }.getOrDefault(-1)
            val ok = when (act) {
                "volume_up" -> after >= before
                "volume_down" -> after <= before
                else -> after == target
            }
            Log.i(TAG, "volume $act stream=$streamName($stream) before=$before after=$after target=$target min=$min max=$max ok=$ok")
        } catch (t: Throwable) {
            Log.w(TAG, "volume $act stream=$streamName($stream) failed: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    // ------------------------------------------------- brightness and DND

    private fun brightnessStep(context: Context, delta: Int) {
        val current = runCatching {
            Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128)
        }.getOrDefault(128)
        val pct = ((current * 100 + 127) / 255).coerceIn(0, 100) + delta
        brightnessSet(context, pct.coerceIn(1, 100))
    }

    private fun brightnessSet(context: Context, percent: Int) {
        val pct = percent.coerceIn(1, 100)
        if (!Settings.System.canWrite(context)) {
            Log.w(TAG, "brightness_set pct=$pct denied: canWrite=false")
            toastLong(context, "需要先允许“修改系统设置”权限，打开开关后再试一次")
            openWriteSettingsPermission(context)
            return
        }
        val value = ((pct * 255 + 50) / 100).coerceIn(1, 255)
        val cr = context.contentResolver
        // Auto-brightness overrides SCREEN_BRIGHTNESS, so switch to manual first.
        val modePut = runCatching {
            Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
        }.getOrDefault(false)
        val valuePut = runCatching {
            Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, value)
        }.getOrDefault(false)
        val modeNow = runCatching { Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, -1) }.getOrDefault(-1)
        val valueNow = runCatching { Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS, -1) }.getOrDefault(-1)
        // Trust only what reads back, not the return of putInt alone.
        val ok = valuePut && modeNow == Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL && kotlin.math.abs(valueNow - value) <= 2
        Log.i(TAG, "brightness_set pct=$pct target=$value valuePut=$valuePut modePut=$modePut modeNow=$modeNow valueNow=$valueNow ok=$ok")
        if (ok) {
            toast(context, "亮度已调到 $pct%")
        } else {
            toastLong(context, "亮度没改成（当前 $valueNow），已打开显示设置")
            try {
                context.startActivity(Intent(Settings.ACTION_DISPLAY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: Exception) {
            }
        }
    }

    /** Opens the app-specific "modify system settings" page; falls back to the
     *  generic special-access list, then display settings, on OEMs that lack it. */
    private fun openWriteSettingsPermission(context: Context) {
        val attempts = listOf(
            Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:" + context.packageName)),
            Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS),
            Intent(Settings.ACTION_DISPLAY_SETTINGS),
        )
        for (intent in attempts) {
            try {
                context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                Log.i(TAG, "opened permission page: ${intent.action}")
                return
            } catch (_: Exception) {
            }
        }
        toast(context, "无法打开系统设置")
    }

    private fun setDnd(context: Context, on: Boolean) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (!nm.isNotificationPolicyAccessGranted) {
            Log.w(TAG, "dnd on=$on denied: policyAccess=false")
            toastLong(context, "需要先允许“勿扰模式访问”权限，打开开关后再试一次")
            try {
                context.startActivity(
                    Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (_: Exception) {
                openSystemSettings(context, "sound")
            }
            return
        }
        val filter = if (on) NotificationManager.INTERRUPTION_FILTER_NONE else NotificationManager.INTERRUPTION_FILTER_ALL
        try {
            nm.setInterruptionFilter(filter)
        } catch (e: Exception) {
            Log.w(TAG, "dnd on=$on failed: ${e.message}")
        }
        val now = runCatching { nm.currentInterruptionFilter }.getOrDefault(-1)
        val ok = now == filter
        Log.i(TAG, "dnd on=$on filter=$filter filterNow=$now ok=$ok")
        toast(context, if (ok) (if (on) "已开启勿扰" else "已关闭勿扰") else "勿扰没改成，请在设置里手动打开")
    }

    // ------------------------------------------------------- alarms & timer

    private fun setAlarm(context: Context, target: String, label: String) {
        val parts = target.trim().split(":")
        if (parts.size != 2) { toast(context, "闹钟时间格式不对"); return }
        val hour = parts[0].toIntOrNull()
        val minute = parts[1].toIntOrNull()
        if (hour == null || minute == null || hour !in 0..23 || minute !in 0..59) {
            toast(context, "闹钟时间格式不对")
            return
        }
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, hour)
            putExtra(AlarmClock.EXTRA_MINUTES, minute)
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            if (label.isNotBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, label.take(60))
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (intent.resolveActivity(context.packageManager) == null) {
            if (!showAlarms(context, quiet = true)) toast(context, "手表上没有可用的闹钟应用")
            return
        }
        try {
            context.startActivity(intent)
            toast(context, "已设置 ${"%02d:%02d".format(hour, minute)} 的闹钟")
        } catch (_: Exception) {
            toast(context, "闹钟设置失败")
        }
    }

    private fun setTimer(context: Context, seconds: Int?, label: String) {
        if (seconds == null || seconds < 1) { toast(context, "计时时长不对"); return }
        val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            if (label.isNotBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, label.take(60))
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (intent.resolveActivity(context.packageManager) == null) {
            toast(context, "手表上没有可用的计时器，已尝试打开时钟")
            openApp(context, "时钟")
            return
        }
        try {
            context.startActivity(intent)
            toast(context, "已设置 ${seconds} 秒计时器")
        } catch (_: Exception) {
            toast(context, "计时器设置失败")
        }
    }

    private fun showAlarms(context: Context, quiet: Boolean = false): Boolean {
        val intent = Intent(AlarmClock.ACTION_SHOW_ALARMS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (intent.resolveActivity(context.packageManager) == null) {
            if (!quiet) toast(context, "手表上没有可用的闹钟应用")
            return false
        }
        return try {
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun launchHealthSetup(context: Context) {
        try {
            context.startActivity(
                Intent(context, HealthSetupActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            toast(context, "请按提示允许健康权限")
        } catch (e: Exception) {
            toast(context, "无法打开健康权限页：${e.message?.take(30) ?: "错误"}")
        }
    }

    private fun toast(context: Context, text: String) {
        runCatching { Toast.makeText(context, text, Toast.LENGTH_SHORT).show() }
    }

    private fun toastLong(context: Context, text: String) {
        runCatching { Toast.makeText(context, text, Toast.LENGTH_LONG).show() }
    }
}

/**
 * Full-screen white overlay torch.  Uses the same SYSTEM_ALERT_WINDOW path as
 * VoiceOverlayController; tap anywhere to dismiss, auto-off after 10 minutes.
 */
private object TorchOverlay {
    private val main = Handler(Looper.getMainLooper())
    private var view: View? = null
    private var timeout: Runnable? = null
    private var lastContext: Context? = null

    fun isOn(): Boolean = view != null

    fun set(context: Context, on: Boolean) {
        val app = context.applicationContext
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { set(app, on) }
            return
        }
        if (on == isOn()) return
        if (!on) {
            timeout?.let { main.removeCallbacks(it) }
            timeout = null
            val v = view
            view = null
            if (v != null) {
                runCatching { app.getSystemService(WindowManager::class.java)?.removeView(v) }
            }
            return
        }
        val wm = app.getSystemService(WindowManager::class.java)
        if (wm == null) {
            runCatching { Toast.makeText(app, "无法打开手电筒", Toast.LENGTH_SHORT).show() }
            return
        }
        if (!Settings.canDrawOverlays(app)) {
            Log.w("DeviceController", "torch_on denied: canDrawOverlays=false")
            runCatching {
                Toast.makeText(app, "手电筒需要先允许“显示在其他应用上层”权限，打开后再试一次", Toast.LENGTH_LONG).show()
            }
            try {
                app.startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + app.packageName))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (_: Exception) {
            }
            return
        }
        val density = app.resources.displayMetrics.density
        val root = FrameLayout(app).apply { setBackgroundColor(0xFFFFFFFF.toInt()) }
        val hint = TextView(app).apply {
            text = "手电筒 · 点按关闭"
            setTextColor(0xFF2A1A0A.toInt())
            textSize = 12f
            gravity = Gravity.CENTER
        }
        val hintLp = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
        ).apply { bottomMargin = (56 * density).toInt() }
        root.addView(hint, hintLp)
        root.setOnClickListener { set(app, false) }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            android.graphics.PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            screenBrightness = 1.0f
        }
        try {
            wm.addView(root, params)
            view = root
            lastContext = app
            val r = Runnable { set(app, false) }
            timeout = r
            main.postDelayed(r, 10 * 60 * 1000L)
        } catch (e: Exception) {
            runCatching { Toast.makeText(app, "无法打开手电筒：${e.message?.take(40) ?: "权限不足"}", Toast.LENGTH_SHORT).show() }
        }
    }
}
