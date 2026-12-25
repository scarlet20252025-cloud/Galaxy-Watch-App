package com.scarlet.watchagent.model

enum class RunState(val label: String) {
    IDLE("空闲"),
    WORKING("运行中"),
    WAITING_APPROVAL("待审批"),
    ERROR("出错"),
    OFFLINE("离线"),
}

data class AgentSession(
    val id: String,
    val title: String,
    val workspace: String,
    val state: RunState,
    val preview: String,
    val updatedAt: String,
    val pendingApprovals: Int = 0,
    val hasMore: Boolean = false,
    val beforeSeq: Long = 0L,
)

enum class MessageRole { USER, AGENT, SYSTEM }

data class ChatMessage(
    val id: String,
    val role: MessageRole,
    val text: String,
    val time: String,
    val sessionId: String = "",
)

data class ApprovalRequest(
    val id: String,
    val sessionId: String,
    val tool: String,
    val summary: String,
    val detail: String,
    val requestedAt: String,
)
