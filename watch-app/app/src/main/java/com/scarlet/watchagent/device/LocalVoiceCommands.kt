package com.scarlet.watchagent.device

import org.json.JSONObject

/** A locally recognized third-party app voice command with its spoken confirmation. */
data class LocalVoiceCommand(val action: JSONObject, val confirmation: String)

/**
 * Fast, deterministic watch-side routing for NetEase Cloud Music and Amap Watch.
 *
 * The cloud voice server usually handles these too (music_play / amap_navigate),
 * but the watch handles them locally as well so the commands still work when the
 * server has not been updated yet, and to cut latency. Intercepted utterances
 * never reach the LLM.
 */
object LocalVoiceCommands {
    private val MUSIC_STOP = setOf(
        "", "歌", "歌曲", "音乐", "歌单", "电台", "吧", "啊", "呀", "一首", "首歌", "歌儿", "歌曲名"
    )

    private fun cleanSong(raw: String): String {
        var q = raw.trim().trim('：', ':', '，', ',', '。', '！', '!', '？', '?', ' ')
        q = q.replace(Regex("^(一首|首|歌曲|首歌|一下|那首|这首)\\s*"), "")
        q = q.replace(Regex("(这首歌|的歌|吧|呀|好吗|可以吗|谢谢)$"), "").trim()
        return q
    }

    private fun musicQueryOk(q: String): Boolean {
        if (q.isBlank() || q in MUSIC_STOP) return false
        if (Regex("音量|调到|调大|调小|大声|小声|静音|亮度|屏幕|设置|打开|关闭|暂停|停止|下一首|上一首|音乐|歌曲|歌单|电台|声音|播放器|视频|电话|语音").containsMatchIn(q)) return false
        return true
    }

    private val CN_DIGITS = mapOf("一" to 1, "二" to 2, "两" to 2, "三" to 3, "四" to 4, "五" to 5, "1" to 1, "2" to 2, "3" to 3, "4" to 4, "5" to 5)

    private fun selectionIndex(text: String, count: Int): Int? {
        val m = Regex("^(?:选|就|去|要|要第|那就|那就去|就选|选第)?\\s*第?\\s*([一二两三四五1-5])\\s*个?(?:吧|呀|啊|好的)?$").find(text) ?: return null
        val n = CN_DIGITS[m.groupValues[1]] ?: return null
        return if (n in 1..count) n - 1 else null
    }

    private val GENERIC_CATEGORIES = setOf(
        "湿地公园", "公园", "医院", "超市", "餐厅", "饭店", "餐馆", "咖啡厅", "咖啡馆", "咖啡店",
        "厕所", "洗手间", "卫生间", "银行", "加油站", "停车场", "商场", "药店", "学校", "酒店",
        "地铁站", "公交站", "景点", "美食", "好吃的", "水果店", "便利店", "书店", "影院", "电影院",
        "商场", "广场", "菜市场", "市场", "诊所", "药店", "奶茶店", "面包店", "火锅店"
    )

    private fun isGenericCategory(text: String): Boolean {
        val q = text.trim()
        return q in GENERIC_CATEGORIES || q.replace(Regex("^(?:附近|周边|最近|旁边)"), "") in GENERIC_CATEGORIES
    }

    fun normalizeTranscript(raw: String): String {
        var rw = raw.trim().trim('，', '。', '！', '!', '？', '?', ' ', '\t', '\n')
        rw = rw.replace("实地公园", "湿地公园").replace("失地公园", "湿地公园").replace("湿的公园", "湿地公园")
        return rw
    }

