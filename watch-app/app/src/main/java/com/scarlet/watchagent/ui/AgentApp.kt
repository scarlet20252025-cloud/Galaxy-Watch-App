package com.scarlet.watchagent.ui

import android.Manifest
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.Text
import androidx.wear.compose.material.TimeText
import androidx.core.content.ContextCompat
import com.scarlet.watchagent.data.MockData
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
import com.scarlet.watchagent.voice.VoiceRuntime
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
    data object Approvals : Screen
    data class ApprovalDetail(val id: String) : Screen
    data object Settings : Screen
}

private fun connectionColor(state: ConnectionState): Color = when (state) {
    ConnectionState.CONNECTED -> Green
    ConnectionState.CONNECTING, ConnectionState.RECONNECTING -> Amber
    ConnectionState.DISCONNECTED -> TextMuted
}

private fun stateColor(state: RunState): Color = when (state) {
    RunState.IDLE -> TextSecondary
    RunState.WORKING -> Accent
    RunState.WAITING_APPROVAL -> Amber
    RunState.ERROR -> Danger
    RunState.OFFLINE -> TextMuted
}

@Composable
fun AgentApp() {
    val context = LocalContext.current
    val store = remember { AgentRuntime.store }
    val client = remember { AgentRuntime.client }
    val voiceState by VoiceRuntime.state.collectAsState()
    var currentSessionId by remember { mutableStateOf("") }
    var wakeWordEnabled by remember {
        mutableStateOf(
            context.getSharedPreferences(WakeWordService.PREFS_NAME, android.content.Context.MODE_PRIVATE)
                .getBoolean(WakeWordService.PREF_WAKE_WORD, false),
        )
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        VoiceRuntime.setUiState(
            if (granted) {
                VoiceUiState(label = "麦克风已授权，请按住说话")
            } else {
                VoiceUiState(phase = VoicePhase.ERROR, label = "未授予麦克风权限（请再试一次）")
            },
        )
    }
    DisposableEffect(Unit) {
        AgentRuntime.ensureStarted(context)
        VoiceRuntime.ensureStarted(context)
        onDispose { }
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
    var screen by remember { mutableStateOf<Screen>(Screen.Home) }
    BackHandler(enabled = screen != Screen.Home) {
        screen = Screen.Home
        currentSessionId = ""
    }

    MaterialTheme {
        Box(Modifier.fillMaxSize()) {
        when (val current = screen) {
            Screen.Home -> HomeScreen(
                sessions = sessions,
                approvals = approvals,
                connection = store.connection,
                statusLine = store.statusLine,
                onOpenSession = { id ->
                    VoiceRuntime.stop()
                    VoiceRuntime.resetState()
                    currentSessionId = id
                    screen = Screen.SessionDetail(id)
                },
                onOpenApprovals = { screen = Screen.Approvals },
                onOpenSettings = { screen = Screen.Settings },
            )

            Screen.Settings -> SettingsScreen(
                connection = store.connection,
                statusLine = store.statusLine,
                endpoint = store.endpoint,
                wakeWordEnabled = wakeWordEnabled,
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
                        onLoadOlder = { client.requestHistory(current.id, session.beforeSeq) },
                        voiceState = voiceState,
                        onVoiceHoldStart = { onVoiceHoldStart(current.id) },
                        onVoiceHoldEnd = onVoiceHoldEnd,
                        onBack = { screen = Screen.Home },
                        onOpenApprovals = { screen = Screen.Approvals },
                        onQuickPrompt = { text ->
                            if (store.connection == ConnectionState.CONNECTED) {
                                val msgId = client.sendPrompt(session.id, text)
                                if (msgId.isNotBlank()) {
                                    store.addLocalMessage(msgId, session.id, text)
                                }
                            }
                        },
                    )
                }
            }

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
        // Fallback orb when SYSTEM_ALERT_WINDOW is not granted: visible in-app
        // (the WindowManager overlay covers all apps when permission exists).
        if (!Settings.canDrawOverlays(context)) {
            AnimatedVisibility(
                visible = voiceState.phase != VoicePhase.IDLE,
                enter = fadeIn(tween(220)),
                exit = fadeOut(tween(280)),
                modifier = Modifier.fillMaxSize(),
            ) {
                AndroidView(
                    factory = { ctx ->
                        VoiceOrbView(ctx).apply {
                            setOnCancelListener { VoiceRuntime.cancel() }
                        }
                    },
                    update = { view -> view.setState(voiceState) },
                    modifier = Modifier.fillMaxSize(),
                )
            }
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
    onOpenSession: (String) -> Unit,
    onOpenApprovals: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val listState = rememberScalingLazyListState()
    Box(Modifier.fillMaxSize().background(WatchColors.backgroundBrush())) {
        ScalingLazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            contentPadding = PaddingValues(top = 28.dp, bottom = 26.dp, start = 10.dp, end = 10.dp),
        ) {
            item {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text("Agent Watch", color = TextPrimary, fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        "${sessions.size} 会话 · ${approvals.size} 待审批",
                        color = TextSecondary,
                        fontSize = 11.sp,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(4.dp))
                    val connColor = connectionColor(connection)
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(connColor.copy(alpha = 0.13f))
                            .border(1.dp, connColor.copy(alpha = 0.38f), RoundedCornerShape(12.dp))
                            .clickable(onClick = onOpenSettings)
                            .padding(horizontal = 10.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(connColor),
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            "${connection.label} · ${statusLine}",
                            color = TextSecondary,
                            fontSize = 10.sp,
                        )
                    }
                }
            }
            if (approvals.isNotEmpty()) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(WatchColors.AmberContainer)
                            .border(1.dp, WatchColors.AmberBorder, RoundedCornerShape(16.dp))
                            .clickable(onClick = onOpenApprovals)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(6.dp).clip(CircleShape).background(Amber))
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    "${approvals.size} 项审批等你决定",
                                    color = Amber,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                            Text("查看 ›", color = Amber, fontSize = 11.sp)
                        }
                    }
                }
            }
            items(count = sessions.size) { index ->
                val session = sessions[index]
                SessionRow(session = session, onClick = { onOpenSession(session.id) })
            }
            item {
                Text(
                    "表盘只读概览 · 审批在手表内完成",
                    color = TextMuted,
                    fontSize = 10.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                )
            }
        }
        TimeText(Modifier.align(Alignment.TopCenter))
    }
}

