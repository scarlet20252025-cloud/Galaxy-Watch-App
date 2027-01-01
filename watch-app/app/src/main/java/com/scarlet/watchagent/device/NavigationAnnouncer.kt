package com.scarlet.watchagent.device

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.scarlet.watchagent.voice.AnnouncementManager

/**
 * Watches the text Amap Watch puts on its navigation HUD through the
 * AccessibilityService and speaks turns / distance milestones with Xiaowan's
 * voice (AnnouncementManager -> ProactiveSpeaker -> GPT-SoVITS).
 *
 * Amap Watch's embedded TTS does not reliably trigger on Wear OS 7, so this
 * gives the user spoken turn-by-turn navigation without modifying Amap.
 * It never sleeps in a busy loop: announcements are only computed when the
 * accessibility service receives a HUD content-change event.
 */
object NavigationAnnouncer {
    private const val TAG = "NavigationAnnouncer"
    private const val MIN_REPEAT_MS = 8_000L
    private const val SPEAK_WITHIN_METERS = 100

    private var lastActionKey = ""
    private var lastBucket = 9
    private var lastSpokenAt = 0L
    private var lastSpokenText = ""
    @Volatile private var navigationVisible = false

    private val distanceRegex = Regex("(\\d+(?:\\.\\d+)?)\\s*(公里|千米|km|KM|米|m)")
    private val stripRegex = Regex("\\d+(?:\\.\\d+)?\\s*(?:公里|千米|km|KM|米|m)")

    /** Called whenever Amap's navigation HUD nodes are present. */
    fun onHud(context: Context, title: String?, extra: String? = null) {
        val cleanTitle = title?.trim().orEmpty()
        val cleanExtra = extra?.trim().orEmpty()
        if (cleanTitle.isBlank() && cleanExtra.isBlank()) return
        navigationVisible = true
        val now = SystemClock.elapsedRealtime()
        val key = actionKey(cleanTitle.ifBlank { cleanExtra })
        val meters = distanceMeters(cleanTitle.ifBlank { cleanExtra })
        val bucket = bucketOf(meters)
        val actionChanged = key != lastActionKey
        val approaching = bucket < lastBucket && bucket <= 2
        val due = actionChanged || (approaching && now - lastSpokenAt >= MIN_REPEAT_MS)
        if (!due) {
            lastBucket = minOf(lastBucket, bucket)
            return
        }
        var speak = cleanTitle
        if (cleanExtra.isNotBlank() && !speak.contains(cleanExtra) && !cleanExtra.contains(speak)) {
            speak = if (speak.isBlank()) cleanExtra else "$speak，$cleanExtra"
        }
        if (speak.isBlank()) return
        if (speak == lastSpokenText && now - lastSpokenAt < MIN_REPEAT_MS) return
        val ok = AnnouncementManager.speakOrQueue(context.applicationContext, "导航：$speak", "navigation")
        Log.i(TAG, "navigation announce ok=$ok action='${key}' meters=$meters bucket=$bucket text='${speak.take(60)}'")
        lastActionKey = key
        lastBucket = bucket
        lastSpokenAt = now
        lastSpokenText = speak
    }

    /** Amap is no longer showing a navigation HUD: allow the next session to announce again. */
    fun reset() {
        lastActionKey = ""
        lastBucket = 9
        lastSpokenAt = 0L
        lastSpokenText = ""
        navigationVisible = false
    }

    fun isNavigationVisible(): Boolean = navigationVisible

    private fun distanceMeters(text: String): Int? {
        val m = distanceRegex.find(text) ?: return null
        val value = m.groupValues[1].toDoubleOrNull() ?: return null
        val unit = m.groupValues[2]
        return if (unit == "公里" || unit == "千米" || unit.equals("km", true)) {
            (value * 1000).toInt()
        } else {
            value.toInt()
        }
    }

    private fun actionKey(text: String): String {
        val stripped = text.replace(stripRegex, "").replace(Regex("[，,。.;；:：\\s]+"), " ").trim()
        return stripped.ifBlank { text.replace(Regex("\\s+"), " ").trim() }
    }

    private fun bucketOf(meters: Int?): Int = when {
        meters == null -> 9
        meters <= 20 -> 0
        meters <= 50 -> 1
        meters <= SPEAK_WITHIN_METERS -> 2
        meters <= 200 -> 3
        else -> 4
    }
}
