package com.scarlet.watchagent.debug

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import com.scarlet.watchagent.voice.VoiceOrbView
import com.scarlet.watchagent.voice.VoicePhase
import com.scarlet.watchagent.voice.VoiceUiState
import kotlinx.coroutines.delay

/** Debug-only harness to render VoiceOrbView with deterministic sample states. */
class VoicePreviewActivity : ComponentActivity() {
    private val longReply = "这是一条专门用来验证语音助手字幕稳定性的长回复。第一页应该保持固定字号、左对齐和固定行距，" +
        "不再随着文字到达而重新居中或者缩小。轻点右半边翻到下一页，左半边返回上一页，双击仍然可以退出语音助手。" +
        "后面继续补充更多内容，确保这段回复会分成多页显示，并且每一页的文字都沿着圆形屏幕的安全宽度自然换行，" +
        "不会被表圈裁掉。最后再加一句，让回复至少有三页，方便检查翻页圆点和稳定布局。"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val mode = intent.getStringExtra("mode") ?: "reply"
        setContent {
            val ctx = LocalContext.current
            val orb = remember { VoiceOrbView(ctx).also { it.setOnCancelListener { finish() } } }
            LaunchedEffect(mode) {
                when (mode) {
                    "reply" -> orb.setState(VoiceUiState(
                        phase = VoicePhase.PLAYING, label = "正在接收回复…",
                        transcript = "用户刚才说的指令", reply = longReply,
                    ))
                    "partial" -> orb.setState(VoiceUiState(
                        phase = VoicePhase.PLAYING, label = "正在播放回复…可直接说话",
                        transcript = "这是下一轮识别中的不完整片段", reply = longReply,
                    ))
                    "short" -> orb.setState(VoiceUiState(
                        phase = VoicePhase.PLAYING, label = "正在回答…",
                        transcript = "用户刚才说的指令", reply = "已经帮你处理好了。",
                    ))
                    "transcript" -> orb.setState(VoiceUiState(
                        phase = VoicePhase.RECORDING, label = "请说指令…",
                        transcript = "这是一段正在识别中的长文字，它会随着语音识别逐渐变长，但显示区域和字号保持固定，只显示最新一页，不再上下乱跳。",
                        reply = longReply,
                    ))
                    "grow" -> {
                        val parts = listOf(
                            "帮我看看手表", "帮我看看手表上的消息", "帮我看看手表上的消息和待审批",
                            "帮我看看手表上的消息和待审批，然后告诉我最新进展", "帮我看看手表上的消息和待审批，然后告诉我最新进展和下一步建议",
                        )
                        for (p in parts) {
                            orb.setState(VoiceUiState(phase = VoicePhase.RECORDING, label = "请说指令…", transcript = p))
                            delay(900)
                        }
                    }
                }
            }
            AndroidView(factory = { orb }, modifier = Modifier.fillMaxSize())
        }
    }
}
