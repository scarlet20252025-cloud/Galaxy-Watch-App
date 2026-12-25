package com.scarlet.watchagent.model

enum class RunState(val label: String) {
    IDLE("空闲"),
    WORKING("运行中"),
    WAITING_APPROVAL("待审批"),
    ERROR("出错"),
    OFFLINE("离线"),
}

/** One compact step of the current turn (tool call / thinking / reply marker). */
data class AgentStep(
    val seq: Long = 0L,
    val kind: String = "",
    val label: String = "",
    val detail: String = "",
    val status: String = "",
    val isError: Boolean = false,
    val time: String = "",
    val role: String = "",
    val thinking: String = "",
    val text: String = "",
    val tools: List<String> = emptyList(),
)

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
    val model: String = "",
    val provider: String = "",
    val effort: String = "",
    val pinned: Boolean = false,
    val archived: Boolean = false,
    /** Server-computed live activity label, e.g. 深度求索中 / 正在执行 ops_bash / 等待审批. */
    val activity: String = "",
    /** Compact steps of the current turn (only while running, trimmed server-side). */
    val steps: List<AgentStep> = emptyList(),
)

/** Server-declared capabilities (AAP-style negotiation handshake). */
data class AgentCapabilities(
    val protocol: Int = 1,
    val backend: String = "",
    val actions: List<String> = emptyList(),
    val events: Boolean = false,
) {
    fun supports(action: String): Boolean = actions.contains(action)
}

enum class MessageRole { USER, AGENT, SYSTEM }

data class ChatMessage(
    val id: String,
    val role: MessageRole,
    val text: String,
    val time: String,
    val sessionId: String = "",
    val seq: Long = 0L,
    val thinking: String = "",
    val tools: List<String> = emptyList(),
)

data class ApprovalRequest(
    val id: String,
    val sessionId: String,
    val tool: String,
    val summary: String,
    val detail: String,
    val requestedAt: String,
)

/** One model (and its available reasoning efforts) offered by a provider. */
data class ModelInfo(
    val id: String,
    val name: String,
    val efforts: List<String> = emptyList(),
)

data class ModelGroup(
    val provider: String,
    val name: String,
    val models: List<ModelInfo> = emptyList(),
)
