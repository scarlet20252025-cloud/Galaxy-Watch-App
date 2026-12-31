package com.scarlet.watchagent.ui

import android.Manifest
import android.app.NotificationManager
import android.bluetooth.BluetoothManager
import android.net.wifi.WifiManager
import com.scarlet.watchagent.device.AudioSettings
import com.scarlet.watchagent.device.DeviceController
import com.scarlet.watchagent.weather.PixelWeather
import android.content.ClipData
import android.media.AudioManager
import android.os.BatteryManager
import org.json.JSONArray
import org.json.JSONObject
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyListState
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.Text
import androidx.wear.compose.material.TimeText
import kotlin.math.abs
import androidx.core.content.ContextCompat
import com.scarlet.watchagent.data.MockData
import com.scarlet.watchagent.model.AgentCapabilities
import com.scarlet.watchagent.model.AgentSession
import com.scarlet.watchagent.model.ApprovalRequest
import com.scarlet.watchagent.model.ChatMessage
import com.scarlet.watchagent.model.MessageRole
import com.scarlet.watchagent.model.RunState
import com.scarlet.watchagent.network.AgentClient
import com.scarlet.watchagent.network.AgentRuntime
import com.scarlet.watchagent.network.AgentStore
import com.scarlet.watchagent.network.ConnectionState
import com.scarlet.watchagent.service.WakeWordService
import com.scarlet.watchagent.voice.VoiceController
import com.scarlet.watchagent.voice.VoiceOrbView
import com.scarlet.watchagent.voice.VoicePhase
import com.scarlet.watchagent.voice.AnnouncementManager
import com.scarlet.watchagent.voice.VoiceRuntime
import com.scarlet.watchagent.voice.TaskProgressNotifier
import com.scarlet.watchagent.voice.VoiceUiState
import com.scarlet.watchagent.voice.WakeWordBus

private val Bg = WatchColors.Background
private val CardBg = WatchColors.Surface
private val CardBgAlt = WatchColors.SurfaceRaised
private val Accent = WatchColors.Accent
private val AccentDim = WatchColors.AccentDim
private val Green = WatchColors.Green
private val Amber = WatchColors.Amber
private val Danger = WatchColors.Danger
private val TextPrimary = WatchColors.TextPrimary
private val TextSecondary = WatchColors.TextSecondary
private val TextMuted = WatchColors.TextMuted

private sealed interface Screen {
    data object Home : Screen
    data class SessionDetail(val id: String) : Screen
    data class SessionSettings(val id: String) : Screen
    data object Approvals : Screen
    data class ApprovalDetail(val id: String) : Screen
    data object Settings : Screen
    data object Diagnostics : Screen
}

private data class ProactiveNotice(val text: String, val target: Screen, val sessionId: String = "")

/** A voice-initiated DSH work task whose result 小腕 should read back aloud. */
private data class VoiceTaskFollow(
    val sessionId: String,
    val baselineIds: Set<String>,
    val startedAt: Long,
    val requestText: String,
    val title: String = "",
)

private fun connectionColor(state: ConnectionState): Color = when (state) {
    ConnectionState.CONNECTED -> Green
    ConnectionState.CONNECTING, ConnectionState.RECONNECTING -> Amber
    ConnectionState.DISCONNECTED -> TextMuted
}

private fun connectionLine(connection: ConnectionState, statusLine: String): String = when {
    statusLine.isBlank() -> connection.label
    statusLine.startsWith(connection.label) -> statusLine
    connection == ConnectionState.RECONNECTING && statusLine.contains("重连") -> statusLine
    else -> "${connection.label} · $statusLine"
}

private fun stateColor(state: RunState): Color = when (state) {
    RunState.IDLE -> TextSecondary
    RunState.WORKING -> Accent
    RunState.WAITING_APPROVAL -> Amber
    RunState.ERROR -> Danger
    RunState.OFFLINE -> TextMuted
}

private fun normalizeSessionText(raw: String): String {
    var x = raw.lowercase()
    x = x.replace(Regex("的?(?:那一个|那一个|那个|这一个|这个)"), "")
    x = x.replace(Regex("会话|对话|聊天"), "")
    x = x.filter { it.isLetterOrDigit() }
    return x.removePrefix("的").removeSuffix("的")
}

private fun sessionSimilarity(a: String, b: String): Double {
    if (a.isEmpty() || b.isEmpty()) return 0.0
    if (a == b) return 1.0
    val ca = a.toSet()
    val cb = b.toSet()
    val union = ca.union(cb).size
    val jaccard = if (union == 0) 0.0 else ca.intersect(cb).size.toDouble() / union
    fun bigrams(x: String): Set<String> =
        if (x.length < 2) setOf(x) else x.windowed(2).toSet()
    val ba = bigrams(a)
    val bb = bigrams(b)
    val dice = if (ba.isEmpty() || bb.isEmpty()) 0.0 else 2.0 * ba.intersect(bb).size / (ba.size + bb.size)
    val boost = if (a.contains(b) || b.contains(a)) 0.25 else 0.0
    return (0.5 * jaccard + 0.5 * dice + boost).coerceIn(0.0, 1.0)
}

/** Resolve a spoken session title/id to one session. Ambiguous or weak matches return null. */
private fun resolveSessionTarget(target: String, directory: List<AgentSession>): AgentSession? {
    val raw = target.trim()
    if (raw.isEmpty() || directory.isEmpty()) return null
    directory.firstOrNull { it.id == raw }?.let { return it }
    val q = normalizeSessionText(raw)
    if (q.isEmpty()) return null
    directory.firstOrNull { normalizeSessionText(it.title) == q }?.let { return it }
    val contains = directory.filter {
        val nt = normalizeSessionText(it.title)
        nt.isNotEmpty() && (nt.contains(q) || q.contains(nt))
    }
    if (contains.size == 1) return contains.first()
    if (contains.size > 1) return null
    val scored = directory.map { it to sessionSimilarity(q, normalizeSessionText(it.title)) }
        .sortedByDescending { it.second }
    if (scored.isEmpty() || scored[0].second < 0.52) return null
    if (scored.size > 1 && scored[0].second - scored[1].second < 0.08) return null
    return scored[0].first
}

