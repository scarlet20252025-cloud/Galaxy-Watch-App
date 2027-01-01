package com.scarlet.watchagent.link

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scarlet.watchagent.link.health.HealthRepository
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun HealthScreen(activity: MainActivity) {
    val ctx = activity.applicationContext
    val scope = rememberCoroutineScope()
    val tick = activity.resumeTick
    var json by remember { mutableStateOf(HealthRepository.cached(ctx)) }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    var granted by remember { mutableStateOf<Boolean?>(null) }

    LaunchedEffect(tick) {
        json = HealthRepository.cached(ctx)
        granted = runCatching { HealthRepository.hasPermission(ctx) }.getOrDefault(false)
    }

    fun refresh() {
        if (busy) return
        busy = true; msg = ""
        scope.launch {
            val res = runCatching { HealthRepository.syncAll(ctx) }.getOrNull()
            json = res ?: HealthRepository.cached(ctx)
            granted = runCatching { HealthRepository.hasPermission(ctx) }.getOrDefault(false)
            msg = when {
                res == null -> "同步失败：未知错误"
                res.optBoolean("ok", false) -> "已同步 ${res.optJSONArray("missing")?.length() ?: 0} 项缺失"
                else -> "没有读到数据：请确认三星健康权限与数据"
            }
            busy = false
        }
    }

    fun authorize() {
        if (busy) return
        busy = true; msg = "正在请求三星健康权限…"
        scope.launch {
            val perms = runCatching { HealthRepository.requestPermissions(activity) }.getOrNull()
            granted = runCatching { HealthRepository.hasPermission(ctx) }.getOrDefault(false)
            val grantedCount = perms?.size ?: 0
            msg = if (grantedCount > 0) "已授权 $grantedCount 项，正在同步…" else "未获得三星健康权限（先确认已开启数据读取开发者模式）"
            val res = runCatching { HealthRepository.syncAll(ctx) }.getOrNull()
            res?.let { json = it }
            busy = false
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(top = 12.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
            Box(
                Modifier.size(36.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.tertiary.copy(alpha = 0.13f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.Favorite, null, Modifier.size(19.dp), tint = MaterialTheme.colorScheme.tertiary)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("三星健康", fontSize = 22.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.2.sp)
                Spacer(Modifier.height(2.dp))
                Text("Samsung Health Data SDK · 手机端读取", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        HubCard(title = "权限与同步", subtitle = when (granted) {
            true -> "已授权（部分维度可能仍需单独授权）"
            false -> "尚未授权或部分未授权"
            null -> "检查中…"
        }) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { authorize() }, enabled = !busy, modifier = Modifier.weight(1f)) {
                        Text("授权三星健康")
                    }
                    OutlinedButton(onClick = { refresh() }, enabled = !busy, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Rounded.Refresh, null, Modifier.size(16.dp)); Spacer(Modifier.width(4.dp)); Text("刷新数据")
                    }
                }
                if (busy) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp)); Text("正在读取三星健康…", fontSize = 12.sp)
                    }
                }
                if (msg.isNotBlank()) Text(msg, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                val ts = HealthRepository.lastUpdated(ctx)
                if (ts > 0L) Text("上次更新：${formatTime(ts)}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("需要先在三星健康 App → 关于/版本号连点开启「数据读取开发者模式」；如未授权会显示空态，不影响手表原有功能。",
                    fontSize = 11.sp, lineHeight = 16.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        val j = json
        if (j == null) {
            HubCard(title = "还没有健康数据") {
                Text("点击上方「授权三星健康」并允许权限后，再点「刷新数据」。", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            val sleep = j.optJSONObject("sleep")
            if (sleep != null && sleep.optBoolean("ok", false)) {
                HubCard(title = "睡眠", subtitle = "来自三星健康（最近一夜 + 近 7 晚）") {
                    val mins = num(sleep, "sleep_minutes")
                    Text(mins?.let { "昨晚睡了 ${dur(it)}" } ?: "昨晚睡眠暂无数据", fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Stat("睡眠评分", num(sleep, "sleep_score")?.roundToInt()?.toString() ?: "—", Modifier.weight(1f))
                        Stat("7 晚平均", num(sleep, "sleep_7d_avg_minutes")?.let { dur(it) } ?: "—", Modifier.weight(1f))
                        Stat("有效夜数", num(sleep, "sleep_7d_nights")?.roundToInt()?.toString() ?: "—", Modifier.weight(1f))
                    }
                    val start = num(sleep, "sleep_start_ms")?.toLong()
                    val end = num(sleep, "sleep_end_ms")?.toLong()
                    if (start != null && end != null) Text("入睡 ${formatClock(start)} · 醒来 ${formatClock(end)}", fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                HubCard(title = "睡眠", subtitle = "近 36 小时 / 近 7 晚") {
                    Text("未读到睡眠数据。确认三星健康已开启数据读取开发者模式并授权 SLEEP；手表上也会显示可手动口述睡眠。",
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            HubCard(title = "今日活动") {
                val steps = j.optJSONObject("steps")
                val act = j.optJSONObject("activity")
                val ex = j.optJSONObject("exercise")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Stat("今日步数", num(steps, "today")?.roundToInt()?.toString() ?: "—", Modifier.weight(1f))
                    Stat("近 24h 步数", num(steps, "last_24h")?.roundToInt()?.toString() ?: "—", Modifier.weight(1f))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Stat("活动热量", act?.let { firstNum(it, "today", "active_calories", "total_calories", "TOTAL_ACTIVE_CALORIES_BURNED")?.roundToInt()?.toString() } ?: "—", Modifier.weight(1f))
                    Stat("活动距离", act?.let { firstNum(it, "today", "distance", "total_distance", "TOTAL_DISTANCE")?.let { d -> if (d >= 1000) "%.2f km".format(d / 1000) else "${d.roundToInt()} m" } } ?: "—", Modifier.weight(1f))
                    Stat("活动时间", act?.let { firstNum(it, "today", "active_minutes", "total_active_time", "TOTAL_ACTIVE_TIME")?.let { m -> dur(m) } } ?: "—", Modifier.weight(1f))
                }
                if (ex != null && num(ex, "count") != null) {
                    Text("近 7 天运动 ${num(ex, "count")?.roundToInt() ?: 0} 次 · ${dur(num(ex, "total_duration_min") ?: 0.0)} · ${num(ex, "total_calories_kcal")?.roundToInt() ?: 0} 千卡 · ${fmtMeters(num(ex, "total_distance_m"))}",
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            HubCard(title = "生命体征") {
                val hr = j.optJSONObject("heart_rate")
                val spo2 = j.optJSONObject("spo2")
                val skin = j.optJSONObject("skin_temperature")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Stat("心率", num(hr, "bpm")?.roundToInt()?.let { "$it bpm" } ?: "—", Modifier.weight(1f))
                    Stat("血氧", num(spo2, "percent")?.roundToInt()?.let { "$it%" } ?: "—", Modifier.weight(1f))
                    Stat("皮温", num(skin, "celsius")?.let { "%.1f℃".format(it) } ?: "—", Modifier.weight(1f))
                }
                if (hr != null) {
                    val mn = num(hr, "min_bpm"); val mx = num(hr, "max_bpm"); val ts = num(hr, "timestamp_ms")?.toLong()
                    val parts = ArrayList<String>()
                    if (mn != null) parts.add("最低 ${mn.roundToInt()}")
                    if (mx != null) parts.add("最高 ${mx.roundToInt()}")
                    if (ts != null) parts.add("时间 ${formatTime(ts)}")
                    if (parts.isNotEmpty()) Text("心率：${parts.joinToString(" · ")}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            val weight = j.optJSONObject("weight")
            val comp = j.optJSONObject("body_composition")
            if (weight != null || comp != null) {
                HubCard(title = "身体成分") {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Stat("体重", num(weight, "kg")?.let { "%.1f kg".format(it) } ?: "—", Modifier.weight(1f))
                        Stat("体脂", num(comp, "body_fat")?.let { "%.1f%%".format(it) } ?: "—", Modifier.weight(1f))
                        Stat("肌肉", (num(comp, "skeletal_muscle_mass") ?: num(comp, "skeletal_muscle_mass_kg"))?.let { "%.1f kg".format(it) } ?: "—", Modifier.weight(1f))
                    }
                    val bmi = num(comp, "body_mass_index") ?: num(comp, "bmi")
                    if (bmi != null) Text("BMI ${"%.1f".format(bmi)}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            val missing = j.optJSONArray("missing")
            if (missing != null && missing.length() > 0) {
                HubCard(title = "未读取到的维度", subtitle = "可能是未授权或三星健康暂无对应数据") {
                    val lines = ArrayList<String>()
                    for (i in 0 until minOf(missing.length(), 8)) lines.add("• ${missing.optString(i)}")
                    Text(lines.joinToString("\n"), fontSize = 11.sp, lineHeight = 17.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun Stat(label: String, value: String, modifier: Modifier = Modifier) {
    androidx.compose.material3.Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)),
        modifier = modifier,
    ) {
        Column(Modifier.padding(vertical = 10.dp, horizontal = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(value, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            Spacer(Modifier.height(2.dp))
            Text(label, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
    }
}

private fun num(o: JSONObject?, key: String): Double? {
    if (o == null || !o.has(key) || o.isNull(key)) return null
    val d = o.optDouble(key, Double.NaN)
    return if (d.isNaN() || d.isInfinite()) null else d
}

private fun firstNum(o: JSONObject, vararg keys: String): Double? {
    for (k in keys) num(o, k)?.let { return it }
    // activity summary uses nested objects in some SDK versions: today.last_24h etc.
    for (k in keys) {
        val today = o.optJSONObject("today") ?: continue
        num(today, k)?.let { return it }
    }
    for (k in keys) {
        val n24 = o.optJSONObject("last_24h") ?: continue
        num(n24, k)?.let { return it }
    }
    return null
}

private fun dur(minutes: Double): String {
    val m = minutes.roundToInt().coerceAtLeast(0)
    return "${m / 60}小时${m % 60}分"
}

private fun fmtMeters(m: Double?): String = when {
    m == null -> "—"
    m >= 1000 -> "%.2f km".format(m / 1000)
    else -> "${m.roundToInt()} m"
}

private fun formatTime(ms: Long): String = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(ms))
private fun formatClock(ms: Long): String = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms))