    fun parse(rawText: String): LocalVoiceCommand? {
        val rw = normalizeTranscript(rawText)
        if (rw.isBlank() || rw.length > 80) return null

        // --- NetEase Cloud Music: search and play a specific song
        var m = Regex("^(?:帮我|给我|请|让|叫)?\\s*(?:用|打开|通过)?\\s*(?:网易云音乐|网易云|云音乐)\\s*(?:来|给我|帮我)?\\s*(?:播放|放|听|搜|搜索)\\s*(?:一下|一首|歌曲|首歌)?\\s*[：:，,]?\\s*(.+?)\\s*$").find(rw)
        if (m != null) {
            val q = cleanSong(m.groupValues[1])
            if (musicQueryOk(q)) return LocalVoiceCommand(
                JSONObject().put("action", "music_play").put("target", q),
                "好呀，用网易云给你放《$q》。"
            )
        }
        m = Regex("^(?:帮我|给我|我想|我要)?\\s*(?:播放|放|来)\\s*(?:一首|首|一下)?\\s*(.+?)\\s*(?:这首歌|的歌)?\\s*(?:吧|呀|好吗)?$").find(rw)
        if (m != null) {
            val q = cleanSong(m.groupValues[1])
            if (musicQueryOk(q)) return LocalVoiceCommand(
                JSONObject().put("action", "music_play").put("target", q),
                "好呀，用网易云给你放《$q》。"
            )
        }
        m = Regex("^(?:我想听|我要听|想听)\\s*(.+?)\\s*(?:这首歌)?\\s*(?:吧|呀|好吗)?$").find(rw)
        if (m != null) {
            val q = cleanSong(m.groupValues[1])
            if (musicQueryOk(q) && q.length <= 20 &&
                !Regex("^(?:你|我|他|她|它|这|那|一下)|说话|声音|唱歌|什么").containsMatchIn(q)) {
                return LocalVoiceCommand(
                    JSONObject().put("action", "music_play").put("target", q),
                    "好呀，用网易云给你放《$q》。"
                )
            }
        }

        // --- Amap Watch: plan a walking/riding route and start navigation (or search options first)
        val mode = if (Regex("骑车|骑行|自行车|单车|bike|cycling", RegexOption.IGNORE_CASE).containsMatchIn(rw)) "ride" else "walk"
        // Selection among the candidates returned by a previous vague-destination search.
        val candidates = LocalNavigationCandidates.fresh()
        if (candidates.isNotEmpty()) {
            if (Regex("^(?:算了|不去了|取消|不用了|先不去了|不找了)$").matches(rw)) {
                LocalNavigationCandidates.clear()
                return LocalVoiceCommand(JSONObject().put("action", "amap_search_cancel"), "好呀，那先不去了。")
            }
            val idx = selectionIndex(rw, candidates.size)
            if (idx != null) {
                val name = candidates[idx].name
                val label = if (mode == "ride") "骑行" else "步行"
                return LocalVoiceCommand(
                    JSONObject().put("action", "amap_navigate").put("target", name).put("mode", mode),
                    "好呀，去第${idx + 1}个《${name}》，正在用高德给你规划${label}路线～"
                )
            }
        }
        var navDest: String? = null
        m = Regex("^(?:帮我|给我|请|让|叫)?\\s*(?:用)?\\s*(?:高德(?:地图)?|地图)?\\s*(?:骑行|骑车|步行|走路)?\\s*(?:导航|带路|带我|领路)\\s*(?:一下)?\\s*(?:去|到)?\\s*(.+?)\\s*(?:怎么走|吧|呀|好吗)?$").find(rw)
        if (m != null) navDest = m.groupValues[1].trim('：', ':', '，', ',', '。', ' ')
        if (navDest == null) {
            m = Regex("^(?:带我去|带我|领我去|领我)\\s*(?:去|到)?\\s*(.+?)\\s*(?:怎么走|吧|呀|好吗)?$").find(rw)
            if (m != null) navDest = m.groupValues[1].trim('：', ':', '，', ',', '。', ' ')
        }
        if (navDest == null) {
            m = Regex("^(?:帮我|给我|请)?\\s*(?:去|到)\\s*(.+?)\\s*怎么走?$").find(rw)
            if (m != null) navDest = m.groupValues[1].trim('：', ':', '，', ',', '。', ' ')
        }
        if (navDest == null) {
            m = Regex("^(?:帮我|给我|请问|请)?\\s*(.+?)\\s*怎么走(?:呀|啊|呢|吧|吗)?$").find(rw)
            if (m != null) navDest = m.groupValues[1].trim('：', ':', '，', ',', '。', ' ')
        }
        if (navDest != null) {
            var dest = navDest
                .replace(Regex("^(?:目的地|地点)\\s*"), "")
                .replace(Regex("^(?:一下|去|到)\\s*"), "")
                .trim('：', ':', '，', ',', '。', ' ')
            if (dest.isNotBlank() && !Regex("^(?:软件|应用|app|App|地图|高德|高德地图)$").matches(dest)) {
                val label = if (mode == "ride") "骑行" else "步行"
                val nearby = Regex("附近|周边|最近|旁边|这附近|那附近|这一带|这一片").containsMatchIn(dest)
                val query = dest
                    .replace(Regex("^(?:附近的?|周边的?|最近的?|旁边的?|这一带的?|这一片的?|附近有什么|附近有哪些|周边有什么|周边有哪些|有什么|有哪些|找一个|找个|找一下|搜一下|搜索)\\s*"), "")
                    .replace(Regex("(?:的|吧|呀|吗)$"), "")
                    .trim()
                val vague = nearby || isGenericCategory(query.ifBlank { dest })
                if (vague) {
                    val q = query.ifBlank { dest.replace(Regex("附近的?|周边的?|最近的?|旁边的?"), "").trim() }
                    if (q.isNotBlank()) {
                        // DeviceController performs the search and speaks the choices;
                        // confirmation is intentionally empty so the list is spoken once.
                        return LocalVoiceCommand(
                            JSONObject().put("action", "amap_search_options").put("target", q).put("mode", mode),
                            ""
                        )
                    }
                }
                return LocalVoiceCommand(
                    JSONObject().put("action", "amap_navigate").put("target", dest).put("mode", mode),
                    "好呀，正在用高德给你规划去${dest}的${label}路线～"
                )
            }
        }

        // --- explicit app launch (keeps behavior independent from older servers)
        if (Regex("^(?:打开|启动|运行|进入|去)(?:一下)?(?:手表上的?|系统)?(?:应用|app|App)?\\s*(?:网易云音乐|网易云|云音乐|网易云音乐手表版)$", RegexOption.IGNORE_CASE).matches(rw)) {
            return LocalVoiceCommand(JSONObject().put("action", "open_app").put("target", "网易云音乐"), "好呀，打开网易云音乐。")
        }
        if (Regex("^(?:打开|启动|运行|进入|去)(?:一下)?(?:手表上的?|系统)?(?:应用|app|App)?\\s*(?:高德地图|高德|高德地图手表版)$", RegexOption.IGNORE_CASE).matches(rw)) {
            return LocalVoiceCommand(JSONObject().put("action", "open_app").put("target", "高德地图"), "好呀，打开高德地图。")
        }
        return null
    }
}

/** Candidate names returned by Amap's search for a vague destination. */
data class NavCandidate(val name: String, val distance: String = "", val address: String = "")

/** Short-lived local state so the user can pick a numbered candidate on the next turn. */
object LocalNavigationCandidates {
    private const val TTL_MS = 10 * 60 * 1000L
    @Volatile private var items: List<NavCandidate> = emptyList()
    @Volatile private var updatedAt: Long = 0L

    fun set(names: List<String>) {
        items = names.map { NavCandidate(it) }
        updatedAt = System.currentTimeMillis()
    }

    fun fresh(): List<NavCandidate> {
        if (System.currentTimeMillis() - updatedAt > TTL_MS) {
            items = emptyList()
            return emptyList()
        }
        return items
    }

    fun clear() {
        items = emptyList()
        updatedAt = 0L
    }
}