@Composable
fun AgentApp() {
    val context = LocalContext.current
    val store = remember { AgentRuntime.store }
    val client = remember { AgentRuntime.client }
    val voiceState by VoiceRuntime.state.collectAsState()
    val phoneMode by VoiceRuntime.phoneMode.collectAsState()
    val phoneMuted by VoiceRuntime.phoneMuted.collectAsState()
    val phoneProactive by VoiceRuntime.phoneProactive.collectAsState()
    val gm = watchMetrics()
    var currentSessionId by remember { mutableStateOf("") }
    var lastWorkspace by remember { mutableStateOf("") }
    var proactiveNotice by remember { mutableStateOf<ProactiveNotice?>(null) }
    var pendingVoiceTask by remember { mutableStateOf<VoiceTaskFollow?>(null) }
    var proactiveSeq by remember { mutableStateOf(0) }
    var lastPendingCount by remember { mutableStateOf<Int?>(null) }
    var lastWorkingIds by remember { mutableStateOf<Set<String>?>(null) }
    var wakeWordEnabled by remember {
        mutableStateOf(
            context.getSharedPreferences(WakeWordService.PREFS_NAME, android.content.Context.MODE_PRIVATE)
                .getBoolean(WakeWordService.PREF_WAKE_WORD, false),
        )
    }
    var pendingQuickVoice by remember { mutableStateOf(false) }
    var pendingPhoneMode by remember { mutableStateOf(false) }
    var pendingConversationSession by remember { mutableStateOf<String?>(null) }
    var pairStatus by remember { mutableStateOf("") }
    var voiceEndpoint by remember {
        mutableStateOf(
            context.getSharedPreferences("agent_runtime", android.content.Context.MODE_PRIVATE)
                .getString("voice_endpoint", null) ?: "wss://39.108.93.52:10021/ws/voice",
        )
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            val convSession = pendingConversationSession
            if (pendingPhoneMode) {
                pendingPhoneMode = false
                VoiceRuntime.startPhoneMode(context)
            } else if (convSession != null) {
                pendingConversationSession = null
                VoiceRuntime.startConversationInput(context, convSession)
            } else if (pendingQuickVoice) {
                pendingQuickVoice = false
                VoiceRuntime.startQuickVoice(context)
            } else {
                VoiceRuntime.setUiState(VoiceUiState(label = "麦克风已授权，请按住说话"))
            }
        } else {
            pendingQuickVoice = false
            pendingPhoneMode = false
            pendingConversationSession = null
            VoiceRuntime.setUiState(
                VoiceUiState(phase = VoicePhase.ERROR, label = "未授予麦克风权限（请再试一次）"),
            )
        }
    }
    val startQuickVoice: () -> Unit = {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            VoiceRuntime.startQuickVoice(context)
        } else {
            pendingQuickVoice = true
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
    // 电话模式：和小腕进行连续的语音通话（权限未授予时先申请）。
    val startPhoneCall: () -> Unit = {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            VoiceRuntime.startPhoneMode(context)
        } else {
            pendingPhoneMode = true
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
    // In-conversation voice input: transcribe only, fills the composer draft.
    // Completely separate from the assistant orb / VoiceAgent.
    val startConversationVoice: (String) -> Unit = { sessionId ->
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            VoiceRuntime.startConversationInput(context, sessionId)
        } else {
            pendingConversationSession = sessionId
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
    DisposableEffect(Unit) {
        AgentRuntime.ensureStarted(context)
        VoiceRuntime.ensureStarted(context)
        onDispose { VoiceRuntime.watchContextProvider = null }
    }
    val onVoiceHoldStart: (String) -> Unit = { sessionId ->
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            VoiceRuntime.startPushToTalk(sessionId)
        } else {
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
    val onVoiceHoldEnd: () -> Unit = { VoiceRuntime.stop() }
    val sessions = store.sessions
    val approvals = store.approvals
    // Workspace-scoped session creation: prefer the open session's workspace,
    // otherwise the last used one, otherwise the first non-archived workspace.
    val defaultWorkspace: () -> String = {
        sessions.firstOrNull { it.id == currentSessionId }?.workspace?.takeIf { it.isNotBlank() }
            ?: lastWorkspace.takeIf { it.isNotBlank() }
            ?: sessions.firstOrNull { !it.archived && it.workspace.isNotBlank() }?.workspace
            ?: ""
    }
    val createSessionHere: (String) -> Unit = { ws ->
        val target = ws.trim().ifBlank { defaultWorkspace() }
        if (target.isNotBlank()) lastWorkspace = target
        client.createSession(target)
    }
    LaunchedEffect(currentSessionId, sessions.size) {
        sessions.firstOrNull { it.id == currentSessionId }?.workspace?.takeIf { it.isNotBlank() }
            ?.let { lastWorkspace = it }
    }
    var screen by remember { mutableStateOf<Screen>(Screen.Home) }
    var pendingOpenSessionId by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(pendingOpenSessionId, sessions.map { it.id }) {
        val pending = pendingOpenSessionId ?: return@LaunchedEffect
        if (sessions.any { it.id == pending }) {
            currentSessionId = pending
            screen = Screen.SessionDetail(pending)
            pendingOpenSessionId = null
        }
    }
    LaunchedEffect(pendingOpenSessionId) {
        val pending = pendingOpenSessionId ?: return@LaunchedEffect
        delay(8000)
        if (pendingOpenSessionId == pending) {
            pendingOpenSessionId = null
            Toast.makeText(context, "会话打开超时，请再试一次", Toast.LENGTH_SHORT).show()
        }
    }
    LaunchedEffect(phoneMode) {
        if (phoneMode) screen = Screen.Home
    }
    var searchQuery by remember { mutableStateOf("") }
    var composerSendTick by remember { mutableStateOf(0) }
    BackHandler(enabled = screen != Screen.Home) {
        screen = when (val cur = screen) {
            is Screen.SessionSettings -> Screen.SessionDetail(cur.id)
            Screen.Diagnostics -> Screen.Settings
            else -> {
                currentSessionId = ""
                Screen.Home
            }
        }
    }

    LaunchedEffect(screen) {
        when (val cur = screen) {
            is Screen.SessionDetail -> client.watchSession(cur.id)
            is Screen.SessionSettings -> client.watchSession(cur.id)
            else -> client.watchSession("")
        }
    }

    // Load the model catalog once after connecting so the voice assistant's
    // context knows the available models (used for spoken model switching).
    LaunchedEffect(store.connection) {
        if (store.connection == ConnectionState.CONNECTED && store.models.isEmpty()) {
            client.requestModels()
        }
    }

    // Voice assistant sees the current watch/DSH state, so it can answer about
    // approvals/running tasks/battery and act proactively instead of only chatting.
    // Build the JSON lazily (only when voice starts / proactive hint is needed)
    // instead of allocating it on every sessions/approvals/message update.
    SideEffect {
        VoiceRuntime.watchContextProvider = {
            val screenName = if (phoneMode) "phone_call" else when (screen) {
                is Screen.SessionDetail -> "conversation"
                is Screen.SessionSettings -> "session_settings"
                Screen.Home -> "home"
                Screen.Settings -> "settings"
                Screen.Diagnostics -> "diagnostics"
                Screen.Approvals, is Screen.ApprovalDetail -> "approvals"
            }
            val directory = store.directorySessions()
            val listed = JSONArray()
            directory.take(60).forEach { s ->
                listed.put(
                    JSONObject().put("id", s.id).put("title", s.title)
                        .put("workspace", s.workspace)
                        .put("state", s.state.name.lowercase())
                        .put("working", s.state == RunState.WORKING || s.state == RunState.WAITING_APPROVAL)
                        .put("preview", s.preview.take(140))
                        .put("activity", s.activity)
                        .put("steps_count", s.steps.size)
                        .put("updated_at", s.updatedAt)
                )
            }
            val modelArr = JSONArray()
            store.models.forEach { g ->
                g.models.forEach { m ->
                    if (modelArr.length() < 40) {
                        modelArr.put(
                            JSONObject().put("id", m.id).put("name", m.name)
                                .put("provider", g.provider)
                                .put("efforts", JSONArray(m.efforts))
                        )
                    }
                }
            }
            val bm = context.getSystemService(BatteryManager::class.java)
            val battery = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
            val charging = runCatching { bm?.isCharging == true }.getOrDefault(false)
            val wifiOn = runCatching {
                context.getSystemService(WifiManager::class.java)?.isWifiEnabled == true
            }.getOrNull()
            val btOn = runCatching {
                context.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled
            }.getOrNull()
            val dndOn = runCatching {
                context.getSystemService(NotificationManager::class.java)
                    ?.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
            }.getOrDefault(false)
            val brightnessRaw = runCatching {
                Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, -1)
            }.getOrDefault(-1)
            val brightnessPct = if (brightnessRaw >= 0) (brightnessRaw * 100 + 127) / 255 else -1
            val canWriteSettings = runCatching { Settings.System.canWrite(context) }.getOrDefault(false)
            val dndAccess = runCatching {
                context.getSystemService(NotificationManager::class.java)?.isNotificationPolicyAccessGranted == true
            }.getOrDefault(false)
            val overlayAllowed = runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)
            val approvalArr = JSONArray()
            approvals.take(5).forEach { ap ->
                approvalArr.put(
                    JSONObject().put("id", ap.id).put("session_id", ap.sessionId)
                        .put("tool", ap.tool).put("summary", ap.summary.take(180))
                        .put("session_title", sessions.firstOrNull { it.id == ap.sessionId }?.title ?: "")
                )
            }
            val currentEntry = directory.firstOrNull { it.id == currentSessionId }
            val curTitle = currentEntry?.title ?: ""
            val curState = currentEntry?.state
            val currentSessionObj = JSONObject()
                .put("id", currentSessionId)
                .put("title", curTitle)
                .put("workspace", currentEntry?.workspace ?: "")
                .put("state", curState?.name?.lowercase() ?: "")
                .put("working", curState == RunState.WORKING || curState == RunState.WAITING_APPROVAL)
                .put("activity", currentEntry?.activity ?: "")
                .put("steps_count", currentEntry?.steps?.size ?: 0)
            val currentMsgs = JSONArray()
            if (currentSessionId.isNotBlank()) {
                store.messagesFor(currentSessionId).takeLast(8).forEach { m ->
                    val role = when (m.role) {
                        MessageRole.USER -> "user"
                        MessageRole.AGENT -> "assistant"
                        else -> "system"
                    }
                    currentMsgs.put(
                        JSONObject().put("role", role)
                            .put("text", MarkdownFormat.toPreview(m.text).take(260))
                            .put("time", m.time)
                    )
                }
            }
            currentSessionObj.put("messages", currentMsgs)
            // Pixel Weather's synced snapshot (read-only provider). Omitted when
            // unavailable so a missing provider never breaks context building.
            val pixelWeather = PixelWeather.read(context)
            val ctx = JSONObject()
                .put("screen", screenName)
                .put("session_id", currentSessionId)
                .put("session_title", curTitle)
                .put("workspace", currentEntry?.workspace ?: lastWorkspace)
                .put("connected", store.connection == ConnectionState.CONNECTED)
                .put("connection", store.connection.name.lowercase())
                .put("pending_approvals", approvals.size)
                .put("running_sessions", sessions.count { it.state == RunState.WORKING || it.state == RunState.WAITING_APPROVAL })
                .put("wakeword_enabled", wakeWordEnabled)
                .put("battery", battery)
                .put("charging", charging)
                .put("wifi", wifiOn)
                .put("bluetooth", btOn)
                .put("dnd", dndOn)
                .put("brightness", brightnessPct)
                .put("can_write_settings", canWriteSettings)
                .put("notification_policy_access", dndAccess)
                .put("overlay", overlayAllowed)
                .put("approvals", approvalArr)
                .put("sessions", listed)
                .put("current_session", currentSessionObj)
                .put("models", modelArr)
            val taskNow = pendingVoiceTask
            if (taskNow != null) {
                val ts = sessions.firstOrNull { it.id == taskNow.sessionId }
                ctx.put("voice_task", JSONObject()
                    .put("active", true)
                    .put("session_id", taskNow.sessionId)
                    .put("title", taskNow.title.ifBlank { ts?.title ?: "" })
                    .put("elapsed_seconds", ((System.currentTimeMillis() - taskNow.startedAt) / 1000L).coerceAtLeast(0L))
                    .put("state", ts?.state?.name?.lowercase() ?: "")
                    .put("activity", ts?.activity ?: "")
                    .put("steps_count", ts?.steps?.size ?: 0))
            }
            if (pixelWeather != null) ctx.put("pixel_weather", pixelWeather)
            runCatching { ctx.put("audio_volume", AudioSettings.snapshot(context)) }
            runCatching {
                ctx.put("health", com.scarlet.watchagent.health.HealthManager.snapshot(context))
                ctx.put("device_info", com.scarlet.watchagent.health.HealthManager.deviceInfo(context))
                ctx.put("reminders", com.scarlet.watchagent.health.ReminderManager.listSorted(context))
                com.scarlet.watchagent.device.MediaInfo.current(context)?.let { ctx.put("media", it) }
            }
            Log.i("WatchAgent", "voice context pixel_weather: ${pixelWeather?.toString() ?: "none"}")
            Log.i("WatchAgent", "voice context sessions=${listed.length()} current=${currentSessionId.take(12)} current_msgs=${currentMsgs.length()} directory=${directory.size}")
            ctx
        }
    }

    // Navigate to a session created by the assistant as soon as it appears in the
    // session list (including an optimistic placeholder sent right after create).
    val createdId = store.lastCreatedSession
    val createdReady = createdId != null && sessions.any { it.id == createdId }
    LaunchedEffect(createdId, createdReady) {
        if (createdId != null && createdReady) {
            sessions.firstOrNull { it.id == createdId }?.workspace?.takeIf { it.isNotBlank() }
                ?.let { lastWorkspace = it }
            currentSessionId = createdId
            screen = Screen.SessionDetail(createdId)
            store.clearCreatedSession()
        }
    }

    // Notification/deep-link navigation requests (e.g. "查看审批" action).
    LaunchedEffect(Unit) {
        VoiceRuntime.navRequest.collect { target ->
            if (target != null) {
                when (target) {
                    "approvals" -> screen = Screen.Approvals
                    "settings" -> screen = Screen.Settings
                    "home" -> {
                        currentSessionId = ""
                        screen = Screen.Home
                    }
                }
                VoiceRuntime.clearNavigation()
            }
        }
    }

    // Execute real watch/DSH actions returned by the voice assistant.
    LaunchedEffect(Unit) {
        var skipNextPrompt = false
        VoiceRuntime.actions.collect { a ->
            val act = a.optString("action")
            // Device/system actions were already executed by DeviceController
            // from VoiceRuntime (works even when this screen is not composed).
            if (DeviceController.handles(act)) return@collect
            // Only adjacent open->prompt sequence steps are linked. Any other UI
            // action resets a stale failure flag so a later standalone prompt is
            // not swallowed.
            if (act != "session_open" && act != "prompt_current") skipNextPrompt = false
            if (act == "prompt_current" && skipNextPrompt) {
                skipNextPrompt = false
                Log.w("WatchAgent", "prompt_current skipped: preceding session_open failed")
                return@collect
            }
            when (act) {
                "navigate" -> {
                    when (a.optString("target")) {
                        "back" -> {
                            screen = when (val cur = screen) {
                                is Screen.SessionSettings -> Screen.SessionDetail(cur.id)
                                is Screen.SessionDetail -> { currentSessionId = ""; Screen.Home }
                                is Screen.ApprovalDetail -> Screen.Approvals
                                else -> Screen.Home
                            }
                        }
                        "settings" -> screen = Screen.Settings
                        "diagnostics" -> screen = Screen.Diagnostics
                        "approvals" -> screen = Screen.Approvals
                        "home" -> { currentSessionId = ""; screen = Screen.Home }
                        else -> screen = Screen.Home
                    }
                }
                "session_open" -> {
                    val q = a.optString("target").trim()
                    val hit = resolveSessionTarget(q, store.directorySessions())
                    if (hit != null) {
                        skipNextPrompt = false
                        if (hit.workspace.isNotBlank()) lastWorkspace = hit.workspace
                        currentSessionId = hit.id
                        if (sessions.any { it.id == hit.id }) {
                            screen = Screen.SessionDetail(hit.id)
                            pendingOpenSessionId = null
                        } else {
                            // Session lives outside the 8-item watch list: ask the
                            // gateway to make it visible/hydrate it, then navigate.
                            pendingOpenSessionId = hit.id
                            client.watchSession(hit.id)
                        }
                    } else {
                        // Never fall back to an arbitrary/current session on a failed
                        // open: skip the following prompt_current of the same sequence.
                        skipNextPrompt = true
                        Log.w("WatchAgent", "session_open not resolved: '$q' (directory=${store.sessionIndex.size})")
                        Toast.makeText(context, "没找到会话：$q", Toast.LENGTH_SHORT).show()
                    }
                }
                "session_current" -> {
                    if (currentSessionId.isNotBlank() && sessions.any { it.id == currentSessionId }) {
                        screen = Screen.SessionDetail(currentSessionId)
                    }
                }
                "session_settings" -> {
                    if (currentSessionId.isNotBlank() && sessions.any { it.id == currentSessionId }) {
                        screen = Screen.SessionSettings(currentSessionId)
                    }
                }
                "session_new" -> createSessionHere(a.optString("target").trim())
                "session_cancel" -> {
                    val id = currentSessionId.takeIf { id -> sessions.any { it.id == id } }
                        ?: sessions.firstOrNull { it.state == RunState.WORKING || it.state == RunState.WAITING_APPROVAL }?.id
                    if (!id.isNullOrBlank()) client.cancelSession(id)
                }
                "approval_allow", "approval_deny" -> {
                    val appr = approvals.firstOrNull { it.sessionId == currentSessionId } ?: approvals.firstOrNull()
                    if (appr == null) {
                        Toast.makeText(context, "当前没有待审批项", Toast.LENGTH_SHORT).show()
                    } else if (store.connection != ConnectionState.CONNECTED) {
                        // Never optimistically resolve an approval while offline:
                        // the server would still hold the tool waiting. Use a toast
                        // instead of overwriting the orb's playing state.
                        Toast.makeText(context, "未连接网关，无法审批", Toast.LENGTH_SHORT).show()
                    } else {
                        val decision = if (act == "approval_allow") "allow_once" else "deny"
                        client.sendApproval(appr.id, decision)
                        store.resolveApproval(0L, appr.id, decision)
                    }
                }
                "wakeword_on", "wakeword_off" -> {
                    val on = act == "wakeword_on"
                    wakeWordEnabled = on
                    context.getSharedPreferences(WakeWordService.PREFS_NAME, android.content.Context.MODE_PRIVATE)
                        .edit().putBoolean(WakeWordService.PREF_WAKE_WORD, on).apply()
                    if (on) {
                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                            runCatching { WakeWordService.start(context) }
                                .onFailure { VoiceRuntime.setUiState(VoiceUiState(phase = VoicePhase.ERROR, label = "无法开启语音唤醒：${it.message}")) }
                        } else {
                            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    } else {
                        WakeWordService.stop(context)
                    }
                }
                "volume_up", "volume_down", "volume_set" -> {
                    val am = context.getSystemService(AudioManager::class.java)
                    if (am != null) {
                        // Voice replies are played with USAGE_ASSISTANT, which maps to
                        // the hidden STREAM_ASSISTANT stream (index 11, not public SDK
                        // as AudioManager.STREAM_ASSISTANT). Adjusting STREAM_MUSIC made
                        // spoken "音量大一点/小一点" have no audible effect.
                        val stream = 11
                        when (act) {
                            "volume_up" -> am.adjustStreamVolume(stream, AudioManager.ADJUST_RAISE, 0)
                            "volume_down" -> am.adjustStreamVolume(stream, AudioManager.ADJUST_LOWER, 0)
                            else -> {
                                val pct = a.optString("target").toIntOrNull()?.coerceIn(0, 100) ?: 50
                                val max = am.getStreamMaxVolume(stream)
                                am.setStreamVolume(stream, (max * pct + 50) / 100, 0)
                            }
                        }
                    }
                }
                "session_model" -> {
                    val target = a.optString("target").trim()
                    val prov = a.optString("provider").trim()
                    val s = sessions.firstOrNull { it.id == currentSessionId }
                        ?: sessions.firstOrNull { it.state == RunState.WORKING || it.state == RunState.WAITING_APPROVAL }
                    if (s != null && target.isNotBlank()) {
                        var selectedProvider = prov
                        var selectedModel = target
                        var efforts: List<String> = emptyList()
                        val group = store.models.firstOrNull { g ->
                            (selectedProvider.isBlank() || g.provider == selectedProvider) &&
                                g.models.any {
                                    it.id.equals(target, ignoreCase = true) ||
                                        it.name.equals(target, ignoreCase = true) ||
                                        it.id.contains(target, ignoreCase = true) ||
                                        it.name.contains(target, ignoreCase = true)
                                }
                        }
                        val model = group?.models?.firstOrNull {
                            it.id.equals(target, ignoreCase = true) ||
                                it.name.equals(target, ignoreCase = true) ||
                                it.id.contains(target, ignoreCase = true) ||
                                it.name.contains(target, ignoreCase = true)
                        }
                        if (group != null && model != null) {
                            selectedProvider = group.provider
                            selectedModel = model.id
                            efforts = model.efforts
                        } else if (selectedProvider.isBlank()) {
                            selectedProvider = s.provider
                        }
                        var effort = s.effort
                        if (efforts.isNotEmpty() && effort.isNotBlank() && effort !in efforts) {
                            effort = if ("medium" in efforts) "medium" else efforts.first()
                        }
                        if (selectedProvider.isNotBlank() && selectedModel.isNotBlank()) {
                            client.setSessionModel(s.id, selectedProvider, selectedModel, effort)
                        }
                    }
                }
                "session_effort" -> {
                    val effort = a.optString("target").trim()
                    val s = sessions.firstOrNull { it.id == currentSessionId }
                        ?: sessions.firstOrNull { it.state == RunState.WORKING || it.state == RunState.WAITING_APPROVAL }
                    if (s != null && effort.isNotBlank() && s.provider.isNotBlank() && s.model.isNotBlank()) {
                        client.setSessionModel(s.id, s.provider, s.model, effort)
                    }
                }
                "session_rename" -> {
                    val title = a.optString("text").trim()
                    if (currentSessionId.isNotBlank() && title.isNotBlank()) {
                        client.renameSession(currentSessionId, title)
                    }
                }
                "session_pin", "session_unpin" -> {
                    if (currentSessionId.isNotBlank()) {
                        client.pinSession(currentSessionId, act == "session_pin")
                    }
                }
                "session_archive", "session_unarchive" -> {
                    if (currentSessionId.isNotBlank()) {
                        client.archiveSession(currentSessionId, act == "session_archive")
                        if (act == "session_archive") {
                            currentSessionId = ""
                            screen = Screen.Home
                        }
                    }
                }
                "prompt_current" -> {
                    skipNextPrompt = false
                    val text = a.optString("text").trim()
                    if (text.isNotBlank()) {
                        // Never fall back to sessions.firstOrNull(): if no session was
                        // explicitly opened/current, refuse instead of sending into a
                        // random (often newly-created) conversation.
                        val id = currentSessionId
                        if (id.isBlank()) {
                            Log.w("WatchAgent", "prompt_current blocked: no current session")
                            Toast.makeText(context, "请先打开要发送的会话", Toast.LENGTH_SHORT).show()
                            return@collect
                        }
                        if (store.connection == ConnectionState.CONNECTED) {
                            val msgId = client.sendPrompt(id, text)
                            if (msgId.isNotBlank()) {
                                store.addLocalMessage(msgId, id, text)
                                val listedHit = sessions.firstOrNull { it.id == id }
                                val entry = listedHit ?: store.directorySessions().firstOrNull { it.id == id }
                                if (a.optBoolean("follow", false) || a.optBoolean("work_task", false)) {
                                    val baseline = store.messagesFor(id)
                                        .filter { it.role == MessageRole.AGENT && it.text.isNotBlank() }
                                        .map { it.id }.toSet()
                                    val taskTitle = entry?.title ?: listedHit?.title ?: ""
                                    pendingVoiceTask = VoiceTaskFollow(
                                        id, baseline, System.currentTimeMillis(), text, taskTitle
                                    )
                                    TaskProgressNotifier.update(context, taskTitle, "正在提交任务", 0, 0)
                                    proactiveNotice = ProactiveNotice(
                                        "小腕开始分析《${taskTitle.ifBlank { "当前会话" }.take(12)}》· 查看进度",
                                        Screen.SessionDetail(id), id
                                    )
                                    proactiveSeq += 1
                                    Log.i("WatchAgent", "voice task follow registered session=${id.take(12)} baseline=${baseline.size} title=${taskTitle.take(16)}")
                                }
                                entry?.workspace?.takeIf { it.isNotBlank() }?.let { lastWorkspace = it }
                                currentSessionId = id
                                if (listedHit != null) {
                                    screen = Screen.SessionDetail(id)
                                } else {
                                    pendingOpenSessionId = id
                                    client.watchSession(id)
                                }
                                composerSendTick += 1
                            }
                        }
                    }
                }
                "session_search" -> {
                    searchQuery = a.optString("target").trim()
                    currentSessionId = ""
                    screen = Screen.Home
                }
                "voice_close" -> VoiceRuntime.cancel()
            }
        }
    }

    // A voice task handed to DSH (prompt_current + follow=true): once the session
    // stops working and a fresh assistant reply exists, read it back aloud via the
    // proactive speaker (queued if the user is in a voice call). DSH usually also
    // appends a "语音播报摘要：" line; prefer that when present.
    LaunchedEffect(sessions.map { it.id to it.state }, store.messages.size, pendingVoiceTask) {
        val task = pendingVoiceTask ?: return@LaunchedEffect
        fun freshReply(): ChatMessage? = store.messagesFor(task.sessionId)
            .filter { it.role == MessageRole.AGENT && it.text.isNotBlank() && it.id !in task.baselineIds }
            .maxByOrNull { it.seq }
        fun isWorking(): Boolean {
            val st = sessions.firstOrNull { it.id == task.sessionId }?.state
            return st == RunState.WORKING || st == RunState.WAITING_APPROVAL
        }
        if (freshReply() == null || isWorking()) return@LaunchedEffect
        delay(1400)
        if (isWorking()) return@LaunchedEffect
        val last = freshReply() ?: return@LaunchedEffect
        val plain = MarkdownFormat.toPlainText(last.text).replace(Regex("\\s+"), " ").trim()
        if (plain.isBlank()) return@LaunchedEffect
        var summary = plain
        val marker = plain.indexOf("语音播报摘要")
        if (marker >= 0) {
            val after = plain.substring(marker).substringAfter("：", "").substringAfter(":", "").trim()
            if (after.isNotBlank()) summary = after
        }
        summary = summary.removePrefix("小腕：").trim()
        if (summary.length > 280) summary = summary.take(280).trimEnd() + "……详细内容在手表屏幕上了，点开就能看。"
        val accepted = AnnouncementManager.speakOrQueue(context, "小腕汇报：$summary", "task")
        val taskTitle = task.title.ifBlank { sessions.firstOrNull { it.id == task.sessionId }?.title ?: "" }
        TaskProgressNotifier.report(context, taskTitle, summary)
        Log.i("WatchAgent", "voice task follow completed session=${task.sessionId.take(12)} chars=${summary.length} spoken=$accepted")
        proactiveNotice = ProactiveNotice("小腕分析完了 · 点此查看", Screen.SessionDetail(task.sessionId), task.sessionId)
        proactiveSeq += 1
        pendingVoiceTask = null
    }

    // Silent visible progress notification while the delegated task runs; cleared
    // when the task ends or the app has no pending task.
    LaunchedEffect(pendingVoiceTask, sessions.map { it.id to Triple(it.state, it.activity, it.steps.size) }) {
        val task = pendingVoiceTask
        if (task == null) {
            TaskProgressNotifier.cancel(context)
            return@LaunchedEffect
        }
        val s = sessions.firstOrNull { it.id == task.sessionId }
        val state = s?.state
        val working = state == RunState.WORKING || state == RunState.WAITING_APPROVAL
        val title = task.title.ifBlank { s?.title ?: "" }
        val activity = when {
            s == null -> "正在提交任务"
            working -> s.activity.ifBlank {
                if (state == RunState.WAITING_APPROVAL) "等待审批" else "正在处理"
            }
            else -> "正在整理分析结果"
        }
        TaskProgressNotifier.update(
            context, title, activity, s?.steps?.size ?: 0,
            ((System.currentTimeMillis() - task.startedAt) / 1000L).coerceAtLeast(0L).toInt(),
        )
    }

    // Proactive assistant notices: new approvals waiting, or a running session
    // finishing while the user is looking elsewhere. Only fires on transitions,
    // never on the initial snapshot, and stays visible for 6 seconds.
    LaunchedEffect(approvals.size, sessions.map { it.id to it.state }) {
        val pending = approvals.size
        val working = sessions.filter { it.state == RunState.WORKING || it.state == RunState.WAITING_APPROVAL }
            .map { it.id }.toSet()
        val prevPending = lastPendingCount
        val prevWorking = lastWorkingIds
        if (prevPending != null && pending > prevPending && pending > 0 &&
            screen !is Screen.Approvals && screen !is Screen.ApprovalDetail) {
            proactiveNotice = ProactiveNotice("$pending 项审批 · 点此查看", Screen.Approvals)
            proactiveSeq += 1
        }
        if (prevWorking != null) {
            val finished = prevWorking - working
            if (finished.isNotEmpty()) {
                val id = finished.first()
                val done = sessions.firstOrNull { it.id == id }
                if (done != null && screen != Screen.SessionDetail(id)) {
                    proactiveNotice = ProactiveNotice("「${done.title.take(16)}」已完成 · 点此查看", Screen.SessionDetail(id), id)
                    proactiveSeq += 1
                }
            }
        }
        lastPendingCount = pending
        lastWorkingIds = working
    }
    LaunchedEffect(proactiveSeq) {
        val seq = proactiveSeq
        if (seq > 0) {
            delay(10000)
            if (proactiveSeq == seq) proactiveNotice = null
        }
    }

    MaterialTheme {
        Box(Modifier.fillMaxSize()) {
        LiquidChromeBackground(Modifier.matchParentSize())
        if (!phoneMode) {
        AnimatedContent(
            targetState = screen,
            transitionSpec = {
                // Outgoing screen fades out before the incoming one appears so the
                // two transparent screens never draw on top of each other mid-switch.
                fadeIn(tween(150, delayMillis = 110)) togetherWith fadeOut(tween(90))
            },
            label = "screenContent",
        ) { target ->
        when (val current = target) {
            Screen.Home -> HomeScreen(
                sessions = sessions,
                approvals = approvals,
                connection = store.connection,
                statusLine = store.statusLine,
                capabilities = store.capabilities,
                searchQuery = searchQuery,
                onClearSearch = { searchQuery = "" },
                onCreateSession = { createSessionHere("") },
                onCreateSessionInWorkspace = { ws -> createSessionHere(ws) },
                onOpenSession = { id ->
                    VoiceRuntime.stop()
                    VoiceRuntime.resetState()
                    sessions.firstOrNull { it.id == id }?.workspace?.takeIf { it.isNotBlank() }
                        ?.let { lastWorkspace = it }
                    currentSessionId = id
                    screen = Screen.SessionDetail(id)
                },
                onOpenApprovals = { screen = Screen.Approvals },
                onOpenSettings = { screen = Screen.Settings },
                onQuickVoice = startQuickVoice,
                onStartPhoneCall = startPhoneCall,
            )

            Screen.Settings -> SettingsScreen(
                connection = store.connection,
                statusLine = store.statusLine,
                endpoint = store.endpoint,
                authToken = store.authToken,
                voiceEndpoint = voiceEndpoint,
                pairStatus = pairStatus,
                onPair = { code ->
                    pairStatus = "正在配对…"
                    client.pair(code) { ok, msg ->
                        pairStatus = if (ok) "配对成功，正在重连" else "配对失败：$msg"
                    }
                },
                onUseVoiceEndpoint = { url ->
                    voiceEndpoint = url
                    context.getSharedPreferences("agent_runtime", android.content.Context.MODE_PRIVATE)
                        .edit().putString("voice_endpoint", url).apply()
                    pairStatus = "语音地址已切换"
                },
                wakeWordEnabled = wakeWordEnabled,
                capabilities = store.capabilities,
                latencyMs = store.latencyMs,
                lastError = store.lastError,
                reconnectCount = store.reconnectCount,
                lastConnectedAt = store.lastConnectedAt,
                onCreateSession = { client.createSession() },
                onShowDiagnostics = { screen = Screen.Diagnostics },
                onQuickVoice = startQuickVoice,
                onBack = { screen = Screen.Home },
                onReconnect = { client.reconnect() },
                onDisconnect = { client.disconnect() },
                onUseEndpoint = { url ->
                    store.updateEndpoint(url)
                    AgentRuntime.saveEndpoint(url)
                    client.reconnect()
                },
                onToggleWakeWord = { enabled ->
                    wakeWordEnabled = enabled
                    context.getSharedPreferences(WakeWordService.PREFS_NAME, android.content.Context.MODE_PRIVATE)
                        .edit().putBoolean(WakeWordService.PREF_WAKE_WORD, enabled).apply()
                    if (enabled) {
                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                            try {
                                WakeWordService.start(context)
                                VoiceRuntime.setUiState(VoiceUiState(label = "语音唤醒已开启，请说“你好小智”"))
                            } catch (e: Exception) {
                                VoiceRuntime.setUiState(VoiceUiState(phase = VoicePhase.ERROR, label = "无法开启语音唤醒：${e.message}"))
                            }
                        } else {
                            VoiceRuntime.setUiState(VoiceUiState(phase = VoicePhase.ERROR, label = "语音唤醒需要麦克风权限"))
                            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    } else {
                        WakeWordService.stop(context)
                        VoiceRuntime.setUiState(VoiceUiState(label = "语音唤醒已关闭"))
                    }
                },
            )

            is Screen.SessionDetail -> {
                val session = sessions.firstOrNull { it.id == current.id }
                if (session == null) {
                    screen = Screen.Home
                } else {
                    SessionDetailScreen(
                        session = session,
                        messages = store.messagesFor(current.id),
                        pendingApprovals = approvals.count { it.sessionId == current.id },
                        connected = store.connection == ConnectionState.CONNECTED,
                        historyLoading = store.historyLoading.contains(current.id),
                        capabilities = store.capabilities,
                        onLoadOlder = { client.requestHistory(current.id, session.beforeSeq) },
                        onStopSession = { client.cancelSession(current.id) },
                        onVoiceInput = { startConversationVoice(session.id) },
                        onOpenAssistant = startQuickVoice,
                        scrollToLatestTick = composerSendTick,
                        voiceState = voiceState,
                        onBack = {
                            if (voiceState.conversation && voiceState.phase != VoicePhase.IDLE) VoiceRuntime.stop()
                            screen = Screen.Home
                        },
                        onOpenApprovals = { screen = Screen.Approvals },
                        onOpenSettings = { screen = Screen.SessionSettings(session.id) },
                        onQuickPrompt = { text ->
                            if (store.connection == ConnectionState.CONNECTED) {
                                val msgId = client.sendPrompt(session.id, text)
                                if (msgId.isNotBlank()) {
                                    store.addLocalMessage(msgId, session.id, text)
                                    composerSendTick += 1
                                }
                            }
                        },
                    )
                }
            }

            is Screen.SessionSettings -> {
                val session = sessions.firstOrNull { it.id == current.id }
                if (session == null) {
                    screen = Screen.Home
                } else {
                    SessionSettingsScreen(
                        session = session,
                        connected = store.connection == ConnectionState.CONNECTED,
                        models = store.models,
                        onRequestModels = { client.requestModels() },
                        onSetModel = { provider, model, effort ->
                            if (store.connection == ConnectionState.CONNECTED) {
                                client.setSessionModel(session.id, provider, model, effort)
                            }
                        },
                        onStopSession = { client.cancelSession(session.id) },
                        onRename = { title -> client.renameSession(session.id, title) },
                        onSetPinned = { pinned -> client.pinSession(session.id, pinned) },
                        onSetArchived = { archived -> client.archiveSession(session.id, archived) },
                        onQuickVoice = startQuickVoice,
                        onOpenGlobalSettings = { screen = Screen.Settings },
                        onBack = { screen = Screen.SessionDetail(session.id) },
                    )
                }
            }

            Screen.Diagnostics -> DiagnosticsScreen(
                connection = store.connection,
                statusLine = store.statusLine,
                endpoint = store.endpoint,
                capabilities = store.capabilities,
                latencyMs = store.latencyMs,
                lastError = store.lastError,
                reconnectCount = store.reconnectCount,
                lastConnectedAt = store.lastConnectedAt,
                diagnostics = store.diagnostics,
                onBack = { screen = Screen.Settings },
                onReconnect = { client.reconnect() },
            )

            Screen.Approvals -> ApprovalsScreen(
                approvals = approvals,
                onBack = { screen = Screen.Home },
                onOpen = { screen = Screen.ApprovalDetail(it) },
            )

            is Screen.ApprovalDetail -> {
                val approval = approvals.firstOrNull { it.id == current.id }
                if (approval == null) {
                    screen = Screen.Approvals
                } else {
                    ApprovalDetailScreen(
                        approval = approval,
                        onBack = { screen = Screen.Approvals },
                        onDecision = { allowed ->
                            val decision = if (allowed) "allow_once" else "deny"
                            if (store.connection == ConnectionState.CONNECTED) {
                                client.sendApproval(approval.id, decision)
                            }
                            store.resolveApproval(0L, approval.id, decision)
                            screen = Screen.SessionDetail(approval.sessionId)
                        },
                    )
                }
            }
        }
        }
        }
        // Proactive assistant notice (approval waiting / session finished).
        AnimatedVisibility(
            visible = !phoneMode && proactiveNotice != null && screen !is Screen.SessionDetail && screen !is Screen.ApprovalDetail,
            enter = fadeIn(tween(200)),
            exit = fadeOut(tween(240)),
            modifier = Modifier.align(Alignment.BottomCenter)
                .padding(bottom = 20.dp, start = 44.dp, end = 44.dp),
        ) {
            val n = proactiveNotice
            if (n != null) {
                Row(
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(15.dp))
                        .background(WatchColors.AmberContainer.copy(alpha = 0.97f))
                        .border(2.dp, WatchColors.AmberBorder, RoundedCornerShape(15.dp))
                        .clickable {
                            screen = n.target
                            if (n.sessionId.isNotBlank()) currentSessionId = n.sessionId
                            proactiveNotice = null
                        }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(5.dp).clip(CircleShape).background(Amber))
                    Spacer(Modifier.width(5.dp))
                    Text(
                        n.text, color = Amber, fontSize = 10.sp, lineHeight = 13.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                    )
                }
            }
        }
        // Fallback orb when SYSTEM_ALERT_WINDOW is not granted: visible in-app
        // (the WindowManager overlay covers all apps when permission exists).
        if (!phoneMode && !Settings.canDrawOverlays(context)) {
            AnimatedVisibility(
                visible = voiceState.phase != VoicePhase.IDLE && !voiceState.conversation && !voiceState.phone,
                enter = fadeIn(tween(220)),
                exit = fadeOut(tween(280)),
                modifier = Modifier.fillMaxSize(),
            ) {
                AndroidView(
                    factory = { ctx ->
                        VoiceOrbView(ctx).apply {
                            setOnCancelListener { VoiceRuntime.cancel() }
                            setOnFinishInputListener { VoiceRuntime.finishInput() }
                        }
                    },
                    update = { view -> view.setState(voiceState) },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        if (phoneMode) {
            val taskText = pendingVoiceTask?.let { t ->
                val ts = sessions.firstOrNull { it.id == t.sessionId }
                val title = t.title.ifBlank { ts?.title ?: "当前会话" }
                buildString {
                    append("正在分析《${title.take(10)}》")
                    ts?.activity?.takeIf { it.isNotBlank() }?.let { append(" · ${it.take(12)}") }
                    val n = ts?.steps?.size ?: 0
                    if (n > 0) append(" · ${n}步")
                }
            }
            PhoneCallScreen(
                state = voiceState,
                muted = phoneMuted,
                proactive = phoneProactive,
                taskProgress = taskText,
                onToggleMute = { VoiceRuntime.setPhoneMuted(!phoneMuted) },
                onToggleProactive = { VoiceRuntime.setPhoneProactive(!phoneProactive) },
                onHangUp = { VoiceRuntime.endPhoneMode() },
                onRetry = { VoiceRuntime.retryPhoneMode() },
                modifier = Modifier.fillMaxSize(),
            )
        }
        }
    }
}

@Composable
private fun HomeScreen(
    sessions: List<AgentSession>,
    approvals: List<ApprovalRequest>,
    connection: ConnectionState,
    statusLine: String,
    capabilities: AgentCapabilities,
    searchQuery: String,
    onClearSearch: () -> Unit,
    onCreateSession: () -> Unit,
    onCreateSessionInWorkspace: (String) -> Unit,
    onOpenSession: (String) -> Unit,
    onOpenApprovals: () -> Unit,
    onOpenSettings: () -> Unit,
    onQuickVoice: () -> Unit,
    onStartPhoneCall: () -> Unit,
) {
    val listState = rememberScalingLazyListState()
    val canCreate = capabilities.supports("session.create")
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("agent_runtime", android.content.Context.MODE_PRIVATE) }
    var collapsedSections by remember {
        mutableStateOf(prefs.getStringSet("collapsed_workspaces", emptySet())?.toSet() ?: emptySet())
    }
    val toggleSection: (String) -> Unit = { key ->
        val next = if (key in collapsedSections) collapsedSections - key else collapsedSections + key
        collapsedSections = next
        prefs.edit().putStringSet("collapsed_workspaces", next).apply()
    }
    Box(Modifier.fillMaxSize()) {
        ScalingLazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            autoCentering = null,
            verticalArrangement = Arrangement.spacedBy(6.dp),
            contentPadding = PaddingValues(top = 26.dp, bottom = 34.dp, start = 20.dp, end = 20.dp),
        ) {
            item {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "会话", color = TextPrimary, fontSize = 26.sp,
                            fontWeight = FontWeight.Black, letterSpacing = (-0.4).sp,
                        )
                        Spacer(Modifier.width(6.dp))
                        Box(Modifier.size(14.dp).clip(CircleShape).background(WatchColors.holoBrush))
                    }
                    Spacer(Modifier.height(6.dp))
                    val connColor = connectionColor(connection)
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(connColor.copy(alpha = 0.12f))
                            .border(2.dp, connColor.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
                            .clickable(onClick = onOpenSettings)
                            .padding(horizontal = 9.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(5.dp).clip(CircleShape).background(connColor))
                        Spacer(Modifier.width(4.dp))
                        Text(
                            connectionLine(connection, statusLine), color = TextSecondary,
                            fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            if (searchQuery.isNotBlank()) {
                item {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(Accent.copy(alpha = 0.14f))
                            .border(2.dp, Accent.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
                            .clickable(onClick = onClearSearch)
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "搜索：$searchQuery  ×",
                            color = Accent, fontSize = 10.sp, maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            item {
                Row(
                    modifier = Modifier.fillMaxWidth()
                        .hardShadow(24.dp)
                        .clip(RoundedCornerShape(24.dp))
                        .background(Brush.linearGradient(listOf(Color(0xFF0C0C10), Color(0xFF2A2A33))))
                        .border(2.dp, WatchColors.Ink, RoundedCornerShape(24.dp))
                        .clickable(onClick = onQuickVoice)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier.size(40.dp).clip(CircleShape).background(WatchColors.holoBrush),
                        contentAlignment = Alignment.Center,
                    ) {
                        MicGlyph(Modifier.size(21.dp), WatchColors.Ink)
                    }
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("说句话", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                        val pendingCount = approvals.size
                        val runningCount = sessions.count { it.state == RunState.WORKING || it.state == RunState.WAITING_APPROVAL }
                        val voiceHint = when {
                            pendingCount > 0 -> "$pendingCount 项待审批"
                            runningCount > 0 -> "$runningCount 个任务运行中"
                            else -> "语音 · 审批 · 设置"
                        }
                        Text(
                            voiceHint, color = Color(0xFFDADAE2), fontSize = 11.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    GlyphIcon("chevron_right", Color.White, Modifier.size(20.dp), "语音")
                }
            }
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    HomeActionButton(
                        label = if (canCreate) "新建" else "刷新",
                        glyph = if (canCreate) "add" else "refresh",
                        modifier = Modifier.weight(1f),
                    ) { if (canCreate) onCreateSession() else onOpenSettings() }
                    HomeActionButton(
                        label = "电话", glyph = "call",
                        modifier = Modifier.weight(1f),
                        onClick = onStartPhoneCall,
                    )
                    HomeActionButton(
                        label = "设置", glyph = "gear",
                        modifier = Modifier.weight(1f),
                        onClick = onOpenSettings,
                    )
                }
            }
            if (approvals.isNotEmpty()) {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .background(WatchColors.AmberContainer)
                            .border(2.dp, WatchColors.AmberBorder, RoundedCornerShape(18.dp))
                            .clickable(onClick = onOpenApprovals)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(7.dp).clip(CircleShape).background(Amber))
                        Spacer(Modifier.width(7.dp))
                        Text(
                            "${approvals.size} 项审批待处理", color = Amber,
                            fontSize = 13.sp, fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1f),
                        )
                        GlyphIcon("chevron_right", Amber, Modifier.size(16.dp), "查看")
                    }
                }
            }
            val q = searchQuery.trim()
            val visibleSessions = if (q.isBlank()) sessions else sessions.filter { s ->
                s.title.contains(q, ignoreCase = true) ||
                    s.workspace.contains(q, ignoreCase = true) ||
                    s.preview.contains(q, ignoreCase = true)
            }
            val pinnedSessions = visibleSessions.filter { it.pinned && !it.archived }
            val restSessions = visibleSessions.filter { !it.archived && !it.pinned }
            val archivedSessions = visibleSessions.filter { it.archived }
            val workspaceGroups = restSessions.groupBy { it.workspace.trim().ifBlank { "未分组" } }.toList()
            if (pinnedSessions.isNotEmpty()) {
                val key = "__pinned__"
                item {
                    WorkspaceSectionHeader(
                        "置顶", pinnedSessions.size,
                        collapsed = key in collapsedSections,
                        onToggle = { toggleSection(key) },
                    )
                }
                if (key !in collapsedSections) {
                    items(count = pinnedSessions.size) { index ->
                        val session = pinnedSessions[index]
                        SessionRow(session = session, onClick = { onOpenSession(session.id) })
                    }
                }
            }
            workspaceGroups.forEach { (workspace, list) ->
                val key = "ws:$workspace"
                item {
                    WorkspaceSectionHeader(
                        "工作区 · $workspace", list.size,
                        collapsed = key in collapsedSections,
                        onToggle = { toggleSection(key) },
                        onCreate = { onCreateSessionInWorkspace(workspace) },
                    )
                }
                if (key !in collapsedSections) {
                    items(count = list.size) { index ->
                        val session = list[index]
                        SessionRow(session = session, onClick = { onOpenSession(session.id) })
                    }
                }
            }
            if (archivedSessions.isNotEmpty()) {
                val key = "__archived__"
                item {
                    WorkspaceSectionHeader(
                        "已归档", archivedSessions.size,
                        collapsed = key in collapsedSections,
                        onToggle = { toggleSection(key) },
                    )
                }
                if (key !in collapsedSections) {
                    items(count = archivedSessions.size) { index ->
                        val session = archivedSessions[index]
                        SessionRow(session = session, onClick = { onOpenSession(session.id) })
                    }
                }
            }
            if (visibleSessions.isEmpty()) {
                item {
                    Text(
                        if (q.isNotBlank()) "没有匹配「$q」的会话，点上方搜索标签清除。"
                        else "暂无会话，点上方「新建」开始。",
                        color = TextMuted, fontSize = 12.sp,
                        textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                    )
                }
            }
            item {
                Text(
                    "DSH · 事件推送 · 审批在手表内完成",
                    color = TextMuted,
                    fontSize = 10.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                )
            }
        }
        WatchTimeText(Modifier.align(Alignment.TopCenter))
    }
}

