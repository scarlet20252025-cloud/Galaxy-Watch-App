package com.scarlet.watchagent.device

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONObject
import java.io.BufferedReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.atan2

/**
 * Keyless nearby-POI fallback using OpenStreetMap Overpass.
 *
 * Amap Watch's own search has good data but its cloud search intermittently
 * hangs on "正在加载"; when that happens a vague request like "附近的湿地公园"
 * can still be answered by querying Overpass around the phone-shared location.
 * Only public HTTPS is used; no API key, no Google services.
 */
object PoiSearch {
    private const val TAG = "PoiSearch"
    private const val ENDPOINT_PRIMARY = "https://overpass-api.de/api/interpreter"
    private const val ENDPOINT_FALLBACK = "https://overpass.kumi.systems/api/interpreter"
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor { r ->
        Thread(r, "poi-search").apply { isDaemon = true }
    }

    data class Result(val name: String, val lat: Double, val lon: Double, val distanceMeters: Int)

    fun searchNearby(context: Context, query: String, callback: (Boolean, String, List<String>) -> Unit) {
        val app = context.applicationContext
        io.execute {
            val outcome = runCatching { doSearch(app, query) }.getOrElse {
                Log.w(TAG, "search failed: ${it.javaClass.simpleName}: ${it.message}")
                Outcome(false, "搜索服务暂时不可用，稍后再试试呀。", emptyList())
            }
            main.post { callback(outcome.ok, outcome.msg, outcome.names) }
        }
    }

    private data class Outcome(val ok: Boolean, val msg: String, val names: List<String>)

    private fun readPhoneLocation(app: Context): Pair<Double, Double>? {
        val direct = readProvider(app)?.let { parseLocation(it) }
        if (direct != null) return direct
        // Fallback: last known location from any system provider (may come from
        // the phone-location bridge's test providers while Amap/Weather is open).
        val lm = app.getSystemService(android.location.LocationManager::class.java)
        if (lm != null) {
            for (p in listOf("network", "gps", "fused", "passive")) {
                val l = runCatching { lm.getLastKnownLocation(p) }.getOrNull() ?: continue
                if (l.latitude != 0.0 || l.longitude != 0.0) return l.latitude to l.longitude
            }
        }
        return null
    }

    private fun readProvider(app: Context): String? {
        return runCatching {
            app.contentResolver.query(
                Uri.parse("content://com.scarlet.pixelweather.weather/location"),
                arrayOf("payload"), null, null, null
            )?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.onFailure { Log.w(TAG, "location provider query failed: ${it.message}") }.getOrNull()
    }

    private fun parseLocation(raw: String): Pair<Double, Double>? {
        return runCatching {
            val o = JSONObject(raw)
            if (o.optBoolean("ok", true) == false) return null
            val lat = o.optDouble("lat", Double.NaN); val lon = o.optDouble("lon", Double.NaN)
            if (lat.isNaN() || lon.isNaN()) null else lat to lon
        }.getOrNull()
    }

    private fun doSearch(app: Context, queryRaw: String): Outcome {
        val query = queryRaw.trim()
        if (query.isEmpty()) return Outcome(false, "要找附近什么呀？", emptyList())
        val loc = readPhoneLocation(app) ?: return Outcome(false, "还没收到手机定位，打开一下手机像素天气或稍等呀。", emptyList())
        val (lat, lon) = loc
        val safe = query.replace("\"", "").replace("\\", "").replace(Regex("(?:附近的?|周边的?|最近的?|旁边的?)"), "").trim()
        val base = safe.removeSuffix("公园").trim()
        val keyword = base.ifBlank { "" }
        val filter = when {
            keyword.isBlank() -> """nwr["leisure"="park"](around:15000,$lat,$lon)"""
            else -> """nwr["name"~"$keyword"](around:20000,$lat,$lon)"""
        }
        val ql = "[out:json][timeout:12];($filter;);out center tags 40;"
        val body = "data=" + URLEncoder.encode(ql, "UTF-8")
        var raw: String? = null
        var lastErr: String? = null
        for (endpoint in listOf(ENDPOINT_PRIMARY, ENDPOINT_FALLBACK)) {
            try {
                val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8000; readTimeout = 14000; requestMethod = "POST"; doOutput = true
                    setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                    setRequestProperty("User-Agent", "WatchAgent/1.0 (personal watch assistant)")
                }
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                if (code in 200..299) {
                    raw = conn.inputStream.bufferedReader(Charsets.UTF_8).use(BufferedReader::readText)
                    conn.disconnect(); break
                } else {
                    lastErr = "HTTP $code"; conn.disconnect()
                }
            } catch (e: Exception) {
                lastErr = "${e.javaClass.simpleName}: ${e.message}"
            }
        }
        if (raw == null) {
            Log.w(TAG, "overpass failed: $lastErr")
            return Outcome(false, "附近地点搜索暂时没响应，稍后再试试呀。", emptyList())
        }
        val elements = JSONObject(raw).optJSONArray("elements") ?: return Outcome(false, "没搜到附近的${safe}，换个说法再试试呀。", emptyList())
        val results = ArrayList<Result>()
        for (i in 0 until elements.length()) {
            val e = elements.optJSONObject(i) ?: continue
            val name = e.optJSONObject("tags")?.optString("name")?.trim().orEmpty()
            if (name.isEmpty()) continue
            if (!matchesQuery(name, safe, keyword)) continue
            val center = e.optJSONObject("center")
            val elat = when {
                e.has("lat") -> e.optDouble("lat", Double.NaN)
                center != null -> center.optDouble("lat", Double.NaN)
                else -> Double.NaN
            }
            val elon = when {
                e.has("lon") -> e.optDouble("lon", Double.NaN)
                center != null -> center.optDouble("lon", Double.NaN)
                else -> Double.NaN
            }
            if (elat.isNaN() || elon.isNaN()) continue
            val dist = haversine(lat, lon, elat, elon).toInt()
            if (dist > 20000) continue
            results.add(Result(name, elat, elon, dist))
        }
        val chosen = results.sortedBy { it.distanceMeters }.distinctBy { it.name }.take(4)
        if (chosen.isEmpty()) {
            Log.i(TAG, "overpass no results for '$query' around $lat,$lon")
            return Outcome(false, "附近没搜到“${safe}”，换个说法再试试呀。", emptyList())
        }
        chosen.forEach { Log.i(TAG, "poi '${it.name}' ${it.distanceMeters}m (${it.lat},${it.lon})") }
        return Outcome(true, "找到${chosen.size}个地点", chosen.map { it.name })
    }

    private fun matchesQuery(name: String, safe: String, keyword: String): Boolean {
        if (keyword.isNotBlank()) return name.contains(keyword)
        return name.contains(safe) || name.contains("公园")
    }

    private fun haversine(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6371000.0
        val p1 = Math.toRadians(lat1); val p2 = Math.toRadians(lat2)
        val dp = Math.toRadians(lat2 - lat1); val dl = Math.toRadians(lon2 - lon1)
        val a = sin(dp / 2).pow(2) + cos(p1) * cos(p2) * sin(dl / 2).pow(2)
        return 2 * r * asin(sqrt(a.coerceIn(0.0, 1.0)))
    }
}
