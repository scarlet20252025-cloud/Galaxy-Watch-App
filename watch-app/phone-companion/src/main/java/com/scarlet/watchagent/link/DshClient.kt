package com.scarlet.watchagent.link

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * Remote DeepSeek Harness client for 小腕中枢.
 *
 * Speaks the same v1 gateway protocol as WatchAgent (/ws/agent): hello -> snapshot,
 * session.delta / message.upsert / approval.* pushes; session.prompt / steer / queue,
 * approval.respond, history.request, models.request, session.create/model/rename/pin/
 * archive/cancel. Chat attachments use file.upload / file.upload.result (base64 body,
 * written into the session workspace by the relay's POST /api/upload).
 * The app connects to the public hub (wss://...:10020/ws/phone) or
 * the LAN gateway (ws://<pc>:8765/ws/agent). Bearer token comes from a pairing code
 * (`POST /pair`) or manual entry. Public TLS certificate is pinned to the same
 * SHA-256 as WatchAgent.
 */
enum class DshStatus { DISCONNECTED, CONNECTING, CONNECTED, RECONNECTING, ERROR }

data class DshSession(
    val id: String,
    val title: String,
    val workspace: String = "",
    val state: String = "idle",
    val preview: String = "",
    val updatedAt: String = "",
    val pendingApprovals: Int = 0,
    val hasMore: Boolean = false,
    val beforeSeq: Long = 0L,
    val model: String = "",
    val provider: String = "",
    val effort: String = "",
    val pinned: Boolean = false,
    val archived: Boolean = false,
    val activity: String = "",
) {
    val working: Boolean get() = state == "working" || state == "running"
    val waitingApproval: Boolean get() = state == "waiting_approval" || state == "waiting" || state == "approval"
    val stateLabel: String get() = when (state.lowercase()) {
        "working", "running" -> "运行中"
        "waiting_approval", "waiting", "approval" -> "待审批"
        "error", "failed" -> "出错"
        "offline" -> "离线"
        else -> "空闲"
    }
}

data class DshMessage(
    val id: String,
    val role: String,
    val text: String,
    val time: String = "",
    val sessionId: String = "",
    val seq: Long = 0L,
    val thinking: String = "",
    val tools: List<String> = emptyList(),
) {
    val isUser: Boolean get() = role == "user"
    val isSystem: Boolean get() = role == "system"
}

data class DshApproval(
    val id: String,
    val sessionId: String,
    val tool: String,
    val summary: String,
    val detail: String = "",
    val requestedAt: String = "",
    val sessionTitle: String = "",
)

data class DshModel(val id: String, val name: String, val efforts: List<String> = emptyList())
data class DshModelGroup(val provider: String, val name: String, val models: List<DshModel> = emptyList())

data class DshState(
    val endpoint: String = DshClient.DEFAULT_ENDPOINT,
    val token: String = "",
    val status: DshStatus = DshStatus.DISCONNECTED,
    val detail: String = "",
    val lastSeq: Long = 0L,
    val backend: String = "",
    val actions: Set<String> = emptySet(),
    val sessions: List<DshSession> = emptyList(),
    val directory: List<DshSession> = emptyList(),
    val approvals: List<DshApproval> = emptyList(),
    val models: List<DshModelGroup> = emptyList(),
    val activeSessionId: String = "",
    val messages: Map<String, List<DshMessage>> = emptyMap(),
    val historyHasMore: Map<String, Boolean> = emptyMap(),
    val historyBefore: Map<String, Long> = emptyMap(),
    val historyLoading: Set<String> = emptySet(),
    val error: String = "",
    val rttMs: Long = 0L,
    val updatedAt: Long = 0L,
    /** True while a file.upload request is waiting for file.upload.result. */
    val uploading: Boolean = false,
    /** Human-readable progress line for the composer (e.g. 正在上传 photo_x.jpg…). */
    val uploadStatus: String = "",
) {
    /** Directory + live rows merged, live values winning. */
    fun mergedSessions(includeArchived: Boolean = false): List<DshSession> {
        val map = LinkedHashMap<String, DshSession>()
        for (s in directory) map[s.id] = s
        for (s in sessions) {
            val old = map[s.id]
            map[s.id] = if (old == null) s else s.copy(
                title = s.title.ifBlank { old.title },
                workspace = s.workspace.ifBlank { old.workspace },
                preview = s.preview.ifBlank { old.preview },
                updatedAt = s.updatedAt.ifBlank { old.updatedAt },
                state = if (s.state.isBlank() || s.state == "idle") old.state else s.state,
            )
        }
        val out = map.values.filter { includeArchived || !it.archived }
        return out.sortedWith(compareByDescending<DshSession> { it.pinned }.thenByDescending { it.updatedAt })
    }
}

object DshClient {
    // Public hub: phone uses its own channel so its gateway backend connection
    // (and watch_targets) is independent from the watch's /ws/agent channel.
    const val DEFAULT_ENDPOINT = "wss://39.108.93.52:10020/ws/phone"
    const val LAN_ENDPOINT = "wss://192.168.3.36:8765/ws/agent"
    private const val CERT_SHA256 = "dd60fb755d62d0ce2c5fba5ad2a40d3e74de221331f0421e4b58a7a93545233a"
    private const val PREFS = "hub_dsh"
    private const val UPLOAD_TIMEOUT_MS = 45_000L

    var state by mutableStateOf(DshState())
        private set

    /** Current upload state, readable from Compose without touching [DshState]. */
    val isUploading: Boolean get() = state.uploading
    val uploadStatus: String get() = state.uploadStatus

    private class PendingUpload(
        val sessionId: String,
        val name: String,
        val callback: (Boolean, String, String) -> Unit,
        val timeout: Runnable,
    )

    private val pendingUploads = HashMap<String, PendingUpload>()

    private val main = Handler(Looper.getMainLooper())
    private var app: Context? = null
    private var socket: WebSocket? = null
    private var manualClosed = true
    private var attempt = 0
    private var reconnectRunnable: Runnable? = null
    private var pingRunnable: Runnable? = null
    private var lastServerAt = 0L
    private var initialized = false
    private var plainClient: OkHttpClient? = null
    private var pinnedClient: OkHttpClient? = null

    fun init(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val ctx = context.applicationContext
            app = ctx
            val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            state = state.copy(
                endpoint = p.getString("endpoint", DEFAULT_ENDPOINT) ?: DEFAULT_ENDPOINT,
                token = p.getString("token", "") ?: "",
            )
            initialized = true
        }
    }

    /** Start a saved connection if we have a token and no socket. */
    fun startIfConfigured() {
        main.post {
            if (state.token.isNotBlank() && socket == null && manualClosed) connect()
        }
    }

    fun saveEndpoint(endpoint: String) {
        val clean = endpoint.trim().ifBlank { DEFAULT_ENDPOINT }
        main.post {
            state = state.copy(endpoint = clean)
            app?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()?.putString("endpoint", clean)?.apply()
        }
    }

    fun saveToken(token: String) {
        val clean = token.trim()
        main.post {
            state = state.copy(token = clean)
            app?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()?.putString("token", clean)?.apply()
        }
    }

    fun connect(endpoint: String? = null, token: String? = null) {
        endpoint?.let { saveEndpoint(it) }
        token?.let { saveToken(it) }
        main.post {
            val ep = state.endpoint.trim().ifBlank { DEFAULT_ENDPOINT }
            manualClosed = false
            attempt = 0
            reconnectRunnable?.let { main.removeCallbacks(it) }
            reconnectRunnable = null
            open(ep)
        }
    }

    fun disconnect() {
        main.post {
            manualClosed = true
            reconnectRunnable?.let { main.removeCallbacks(it) }
            reconnectRunnable = null
            pingRunnable?.let { main.removeCallbacks(it) }
            pingRunnable = null
            val ws = socket
            socket = null
            runCatching { ws?.close(1000, "user") }
            failPendingUploads("已断开连接，上传未完成")
            state = state.copy(status = DshStatus.DISCONNECTED, detail = "已断开")
        }
    }

    private fun open(endpoint: String) {
        state = state.copy(
            status = if (attempt == 0) DshStatus.CONNECTING else DshStatus.RECONNECTING,
            detail = if (attempt == 0) "正在连接…" else "第 ${attempt} 次重连…",
            error = "",
        )
        val request = try {
            val b = Request.Builder().url(endpoint)
            if (state.token.isNotBlank()) b.header("Authorization", "Bearer ${state.token}")
            b.build()
        } catch (e: Exception) {
            state = state.copy(status = DshStatus.ERROR, detail = "地址无效", error = e.message ?: "地址无效")
            return
        }
        socket = clientFor(endpoint).newWebSocket(request, listener)
    }

    /** POST <origin>/pair {"code":"123456"} -> {"token":"..."} and connect. */
    fun pairAndConnect(code: String, callback: (Boolean, String) -> Unit) {
        val endpoint = state.endpoint.trim().ifBlank { DEFAULT_ENDPOINT }
        val base = when {
            endpoint.startsWith("wss://") -> "https://" + endpoint.removePrefix("wss://")
            endpoint.startsWith("ws://") -> "http://" + endpoint.removePrefix("ws://")
            else -> endpoint
        }
        val cut = base.indexOf("/ws/")
        val origin = (if (cut >= 0) base.substring(0, cut) else base).trimEnd('/')
        val body = JSONObject().put("code", code.trim()).toString().toRequestBody("application/json; charset=utf-8".toMediaType())
        val req = Request.Builder().url("$origin/pair").post(body).build()
        clientFor("$origin/").newBuilder().callTimeout(15, TimeUnit.SECONDS).readTimeout(12, TimeUnit.SECONDS).build()
            .newCall(req).enqueue(object : okhttp3.Callback {
                override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                    main.post { callback(false, e.message ?: "网络错误") }
                }
                override fun onResponse(call: okhttp3.Call, response: Response) {
                    val text = response.body?.string() ?: ""
                    val obj = runCatching { JSONObject(text) }.getOrNull() ?: JSONObject()
                    val token = obj.optString("token", "")
                    val ok = response.isSuccessful && token.isNotBlank()
                    main.post {
                        if (ok) {
                            saveToken(token)
                            connect()
                            callback(true, "配对成功")
                        } else callback(false, obj.optString("error", "HTTP ${response.code}"))
                    }
                }
            })
    }

    private val listener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            main.post {
                if (socket !== webSocket) { webSocket.close(1000, "stale"); return@post }
                manualClosed = false
                attempt = 0
                lastServerAt = System.currentTimeMillis()
                state = state.copy(status = DshStatus.CONNECTED, detail = "已连接", error = "")
                webSocket.send(hello())
                val sid = state.activeSessionId
                if (sid.isNotBlank()) webSocket.send(watchSession(sid))
                startPing(webSocket)
            }
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            lastServerAt = System.currentTimeMillis()
            val obj = runCatching { JSONObject(text) }.getOrNull() ?: return
            val type = obj.optString("type")
            if (type.isBlank()) return
            val seq = obj.optLong("seq", 0L)
            val payload = obj.optJSONObject("payload") ?: JSONObject()
            main.post { if (socket === webSocket) handle(type, seq, payload) }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            main.post {
                if (socket === webSocket) {
                    socket = null
                    stopPing()
                    failPendingUploads("连接已断开，上传未完成")
                    scheduleReconnect(reason)
                }
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            main.post {
                if (socket !== webSocket) return@post
                socket = null
                stopPing()
                val msg = when {
                    response?.code == 401 -> "认证失败：令牌无效或缺失，请重新配对/填写令牌"
                    response != null -> "HTTP ${response.code}: ${t.message}"
                    else -> t.message ?: t.javaClass.simpleName
                }
                failPendingUploads("连接已断开，上传未完成")
                state = state.copy(error = msg, detail = msg)
                scheduleReconnect(msg)
            }
        }
    }

    private fun scheduleReconnect(reason: String) {
        if (manualClosed) return
        if (reconnectRunnable != null) return
        val delay = when (attempt) { 0 -> 1000L; 1 -> 2000L; 2 -> 4000L; 3 -> 8000L; else -> 15000L }
        attempt += 1
        state = state.copy(status = DshStatus.RECONNECTING, detail = "连接中断（$reason），${delay / 1000} 秒后重连…")
        val r = Runnable { reconnectRunnable = null; if (!manualClosed) open(state.endpoint) }
        reconnectRunnable = r
        main.postDelayed(r, delay)
    }

    private fun startPing(ws: WebSocket) {
        stopPing()
        val r = object : Runnable {
            override fun run() {
                if (socket !== ws || manualClosed) return
                if (System.currentTimeMillis() - lastServerAt > 90_000L) {
                    ws.close(1000, "watchdog"); return
                }
                runCatching { ws.send(JSONObject().put("v", 1).put("type", "ping").put("ts", System.currentTimeMillis()).toString()) }
                main.postDelayed(this, 20_000L)
            }
        }
        pingRunnable = r
        main.postDelayed(r, 20_000L)
    }

    private fun stopPing() {
        pingRunnable?.let { main.removeCallbacks(it) }
        pingRunnable = null
    }

    private fun sendOrFail(text: String): Boolean {
        val ws = socket
        if (ws == null || state.status != DshStatus.CONNECTED) {
            state = state.copy(error = "尚未连接 DSH 网关")
            return false
        }
        return runCatching { ws.send(text) }.getOrDefault(false)
    }

    // ---------------------------------------------------------------- ui actions

    fun openSession(sessionId: String) {
        main.post {
            state = state.copy(activeSessionId = sessionId)
            val ws = socket
            if (ws != null && state.status == DshStatus.CONNECTED) ws.send(watchSession(sessionId))
            if (state.models.isEmpty()) requestModels()
        }
    }

    fun closeSession() {
        main.post { state = state.copy(activeSessionId = "") }
    }

    fun loadOlder(sessionId: String) {
        main.post {
            if (sessionId.isBlank() || sessionId in state.historyLoading) return@post
            val before = state.historyBefore[sessionId] ?: 0L
            if (before <= 0L) return@post
            state = state.copy(historyLoading = state.historyLoading + sessionId)
            sendOrFail(JSONObject().put("v", 1).put("type", "history.request")
                .put("payload", JSONObject().put("session_id", sessionId).put("before_seq", before)).toString())
                .let { if (!it) state = state.copy(historyLoading = state.historyLoading - sessionId) }
        }
    }

    fun sendPrompt(sessionId: String, text: String, mode: String = "queue"): Boolean {
        val clean = text.trim()
        if (sessionId.isBlank() || clean.isEmpty()) return false
        val cid = "phone-" + UUID.randomUUID().toString()
        val now = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date())
        main.post {
            val cur = state.messages[sessionId] ?: emptyList()
            val seq = (cur.maxOfOrNull { it.seq } ?: 0L) + 1L
            val optimistic = DshMessage(cid, "user", clean, time = now, sessionId = sessionId, seq = seq)
            state = state.copy(messages = state.messages + (sessionId to (cur + optimistic)))
        }
        val ok = sendOrFail(JSONObject().put("v", 1).put("type", "session.prompt").put("client_msg_id", cid)
            .put("payload", JSONObject().put("session_id", sessionId).put("text", clean).put("mode", mode)).toString())
        if (!ok) {
            main.post {
                val cur = state.messages[sessionId] ?: emptyList()
                state = state.copy(messages = state.messages + (sessionId to cur.filterNot { it.id == cid }))
            }
        }
        return ok
    }

    fun cancelSession(sessionId: String) = sendOrFail(JSONObject().put("v", 1).put("type", "session.cancel")
        .put("payload", JSONObject().put("session_id", sessionId)).toString())

    fun createSession(workspace: String = "") {
        val payload = JSONObject().apply { if (workspace.isNotBlank()) put("workspace", workspace) }
        sendOrFail(JSONObject().put("v", 1).put("type", "session.create").put("payload", payload).toString())
    }

    fun renameSession(sessionId: String, title: String) = sendOrFail(JSONObject().put("v", 1).put("type", "session.rename")
        .put("payload", JSONObject().put("session_id", sessionId).put("title", title.trim())).toString())

    fun sessionAction(sessionId: String, action: String) = sendOrFail(JSONObject().put("v", 1).put("type", action)
        .put("payload", JSONObject().put("session_id", sessionId)).toString())

    fun setModel(sessionId: String, provider: String, model: String, effort: String = "") = sendOrFail(
        JSONObject().put("v", 1).put("type", "session.model").put("payload",
            JSONObject().put("session_id", sessionId).put("provider", provider).put("model", model).put("effort", effort)).toString())

    fun requestModels() = sendOrFail(JSONObject().put("v", 1).put("type", "models.request").put("payload", JSONObject()).toString())

    fun respondApproval(requestId: String, decision: String) {
        val cid = "phone-" + UUID.randomUUID().toString()
        val ok = sendOrFail(JSONObject().put("v", 1).put("type", "approval.respond").put("client_msg_id", cid)
            .put("payload", JSONObject().put("request_id", requestId).put("decision", decision)).toString())
        if (ok) main.post { state = state.copy(approvals = state.approvals.filterNot { it.id == requestId }) }
    }

    /**
     * Upload one file into [sessionId]'s DSH workspace.
     *
     * Sends `file.upload` (payload: session_id / name / base64) and waits up to 45 s for
     * `file.upload.result`. [callback] is always invoked on the main thread:
     * `(ok, path, error)` where `path` is the relay-returned relative path (falls back
     * to the final file name) and `error` is empty on success. While an upload is in
     * flight [state].uploading is true and a second call is rejected immediately.
     * JSON encoding of the (multi-MB) base64 body happens off the main thread.
     */
    fun uploadFile(sessionId: String, name: String, base64: String, callback: (Boolean, String, String) -> Unit) {
        val sid = sessionId.trim()
        val cleanName = name.trim()
        if (sid.isEmpty() || cleanName.isEmpty() || base64.isEmpty()) {
            main.post { callback(false, "", "会话或文件内容为空") }
            return
        }
        val cid = "phone-" + UUID.randomUUID().toString()
        main.post {
            if (state.uploading) {
                callback(false, "", "已有文件正在上传，请稍候")
                return@post
            }
            state = state.copy(uploading = true, uploadStatus = "正在上传 $cleanName…", error = "")
            Thread({
                val frame = runCatching {
                    JSONObject().put("v", 1).put("type", "file.upload").put("client_msg_id", cid)
                        .put("payload", JSONObject().put("session_id", sid).put("name", cleanName).put("base64", base64))
                        .toString()
                }.getOrNull()
                main.post {
                    fun fail(msg: String) {
                        state = state.copy(uploading = false, uploadStatus = "", error = msg)
                        callback(false, "", msg)
                    }
                    if (frame == null) {
                        fail("无法构造上传请求")
                        return@post
                    }
                    val ws = socket
                    if (ws == null || state.status != DshStatus.CONNECTED) {
                        fail("尚未连接 DSH 网关")
                        return@post
                    }
                    if (!runCatching { ws.send(frame) }.getOrDefault(false)) {
                        fail("发送上传请求失败")
                        return@post
                    }
                    val timeout = Runnable {
                        val p = pendingUploads.remove(cid) ?: return@Runnable
                        state = state.copy(uploading = false, uploadStatus = "", error = "上传超时")
                        runCatching { p.callback(false, "", "上传超时（${UPLOAD_TIMEOUT_MS / 1000} 秒），请检查网络后重试") }
                    }
                    pendingUploads[cid] = PendingUpload(sid, cleanName, callback, timeout)
                    main.postDelayed(timeout, UPLOAD_TIMEOUT_MS)
                }
            }, "dsh-upload-encode").start()
        }
    }

    /** Fail every in-flight upload (disconnect / heartbeat loss) and clear the busy flag. */
    private fun failPendingUploads(reason: String) {
        if (pendingUploads.isEmpty()) {
            if (state.uploading) state = state.copy(uploading = false, uploadStatus = "")
            return
        }
        val list = pendingUploads.values.toList()
        pendingUploads.clear()
        for (p in list) {
            main.removeCallbacks(p.timeout)
            runCatching { p.callback(false, "", reason) }
        }
        state = state.copy(uploading = false, uploadStatus = "", error = state.error.ifBlank { reason })
    }

    // ---------------------------------------------------------------- inbound

    private fun handle(type: String, seq: Long, payload: JSONObject) {
        when (type) {
            "snapshot" -> {
                val sessions = parseSessions(payload.optJSONArray("sessions"))
                val index = payload.optJSONArray("session_index")?.let { parseSessions(it) } ?: state.directory
                val approvals = parseApprovals(payload)
                val grouped = HashMap<String, MutableList<DshMessage>>()
                payload.optJSONArray("messages")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val m = parseMessage(arr.optJSONObject(i) ?: continue) ?: continue
                        if (m.sessionId.isNotBlank()) grouped.getOrPut(m.sessionId) { ArrayList() }.add(m)
                    }
                }
                val msgs = state.messages.toMutableMap()
                for ((sid, list) in grouped) msgs[sid] = list.sortedBy { it.seq }.dedupeByText()
                val cap = payload.optJSONObject("capabilities")
                val actions = HashSet<String>()
                cap?.optJSONArray("actions")?.let { for (i in 0 until it.length()) actions.add(it.optString(i)) }
                state = state.copy(
                    lastSeq = maxOf(state.lastSeq, seq), sessions = sessions, directory = index,
                    approvals = approvals, messages = msgs, backend = cap?.optString("backend", "") ?: "",
                    actions = actions, updatedAt = System.currentTimeMillis(),
                    historyHasMore = state.historyHasMore + sessions.associate { it.id to it.hasMore },
                    historyBefore = state.historyBefore + sessions.associate { it.id to it.beforeSeq },
                )
            }
            "session.delta" -> {
                val s = payload.optJSONObject("session") ?: payload
                val session = parseSession(s) ?: return
                val sessions = upsertSession(state.sessions, session)
                val dir = upsertSession(state.directory, session.copy(activity = "", preview = ""))
                state = state.copy(sessions = sessions, directory = dir, updatedAt = System.currentTimeMillis())
            }
            "message.upsert" -> {
                val m = parseMessage(payload.optJSONObject("message") ?: payload) ?: return
                if (m.sessionId.isBlank()) return
                val cur = state.messages[m.sessionId] ?: emptyList()
                val next = if (cur.any { it.id == m.id }) cur.map { if (it.id == m.id) m else it } else cur + m
                state = state.copy(messages = state.messages + (m.sessionId to next.sortedBy { it.seq }.dedupeByText()),
                    lastSeq = maxOf(state.lastSeq, seq), updatedAt = System.currentTimeMillis())
            }
            "approval.requested" -> {
                val a = parseApproval(payload.optJSONObject("approval") ?: payload) ?: return
                val list = state.approvals.filterNot { it.id == a.id } + a
                state = state.copy(approvals = list, updatedAt = System.currentTimeMillis())
                HubNotifier.notifyApproval(app, a)
            }
            "approval.resolved" -> {
                val id = payload.optString("request_id", payload.optString("id"))
                if (id.isNotBlank()) state = state.copy(approvals = state.approvals.filterNot { it.id == id })
            }
            "models.list" -> {
                val groups = ArrayList<DshModelGroup>()
                payload.optJSONArray("groups")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val g = arr.optJSONObject(i) ?: continue
                        val models = ArrayList<DshModel>()
                        g.optJSONArray("models")?.let { ms ->
                            for (j in 0 until ms.length()) {
                                val m = ms.optJSONObject(j) ?: continue
                                val efforts = ArrayList<String>()
                                m.optJSONArray("efforts")?.let { es -> for (k in 0 until es.length()) { val e = es.optString(k); if (e.isNotBlank()) efforts.add(e) } }
                                models.add(DshModel(m.optString("id"), m.optString("name", m.optString("id")), efforts))
                            }
                        }
                        groups.add(DshModelGroup(g.optString("provider"), g.optString("name", g.optString("provider")), models))
                    }
                }
                state = state.copy(models = groups)
            }
            "history.page" -> {
                val sid = payload.optString("session_id")
                val older = parseMessages(payload.optJSONArray("messages"))
                if (sid.isNotBlank()) {
                    val cur = state.messages[sid] ?: emptyList()
                    val merged = (older + cur).distinctBy { it.id }.sortedBy { it.seq }
                    state = state.copy(
                        messages = state.messages + (sid to merged),
                        historyHasMore = state.historyHasMore + (sid to payload.optBoolean("has_more", false)),
                        historyBefore = state.historyBefore + (sid to payload.optLong("before_seq", 0L)),
                        historyLoading = state.historyLoading - sid,
                    )
                }
            }
            "command.result" -> {
                val action = payload.optString("action", "?")
                val ok = payload.optBoolean("ok", false)
                if (!ok) {
                    state = state.copy(error = "$action 失败：${payload.optString("error", "unknown")}")
                } else if (action == "session.create") {
                    val sid = payload.optString("session_id", "")
                    if (sid.isNotBlank()) {
                        state = state.copy(activeSessionId = sid)
                        socket?.send(watchSession(sid))
                    }
                }
            }
            "file.upload.result" -> {
                val cid = payload.optString("client_msg_id", "")
                // Only one upload is in flight at a time, so a gateway that omits
                // client_msg_id still resolves to the single pending request.
                val pending = pendingUploads.remove(cid)
                    ?: pendingUploads.values.singleOrNull()?.also { pendingUploads.clear() }
                    ?: return
                main.removeCallbacks(pending.timeout)
                val ok = payload.optBoolean("ok", false)
                val name = payload.optString("name", "").ifBlank { pending.name }
                val path = payload.optString("path", "")
                val err = payload.optString("error", "")
                state = state.copy(
                    uploading = pendingUploads.isNotEmpty(),
                    uploadStatus = "",
                    error = if (ok) state.error else err.ifBlank { "上传失败" },
                )
                if (ok) {
                    runCatching { pending.callback(true, path.ifBlank { name }, "") }
                } else {
                    runCatching { pending.callback(false, "", err.ifBlank { "上传失败" }) }
                }
            }
            "pong" -> {
                val ts = payload.optLong("ts", 0L)
                if (ts > 0) state = state.copy(rttMs = (System.currentTimeMillis() - ts).coerceAtLeast(0))
            }
            else -> {}
        }
    }

    private fun upsertSession(list: List<DshSession>, s: DshSession): List<DshSession> {
        return if (list.any { it.id == s.id }) list.map {
            if (it.id == s.id) s.copy(
                title = s.title.ifBlank { it.title }, workspace = s.workspace.ifBlank { it.workspace },
                preview = s.preview.ifBlank { it.preview }, updatedAt = s.updatedAt.ifBlank { it.updatedAt },
                state = if (s.state.isBlank() || s.state == "idle") it.state else s.state,
            ) else it
        } else listOf(s) + list
    }

    private fun parseSessions(arr: JSONArray?): List<DshSession> {
        if (arr == null) return emptyList()
        val out = ArrayList<DshSession>()
        for (i in 0 until arr.length()) parseSession(arr.optJSONObject(i) ?: continue)?.let { out.add(it) }
        return out
    }

    private fun parseSession(o: JSONObject): DshSession? {
        val id = o.optString("id")
        if (id.isBlank()) return null
        return DshSession(
            id = id, title = o.optString("title", "未命名任务"), workspace = o.optString("workspace", ""),
            state = o.optString("state", "idle"), preview = o.optString("preview", ""),
            updatedAt = o.optString("updated_at", ""), pendingApprovals = o.optInt("pending_approvals", 0),
            hasMore = o.optBoolean("has_more", false), beforeSeq = o.optLong("before_seq", 0L),
            model = o.optString("model", ""), provider = o.optString("provider", ""),
            effort = o.optString("effort", ""), pinned = o.optBoolean("pinned", false),
            archived = o.optBoolean("archived", false), activity = o.optString("activity", ""),
        )
    }

    private fun parseApproval(o: JSONObject): DshApproval? {
        val id = o.optString("id", o.optString("request_id"))
        if (id.isBlank()) return null
        return DshApproval(id, o.optString("session_id"), o.optString("tool"), o.optString("summary"),
            o.optString("detail"), o.optString("requested_at"), o.optString("session_title", ""))
    }

    private fun parseApprovals(payload: JSONObject): List<DshApproval> {
        val arr = payload.optJSONArray("approvals") ?: return emptyList()
        val out = ArrayList<DshApproval>()
        for (i in 0 until arr.length()) parseApproval(arr.optJSONObject(i) ?: continue)?.let { out.add(it) }
        return out
    }

    private fun parseMessages(arr: JSONArray?): List<DshMessage> {
        if (arr == null) return emptyList()
        val out = ArrayList<DshMessage>()
        for (i in 0 until arr.length()) parseMessage(arr.optJSONObject(i) ?: continue)?.let { out.add(it) }
        return out
    }

    private fun parseMessage(o: JSONObject): DshMessage? {
        val id = o.optString("id"); if (id.isBlank()) return null
        val tools = ArrayList<String>()
        o.optJSONArray("tools")?.let { for (i in 0 until it.length()) { val t = it.optString(i); if (t.isNotBlank()) tools.add(t) } }
        val role = when (o.optString("role", "agent").lowercase()) {
            "user" -> "user"; "system" -> "system"; else -> "agent"
        }
        return DshMessage(id, role, o.optString("text", ""), o.optString("time", ""),
            o.optString("session_id", ""), o.optLong("seq", 0L), o.optString("thinking", ""), tools)
    }

    private fun List<DshMessage>.dedupeByText(): List<DshMessage> {
        val out = ArrayList<DshMessage>()
        for (m in this) {
            if (m.isUser && out.any { it.isUser && it.text.trim() == m.text.trim() }) continue
            out.add(m)
        }
        return out
    }

    private fun hello(): String = JSONObject().put("v", 1).put("type", "hello").put("client", "watchagent-phone")
        .put("last_seq", state.lastSeq).toString()

    private fun watchSession(sid: String): String = JSONObject().put("v", 1).put("type", "watch.session")
        .put("payload", JSONObject().put("session_id", sid)).toString()

    private fun clientFor(url: String): OkHttpClient {
        val secure = url.startsWith("wss://", true) || url.startsWith("https://", true)
        if (!secure) {
            plainClient?.let { return it }
            synchronized(this) {
                plainClient?.let { return it }
                val built = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(0, TimeUnit.MILLISECONDS)
                    .pingInterval(30, TimeUnit.SECONDS).retryOnConnectionFailure(true).build()
                plainClient = built
                return built
            }
        }
        pinnedClient?.let { return it }
        synchronized(this) {
            pinnedClient?.let { return it }
            val tm = PinnedTrustManager(CERT_SHA256)
            val ctx = SSLContext.getInstance("TLS")
            ctx.init(null, arrayOf<TrustManager>(tm), SecureRandom())
            // The self-signed LAN gateway certificate is pinned by SHA-256 above
            // (stronger than a CA chain); allow any host because the LAN IP can
            // change (192.168.3.x / 192.168.137.x / 127.0.0.1).
            val built = OkHttpClient.Builder().sslSocketFactory(ctx.socketFactory, tm)
                .hostnameVerifier { _, _ -> true }
                .connectTimeout(10, TimeUnit.SECONDS).readTimeout(0, TimeUnit.MILLISECONDS)
                .pingInterval(30, TimeUnit.SECONDS).retryOnConnectionFailure(true).build()
            pinnedClient = built
            return built
        }
    }

    private class PinnedTrustManager(private val sha256: String) : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            throw CertificateException("client certificates are not supported")
        }
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            if (chain.isNullOrEmpty()) throw CertificateException("missing server certificate")
            val cert = chain[0]; cert.checkValidity()
            val fp = MessageDigest.getInstance("SHA-256").digest(cert.encoded).joinToString("") { "%02x".format(it) }
            if (!fp.equals(sha256, ignoreCase = true)) throw CertificateException("certificate mismatch")
        }
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }
}

/** Local notifications for DSH approval requests (best effort). */
object HubNotifier {
    private const val CHANNEL = "hub_dsh_events"
    fun notifyApproval(context: Context?, approval: DshApproval) {
        val ctx = context?.applicationContext ?: return
        runCatching {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL) == null) {
                nm.createNotificationChannel(NotificationChannel(CHANNEL, "小腕中枢 · DSH 事件", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "DSH 审批请求与远程任务提醒"
                })
            }
            val intent = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)
            val pi = if (intent != null) android.app.PendingIntent.getActivity(ctx, 0, intent,
                android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE) else null
            val n = android.app.Notification.Builder(ctx, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_link)
                .setContentTitle("DSH 需要审批")
                .setContentText((approval.summary.ifBlank { approval.tool }).take(80))
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build()
            nm.notify(approval.id.hashCode(), n)
        }
    }
}