@Composable
private fun WorkspaceSectionHeader(
    title: String,
    count: Int,
    collapsed: Boolean = false,
    onToggle: (() -> Unit)? = null,
    onCreate: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = onToggle != null) { onToggle?.invoke() }
            .padding(start = 8.dp, end = 4.dp, top = 5.dp, bottom = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title, color = TextSecondary, fontSize = 12.sp,
            fontWeight = FontWeight.Bold, letterSpacing = 0.4.sp,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(4.dp))
        Text("$count", color = TextMuted, fontSize = 11.sp)
        if (onCreate != null) {
            Spacer(Modifier.width(2.dp))
            Box(
                modifier = Modifier.size(28.dp).clip(CircleShape)
                    .background(AccentDim.copy(alpha = 0.55f))
                    .clickable(onClick = onCreate),
                contentAlignment = Alignment.Center,
            ) {
                GlyphIcon("add", Accent, Modifier.size(14.dp), "在工作区新建会话")
            }
        }
        if (onToggle != null) {
            Box(
                modifier = Modifier.size(26.dp).clip(CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                val chevronAngle by animateFloatAsState(
                    targetValue = if (collapsed) 180f else 0f,
                    animationSpec = tween(180, easing = FastOutSlowInEasing),
                    label = "workspaceChevron",
                )
                GlyphIcon(
                    "down", TextMuted,
                    Modifier.size(12.dp).rotate(chevronAngle),
                    if (collapsed) "展开" else "折叠",
                )
            }
        }
    }
}

