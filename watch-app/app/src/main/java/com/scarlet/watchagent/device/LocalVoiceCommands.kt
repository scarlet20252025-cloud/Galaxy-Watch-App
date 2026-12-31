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

    fun parse(rawText: String): LocalVoiceCommand? {
        val rw = rawText.trim().trim('，', '。', '！', '!', '？', '?', ' ', '\t', '\n')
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

        // --- Amap Watch: plan a walking/riding route and start navigation
        val mode = if (Regex("骑车|骑行|自行车|单车|bike|cycling", RegexOption.IGNORE_CASE).containsMatchIn(rw)) "ride" else "walk"
        m = Regex("^(?:帮我|给我|请|让|叫)?\\s*(?:用)?\\s*(?:高德(?:地图)?|地图)?\\s*(?:骑行|骑车|步行|走路)?\\s*(?:导航|带路|带我|领路)\\s*(?:一下)?\\s*(?:去|到)\\s*(.+?)\\s*(?:怎么走|吧|呀|好吗)?$").find(rw)
        if (m != null) {
            var dest = m.groupValues[1].trim('：', ':', '，', ',', '。', ' ')
            dest = dest.replace(Regex("^(?:目的地|地点)\\s*"), "")
            if (dest.isNotBlank()) {
                val label = if (mode == "ride") "骑行" else "步行"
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