@Composable
private fun SessionRow(session: AgentSession, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(CardBg)
            .border(1.dp, WatchColors.SurfaceBorder, RoundedCornerShape(18.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 9.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                Box(
                    Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(stateColor(session.state)),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    session.title,
                    color = TextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.width(6.dp))
            Text(session.state.label, color = stateColor(session.state), fontSize = 11.sp)
        }
        Spacer(Modifier.height(2.dp))
        Text(
            session.preview,
            color = TextSecondary,
            fontSize = 11.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(4.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(session.workspace, color = TextMuted, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(session.updatedAt, color = TextMuted, fontSize = 10.sp)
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
    onLoadOlder: () -> Unit,
    voiceState: VoiceUiState,
    onVoiceHoldStart: () -> Unit,
    onVoiceHoldEnd: () -> Unit,
    onBack: () -> Unit,
    onOpenApprovals: () -> Unit,
    onQuickPrompt: (String) -> Unit,
) {
    val listState = rememberScalingLazyListState()
    Box(Modifier.fillMaxSize().background(WatchColors.backgroundBrush())) {
        ScalingLazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            contentPadding = PaddingValues(top = 28.dp, bottom = 26.dp, start = 10.dp, end = 10.dp),
        ) {
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .clickable(onClick = onBack)
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("← 返回", color = Accent, fontSize = 12.sp)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(6.dp).clip(CircleShape).background(stateColor(session.state)))
                        Spacer(Modifier.width(5.dp))
                        Text(session.state.label, color = stateColor(session.state), fontSize = 11.sp)
                    }
                }
            }
            item {
                Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp)) {
                    Text(
                        session.title,
                        color = TextPrimary,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text("${session.workspace} · ${session.updatedAt}", color = TextMuted, fontSize = 10.sp)
                }
            }
            if (pendingApprovals > 0) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(WatchColors.AmberContainer)
                            .border(1.dp, WatchColors.AmberBorder, RoundedCornerShape(16.dp))
                            .clickable(onClick = onOpenApprovals)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(6.dp).clip(CircleShape).background(Amber))
                                Spacer(Modifier.width(6.dp))
                                Text("$pendingApprovals 项审批待处理", color = Amber, fontSize = 12.sp)
                            }
                            Text("去审批 ›", color = Amber, fontSize = 11.sp)
                        }
                    }
                }
            }
            if (session.hasMore && session.beforeSeq > 0L) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(CardBgAlt)
                            .clickable(enabled = connected && !historyLoading) { onLoadOlder() }
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            if (historyLoading) "加载中…" else "加载更早消息",
                            color = if (connected) Accent else TextMuted,
                            fontSize = 12.sp,
                        )
                    }
                }
            }
            if (messages.isEmpty()) {
                item {
                    Text(
                        "暂无消息；点下方快速指令发送一条测试指令。",
                        color = TextMuted,
                        fontSize = 11.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                    )
                }
            }
            items(count = messages.size) { index ->
                MessageBubble(messages[index])
            }
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    QuickActionChip("继续", Modifier.weight(1f), connected) { onQuickPrompt("继续") }
                    QuickActionChip("总结进展", Modifier.weight(1f), connected) { onQuickPrompt("总结当前进展") }
                }
            }
            item {
                val recording = voiceState.phase == VoicePhase.RECORDING
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(if (recording) AccentDim else CardBgAlt)
                        .pointerInput(Unit) {
                            detectTapGestures(
                                onPress = {
                                    onVoiceHoldStart()
                                    // If the gesture is cancelled (e.g. the list starts scrolling),
                                    // awaitRelease throws CancellationException; always send voice.end.
                                    try {
                                        awaitRelease()
                                    } finally {
                                        onVoiceHoldEnd()
                                    }
                                },
                            )
                        }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Text(
                        voiceState.label,
                        color = when {
                            recording -> TextPrimary
                            voiceState.phase == VoicePhase.ERROR -> Danger
                            else -> TextSecondary
                        },
                        fontSize = 11.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    voiceState.transcript?.let {
                        Text(
                            "ASR：$it",
                            color = TextMuted,
                            fontSize = 10.sp,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                        )
                    }
                    voiceState.reply?.let {
                        Text(
                            "TTS：$it",
                            color = TextMuted,
                            fontSize = 10.sp,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth().padding(top = 1.dp),
                        )
                    }
                }
            }
        }
        TimeText(Modifier.align(Alignment.TopCenter))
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
            .border(1.dp, if (enabled) Accent.copy(alpha = 0.24f) else WatchColors.SurfaceBorder, RoundedCornerShape(14.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = if (enabled) Accent else TextMuted, fontSize = 12.sp)
    }
}

