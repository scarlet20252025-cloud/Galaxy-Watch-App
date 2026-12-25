package com.scarlet.watchagent.data

import com.scarlet.watchagent.model.AgentSession
import com.scarlet.watchagent.model.ApprovalRequest
import com.scarlet.watchagent.model.ChatMessage
import com.scarlet.watchagent.model.MessageRole
import com.scarlet.watchagent.model.RunState

/** Local mock data for the first UI shell. No network yet. */
object MockData {
    val sessions: List<AgentSession> = listOf(
        AgentSession(
            id = "s1",
            title = "修手表配对脚本",
            workspace = "Galaxy-Watch-App",
            state = RunState.WAITING_APPROVAL,
            preview = "需要允许执行 adb connect …",
            updatedAt = "13:42",
            pendingApprovals = 1,
        ),
        AgentSession(
            id = "s2",
            title = "网关 WSS 协议",
            workspace = "watch-gateway",
            state = RunState.WORKING,
            preview = "正在实现 snapshot / delta 重连…",
            updatedAt = "13:40",
        ),
        AgentSession(
            id = "s3",
            title = "语音链路 PoC",
            workspace = "voice-poc",
            state = RunState.IDLE,
            preview = "上次：Opus 24kbps 回放正常",
            updatedAt = "12:15",
        ),
        AgentSession(
            id = "s4",
            title = "表盘 Agent Pulse",
            workspace = "watch-face",
            state = RunState.ERROR,
            preview = "WFF 校验失败：缺少 Preview",
            updatedAt = "11:02",
        ),
    )

    val approvals: List<ApprovalRequest> = listOf(
        ApprovalRequest(
            id = "a1",
            sessionId = "s1",
            tool = "shell",
            summary = "运行 adb connect 192.168.137.184:44357",
            detail = "adbd 无线调试已打开。允许后会把当前电脑连到手表；\n仅本次生效，不提供「总是允许」。",
            requestedAt = "13:42",
        ),
        ApprovalRequest(
            id = "a2",
            sessionId = "s2",
            tool = "write_file",
            summary = "写入 Gateway.kt 的 snapshot 逻辑",
            detail = "路径：app/src/main/.../Gateway.kt\n+42 行 / -3 行\n内容：首次连接发送全量快照，重连带 last_seq。",
            requestedAt = "13:41",
        ),
    )

    val messagesBySession: Map<String, List<ChatMessage>> = mapOf(
        "s1" to listOf(
            ChatMessage("m1", MessageRole.USER, "帮我把这个端口连上 192.168.137.184:44357", "13:40"),
            ChatMessage("m2", MessageRole.AGENT, "收到。先确认 adbd 正在监听，再执行 adb connect。需要你点一下批准。", "13:41"),
            ChatMessage("m3", MessageRole.SYSTEM, "审批请求已发送：shell / adb connect", "13:42"),
        ),
        "s2" to listOf(
            ChatMessage("m4", MessageRole.USER, "控制面 WSS 先按快照+增量做，断线要能补齐。", "13:30"),
            ChatMessage("m5", MessageRole.AGENT, "方案：session.snapshot 带 seq；之后 *.delta 带 seq 递增；重连带 last_seq；客户端消息带 client_msg_id 幂等。", "13:34"),
            ChatMessage("m6", MessageRole.AGENT, "正在写 Gateway.kt；写文件前会发审批请求。", "13:40"),
        ),
        "s3" to listOf(
            ChatMessage("m7", MessageRole.USER, "语音先做按住说话，半双工。", "11:50"),
            ChatMessage("m8", MessageRole.AGENT, "链路：16k PCM → Opus 24kbps/20ms → WSS /ws/voice → ASR/LLM/TTS → 回播。第一版不做 AEC。", "11:55"),
            ChatMessage("m9", MessageRole.SYSTEM, "最近一次：3 秒语音往返 1.8s，回放正常。", "12:15"),
        ),
        "s4" to listOf(
            ChatMessage("m10", MessageRole.USER, "表盘放状态和待审批数量就行，别在表盘上审批。", "10:50"),
            ChatMessage("m11", MessageRole.AGENT, "收到，按 Agent Pulse 方案做；正在校验 WFF XML。", "10:58"),
            ChatMessage("m12", MessageRole.SYSTEM, "错误：watch_face_info.xml 缺少 Preview 资源", "11:02"),
        ),
    )
}
