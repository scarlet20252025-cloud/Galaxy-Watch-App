package com.scarlet.watchagent.network

import com.scarlet.watchagent.model.AgentCapabilities
import com.scarlet.watchagent.model.AgentSession
import com.scarlet.watchagent.model.AgentStep
import com.scarlet.watchagent.model.ModelGroup
import com.scarlet.watchagent.model.ModelInfo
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

    /**
     * Full session directory for voice search / opening sessions beyond the
     * few shown in the watch list. Returns null when the gateway does not send
     * the field (old gateway / mock), so the store can keep its last directory.
     */
    fun parseSessionIndex(payload: JSONObject): List<AgentSession>? {
        val array = payload.optJSONArray("session_index") ?: return null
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
        seq = obj.optLong("seq", 0L),
        thinking = obj.optString("thinking", ""),
        tools = stringList(obj.optJSONArray("tools")),
    )

    private fun stringList(arr: org.json.JSONArray?): List<String> {
        if (arr == null) return emptyList()
        val out = ArrayList<String>(arr.length())
        for (i in 0 until arr.length()) {
            val v = arr.optString(i, "")
            if (v.isNotBlank()) out.add(v)
        }
        return out
    }

    fun stepFromJson(obj: JSONObject): AgentStep = AgentStep(
        seq = obj.optLong("seq", 0L),
        kind = obj.optString("kind", ""),
        label = obj.optString("label", ""),
        detail = obj.optString("detail", ""),
        status = obj.optString("status", ""),
        isError = obj.optBoolean("is_error", false),
        time = obj.optString("time", ""),
        role = obj.optString("role", ""),
        thinking = obj.optString("thinking", ""),
        text = obj.optString("text", ""),
        tools = stringList(obj.optJSONArray("tools")),
    )

    fun roleFromWire(value: String): MessageRole = when (value.lowercase()) {
        "user" -> MessageRole.USER
        "system" -> MessageRole.SYSTEM
        "agent", "assistant" -> MessageRole.AGENT
        else -> MessageRole.SYSTEM
    }

    fun sessionPrompt(
        clientMsgId: String,
        sessionId: String,
        text: String,
        mode: String = "queue",
    ): String =
        JSONObject()
            .put("v", 1)
            .put("type", "session.prompt")
            .put("client_msg_id", clientMsgId)
            .put(
                "payload",
                JSONObject()
                    .put("session_id", sessionId)
                    .put("text", text)
                    .put("mode", mode),
            )
            .toString()

    fun sessionRename(sessionId: String, title: String): String =
        JSONObject().put("v", 1).put("type", "session.rename")
            .put("payload", JSONObject().put("session_id", sessionId).put("title", title)).toString()

    fun sessionAction(sessionId: String, action: String): String =
        JSONObject().put("v", 1).put("type", action)
            .put("payload", JSONObject().put("session_id", sessionId)).toString()

    fun sessionCancel(sessionId: String): String =
        JSONObject()
            .put("v", 1)
            .put("type", "session.cancel")
            .put("payload", JSONObject().put("session_id", sessionId))
            .toString()

    fun sessionCreate(workspace: String = ""): String {
        val payload = JSONObject()
        if (workspace.isNotBlank()) payload.put("workspace", workspace)
        return JSONObject()
            .put("v", 1)
            .put("type", "session.create")
            .put("payload", payload)
            .toString()
    }

    fun sessionModel(sessionId: String, provider: String, model: String, effort: String = ""): String =
        JSONObject()
            .put("v", 1)
            .put("type", "session.model")
            .put(
                "payload",
                JSONObject()
                    .put("session_id", sessionId)
                    .put("provider", provider)
                    .put("model", model)
                    .put("effort", effort),
            )
            .toString()

    fun modelsRequest(): String =
        JSONObject().put("v", 1).put("type", "models.request").put("payload", JSONObject()).toString()

    fun parseModels(payload: JSONObject): List<ModelGroup> {
        val arr = payload.optJSONArray("groups") ?: return emptyList()
        val out = ArrayList<ModelGroup>()
        for (i in 0 until arr.length()) {
            val g = arr.optJSONObject(i) ?: continue
            val provider = g.optString("provider", "")
            val models = ArrayList<ModelInfo>()
            g.optJSONArray("models")?.let { ms ->
                for (j in 0 until ms.length()) {
                    val m = ms.optJSONObject(j) ?: continue
                    val efforts = ArrayList<String>()
                    m.optJSONArray("efforts")?.let { es ->
                        for (k in 0 until es.length()) {
                            val e = es.optString(k, "")
                            if (e.isNotBlank()) efforts.add(e)
                        }
                    }
                    models.add(ModelInfo(m.optString("id", ""), m.optString("name", m.optString("id", "")), efforts))
                }
            }
            if (provider.isNotBlank() || models.isNotEmpty()) {
                out.add(ModelGroup(provider, g.optString("name", provider), models))
            }
        }
        return out
    }

    fun ping(ts: Long): String =
        JSONObject()
            .put("v", 1)
            .put("type", "ping")
            .put("ts", ts)
            .toString()

    fun parseCapabilities(payload: JSONObject): AgentCapabilities {
        val obj = payload.optJSONObject("capabilities") ?: return AgentCapabilities()
        val actions = mutableListOf<String>()
        obj.optJSONArray("actions")?.let { arr ->
            for (i in 0 until arr.length()) {
                val s = arr.optString(i, "")
                if (s.isNotBlank()) actions.add(s)
            }
        }
        return AgentCapabilities(
            protocol = obj.optInt("protocol", 1),
            backend = obj.optString("backend", ""),
            actions = actions,
            events = obj.optBoolean("events", false),
        )
    }

    fun watchSession(sessionId: String): String =
        JSONObject().put("v", 1).put("type", "watch.session")
            .put("payload", JSONObject().put("session_id", sessionId)).toString()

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
        model = obj.optString("model", ""),
        provider = obj.optString("provider", ""),
        effort = obj.optString("effort", ""),
        pinned = obj.optBoolean("pinned", false),
        archived = obj.optBoolean("archived", false),
        activity = obj.optString("activity", ""),
        steps = (obj.optJSONArray("steps")?.let { arr ->
            buildList {
                for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { add(stepFromJson(it)) }
            }
        } ?: emptyList()),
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
