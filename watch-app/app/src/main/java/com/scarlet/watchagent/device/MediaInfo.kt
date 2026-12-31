package com.scarlet.watchagent.device

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.util.Log
import com.scarlet.watchagent.voice.WatchNotificationRelayService
import org.json.JSONObject

/**
 * Read-only snapshot of the active media session (NetEase Cloud Music watch
 * preferred) for voice context. Uses the notification-listener grant already
 * held by WatchNotificationRelayService; no Google services involved.
 */
object MediaInfo {
    private const val TAG = "MediaInfo"
    private const val PKG_MUSIC = "com.netease.cloudmusic.watch"

    fun current(context: Context): JSONObject? {
        val msm = context.getSystemService(MediaSessionManager::class.java) ?: return null
        val listener = ComponentName(context, WatchNotificationRelayService::class.java)
        val sessions = runCatching { msm.getActiveSessions(listener) }.getOrNull() ?: return null
        if (sessions.isEmpty()) return null
        val c = sessions.firstOrNull { it.packageName == PKG_MUSIC } ?: run {
            sessions.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
                ?: sessions.firstOrNull { !it.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE).isNullOrBlank() }
                ?: return null
        }
        val md = c.metadata
        val st = c.playbackState?.state ?: PlaybackState.STATE_NONE
        val stateName = when (st) {
            PlaybackState.STATE_PLAYING -> "playing"
            PlaybackState.STATE_PAUSED -> "paused"
            PlaybackState.STATE_STOPPED -> "stopped"
            PlaybackState.STATE_BUFFERING -> "buffering"
            else -> "idle"
        }
        return runCatching {
            JSONObject()
                .put("package", c.packageName)
                .put("title", md?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: "")
                .put("artist", md?.getString(MediaMetadata.METADATA_KEY_ARTIST)
                    ?: md?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST) ?: "")
                .put("playing", st == PlaybackState.STATE_PLAYING)
                .put("state", stateName)
        }.onFailure { Log.w(TAG, "snapshot failed: ${it.message}") }.getOrNull()
    }
}
