package com.scarlet.watchagent.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.Text
import androidx.wear.compose.material.TimeText
import com.scarlet.watchagent.data.MockData
import com.scarlet.watchagent.model.AgentSession
import com.scarlet.watchagent.model.ApprovalRequest
import com.scarlet.watchagent.model.ChatMessage
import com.scarlet.watchagent.model.MessageRole
import com.scarlet.watchagent.model.RunState

private val Bg = Color(0xFF0B0F14)
private val CardBg = Color(0xFF151C25)
private val CardBgAlt = Color(0xFF1B2531)
private val Accent = Color(0xFF4CC2FF)
private val AccentDim = Color(0xFF14384A)
private val Green = Color(0xFF2DD4BF)
private val Amber = Color(0xFFF5B041)
private val Danger = Color(0xFFEF5350)
private val TextPrimary = Color(0xFFE6EDF3)
private val TextSecondary = Color(0xFF9FB0C0)
private val TextMuted = Color(0xFF6B7A89)

private sealed interface Screen {
    data object Home : Screen
    data class SessionDetail(val id: String) : Screen
    data object Approvals : Screen
    data class ApprovalDetail(val id: String) : Screen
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
    val sessions = remember {
        mutableStateListOf<AgentSession>().apply { addAll(MockData.sessions) }
    }
    val approvals = remember {
        mutableStateListOf<ApprovalRequest>().apply { addAll(MockData.approvals) }
    }
    var screen by remember { mutableStateOf<Screen>(Screen.Home) }
    BackHandler(enabled = screen != Screen.Home) { screen = Screen.Home }

    MaterialTheme {
        when (val current = screen) {
            Screen.Home -> HomeScreen(
                sessions = sessions,
                approvals = approvals,
                onOpenSession = { screen = Screen.SessionDetail(it) },
                onOpenApprovals = { screen = Screen.Approvals },
            )

            is Screen.SessionDetail -> {
                val session = sessions.firstOrNull { it.id == current.id }
                if (session == null) {
                    screen = Screen.Home
                } else {
                    SessionDetailScreen(
                        session = session,
                        messages = MockData.messagesBySession[current.id].orEmpty(),
                        pendingApprovals = approvals.count { it.sessionId == current.id },
                        onBack = { screen = Screen.Home },
                        onOpenApprovals = { screen = Screen.Approvals },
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
                            approvals.removeAll { it.id == approval.id }
                            val index = sessions.indexOfFirst { it.id == approval.sessionId }
                            if (index >= 0) {
                                val session = sessions[index]
                                val remaining = approvals.count { it.sessionId == session.id && it.id != approval.id }
                                sessions[index] = session.copy(
                                    pendingApprovals = remaining,
                                    state = if (remaining > 0) RunState.WAITING_APPROVAL else RunState.WORKING,
                                    preview = if (allowed) "已允许：${approval.summary}" else "已拒绝：${approval.summary}",
                                )
                                screen = Screen.SessionDetail(session.id)
                            } else {
                                screen = Screen.Home
                            }
                        },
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
    onOpenSession: (String) -> Unit,
    onOpenApprovals: () -> Unit,
) {
    val listState = rememberScalingLazyListState()
    Box(Modifier.fillMaxSize().background(Bg)) {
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
                        "${sessions.size} 会话 · ${approvals.size} 待审批 · 本地模拟",
                        color = TextSecondary,
                        fontSize = 11.sp,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            if (approvals.isNotEmpty()) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color(0xFF3A2A10))
                            .clickable(onClick = onOpenApprovals)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "${approvals.size} 项审批等你决定",
                                color = Amber,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                            )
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
                    "手表端只读概览 · 审批在手表内完成",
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
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 9.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                session.title,
                color = TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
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
    onBack: () -> Unit,
    onOpenApprovals: () -> Unit,
) {
    val listState = rememberScalingLazyListState()
    Box(Modifier.fillMaxSize().background(Bg)) {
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
                    Text(session.state.label, color = stateColor(session.state), fontSize = 11.sp)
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
                            .background(Color(0xFF3A2A10))
                            .clickable(onClick = onOpenApprovals)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("$pendingApprovals 项审批待处理", color = Amber, fontSize = 12.sp)
                            Text("去审批 ›", color = Amber, fontSize = 11.sp)
                        }
                    }
                }
            }
            items(count = messages.size) { index ->
                MessageBubble(messages[index])
            }
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(CardBgAlt)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Text(
                        "语音输入（即将接入）· 点按说话",
                        color = TextMuted,
                        fontSize = 11.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
        TimeText(Modifier.align(Alignment.TopCenter))
    }
}

@Composable
private fun MessageBubble(message: ChatMessage) {
    val isUser = message.role == MessageRole.USER
    val isSystem = message.role == MessageRole.SYSTEM
    val bubbleColor = when {
        isUser -> AccentDim
        isSystem -> Color(0xFF232B36)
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
    Box(Modifier.fillMaxSize().background(Bg)) {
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
    Box(Modifier.fillMaxSize().background(Bg)) {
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
