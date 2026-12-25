package com.scarlet.watchagent.network

import com.scarlet.watchagent.model.AgentSession
import com.scarlet.watchagent.model.ApprovalRequest
import com.scarlet.watchagent.model.ChatMessage
import com.scarlet.watchagent.model.MessageRole
import com.scarlet.watchagent.model.RunState
import org.json.JSONObject

data class AgentEnvelope(
    val type: String,
    val seq: Long,
    val payload: JSONObject,
)

object AgentProtocol {
    fun parse(text: String): AgentEnvelope? {
        return try {
            val obj = JSONObject(text)
            val type = obj.optString("type")
            if (type.isBlank()) {
                null
            } else {
                AgentEnvelope(
                    type = type,
                    seq = obj.optLong("seq", 0L),
                    payload = obj.optJSONObject("payload") ?: JSONObject(),
                )
            }
        } catch (_: Exception) {
            null
        }
    }

    fun parseSessions(payload: JSONObject): List<AgentSession> {
        val array = payload.optJSONArray("sessions") ?: return emptyList()
        return buildList {
            for (i in 0 until array.length()) {
                array.optJSONObject(i)?.let { add(sessionFromJson(it)) }
            }
        }
    }

    fun parseApprovals(payload: JSONObject): List<ApprovalRequest> {
        val array = payload.optJSONArray("approvals") ?: return emptyList()
        return buildList {
            for (i in 0 until array.length()) {
                array.optJSONObject(i)?.let { add(approvalFromJson(it)) }
            }
        }
    }

    fun parseMessages(payload: JSONObject): List<ChatMessage> {
        val array = payload.optJSONArray("messages") ?: return emptyList()
        return buildList {
            for (i in 0 until array.length()) {
                array.optJSONObject(i)?.let { add(messageFromJson(it)) }
            }
        }
    }

    fun messageFromJson(obj: JSONObject): ChatMessage = ChatMessage(
        id = obj.optString("id"),
        role = roleFromWire(obj.optString("role", "agent")),
        text = obj.optString("text", ""),
        time = obj.optString("time", ""),
        sessionId = obj.optString("session_id", ""),
    )

    fun roleFromWire(value: String): MessageRole = when (value.lowercase()) {
        "user" -> MessageRole.USER
        "system" -> MessageRole.SYSTEM
        "agent", "assistant" -> MessageRole.AGENT
        else -> MessageRole.SYSTEM
    }

    fun sessionPrompt(clientMsgId: String, sessionId: String, text: String): String =
        JSONObject()
            .put("v", 1)
            .put("type", "session.prompt")
            .put("client_msg_id", clientMsgId)
            .put(
                "payload",
                JSONObject()
                    .put("session_id", sessionId)
                    .put("text", text),
            )
            .toString()

    fun historyRequest(sessionId: String, beforeSeq: Long): String =
        JSONObject()
            .put("v", 1)
            .put("type", "history.request")
            .put(
                "payload",
                JSONObject()
                    .put("session_id", sessionId)
                    .put("before_seq", beforeSeq),
            )
            .toString()

    fun sessionFromJson(obj: JSONObject): AgentSession = AgentSession(
        id = obj.optString("id"),
        title = obj.optString("title", "未命名任务"),
        workspace = obj.optString("workspace", ""),
        state = stateFromWire(obj.optString("state", "idle")),
        preview = obj.optString("preview", ""),
        updatedAt = obj.optString("updated_at", ""),
        pendingApprovals = obj.optInt("pending_approvals", 0),
        hasMore = obj.optBoolean("has_more", false),
        beforeSeq = obj.optLong("before_seq", 0L),
    )

    fun approvalFromJson(obj: JSONObject): ApprovalRequest = ApprovalRequest(
        id = obj.optString("id", obj.optString("request_id")),
        sessionId = obj.optString("session_id"),
        tool = obj.optString("tool"),
        summary = obj.optString("summary"),
        detail = obj.optString("detail"),
        requestedAt = obj.optString("requested_at"),
    )

    fun stateFromWire(value: String): RunState = when (value.lowercase()) {
        "working", "running" -> RunState.WORKING
        "waiting_approval", "waiting", "approval" -> RunState.WAITING_APPROVAL
        "error", "failed" -> RunState.ERROR
        "offline" -> RunState.OFFLINE
        else -> RunState.IDLE
    }

    fun hello(lastSeq: Long): String = JSONObject()
        .put("v", 1)
        .put("type", "hello")
        .put("client", "watchagent")
        .put("last_seq", lastSeq)
        .toString()

    fun approvalResponse(clientMsgId: String, requestId: String, decision: String): String =
        JSONObject()
            .put("v", 1)
            .put("type", "approval.respond")
            .put("client_msg_id", clientMsgId)
            .put(
                "payload",
                JSONObject()
                    .put("request_id", requestId)
                    .put("decision", decision),
            )
            .toString()
}
