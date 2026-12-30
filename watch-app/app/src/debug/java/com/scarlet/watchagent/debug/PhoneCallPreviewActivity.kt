package com.scarlet.watchagent.debug

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.wear.compose.material.MaterialTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.scarlet.watchagent.ui.PhoneCallScreen
import com.scarlet.watchagent.voice.VoicePhase
import com.scarlet.watchagent.voice.VoiceUiState
import kotlinx.coroutines.delay

/**
 * Debug-only preview for the phone-mode call screen. It drives a long reply
 * (optionally revealed char-by-char) so the caption auto-scroll can be checked
 * without a live voice call:
 *   adb shell am start -n com.scarlet.watchagent/.debug.PhoneCallPreviewActivity \
 *     --es mode stream|long|short
 * Debug source set only; never part of release.
 */
class PhoneCallPreviewActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val mode = intent.getStringExtra("mode") ?: "stream"
        setContent {
            MaterialTheme {
                val full = "这是电话模式的一段比较长的测试回复。" +
                    "显示区域只有三行左右，超过以后应该从第一行开始平滑自动向上滚动，" +
                    "而不是一下子跳到后半段。" +
                    "滚动速度保持匀速，方便边听边看字幕。" +
                    "如果你看到最后一句，说明自动滚动完整走完了整段文字。" +
                    "后面再来一点内容，确保超出显示上限。" +
                    "最后一句：滚动结束啦。"
                var shown by remember { mutableStateOf(if (mode == "short") "好的，我在听哦。" else "") }
                if (mode == "stream" || mode == "long") {
                    LaunchedEffect(Unit) {
                        if (mode == "stream") {
                            for (i in 1..full.length) {
                                shown = full.substring(0, i)
                                delay(if (i < 26) 80L else 50L)
                            }
                        } else {
                            shown = full
                        }
                    }
                }
                Box(Modifier.fillMaxSize()) {
                    PhoneCallScreen(
                        state = VoiceUiState(
                            phase = VoicePhase.PLAYING,
                            label = "小腕正在说…",
                            transcript = "你给我讲讲这个电话模式字幕怎么滚动",
                            reply = shown,
                        ),
                        muted = false,
                        proactive = true,
                        onToggleMute = {},
                        onToggleProactive = {},
                        onHangUp = { finish() },
                        onRetry = {},
                    )
                }
            }
        }
    }
}