@Composable
private fun MessageBubble(message: ChatMessage) {
    val isUser = message.role == MessageRole.USER
    val isSystem = message.role == MessageRole.SYSTEM
    val bubbleColor = when {
        isUser -> AccentDim
        isSystem -> WatchColors.SystemBubble
        else -> CardBg
    }
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start,
    ) {
        Box(
            modifier = Modifier
                .widthIn(max = 225.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(bubbleColor)
                .padding(horizontal = 11.dp, vertical = 8.dp),
        ) {
            Text(
                message.text,
                color = if (isUser) TextPrimary else if (isSystem) TextSecondary else TextPrimary,
                fontSize = 12.sp,
            )
        }
        Text(message.time, color = TextMuted, fontSize = 9.sp, modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp))
    }
}

@Composable
private fun ApprovalsScreen(
    approvals: List<ApprovalRequest>,
    onBack: () -> Unit,
    onOpen: (String) -> Unit,
) {
    val listState = rememberScalingLazyListState()
    Box(Modifier.fillMaxSize().background(WatchColors.backgroundBrush())) {
        ScalingLazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            contentPadding = PaddingValues(top = 28.dp, bottom = 26.dp, start = 10.dp, end = 10.dp),
        ) {
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .clickable(onClick = onBack)
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("← 返回", color = Accent, fontSize = 12.sp)
                    Text("${approvals.size} 待审批", color = Amber, fontSize = 11.sp)
                }
            }
            if (approvals.isEmpty()) {
                item {
                    Text(
                        "目前没有待审批请求。\n后台收到新请求后会在这里出现。",
                        color = TextSecondary,
                        fontSize = 12.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(20.dp),
                    )
                }
            }
            items(count = approvals.size) { index ->
                val approval = approvals[index]
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(CardBg)
                        .border(1.dp, WatchColors.SurfaceBorder, RoundedCornerShape(18.dp))
                        .clickable { onOpen(approval.id) }
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(approval.tool, color = Amber, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                        Text(approval.requestedAt, color = TextMuted, fontSize = 10.sp)
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        approval.summary,
                        color = TextPrimary,
                        fontSize = 13.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text("点开查看详情并决定", color = TextSecondary, fontSize = 10.sp)
                }
            }
        }
        TimeText(Modifier.align(Alignment.TopCenter))
    }
}