@Composable
private fun HomeActionButton(
    label: String,
    glyph: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Row(
        modifier = modifier.hardShadow(23.dp).height(46.dp)
            .clip(RoundedCornerShape(23.dp))
            .background(CardBg)
            .border(2.dp, WatchColors.SurfaceBorder, RoundedCornerShape(23.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 5.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GlyphIcon(glyph, if (enabled) Accent else TextMuted, Modifier.size(15.dp), label)
        Spacer(Modifier.width(4.dp))
        Text(label, color = if (enabled) TextPrimary else TextMuted, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

@Composable
private fun SessionRow(session: AgentSession, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .hardShadow(18.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(CardBg)
            .border(2.dp, WatchColors.SurfaceBorder, RoundedCornerShape(18.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                session.title,
                color = TextPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            val sc = stateColor(session.state)
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(sc.copy(alpha = 0.12f))
                    .padding(horizontal = 7.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(5.dp).clip(CircleShape).background(sc))
                Spacer(Modifier.width(4.dp))
                Text(session.state.label, color = sc, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
        }
        Spacer(Modifier.height(4.dp))
        val previewText = remember(session.preview) { MarkdownFormat.toPreview(session.preview) }
        Text(
            previewText.ifBlank { "点击查看会话" },
            color = TextSecondary,
            fontSize = 13.sp,
            lineHeight = 17.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(5.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                session.workspace.ifBlank { "DSH" }, color = TextMuted, fontSize = 11.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
            if (session.updatedAt.isNotBlank()) {
                Spacer(Modifier.width(6.dp))
                Text(session.updatedAt, color = TextMuted, fontSize = 11.sp)
            }
        }
    }
}

@Composable
private fun SessionDetailScreen(
    session: AgentSession,
    messages: List<ChatMessage>,
    pendingApprovals: Int,
    connected: Boolean,
    historyLoading: Boolean,
    capabilities: AgentCapabilities,
    onLoadOlder: () -> Unit,
    onStopSession: () -> Unit,
    onVoiceInput: () -> Unit,
    onOpenAssistant: () -> Unit,
    scrollToLatestTick: Int,
    voiceState: VoiceUiState,
    onBack: () -> Unit,
    onOpenApprovals: () -> Unit,
    onOpenSettings: () -> Unit,
    onQuickPrompt: (String) -> Unit,
) {
    var draft by remember { mutableStateOf("") }
    var readerMessage by remember { mutableStateOf<ChatMessage?>(null) }
    BackHandler(enabled = readerMessage != null) { readerMessage = null }
    val conversationListening = voiceState.conversation && (
        voiceState.phase == VoicePhase.CONNECTING ||
            voiceState.phase == VoicePhase.RECORDING ||
            voiceState.phase == VoicePhase.WAITING
        )
    LaunchedEffect(Unit) {
        VoiceRuntime.conversationDraft.collect { text ->
            if (text.isNotBlank()) {
                draft = if (draft.isBlank()) text else draft.trimEnd() + " " + text
            }
        }
    }
    // The composer grows upward as text wraps (up to 4 lines). Reserve matching
    // bottom content padding so the last message stays reachable above it.
    // Compact single-line pill by default; expands into a multi-line card only
    // when there is enough text to wrap (keeps the empty composer slim and low).
    val composerExpanded = draft.length > 4 || draft.contains('\n') ||
        (conversationListening && (voiceState.transcript?.length ?: 0) > 4)
    val composerExtra by animateDpAsState(
        targetValue = if (composerExpanded) 42.dp else 0.dp,
        animationSpec = tween(200, easing = FastOutSlowInEasing),
        label = "composerExtra",
    )
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val m = watchMetrics()
    val ordered = remember(messages) { messages.sortedBy { it.seq } }
    val displayMessages = remember(ordered, session.id) { collapseProcessMessages(ordered, session.id) }
    val working = session.state == RunState.WORKING || session.state == RunState.WAITING_APPROVAL
    val canStop = capabilities.supports("session.cancel")
    val hasOlder = session.hasMore && session.beforeSeq > 0L
    val hasLive = session.activity.isNotBlank() || session.steps.isNotEmpty() || working
    val isAtBottom by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            info.totalItemsCount == 0 ||
                (info.visibleItemsInfo.lastOrNull()?.index ?: -1) >= info.totalItemsCount - 2
        }
    }
    var follow by remember(session.id) { mutableStateOf(true) }
    // A user send (text or voice-to-text draft) must jump the viewport to the
    // freshly inserted optimistic message even if they had scrolled up earlier.
    LaunchedEffect(scrollToLatestTick) {
        if (scrollToLatestTick > 0) {
            follow = true
            withFrameNanos { }
            val count = listState.layoutInfo.totalItemsCount
            if (count > 1 && ordered.isNotEmpty()) runCatching { listState.scrollToItem(count - 1) }
        }
    }
    val dragged by listState.interactionSource.collectIsDraggedAsState()
    LaunchedEffect(session.id) {
        snapshotFlow { listState.layoutInfo.totalItemsCount }.collect { count ->
            // Never scroll a title-only / live-card-only conversation: scrollToItem
            // ignores the top contentPadding and drags content under the header.
            if (count > 1 && ordered.isNotEmpty() && follow) runCatching { listState.scrollToItem(count - 1) }
        }
    }
    LaunchedEffect(dragged) {
        if (dragged) follow = false else { withFrameNanos { }; follow = isAtBottom }
    }
    LaunchedEffect(ordered.size, ordered.lastOrNull()?.id, session.steps.size, session.activity) {
        if (follow && ordered.isNotEmpty()) {
            withFrameNanos { }
            val count = listState.layoutInfo.totalItemsCount
            if (count > 1) runCatching { listState.scrollToItem(count - 1) }
        }
    }
    // The list is clipped above the bottom controls instead of scrolling behind
    // them: a translucent composer must never sit on top of an opaque bubble.
    // The top stays full-bleed so content scrolls transparently under the clock
    // and the small glass controls.
    val bottomOverlay = m.composerHeight + composerExtra +
        if (pendingApprovals > 0) 44.dp else 2.dp
    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            // Full-height reading pane: messages scroll behind the fully
            // translucent top buttons and bottom composer (never clipped into
            // a narrow middle strip). contentPadding keeps first/last reachable.
            modifier = Modifier.fillMaxSize()
                .padding(horizontal = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            contentPadding = PaddingValues(
                top = m.headerTop + m.headerButton + 2.dp,
                bottom = bottomOverlay + 4.dp,
            ),
        ) {
            if (hasOlder) {
                item {
                    Box(
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                            .background(CardBgAlt)
                            .clickable(enabled = connected && !historyLoading) { onLoadOlder() }
                            .padding(vertical = 7.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            if (historyLoading) "加载中…" else "↑ 加载更早消息",
                            color = if (connected) Accent else TextMuted, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }
            if (ordered.isEmpty() && !hasLive) {
                item {
                    Text(
                        "暂无消息 · 点输入框或麦克风",
                        color = TextMuted, fontSize = 12.sp, textAlign = TextAlign.Center,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp),
                    )
                }
            }
            items(count = displayMessages.size, key = { index -> "msg-${displayMessages[index].id}" }) { index ->
                val msg = displayMessages[index]
                MessageBubble(msg, onOpenReader = {
                    Log.i("WatchAgent", "open reader: ${msg.id} len=${msg.text.length}")
                    readerMessage = msg
                })
            }
            if (hasLive) item { LiveActivityCard(session) }
            item { Spacer(Modifier.height(1.dp)) }
        }
        RoundIconButton(
            "back", "返回会话列表", onBack,
            modifier = Modifier.align(Alignment.TopStart).padding(start = m.headerInset, top = m.headerTop).size(m.headerButton),
        )
        RoundIconButton(
            "gear", "会话设置", onOpenSettings,
            modifier = Modifier.align(Alignment.TopEnd).padding(end = m.headerInset, top = m.headerTop).size(m.headerButton),
        )
        // Visible, human-usable assistant entry. Separate from the composer mic:
        // this opens the global voice assistant (orb), the mic transcribes into DSH.
        Row(
            modifier = Modifier.align(Alignment.TopCenter)
                .padding(top = m.headerTop + 2.dp)
                .height(26.dp)
                .widthIn(min = 54.dp, max = 62.dp)
                .clip(RoundedCornerShape(13.dp))
                .background(WatchColors.Surface.copy(alpha = 0.06f))
                .border(1.5.dp, WatchColors.Ink.copy(alpha = 0.72f), RoundedCornerShape(13.dp))
                .clickable(onClick = onOpenAssistant)
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            GlyphIcon("orb", Accent, Modifier.size(13.dp), "语音助手")
            Spacer(Modifier.width(3.dp))
            Text("助手", color = TextPrimary, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        }
        if (!follow && !isAtBottom && pendingApprovals == 0) {
            Box(
                modifier = Modifier.align(Alignment.BottomEnd)
                    .padding(end = 10.dp, bottom = m.composerHeight + composerExtra + 10.dp)
                    .size(36.dp)
                    .hardShadow(18.dp)
                    .clip(CircleShape)
                    .background(WatchColors.Surface)
                    .border(2.dp, WatchColors.Ink, CircleShape)
                    .clickable {
                        follow = true
                        scope.launch {
                            val last = listState.layoutInfo.totalItemsCount - 1
                            if (last >= 0) runCatching { listState.animateScrollToItem(last) }
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                GlyphIcon("down", Accent, Modifier.size(20.dp), "回到最新消息")
            }
        }
        // Approval capsule only. The model picker lives in session settings; the
        // old persistent model chip sat mid-screen and covered the conversation.
        if (pendingApprovals > 0 && (ordered.isNotEmpty() || hasLive)) {
            Row(
                modifier = Modifier.align(Alignment.BottomCenter)
                    .padding(bottom = m.composerHeight + composerExtra + 8.dp)
                    .height(34.dp)
                    .widthIn(max = 172.dp)
                    .clip(RoundedCornerShape(17.dp))
                    .background(WatchColors.AmberContainer)
                    .border(2.dp, WatchColors.Ink, RoundedCornerShape(17.dp))
                    .clickable(onClick = onOpenApprovals)
                    .padding(horizontal = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(6.dp).clip(CircleShape).background(Amber))
                Spacer(Modifier.width(6.dp))
                Text(
                    "待审批 · $pendingApprovals 项", color = Amber, fontSize = 12.sp,
                    fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f),
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                GlyphIcon("chevron_right", Amber, Modifier.size(16.dp), "查看审批")
            }
        }
        val compactComposer = !composerExpanded
        val composerBorder by animateColorAsState(
            if (conversationListening) WatchColors.HoloViolet else WatchColors.Ink,
            animationSpec = tween(180), label = "composerBorder",
        )
        val micBg by animateColorAsState(
            if (conversationListening) WatchColors.HoloViolet else Color.Transparent,
            animationSpec = tween(180), label = "micBg",
        )
        val sendEnabled = if (working) connected && canStop else connected && draft.isNotBlank()
        val sendBg by animateColorAsState(
            if (sendEnabled) WatchColors.Ink else WatchColors.SurfaceRaised,
            animationSpec = tween(180), label = "sendBg",
        )
        val composerShape = RoundedCornerShape(if (compactComposer) 22.dp else 24.dp)
        val liveText = if (conversationListening) voiceState.transcript.orEmpty() else draft
        val iconButtons: @Composable () -> Unit = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier.size(30.dp).clip(CircleShape).background(micBg)
                        .clickable(onClick = onVoiceInput),
                    contentAlignment = Alignment.Center,
                ) {
                    if (conversationListening) {
                        Box(Modifier.size(9.dp).clip(RoundedCornerShape(2.dp)).background(Color.White))
                    } else {
                        MicGlyph(Modifier.size(17.dp), Accent)
                    }
                }
                Spacer(Modifier.width(6.dp))
                Box(
                    modifier = Modifier.size(30.dp).clip(CircleShape)
                        .background(sendBg)
                        .clickable(enabled = sendEnabled) {
                            if (working) onStopSession() else {
                                val text = draft.trim()
                                if (text.isNotEmpty()) { onQuickPrompt(text); draft = "" }
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    if (working) {
                        Box(Modifier.size(9.dp).clip(RoundedCornerShape(2.dp)).background(if (sendEnabled) Color.White else WatchColors.TextMuted))
                    } else {
                        GlyphIcon("send", if (sendEnabled) Color.White else WatchColors.TextMuted, Modifier.size(15.dp), "发送")
                    }
                }
            }
        }
        Box(
            modifier = Modifier.align(Alignment.BottomCenter)
                .padding(bottom = m.composerBottomGap)
                .width(m.composerWidth)
                .animateContentSize(animationSpec = tween(220, easing = FastOutSlowInEasing))
                .clip(composerShape)
                .background(WatchColors.Surface.copy(alpha = 0.10f))
                .border(2.dp, composerBorder, composerShape),
        ) {
            Column(Modifier.fillMaxWidth()) {
                // Kept at the same position in the Column tree so the BasicTextField
                // node (and IME focus) survives the compact <-> expanded transition.
                BasicTextField(
                    value = liveText,
                    onValueChange = { newText ->
                        // Never block the native IME: if the user starts typing while
                        // conversation voice input is listening, end voice input and
                        // keep the typed text.
                        if (conversationListening) VoiceRuntime.stop()
                        draft = newText
                    },
                    modifier = Modifier.fillMaxWidth().padding(
                        start = 12.dp,
                        end = if (compactComposer) 74.dp else 10.dp,
                        top = 5.dp,
                        bottom = if (compactComposer) 5.dp else 0.dp,
                    ),
                    singleLine = false,
                    maxLines = 4,
                    textStyle = TextStyle(color = TextPrimary, fontSize = 15.sp, lineHeight = 20.sp),
                    cursorBrush = SolidColor(Accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Default),
                    decorationBox = { inner ->
                        Box(contentAlignment = Alignment.CenterStart) {
                            if (liveText.isEmpty()) {
                                Text(if (conversationListening) "语音输入…" else "发消息…", color = TextMuted, fontSize = 14.sp)
                            }
                            inner()
                        }
                    },
                )
                if (!compactComposer) {
                    Spacer(Modifier.height(5.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(start = 10.dp, end = 8.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (conversationListening) {
                            Box(Modifier.size(6.dp).clip(CircleShape).background(Accent))
                            Spacer(Modifier.width(5.dp))
                            Text("语音输入中…", color = Accent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                        Spacer(Modifier.weight(1f))
                        iconButtons()
                    }
                }
            }
            if (compactComposer) {
                Box(Modifier.align(Alignment.CenterEnd).padding(end = 6.dp)) {
                    iconButtons()
                }
            }
        }
        readerMessage?.let { msg ->
            MessageReaderOverlay(
                message = msg,
                m = m,
                onClose = { readerMessage = null },
            )
        }
        WatchTimeText(Modifier.align(Alignment.TopCenter))
    }
}

@Composable
private fun MessageReaderOverlay(
    message: ChatMessage,
    m: WatchMetrics,
    onClose: () -> Unit,
) {
    Box(Modifier.fillMaxSize().background(WatchColors.Background)) {
        AndroidView(
            factory = { ctx -> CircularReaderView(ctx, message.text) },
            modifier = Modifier.fillMaxSize(),
        )
        RoundIconButton(
            "back", "返回会话", onClose,
            modifier = Modifier.align(Alignment.TopStart)
                .padding(start = m.headerInset, top = m.headerTop)
                .size(m.headerButton),
        )
    }
}

@Composable
private fun LiveActivityCard(session: AgentSession) {
    val activity = session.activity.ifBlank {
        if (session.state == RunState.WORKING) "正在处理…" else "步骤记录"
    }
    var expandedStep by remember(session.id) { mutableStateOf(-1) }
    var stepsExpanded by remember(session.id) { mutableStateOf(false) }
    val steps = session.steps
    Column(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
            .background(WatchColors.Surface)
            .border(2.dp, WatchColors.Ink, RoundedCornerShape(18.dp))
            .padding(horizontal = 9.dp, vertical = 5.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().clickable(enabled = steps.isNotEmpty()) { stepsExpanded = !stepsExpanded },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(7.dp).clip(CircleShape)
                    .background(if (session.state == RunState.WORKING) Accent else TextMuted),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                activity, color = if (session.state == RunState.WORKING) Accent else TextSecondary,
                fontSize = 12.5.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (steps.isNotEmpty()) {
                Text("${steps.size} 步 ${if (stepsExpanded) "▴" else "▾"}", color = TextSecondary, fontSize = 10.sp)
            }
        }
        if (steps.isNotEmpty() && stepsExpanded) {
            Spacer(Modifier.height(2.dp))
            val shown = steps.takeLast(3)
            shown.forEachIndexed { idx, st ->
                val running = st.status == "running" || st.status == "pending" || st.status == "in_progress"
                val failed = st.isError || st.status == "error"
                val expanded = expandedStep == idx
                Column(
                    modifier = Modifier.fillMaxWidth()
                        .clickable { expandedStep = if (expanded) -1 else idx }
                        .padding(vertical = 1.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            when { running -> "◌"; failed -> "✕"; else -> "✓" },
                            color = when { running -> Accent; failed -> Danger; else -> Green },
                            fontSize = 11.sp,
                        )
                        Spacer(Modifier.width(4.dp))
                        val stepLabel = st.label.ifBlank { st.kind.ifBlank { "步骤" } }
                        Text(
                            stepLabel, color = if (running) Accent else TextSecondary,
                            fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1,
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            st.detail, color = TextMuted, fontSize = 11.sp, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                        )
                    }
                    if (expanded && st.detail.isNotBlank()) {
                        Text(
                            st.detail, color = TextSecondary, fontSize = 11.sp, lineHeight = 15.sp,
                            modifier = Modifier.padding(start = 15.dp, top = 2.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickActionChip(
    text: String,
    modifier: Modifier = Modifier,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(if (enabled) CardBg else CardBgAlt)
            .border(2.dp, if (enabled) Accent.copy(alpha = 0.24f) else WatchColors.SurfaceBorder, RoundedCornerShape(14.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = if (enabled) Accent else TextMuted, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
}

/**
 * Watch-face-like focus scaling: the message at the viewport center is full
 * size/brightness; items toward the top/bottom edges shrink to ~0.78x and fade
 * to ~0.38 alpha. Implemented in graphicsLayer so scrolling only invalidates
 * layers (no per-frame recomposition of message content).
 */
@Composable
private fun Modifier.edgeScale(listState: LazyListState, key: Any): Modifier =
    this.graphicsLayer {
        val info = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key } ?: return@graphicsLayer
        val vp = listState.layoutInfo
        val center = (vp.viewportStartOffset + vp.viewportEndOffset) / 2f
        val half = ((vp.viewportEndOffset - vp.viewportStartOffset).coerceAtLeast(1)) / 2f
        val itemCenter = info.offset + info.size / 2f
        val t = (1f - abs(itemCenter - center) / half).coerceIn(0f, 1f)
        val s = 0.92f + 0.08f * (t * t * (3f - 2f * t))
        scaleX = s
        scaleY = s
        alpha = 0.72f + 0.28f * t
        transformOrigin = TransformOrigin(0.5f, 0.5f)
    }

/**
 * Collapse each assistant turn's reasoning/tool progress into ONE folded
 * process block, matching DSH's folded "thinking and tool steps" presentation.
 * Intermediate assistant messages with no answer text are not shown as
 * separate cards; their thinking snippets and tool names accumulate until the
 * final answer (or the end of the running turn / next user message).
 */
private fun collapseProcessMessages(messages: List<ChatMessage>, sessionId: String): List<ChatMessage> {
    val out = ArrayList<ChatMessage>(messages.size)
    val thinkingParts = ArrayList<String>()
    val toolNames = LinkedHashSet<String>()
    var firstId: String? = null
    var firstSeq = 0L
    fun flushProcess() {
        if (thinkingParts.isEmpty() && toolNames.isEmpty()) return
        val id = "proc-" + (firstId ?: "turn")
        out.add(
            ChatMessage(
                id = id,
                role = MessageRole.AGENT,
                text = "",
                time = "",
                sessionId = sessionId,
                seq = firstSeq,
                thinking = thinkingParts.joinToString("\n\n"),
                tools = toolNames.toList(),
            ),
        )
        thinkingParts.clear()
        toolNames.clear()
        firstId = null
        firstSeq = 0L
    }
    for (m in messages) {
        if (m.role == MessageRole.AGENT) {
            val hasMeta = m.thinking.isNotBlank() || m.tools.isNotEmpty()
            if (m.text.isBlank()) {
                // Pure process/placeholder message: fold its metadata, never show it as a bubble.
                if (!hasMeta) continue
                if (firstId == null) { firstId = m.id; firstSeq = m.seq }
                val t = m.thinking.trim()
                if (t.isNotEmpty() && !thinkingParts.contains(t)) thinkingParts.add(t)
                toolNames.addAll(m.tools)
                continue
            }
            // Final/answer message: attach its own metadata to the same folded block,
            // emit the folded block once before the answer, then the answer without meta.
            if (hasMeta) {
                if (firstId == null) { firstId = m.id; firstSeq = m.seq }
                val t = m.thinking.trim()
                if (t.isNotEmpty() && !thinkingParts.contains(t)) thinkingParts.add(t)
                toolNames.addAll(m.tools)
            }
            flushProcess()
            out.add(if (hasMeta) m.copy(thinking = "", tools = emptyList()) else m)
        } else {
            flushProcess()
            out.add(m)
        }
    }
    flushProcess()
    return out
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MessageBubble(
    message: ChatMessage,
    modifier: Modifier = Modifier,
    onOpenReader: () -> Unit = {},
) {
    val isUser = message.role == MessageRole.USER
    val isSystem = message.role == MessageRole.SYSTEM
    val ctx = LocalContext.current
    var expanded by remember(message.id) { mutableStateOf(false) }
    val hasMeta = message.thinking.isNotBlank() || message.tools.isNotEmpty()
    val copyMessage = {
        if (message.text.isNotBlank()) {
            try {
                val cm = ctx.getSystemService(ClipboardManager::class.java)
                cm?.setPrimaryClip(ClipData.newPlainText("WatchAgent message", message.text))
                Toast.makeText(ctx, "已复制", Toast.LENGTH_SHORT).show()
                Log.i("WatchAgent", "message copied: ${message.id}")
            } catch (e: Exception) {
                Log.w("WatchAgent", "copy failed: ${e.message}")
            }
        }
    }
    if (isSystem) {
        val renderedSystem = remember(message.id, message.text) { MarkdownFormat.toAnnotated(message.text) }
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Text(
                renderedSystem, color = TextSecondary, fontSize = 12.sp, textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
            )
        }
        return
    }
    if (!isUser && message.text.isBlank() && !hasMeta) return
    val renderedText = remember(message.id, message.text) { MarkdownFormat.toAnnotated(message.text) }
    val shape = RoundedCornerShape(15.dp)
    val fill: Brush = if (isUser) {
        Brush.linearGradient(
            listOf(Color(0xB8C9BCFF), Color(0xB8A9F4EA), Color(0xB8FFBFEF)),
        )
    } else {
        SolidColor(Color(0xFFF7F7FA).copy(alpha = 0.84f))
    }
    val bubbleModifier = Modifier
        .then(if (isUser) Modifier.widthIn(max = 214.dp) else Modifier.fillMaxWidth())
        .clip(shape)
        .background(fill)
        .border(1.5.dp, WatchColors.Ink.copy(alpha = 0.86f), shape)
        .padding(horizontal = 8.dp, vertical = 5.dp)
    val rowClickModifier = if (message.text.isNotBlank()) {
        Modifier.combinedClickable(
            onClick = {
                Log.i("WatchAgent", "bubble clicked: ${message.id} len=${message.text.length}")
                onOpenReader()
            },
            onLongClick = { copyMessage() },
        )
    } else {
        Modifier
    }
    Column(
        modifier = modifier.fillMaxWidth().then(rowClickModifier),
        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start,
    ) {
        if (message.text.isNotBlank()) {
            Text(
                renderedText,
                color = TextPrimary,
                fontSize = 15.sp,
                lineHeight = 20.sp,
                fontWeight = if (isUser) FontWeight.Medium else FontWeight.Normal,
                modifier = bubbleModifier,
            )
            if (renderedText.text.length > 90) {
                Text(
                    "点开 · 全屏阅读",
                    color = Accent,
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .padding(start = 4.dp, top = 2.dp)
                        .clickable(onClick = onOpenReader),
                )
            }
        }
        if (!isUser && hasMeta) {
            // Like DSH, thinking and tool steps stay folded by default. The
            // collapsed header only says what is available; tool names and
            // thinking text appear only after the user taps it.
            AssistantProcessBlock(
                message = message,
                expanded = expanded,
                onToggle = { expanded = !expanded },
                asCard = message.text.isBlank(),
            )
        }
    }
}

@Composable
private fun AssistantProcessBlock(
    message: ChatMessage,
    expanded: Boolean,
    onToggle: () -> Unit,
    asCard: Boolean,
) {
    val thinking = message.thinking
    val tools = message.tools
    val title = buildString {
        if (thinking.isNotBlank()) append("💭 思考过程")
        if (tools.isNotEmpty()) {
            if (isNotEmpty()) append(" · ")
            append("🔧 ").append(tools.size).append(" 个工具")
        }
        append(if (expanded) " ▴" else " ▾")
    }
    val header: @Composable () -> Unit = {
        Text(
            title,
            color = TextSecondary,
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable(onClick = onToggle)
                .padding(horizontal = 4.dp, vertical = 3.dp),
        )
    }
    val detail: @Composable () -> Unit = {
        if (expanded) {
            Column(
                modifier = Modifier
                    .padding(top = 3.dp)
                    .widthIn(max = 206.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(WatchColors.SurfaceRaised)
                    .border(1.5.dp, WatchColors.Ink.copy(alpha = 0.7f), RoundedCornerShape(14.dp))
                    .padding(horizontal = 9.dp, vertical = 6.dp),
            ) {
                if (thinking.isNotBlank()) {
                    Text(thinking, color = TextSecondary, fontSize = 11.sp, lineHeight = 15.sp)
                }
                if (tools.isNotEmpty()) {
                    Text(
                        "工具：" + tools.joinToString(" · "),
                        color = Accent,
                        fontSize = 10.sp,
                        modifier = Modifier.padding(top = if (thinking.isNotBlank()) 3.dp else 0.dp),
                    )
                }
            }
        }
    }
    if (asCard) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(WatchColors.Surface.copy(alpha = 0.72f))
                .border(1.dp, WatchColors.Ink.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
                .padding(horizontal = 4.dp, vertical = 3.dp),
        ) {
            header()
            detail()
        }
    } else {
        Column(modifier = Modifier.fillMaxWidth()) {
            header()
            detail()
        }
    }
}

@Composable
private fun ApprovalsScreen(
    approvals: List<ApprovalRequest>,
    onBack: () -> Unit,
    onOpen: (String) -> Unit,
) {
    val listState = rememberScalingLazyListState()
    Box(Modifier.fillMaxSize()) {
        ScalingLazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            autoCentering = null,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(top = 26.dp, bottom = 36.dp, start = 20.dp, end = 20.dp),
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RoundIconButton("back", "返回", onBack, modifier = Modifier.size(44.dp))
                    Text(
                        "审批", color = TextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Black,
                        letterSpacing = (-0.3).sp, textAlign = TextAlign.Center, modifier = Modifier.weight(1f),
                    )
                    Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
                        if (approvals.isNotEmpty()) {
                            Text("${approvals.size}", color = Amber, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
            if (approvals.isEmpty()) {
                item {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(top = 26.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        GlyphIcon("orb", TextMuted, Modifier.size(34.dp), null)
                        Spacer(Modifier.height(8.dp))
                        Text("没有待审批", color = TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                        Text(
                            "后台收到请求后会出现在这里", color = TextMuted, fontSize = 12.sp,
                            textAlign = TextAlign.Center, modifier = Modifier.padding(top = 3.dp),
                        )
                    }
                }
            }
            items(count = approvals.size) { index ->
                val approval = approvals[index]
                Column(
                    modifier = Modifier.fillMaxWidth().hardShadow(18.dp).clip(RoundedCornerShape(18.dp))
                        .background(CardBg)
                        .border(2.dp, WatchColors.Ink, RoundedCornerShape(18.dp))
                        .clickable { onOpen(approval.id) }
                        .padding(horizontal = 13.dp, vertical = 10.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(7.dp).clip(CircleShape).background(Amber))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            approval.tool.ifBlank { "工具" }, color = Amber, fontSize = 12.sp,
                            fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f),
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        Text(approval.requestedAt, color = TextMuted, fontSize = 11.sp)
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        approval.summary, color = TextPrimary, fontSize = 15.sp, lineHeight = 19.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(4.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("查看详情并决定", color = Accent, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        GlyphIcon("chevron_right", Accent, Modifier.size(16.dp), null)
                    }
                }
            }
        }
        WatchTimeText(Modifier.align(Alignment.TopCenter))
    }
}

@Composable
private fun ApprovalDetailScreen(
    approval: ApprovalRequest,
    onBack: () -> Unit,
    onDecision: (Boolean) -> Unit,
) {
    val view = LocalView.current
    val listState = rememberScalingLazyListState()
    Box(Modifier.fillMaxSize()) {
        ScalingLazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            autoCentering = null,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(top = 26.dp, bottom = 36.dp, start = 20.dp, end = 20.dp),
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RoundIconButton("back", "返回", onBack, modifier = Modifier.size(44.dp))
                    Text(
                        "需要确认", color = TextPrimary, fontSize = 18.sp, fontWeight = FontWeight.Black,
                        textAlign = TextAlign.Center, modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.size(44.dp))
                }
            }
            item {
                Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
                    Text(
                        approval.tool.ifBlank { "工具请求" }, color = Amber, fontSize = 12.sp,
                        fontWeight = FontWeight.Bold, letterSpacing = 0.5.sp,
                    )
                    Spacer(Modifier.height(4.dp))
                    val summaryParts = remember(approval.summary) {
                        val text = approval.summary.trim()
                        val cut = text.lastIndexOf(' ')
                        val tail = if (cut > 0) text.substring(cut + 1) else ""
                        if (cut > 0 && tail.length > 14) text.substring(0, cut) to tail else text to ""
                    }
                    Text(
                        summaryParts.first, color = TextPrimary, fontSize = 18.sp, lineHeight = 23.sp,
                        fontWeight = FontWeight.ExtraBold,
                    )
                    if (summaryParts.second.isNotBlank()) {
                        Spacer(Modifier.height(3.dp))
                        Text(
                            summaryParts.second, color = TextPrimary, fontSize = 14.sp, lineHeight = 19.sp,
                            fontWeight = FontWeight.ExtraBold,
                        )
                    }
                }
            }
            item {
                Column(
                    modifier = Modifier.fillMaxWidth().hardShadow(18.dp).clip(RoundedCornerShape(18.dp)).background(CardBg)
                        .border(2.dp, WatchColors.Ink, RoundedCornerShape(18.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    Text("详情", color = TextMuted, fontSize = 11.sp, letterSpacing = 0.6.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(4.dp))
                    Text(approval.detail, color = TextSecondary, fontSize = 13.sp, lineHeight = 18.sp)
                }
            }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PillButton(
                        "允许一次", WatchColors.Ink, Modifier.fillMaxWidth().height(54.dp),
                        textColor = Color.White,
                    ) { view.performHapticFeedback(HapticFeedbackConstants.CONFIRM); onDecision(true) }
                    PillButton(
                        "拒绝", WatchColors.Surface, Modifier.fillMaxWidth().height(50.dp),
                        textColor = TextPrimary,
                    ) { view.performHapticFeedback(HapticFeedbackConstants.REJECT); onDecision(false) }
                }
            }
            item {
                Text(
                    "只影响本次请求 · 不提供“总是允许”", color = TextMuted, fontSize = 11.sp,
                    textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                )
            }
        }
        WatchTimeText(Modifier.align(Alignment.TopCenter))
    }
}

@Composable
private fun SessionSettingsScreen(
    session: AgentSession,
    connected: Boolean,
    models: List<com.scarlet.watchagent.model.ModelGroup>,
    onRequestModels: () -> Unit,
    onSetModel: (provider: String, model: String, effort: String) -> Unit,
    onStopSession: () -> Unit,
    onRename: (String) -> Unit,
    onSetPinned: (Boolean) -> Unit,
    onSetArchived: (Boolean) -> Unit,
    onQuickVoice: () -> Unit,
    onOpenGlobalSettings: () -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val tick = { view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
    var openProvider by remember(session.id) { mutableStateOf<String?>(null) }
    var pendingModelKey by remember(session.id) { mutableStateOf<String?>(null) }
    var pendingModel by remember(session.id) { mutableStateOf<Triple<String, String, String>?>(null) }
    var searching by remember(session.id) { mutableStateOf(false) }
    var modelQuery by remember(session.id) { mutableStateOf("") }
    val prefs = remember { context.getSharedPreferences("agent_runtime", android.content.Context.MODE_PRIVATE) }
    var recentProvider by remember(session.id) { mutableStateOf(prefs.getString("recent_model_provider", "") ?: "") }
    var copied by remember { mutableStateOf(false) }
    var renaming by remember(session.id) { mutableStateOf(false) }
    var titleDraft by remember(session.id) { mutableStateOf(session.title) }
    var requestedModels by remember(session.id) { mutableStateOf(false) }
    LaunchedEffect(session.provider, session.model, session.effort) {
        val p = pendingModel
        if (p != null && p.first == session.provider && p.second == session.model && p.third == session.effort) {
            pendingModel = null
        }
    }
    LaunchedEffect(pendingModel) {
        val p = pendingModel
        if (p != null) {
            delay(8000)
            if (pendingModel == p) pendingModel = null
        }
    }
    LaunchedEffect(connected) {
        if (connected) {
            requestedModels = true
            onRequestModels()
        }
    }
    val working = session.state == RunState.WORKING || session.state == RunState.WAITING_APPROVAL
    val effectiveProvider = pendingModel?.first ?: session.provider
    val effectiveModel = pendingModel?.second ?: session.model
    val effectiveEffort = pendingModel?.third ?: session.effort
    val currentGroup = models.firstOrNull { it.provider == effectiveProvider }
    val currentModel = currentGroup?.models?.firstOrNull { it.id == effectiveModel }
    val curModelName = currentModel?.name?.ifBlank { currentModel.id }
        ?: effectiveModel.ifBlank { "跟随电脑端默认" }
    val curProviderLabel = currentGroup?.name?.ifBlank { currentGroup.provider } ?: effectiveProvider
    val activeProvider = openProvider ?: effectiveProvider.ifBlank { models.firstOrNull()?.provider ?: "" }
    val orderedGroups = remember(models, effectiveProvider, recentProvider, modelQuery) {
        val base = models.sortedWith(
            compareByDescending<com.scarlet.watchagent.model.ModelGroup> { it.provider == effectiveProvider }
                .thenByDescending { it.provider == recentProvider }
                .thenBy { it.name.lowercase() },
        )
        if (modelQuery.isBlank()) base
        else base.mapNotNull { g ->
            val q = modelQuery.trim()
            val providerHit = g.name.contains(q, ignoreCase = true) || g.provider.contains(q, ignoreCase = true)
            val ms = if (providerHit) g.models else g.models.filter {
                it.id.contains(q, ignoreCase = true) || it.name.contains(q, ignoreCase = true)
            }
            if (ms.isEmpty()) null else com.scarlet.watchagent.model.ModelGroup(g.provider, g.name, ms)
        }
    }
    val stateList = rememberScalingLazyListState()
    Box(Modifier.fillMaxSize()) {
        ScalingLazyColumn(
            state = stateList,
            modifier = Modifier.fillMaxSize(),
            autoCentering = null,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(top = 26.dp, bottom = 42.dp, start = 20.dp, end = 20.dp),
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RoundIconButton("back", "返回会话", onBack, modifier = Modifier.size(44.dp))
                    Text(
                        "会话设置", color = TextPrimary, fontSize = 17.sp,
                        fontWeight = FontWeight.Black, letterSpacing = (-0.3).sp,
                        textAlign = TextAlign.Center, modifier = Modifier.weight(1f),
                    )
                    RoundIconButton("mic", "说句话", onQuickVoice, modifier = Modifier.size(44.dp))
                }
            }
            // Title + compact context tags (single line keeps the current-model
            // hero on the first screen without scrolling).
            item {
                Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 0.dp)) {
                    Text(
                        session.title, color = TextPrimary, fontSize = 17.sp, lineHeight = 21.sp,
                        fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.2).sp, maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(4.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TagChip(session.workspace.ifBlank { "未分组" }, Accent, WatchColors.AccentDim)
                        TagChip(session.state.label, stateColor(session.state), stateColor(session.state).copy(alpha = 0.16f))
                    }
                }
            }
            // Current model hero — unmistakable at a glance.
            item {
                Column(
                    modifier = Modifier.fillMaxWidth().hardShadow(22.dp).clip(RoundedCornerShape(22.dp))
                        .background(Brush.linearGradient(listOf(Color(0xFFF7F7FA), Color(0xFFE6E6EF))))
                        .border(2.dp, WatchColors.Ink, RoundedCornerShape(22.dp))
                        .padding(horizontal = 14.dp, vertical = 9.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(6.dp).clip(CircleShape).background(if (connected) Green else TextMuted))
                        Spacer(Modifier.width(5.dp))
                        Text(
                            "当前模型", color = Accent, fontSize = 11.sp,
                            fontWeight = FontWeight.Bold, letterSpacing = 0.6.sp,
                            modifier = Modifier.weight(1f),
                        )
                        if (pendingModel != null) {
                            Text("切换中…", color = Accent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        } else if (effectiveEffort.isNotBlank()) {
                            Text(
                                "思考 · ${effortLabel(effectiveEffort)}", color = Amber,
                                fontSize = 11.sp, fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        curModelName, color = TextPrimary, fontSize = 18.sp, lineHeight = 22.sp,
                        fontWeight = FontWeight.ExtraBold, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        curProviderLabel.ifBlank { "电脑端模型" } + if (working) " · 下次回复生效" else "",
                        color = TextSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            // Model picker — always visible, current provider expanded first.
            item {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("切换模型", color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    if (models.isNotEmpty()) {
                        Text("${models.sumOf { it.models.size }} 个", color = TextMuted, fontSize = 11.sp)
                        Spacer(Modifier.width(6.dp))
                        Box(
                            modifier = Modifier.clip(RoundedCornerShape(14.dp))
                                .background(if (searching) AccentDim else WatchColors.Surface)
                                .border(2.dp, WatchColors.Ink, RoundedCornerShape(14.dp))
                                .clickable { searching = !searching; if (!searching) modelQuery = "" }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                        ) {
                            Text(if (searching) "收起" else "搜索", color = Accent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
            if (searching && models.isNotEmpty()) {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        BasicTextField(
                            value = modelQuery,
                            onValueChange = { modelQuery = it.take(24) },
                            singleLine = true,
                            textStyle = TextStyle(color = TextPrimary, fontSize = 14.sp),
                            modifier = Modifier.weight(1f).clip(RoundedCornerShape(12.dp))
                                .background(WatchColors.Surface)
                                .border(2.dp, WatchColors.Ink, RoundedCornerShape(12.dp))
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                            decorationBox = { inner ->
                                if (modelQuery.isEmpty()) Text("模型或供应商名称", color = TextMuted, fontSize = 12.sp)
                                inner()
                            },
                        )
                        if (modelQuery.isNotEmpty()) {
                            Text(
                                "清空", color = Accent, fontSize = 11.sp,
                                modifier = Modifier.clip(RoundedCornerShape(12.dp)).clickable { modelQuery = "" }
                                    .padding(horizontal = 8.dp, vertical = 8.dp),
                            )
                        }
                    }
                }
            }
            if (models.isEmpty()) {
                item {
                    Column(
                        modifier = Modifier.fillMaxWidth().hardShadow(18.dp).clip(RoundedCornerShape(18.dp)).background(CardBg)
                            .border(2.dp, WatchColors.SurfaceBorder, RoundedCornerShape(18.dp))
                            .clickable(enabled = connected) { onRequestModels() }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                    ) {
                        Text(
                            when {
                                !connected -> "未连接电脑"
                                requestedModels -> "正在读取模型列表…"
                                else -> "轻点加载模型列表"
                            },
                            color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold,
                        )
                        Text("轻点重试 · 由 DSH 提供", color = TextMuted, fontSize = 11.sp, modifier = Modifier.padding(top = 2.dp))
                    }
                }
            } else {
                orderedGroups.forEach { group ->
                    val isCurrentProvider = group.provider == effectiveProvider
                    val expanded = group.provider == activeProvider || modelQuery.isNotBlank()
                    item(key = "provider:${group.provider}") {
                        ProviderHeaderRow(
                            title = group.name.ifBlank { group.provider },
                            count = group.models.size,
                            currentProvider = isCurrentProvider,
                            expanded = expanded,
                            onClick = { tick(); openProvider = if (expanded) null else group.provider },
                        )
                    }
                    if (expanded) {
                        group.models.forEach { m ->
                            val key = "${group.provider}::${m.id}"
                            val selected = group.provider == effectiveProvider && m.id == effectiveModel
                            val pending = pendingModelKey == key
                            val showEfforts = m.efforts.isNotEmpty() && ((selected && pendingModelKey == null) || pending)
                            item(key = "model:$key") {
                                ModelPickerRow(
                                    name = m.name.ifBlank { m.id },
                                    selected = selected,
                                    pending = pending,
                                    hasEfforts = m.efforts.isNotEmpty(),
                                    onClick = {
                                        tick()
                                        if (m.efforts.isEmpty()) {
                                            pendingModelKey = null
                                            pendingModel = Triple(group.provider, m.id, "")
                                            recentProvider = group.provider
                                            prefs.edit().putString("recent_model_provider", group.provider).apply()
                                            onSetModel(group.provider, m.id, "")
                                        } else if (pending) {
                                            pendingModelKey = null
                                        } else if (m.efforts.size == 1) {
                                            pendingModelKey = null
                                            pendingModel = Triple(group.provider, m.id, m.efforts.first())
                                            recentProvider = group.provider
                                            prefs.edit().putString("recent_model_provider", group.provider).apply()
                                            onSetModel(group.provider, m.id, m.efforts.first())
                                        } else {
                                            pendingModelKey = key
                                            openProvider = group.provider
                                        }
                                    },
                                )
                            }
                            if (showEfforts) {
                                item(key = "effort:$key") {
                                    Column(Modifier.fillMaxWidth().padding(start = 10.dp, end = 2.dp, bottom = 2.dp)) {
                                        Text(
                                            if (pending) "选择思考强度即切换" else "思考强度",
                                            color = TextMuted, fontSize = 11.sp,
                                            modifier = Modifier.padding(start = 4.dp, bottom = 4.dp),
                                        )
                                        Column(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            m.efforts.chunked(3).forEach { rowEfforts ->
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                ) {
                                                    rowEfforts.forEach { e ->
                                                        EffortChip(
                                                            label = effortLabel(e),
                                                            selected = selected && effectiveEffort == e,
                                                            modifier = Modifier.weight(1f),
                                                        ) {
                                                            tick()
                                                            pendingModel = Triple(group.provider, m.id, e)
                                                            recentProvider = group.provider
                                                            prefs.edit().putString("recent_model_provider", group.provider).apply()
                                                            onSetModel(group.provider, m.id, e)
                                                            pendingModelKey = null
                                                        }
                                                    }
                                                    repeat(3 - rowEfforts.size) { Spacer(Modifier.weight(1f)) }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            // Session management
            item {
                Text(
                    "会话管理", color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.fillMaxWidth().padding(start = 6.dp, top = 4.dp, bottom = 2.dp),
                )
            }
            if (working) {
                item {
                    PillButton("停止生成", WatchColors.Surface, Modifier.fillMaxWidth().height(48.dp), textColor = Danger) {
                        onStopSession()
                    }
                }
            }
            if (!renaming) {
                item {
                    Column(
                        modifier = Modifier.fillMaxWidth().hardShadow(18.dp).clip(RoundedCornerShape(18.dp)).background(CardBg)
                            .border(2.dp, WatchColors.Ink, RoundedCornerShape(18.dp)),
                    ) {
                        ActionRow("edit", "重命名", session.title.take(20)) { titleDraft = session.title; renaming = true }
                        RowDivider()
                        ActionRow(
                            if (session.pinned) "pin_off" else "pin",
                            if (session.pinned) "取消置顶" else "置顶到首页",
                            if (session.pinned) "已置顶" else null,
                        ) { onSetPinned(!session.pinned) }
                        RowDivider()
                        ActionRow(
                            if (session.archived) "unarchive" else "archive",
                            if (session.archived) "恢复归档" else "归档会话",
                            if (session.archived) "已归档" else null,
                        ) { onSetArchived(!session.archived) }
                        RowDivider()
                        ActionRow("copy", if (copied) "已复制会话 ID" else "复制会话 ID", null) {
                            val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cm?.setPrimaryClip(ClipData.newPlainText("session_id", session.id))
                            copied = true
                        }
                        RowDivider()
                        ActionRow("gear", "连接与配对设置", null) { onOpenGlobalSettings() }
                    }
                }
            } else {
                item {
                    Column(
                        modifier = Modifier.fillMaxWidth().hardShadow(18.dp).clip(RoundedCornerShape(18.dp)).background(CardBg)
                            .border(2.dp, WatchColors.Ink, RoundedCornerShape(18.dp))
                            .padding(horizontal = 14.dp, vertical = 11.dp),
                    ) {
                        Text("重命名会话", color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(6.dp))
                        BasicTextField(
                            value = titleDraft,
                            onValueChange = { titleDraft = it },
                            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                                .background(WatchColors.Surface)
                                .border(2.dp, WatchColors.Ink, RoundedCornerShape(12.dp))
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            singleLine = true,
                            textStyle = TextStyle(color = TextPrimary, fontSize = 15.sp),
                            cursorBrush = SolidColor(WatchColors.Accent),
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            PillButton("保存", Accent, Modifier.weight(1f).height(42.dp)) {
                                val t = titleDraft.trim()
                                if (t.isNotEmpty()) onRename(t)
                                renaming = false
                            }
                            PillButton("取消", WatchColors.Surface, Modifier.weight(1f).height(42.dp), textColor = TextPrimary) {
                                renaming = false
                            }
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(12.dp)) }
        }
        WatchTimeText(Modifier.align(Alignment.TopCenter))
    }
}

@Composable
private fun TagChip(text: String, tint: Color, background: Color) {
    Box(
        modifier = Modifier.clip(RoundedCornerShape(50)).background(background)
            .border(1.5.dp, WatchColors.SurfaceBorder.copy(alpha = 0.65f), RoundedCornerShape(50))
            .padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        Text(text, color = tint, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

@Composable
private fun RowDivider() {
    Box(Modifier.fillMaxWidth().padding(horizontal = 14.dp).height(1.dp).background(WatchColors.SurfaceBorder.copy(alpha = 0.18f)))
}

@Composable
private fun ProviderHeaderRow(
    title: String,
    count: Int,
    currentProvider: Boolean,
    expanded: Boolean,
    onClick: () -> Unit,
) {
    val bg by animateColorAsState(
        if (currentProvider) WatchColors.AccentDim else CardBg,
        animationSpec = tween(180), label = "providerBg",
    )
    val borderColor by animateColorAsState(
        if (expanded) WatchColors.Ink else WatchColors.Ink.copy(alpha = 0.75f),
        animationSpec = tween(180), label = "providerBorder",
    )
    val angle by animateFloatAsState(if (expanded) 180f else 0f, tween(200), label = "providerChevron")
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).hardShadow(16.dp).clip(RoundedCornerShape(16.dp))
            .background(bg).border(2.dp, borderColor, RoundedCornerShape(16.dp))
            .clickable { onClick() }.padding(horizontal = 13.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title, color = TextPrimary,
                    fontSize = 14.sp, fontWeight = FontWeight.Bold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (currentProvider) {
                    Spacer(Modifier.width(6.dp))
                    TagChip("当前", Accent, WatchColors.AccentDim)
                }
            }
            Text("$count 个模型", color = TextMuted, fontSize = 11.sp, modifier = Modifier.padding(top = 1.dp))
        }
        GlyphIcon("down", if (expanded) Accent else TextMuted, Modifier.size(14.dp).rotate(angle), if (expanded) "收起" else "展开")
    }
}

@Composable
private fun ModelPickerRow(
    name: String,
    selected: Boolean,
    pending: Boolean,
    hasEfforts: Boolean,
    onClick: () -> Unit,
) {
    val bg by animateColorAsState(
        when {
            selected -> WatchColors.Ink
            pending -> WatchColors.AccentDim
            else -> CardBg
        },
        animationSpec = tween(180), label = "modelRowBg",
    )
    val borderColor by animateColorAsState(
        if (selected) WatchColors.Ink else WatchColors.Ink.copy(alpha = 0.8f),
        animationSpec = tween(180), label = "modelRowBorder",
    )
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp).padding(start = 8.dp)
            .hardShadow(16.dp).clip(RoundedCornerShape(16.dp)).background(bg).border(2.dp, borderColor, RoundedCornerShape(16.dp))
            .clickable { onClick() }.padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.width(4.dp).height(28.dp).clip(RoundedCornerShape(2.dp))
                .background(if (selected) Color.White else if (pending) WatchColors.HoloViolet else Color.Transparent),
        )
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(
                name, color = if (selected) Color.White else TextPrimary,
                fontSize = 14.sp, lineHeight = 18.sp,
                fontWeight = if (selected || pending) FontWeight.Bold else FontWeight.Medium,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            Text(
                when {
                    selected -> "当前使用" + if (hasEfforts) " · 点按调整强度" else ""
                    pending -> "点选下方思考强度后切换"
                    hasEfforts -> "可选思考强度"
                    else -> "无强度选项 · 点按切换"
                },
                color = if (selected) Color(0xFFD6D6DE) else TextMuted, fontSize = 11.sp,
                modifier = Modifier.padding(top = 1.dp),
            )
        }
        if (selected) {
            Box(Modifier.size(22.dp).clip(CircleShape).background(Color.White), contentAlignment = Alignment.Center) {
                GlyphIcon("check", WatchColors.Ink, Modifier.size(12.dp), "当前模型")
            }
        } else if (pending) {
            Box(Modifier.size(22.dp).clip(CircleShape).background(Color.White), contentAlignment = Alignment.Center) {
                GlyphIcon("down", WatchColors.Ink, Modifier.size(11.dp), null)
            }
        }
    }
}

@Composable
private fun EffortChip(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val bg by animateColorAsState(if (selected) WatchColors.Ink else WatchColors.Surface, tween(180), label = "effortBg")
    val fg by animateColorAsState(if (selected) Color.White else TextPrimary, tween(180), label = "effortFg")
    Box(
        modifier = modifier.height(44.dp).clip(RoundedCornerShape(50)).background(bg)
            .border(2.dp, WatchColors.Ink, RoundedCornerShape(50))
            .clickable { onClick() }.padding(horizontal = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = fg, fontSize = 12.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium, maxLines = 1)
    }
}

@Composable
private fun ActionRow(glyph: String, title: String, subtitle: String?, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(28.dp).clip(CircleShape).background(WatchColors.SurfaceRaised)
                .border(1.5.dp, WatchColors.Ink, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            GlyphIcon(glyph, Accent, Modifier.size(14.dp), null)
        }
        Spacer(Modifier.width(9.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, color = TextMuted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 1.dp))
            }
        }
        GlyphIcon("chevron_right", TextMuted.copy(alpha = 0.65f), Modifier.size(16.dp), null)
    }
}

private fun effortLabel(e: String): String = when (e.lowercase()) {
    "off" -> "关闭"
    "low" -> "低"
    "medium" -> "均衡"
    "high" -> "高"
    "xhigh" -> "更高"
    "max" -> "最高"
    "ultra" -> "极致"
    else -> e.ifBlank { "默认" }
}

@Composable
private fun SettingsScreen(
    connection: ConnectionState,
    statusLine: String,
    endpoint: String,
    authToken: String,
    voiceEndpoint: String,
    pairStatus: String,
    onPair: (String) -> Unit,
    onUseVoiceEndpoint: (String) -> Unit,
    wakeWordEnabled: Boolean,
    capabilities: AgentCapabilities,
    latencyMs: Long?,
    lastError: String,
    reconnectCount: Int,
    lastConnectedAt: String,
    onCreateSession: () -> Unit,
    onShowDiagnostics: () -> Unit,
    onQuickVoice: () -> Unit,
    onBack: () -> Unit,
    onReconnect: () -> Unit,
    onDisconnect: () -> Unit,
    onUseEndpoint: (String) -> Unit,
    onToggleWakeWord: (Boolean) -> Unit,
) {
    val listState = rememberScalingLazyListState()
    var pairCode by remember { mutableStateOf("") }
    Box(Modifier.fillMaxSize()) {
        ScalingLazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            autoCentering = null,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(top = 26.dp, bottom = 34.dp, start = 20.dp, end = 20.dp),
        ) {
            item { Spacer(Modifier.height(4.dp)) }
            item {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RoundIconButton("back", "返回", onBack, modifier = Modifier.size(44.dp))
                    Text(
                        "设置", color = TextPrimary, fontSize = 20.sp,
                        fontWeight = FontWeight.Black, letterSpacing = (-0.3).sp,
                        textAlign = TextAlign.Center, modifier = Modifier.weight(1f),
                    )
                    RoundIconButton(
                        "add", "新建会话", onCreateSession,
                        modifier = Modifier.size(44.dp),
                        enabled = capabilities.supports("session.create"),
                    )
                }
            }
            item { SectionLabel("连接状态") }
            item {
                Column(
                    modifier = Modifier.fillMaxWidth().hardShadow(20.dp).clip(RoundedCornerShape(20.dp))
                        .background(CardBg).border(2.dp, WatchColors.Ink, RoundedCornerShape(20.dp))
                        .padding(horizontal = 14.dp, vertical = 11.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(8.dp).clip(CircleShape).background(connectionColor(connection)))
                        Spacer(Modifier.width(7.dp))
                        Text(connectionLine(connection, statusLine), color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    }
                    Spacer(Modifier.height(5.dp))
                    Text(endpoint, color = TextSecondary, fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "RTT ${latencyMs?.let { "${it}ms" } ?: "—"} · 重连 $reconnectCount 次",
                        color = TextMuted, fontSize = 11.sp,
                    )
                    if (lastConnectedAt.isNotBlank()) {
                        Text("上次在线 $lastConnectedAt", color = TextMuted, fontSize = 11.sp)
                    }
                    if (lastError.isNotBlank()) {
                        Spacer(Modifier.height(3.dp))
                        Text("错误：$lastError", color = Danger, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PillButton("重新连接", Green, Modifier.weight(1f).height(44.dp)) { onReconnect() }
                    PillButton("断开", WatchColors.SurfaceRaised, Modifier.weight(1f).height(44.dp), textColor = Danger) { onDisconnect() }
                }
            }
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PillButton("说句话", Accent, Modifier.weight(1f).height(44.dp)) { onQuickVoice() }
                    PillButton("新会话", WatchColors.SurfaceRaised, Modifier.weight(1f).height(44.dp), textColor = TextPrimary) { onCreateSession() }
                }
            }
            item { SectionLabel("连接通道") }
            item {
                Column(
                    modifier = Modifier.fillMaxWidth().hardShadow(18.dp).clip(RoundedCornerShape(18.dp))
                        .background(CardBg).border(2.dp, WatchColors.Ink, RoundedCornerShape(18.dp)),
                ) {
                    SettingsRow("公网 · 阿里云 WSS", "wss://39.108.93.52:10020/ws/agent", selected = endpoint == AgentStore.DEFAULT_ENDPOINT) { onUseEndpoint(AgentStore.DEFAULT_ENDPOINT) }
                    Box(Modifier.fillMaxWidth().height(1.dp).background(WatchColors.SurfaceBorder.copy(alpha = 0.5f)))
                    SettingsRow("PC 热点局域网", "wss://192.168.137.1:8765/ws/agent", selected = endpoint == AgentStore.LAN_ENDPOINT) { onUseEndpoint(AgentStore.LAN_ENDPOINT) }
                    Box(Modifier.fillMaxWidth().height(1.dp).background(WatchColors.SurfaceBorder.copy(alpha = 0.5f)))
                    SettingsRow("本机反向 · ADB", "wss://127.0.0.1:8765/ws/agent", selected = endpoint == AgentStore.ADB_ENDPOINT) { onUseEndpoint(AgentStore.ADB_ENDPOINT) }
                }
            }
            item { SectionLabel("公网配对") }
            item {
                Column(
                    modifier = Modifier.fillMaxWidth().hardShadow(18.dp).clip(RoundedCornerShape(18.dp))
                        .background(CardBg).border(2.dp, WatchColors.Ink, RoundedCornerShape(18.dp))
                        .padding(horizontal = 14.dp, vertical = 11.dp),
                ) {
                    Text("配对码", color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Text(
                        if (authToken.isNotBlank()) "访问令牌已配置" else "访问令牌未配置 · 输入网关日志里的 6 位配对码",
                        color = if (authToken.isNotBlank()) Green else Amber, fontSize = 10.sp,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        BasicTextField(
                            value = pairCode,
                            onValueChange = { v -> pairCode = v.filter { it.isDigit() }.take(6) },
                            singleLine = true,
                            textStyle = TextStyle(color = TextPrimary, fontSize = 15.sp),
                            modifier = Modifier.weight(1f).clip(RoundedCornerShape(10.dp))
                                .background(WatchColors.Surface)
                                .border(2.dp, WatchColors.Ink, RoundedCornerShape(10.dp))
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            decorationBox = { inner ->
                                if (pairCode.isEmpty()) {
                                    Text("6 位配对码", color = TextMuted, fontSize = 13.sp)
                                }
                                inner()
                            },
                        )
                        PillButton("配对", Accent, Modifier.height(42.dp)) {
                            if (pairCode.length == 6) onPair(pairCode)
                        }
                    }
                    if (pairStatus.isNotBlank()) {
                        Text(pairStatus, color = TextSecondary, fontSize = 11.sp, modifier = Modifier.padding(top = 5.dp))
                    }
                }
            }
            item { SectionLabel("语音通道") }
            item {
                Column(
                    modifier = Modifier.fillMaxWidth().hardShadow(18.dp).clip(RoundedCornerShape(18.dp))
                        .background(CardBg).border(2.dp, WatchColors.Ink, RoundedCornerShape(18.dp)),
                ) {
                    Text(
                        "当前 · $voiceEndpoint",
                        color = TextSecondary, fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    )
                    SettingsRow("语音 · 公网", "wss://39.108.93.52:10021/ws/voice", selected = voiceEndpoint == "wss://39.108.93.52:10021/ws/voice") {
                        onUseVoiceEndpoint("wss://39.108.93.52:10021/ws/voice")
                    }
                    Box(Modifier.fillMaxWidth().height(1.dp).background(WatchColors.SurfaceBorder.copy(alpha = 0.5f)))
                    SettingsRow("语音 · 局域网", "wss://10.13.24.1:8766/ws/voice", selected = voiceEndpoint == "wss://10.13.24.1:8766/ws/voice") {
                        onUseVoiceEndpoint("wss://10.13.24.1:8766/ws/voice")
                    }
                }
            }
            item { SectionLabel("语音唤醒") }
            item {
                Row(
                    modifier = Modifier.fillMaxWidth().hardShadow(18.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(if (wakeWordEnabled) WatchColors.AccentDim else CardBg)
                        .border(2.dp, WatchColors.Ink, RoundedCornerShape(18.dp))
                        .clickable { onToggleWakeWord(!wakeWordEnabled) }
                        .padding(horizontal = 14.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("语音唤醒", color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                        Text(
                            "本地 KWS · 常驻麦克风，较耗电",
                            color = TextSecondary, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                    Text(
                        if (wakeWordEnabled) "已开启" else "已关闭",
                        color = if (wakeWordEnabled) Accent else TextMuted, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                    )
                }
            }
            item { SectionLabel("更多") }
            item {
                Column(
                    modifier = Modifier.fillMaxWidth().hardShadow(18.dp).clip(RoundedCornerShape(18.dp))
                        .background(CardBg).border(2.dp, WatchColors.Ink, RoundedCornerShape(18.dp)),
                ) {
                    SettingsRow("关于与诊断", "版本 · 控制面能力 · 连接日志", showChevron = true, onClick = onShowDiagnostics)
                }
            }
            item {
                Text(
                    "网关运行在电脑上；手表经 Wi-Fi 或 ADB 反向通道连接。审批决定只作用于本次请求。",
                    color = TextMuted, fontSize = 12.sp, textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 2.dp),
                )
            }
        }
        WatchTimeText(Modifier.align(Alignment.TopCenter))
    }
}


@Composable
private fun DiagnosticsScreen(
    connection: ConnectionState,
    statusLine: String,
    endpoint: String,
    capabilities: AgentCapabilities,
    latencyMs: Long?,
    lastError: String,
    reconnectCount: Int,
    lastConnectedAt: String,
    diagnostics: List<String>,
    onBack: () -> Unit,
    onReconnect: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val listState = rememberScalingLazyListState()
    val versionName = remember {
        try { context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "dev" }
        catch (_: Exception) { "dev" }
    }
    val diagText = buildString {
        appendLine("WatchAgent $versionName")
        appendLine("endpoint: $endpoint")
        appendLine("state: ${connectionLine(connection, statusLine)}")
        appendLine("rtt: ${latencyMs?.let { "$it ms" } ?: "—"} · reconnect: $reconnectCount")
        appendLine("capabilities: backend=${capabilities.backend} protocol=${capabilities.protocol} events=${capabilities.events}")
        appendLine("actions: ${capabilities.actions.joinToString(",")}")
        appendLine("--- recent diagnostics ---")
        diagnostics.takeLast(20).reversed().forEach { appendLine(it) }
    }
    Box(Modifier.fillMaxSize()) {
        ScalingLazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            autoCentering = null,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(top = 26.dp, bottom = 38.dp, start = 20.dp, end = 20.dp),
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RoundIconButton("back", "返回设置", onBack, modifier = Modifier.size(44.dp))
                    Text(
                        "关于与诊断", color = TextPrimary, fontSize = 14.sp, maxLines = 1, softWrap = false,
                        fontWeight = FontWeight.Black, letterSpacing = (-0.5).sp,
                        textAlign = TextAlign.Center, modifier = Modifier.weight(1f),
                    )
                    RoundIconButton("refresh", "重新连接", onReconnect, modifier = Modifier.size(44.dp))
                }
            }
            item {
                Column(
                    modifier = Modifier.fillMaxWidth().hardShadow(18.dp).clip(RoundedCornerShape(18.dp))
                        .background(CardBg).border(2.dp, WatchColors.Ink, RoundedCornerShape(18.dp))
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(8.dp).clip(CircleShape).background(connectionColor(connection)))
                        Spacer(Modifier.width(7.dp))
                        Text("WatchAgent", color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Black, modifier = Modifier.weight(1f))
                        Text("v$versionName", color = TextMuted, fontSize = 11.sp)
                    }
                    Spacer(Modifier.height(4.dp))
                    Text("Wear OS · ${connectionLine(connection, statusLine)}", color = TextSecondary, fontSize = 12.sp)
                    Text(endpoint, color = TextMuted, fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(
                        "RTT ${latencyMs?.let { "${it}ms" } ?: "—"} · 重连 $reconnectCount 次",
                        color = TextMuted, fontSize = 11.sp, modifier = Modifier.padding(top = 2.dp),
                    )
                    if (lastConnectedAt.isNotBlank()) {
                        Text("上次在线 $lastConnectedAt", color = TextMuted, fontSize = 11.sp)
                    }
                    if (lastError.isNotBlank()) {
                        Spacer(Modifier.height(3.dp))
                        Text("错误：$lastError", color = Danger, fontSize = 12.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            item { SectionLabel("控制面能力") }
            item {
                Column(
                    modifier = Modifier.fillMaxWidth().hardShadow(18.dp).clip(RoundedCornerShape(18.dp))
                        .background(CardBg).border(2.dp, WatchColors.Ink, RoundedCornerShape(18.dp))
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                ) {
                    Text(
                        "backend=${capabilities.backend.ifBlank { "—" }} · protocol=${capabilities.protocol} · events=${if (capabilities.events) "开" else "关"}",
                        color = TextSecondary, fontSize = 12.sp,
                    )
                    Spacer(Modifier.height(5.dp))
                    Text("支持动作", color = TextMuted, fontSize = 11.sp, letterSpacing = 0.4.sp)
                    Text(
                        capabilities.actions.joinToString(" · ").ifBlank { "无" },
                        color = TextSecondary, fontSize = 11.sp, lineHeight = 15.sp,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
            item { SectionLabel("最近诊断") }
            item {
                Column(
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
                        .background(Color(0xFFE4E4EC)).border(2.dp, WatchColors.Ink, RoundedCornerShape(18.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    if (diagnostics.isEmpty()) {
                        Text("暂无诊断记录", color = TextMuted, fontSize = 12.sp)
                    } else {
                        diagnostics.takeLast(10).reversed().forEach { line ->
                            Text(line, color = TextSecondary, fontSize = 10.5.sp, lineHeight = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(bottom = 3.dp))
                        }
                    }
                }
            }
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PillButton("重新连接", Green, Modifier.weight(1f).height(44.dp)) { onReconnect() }
                    PillButton("复制诊断", WatchColors.SurfaceRaised, Modifier.weight(1f).height(44.dp), textColor = TextPrimary) {
                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        try {
                            val cm = context.getSystemService(ClipboardManager::class.java)
                            cm.setPrimaryClip(ClipData.newPlainText("watchagent-diagnostics", diagText))
                            Toast.makeText(context, "诊断信息已复制", Toast.LENGTH_SHORT).show()
                        } catch (_: Exception) {}
                    }
                }
            }
        }
        WatchTimeText(Modifier.align(Alignment.TopCenter))
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text, color = TextMuted, fontSize = 11.sp, fontWeight = FontWeight.Bold,
        letterSpacing = 0.8.sp, modifier = Modifier.fillMaxWidth().padding(start = 8.dp, top = 4.dp, bottom = 0.dp),
    )
}

@Composable
private fun SettingsRow(
    title: String,
    subtitle: String,
    selected: Boolean = false,
    showChevron: Boolean = false,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title, color = if (selected) Accent else TextPrimary,
                fontSize = 14.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            )
            Text(subtitle, color = TextMuted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp))
        }
        if (selected) {
            Text(
                "当前", color = Accent, fontSize = 10.5.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.clip(RoundedCornerShape(50)).background(AccentDim)
                    .border(1.5.dp, WatchColors.Ink, RoundedCornerShape(50))
                    .padding(horizontal = 7.dp, vertical = 3.dp),
            )
        } else if (showChevron) {
            Text("›", color = Accent, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 6.dp))
        }
    }
}

@Composable
private fun PillButton(
    text: String,
    color: Color,
    modifier: Modifier = Modifier,
    textColor: Color = Color.White,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.94f else 1f, tween(120), label = "pillScale")
    Box(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .hardShadow(22.dp)
            .clip(RoundedCornerShape(22.dp))
            .background(color)
            .border(2.dp, WatchColors.Ink, RoundedCornerShape(22.dp))
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = textColor, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}