@Composable
private fun ApprovalDetailScreen(
    approval: ApprovalRequest,
    onBack: () -> Unit,
    onDecision: (Boolean) -> Unit,
) {
    val listState = rememberScalingLazyListState()
    Box(Modifier.fillMaxSize().background(WatchColors.backgroundBrush())) {
        ScalingLazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            contentPadding = PaddingValues(top = 28.dp, bottom = 26.dp, start = 10.dp, end = 10.dp),
        ) {
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .clickable(onClick = onBack)
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("← 返回", color = Accent, fontSize = 12.sp)
                    Text(approval.tool, color = Amber, fontSize = 11.sp)
                }
            }
            item {
                Text(
                    approval.summary,
                    color = TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                )
            }
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(CardBg)
                        .border(1.dp, WatchColors.SurfaceBorder, RoundedCornerShape(16.dp))
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                ) {
                    Text(approval.detail, color = TextSecondary, fontSize = 12.sp)
                }
            }
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PillButton("允许一次", Green, Modifier.weight(1f)) { onDecision(true) }
                    PillButton("拒绝", Danger, Modifier.weight(1f)) { onDecision(false) }
                }
            }
            item {
                Text(
                    "只影响本次请求；不提供「总是允许」。",
                    color = TextMuted,
                    fontSize = 10.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                )
            }
        }
        TimeText(Modifier.align(Alignment.TopCenter))
    }
}

@Composable
private fun SettingsScreen(
    connection: ConnectionState,
    statusLine: String,
    endpoint: String,
    wakeWordEnabled: Boolean,
    onBack: () -> Unit,
    onReconnect: () -> Unit,
    onDisconnect: () -> Unit,
    onUseEndpoint: (String) -> Unit,
    onToggleWakeWord: (Boolean) -> Unit,
) {
    val listState = rememberScalingLazyListState()
    Box(Modifier.fillMaxSize().background(WatchColors.backgroundBrush())) {
        ScalingLazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            contentPadding = PaddingValues(top = 28.dp, bottom = 26.dp, start = 10.dp, end = 10.dp),
        ) {
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .clickable(onClick = onBack)
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("← 返回", color = Accent, fontSize = 12.sp)
                    Text("网关连接", color = TextPrimary, fontSize = 12.sp)
                }
            }
            item {
                Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(8.dp).clip(CircleShape).background(connectionColor(connection)))
                        Spacer(Modifier.width(6.dp))
                        Text("${connection.label} · ${statusLine}", color = TextSecondary, fontSize = 11.sp)
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        endpoint,
                        color = TextMuted,
                        fontSize = 10.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(CardBg)
                        .clickable { onUseEndpoint(AgentStore.DEFAULT_ENDPOINT) }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Text("本机反向（ADB reverse）", color = TextPrimary, fontSize = 12.sp)
                    Text("ws://127.0.0.1:8765/ws/agent", color = TextMuted, fontSize = 10.sp)
                }
            }
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(CardBg)
                        .clickable { onUseEndpoint(AgentStore.LAN_ENDPOINT) }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Text("PC 热点局域网", color = TextPrimary, fontSize = 12.sp)
                    Text("ws://192.168.137.1:8765/ws/agent", color = TextMuted, fontSize = 10.sp)
                }
            }
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(CardBg)
                        .clickable { onToggleWakeWord(!wakeWordEnabled) }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("语音唤醒", color = TextPrimary, fontSize = 12.sp)
                        Text(
                            if (wakeWordEnabled) "已开启" else "已关闭",
                            color = if (wakeWordEnabled) Accent else TextMuted,
                            fontSize = 11.sp,
                        )
                    }
                    Text("本地 KWS：你好小智 / 小智小智 / 你好肥鱼；常驻麦克风，较耗电", color = TextMuted, fontSize = 9.sp)
                }
            }
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PillButton("重新连接", Green, Modifier.weight(1f)) { onReconnect() }
                    PillButton("断开", Danger, Modifier.weight(1f)) { onDisconnect() }
                }
            }
            item {
                Text(
                    "网关运行在电脑上；手表经 Wi-Fi 或 ADB 反向通道连接。审批决定只作用于本次请求。",
                    color = TextMuted,
                    fontSize = 10.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                )
            }
        }
        TimeText(Modifier.align(Alignment.TopCenter))
    }
}

@Composable
private fun PillButton(text: String, color: Color, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(20.dp))
            .background(color)
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = Color(0xFF061117), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}
