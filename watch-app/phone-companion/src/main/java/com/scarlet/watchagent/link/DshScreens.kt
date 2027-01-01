package com.scarlet.watchagent.link

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun DshScreen(activity: MainActivity) {
    val st = DshClient.state
    val active = st.activeSessionId
    if (active.isNotBlank()) {
        DshChatScreen(activity, active)
        return
    }
    var subTab by remember { mutableIntStateOf(0) }
    Column(Modifier.fillMaxSize()) {
        when (st.status) {
            DshStatus.CONNECTED -> {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StatusDot(Color(0xFF4ADE80))
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text("DSH 已连接", fontWeight = FontWeight.SemiBold)
                        Text(
                            "${st.endpoint} · ${st.backend.ifBlank { "?" }} · RTT ${st.rttMs}ms",
                            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(onClick = { DshClient.requestModels() }) { Icon(Icons.Rounded.Refresh, "刷新模型") }
                    OutlinedButton(onClick = { DshClient.disconnect() }, contentPadding = PaddingValues(horizontal = 10.dp)) {
                        Text("断开", fontSize = 12.sp)
                    }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = subTab == 0, onClick = { subTab = 0 }, label = { Text("会话 ${st.mergedSessions().size}") })
                    FilterChip(selected = subTab == 1, onClick = { subTab = 1 }, label = { Text("审批 ${st.approvals.size}") })
                    FilterChip(selected = subTab == 2, onClick = { subTab = 2 }, label = { Text("模型 ${st.models.sumOf { it.models.size }}") })
                }
                if (st.error.isNotBlank()) {
                    Text(st.error, color = MaterialTheme.colorScheme.error, fontSize = 12.sp,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
                }
                when (subTab) {
                    0 -> DshSessionsTab(activity)
                    1 -> DshApprovalsTab(activity)
                    else -> DshModelsTab()
                }
            }
            else -> DshConnectionPane(activity)
        }
    }
}

@Composable
private fun DshConnectionPane(activity: MainActivity) {
    val st = DshClient.state
    var endpoint by remember { mutableStateOf(st.endpoint) }
    var code by remember { mutableStateOf("") }
    var token by remember { mutableStateOf(st.token) }
    var pairMsg by remember { mutableStateOf("") }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        HubCard(title = "远程连接 DSH") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("连接你的 DeepSeek Harness 网关，在手机上查看会话、发消息、审批与切换模型。",
                    fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { endpoint = DshClient.DEFAULT_ENDPOINT }, contentPadding = PaddingValues(horizontal = 10.dp)) {
                        Text("公网 Hub", fontSize = 12.sp)
                    }
                    OutlinedButton(onClick = { endpoint = DshClient.LAN_ENDPOINT }, contentPadding = PaddingValues(horizontal = 10.dp)) {
                        Text("局域网网关", fontSize = 12.sp)
                    }
                }
                OutlinedTextField(value = endpoint, onValueChange = { endpoint = it }, modifier = Modifier.fillMaxWidth(),
                    label = { Text("网关 WebSocket 地址") }, singleLine = true)
                OutlinedTextField(value = code, onValueChange = { code = it }, modifier = Modifier.fillMaxWidth(),
                    label = { Text("6 位配对码（网关上显示/询问）") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                Button(onClick = {
                    DshClient.saveEndpoint(endpoint)
                    pairMsg = "正在配对…"
                    DshClient.pairAndConnect(code) { ok, msg ->
                        pairMsg = if (ok) "配对成功，已连接" else "配对失败：$msg"
                    }
                }, enabled = code.trim().isNotEmpty(), modifier = Modifier.fillMaxWidth()) {
                    Text("配对并连接")
                }
                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                OutlinedTextField(value = token, onValueChange = { token = it }, modifier = Modifier.fillMaxWidth(),
                    label = { Text("或直接填写长期令牌（Bearer token）") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation())
                OutlinedButton(onClick = {
                    DshClient.connect(endpoint, token)
                }, enabled = token.trim().isNotEmpty(), modifier = Modifier.fillMaxWidth()) {
                    Text("使用令牌连接")
                }
                if (pairMsg.isNotBlank()) Text(pairMsg, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (st.status == DshStatus.CONNECTING || st.status == DshStatus.RECONNECTING) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(st.detail.ifBlank { st.status.name.lowercase() }, fontSize = 12.sp,
                        color = if (st.status == DshStatus.ERROR) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (st.error.isNotBlank()) Text(st.error, fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
            }
        }
        HubCard(title = "配对提示") {
            Text("1. 先在电脑端启动 DSH 与小腕网关（keeper 会自动拉起 relay/gateway）。\n" +
                "2. 网关日志会打印 6 位配对码；在手机输入配对码即可换取长期令牌。\n" +
                "3. 公网 Hub 用 wss，局域网网关用 ws（同一 Wi-Fi）；已配对设备无需重复配对。\n" +
                "4. 手机端也可直接填写训练/接入令牌（只保存在本机私有存储）。",
                fontSize = 12.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun DshSessionsTab(activity: MainActivity) {
    val st = DshClient.state
    var query by remember { mutableStateOf("") }
    var showNew by remember { mutableStateOf(false) }
    val all = st.mergedSessions(includeArchived = false)
    val sessions = if (query.isBlank()) all else all.filter {
        it.title.contains(query, true) || it.workspace.contains(query, true) || it.preview.contains(query, true)
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = query, onValueChange = { query = it }, modifier = Modifier.weight(1f),
                placeholder = { Text("搜索会话 / 工作区", fontSize = 13.sp) }, singleLine = true,
                shape = RoundedCornerShape(14.dp),
                leadingIcon = { Icon(Icons.Rounded.Search, null, Modifier.size(18.dp)) },
            )
            Spacer(Modifier.width(8.dp))
            Button(onClick = { showNew = true }, shape = RoundedCornerShape(14.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)) {
                Icon(Icons.Rounded.Add, null, Modifier.size(18.dp)); Spacer(Modifier.width(3.dp)); Text("新建", fontSize = 13.sp)
            }
        }
        if (sessions.isEmpty()) {
            Column(
                Modifier.fillMaxSize().padding(horizontal = 32.dp, vertical = 24.dp),
                verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Surface(shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)) {
                    Icon(Icons.Rounded.ChatBubbleOutline, null, Modifier.padding(16.dp).size(28.dp),
                        tint = MaterialTheme.colorScheme.secondary)
                }
                Spacer(Modifier.height(14.dp))
                Text(if (query.isBlank()) "还没有 DSH 会话" else "没有匹配的会话",
                    fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                Text(
                    if (query.isBlank()) "在电脑端 DSH 开始任务后会自动出现在这里，也可以马上新建一个会话。"
                    else "换一个关键词试试。",
                    fontSize = 12.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                if (query.isBlank()) {
                    Spacer(Modifier.height(14.dp))
                    Button(onClick = { showNew = true }, shape = RoundedCornerShape(14.dp)) {
                        Icon(Icons.Rounded.Add, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("新建会话")
                    }
                }
            }
        } else {
            LazyColumn(contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(sessions, key = { it.id }) { s -> SessionCard(s) { DshClient.openSession(s.id) } }
            }
        }
    }
    if (showNew) NewSessionDialog(onDismiss = { showNew = false })
}

@Composable
private fun SessionCard(s: DshSession, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(8.dp).background(stateColor(s.state), RoundedCornerShape(50)))
                Spacer(Modifier.width(8.dp))
                if (s.pinned) { Icon(Icons.Rounded.Star, "置顶", Modifier.size(14.dp), tint = Color(0xFFFFD166)); Spacer(Modifier.width(3.dp)) }
                Text(s.title, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(8.dp))
                StatePill(s.stateLabel, stateColor(s.state))
            }
            if (s.preview.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(s.preview, fontSize = 12.sp, lineHeight = 17.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Folder, null, Modifier.size(12.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f))
                Spacer(Modifier.width(3.dp))
                Text(s.workspace.ifBlank { "未指定工作区" }, fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                if (s.working && s.activity.isNotBlank()) {
                    Spacer(Modifier.width(6.dp))
                    Text(s.activity, fontSize = 11.sp, color = Color(0xFF7DD3FC), maxLines = 1,
                        overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 104.dp))
                }
                if (s.pendingApprovals > 0) {
                    Spacer(Modifier.width(6.dp))
                    StatePill("待审批 ${s.pendingApprovals}", Color(0xFFFFB020))
                }
                Spacer(Modifier.width(8.dp))
                Text(s.updatedAt, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun DshApprovalsTab(activity: MainActivity) {
    val approvals = DshClient.state.approvals
    if (approvals.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("目前没有待审批请求", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        items(approvals, key = { it.id }) { a ->
            HubCard(title = a.summary.ifBlank { a.tool.ifBlank { "需要确认" } }, subtitle = "工具 · ${a.tool}") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (a.detail.isNotBlank()) Text(a.detail, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(a.sessionTitle.ifBlank { a.sessionId.take(12) }, fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                        if (a.sessionId.isNotBlank()) {
                            TextButton(onClick = { DshClient.openSession(a.sessionId) }) { Text("查看会话", fontSize = 12.sp) }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { DshClient.respondApproval(a.id, "allow_once") }, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Rounded.Check, null, Modifier.size(16.dp)); Spacer(Modifier.width(4.dp)); Text("允许一次")
                        }
                        OutlinedButton(onClick = { DshClient.respondApproval(a.id, "deny") }, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Rounded.Close, null, Modifier.size(16.dp)); Spacer(Modifier.width(4.dp)); Text("拒绝")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DshModelsTab() {
    val models = DshClient.state.models
    if (models.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("还没有读取到模型列表", color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(8.dp))
                Button(onClick = { DshClient.requestModels() }) { Text("刷新模型") }
            }
        }
        return
    }
    LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(models) { g ->
            HubCard(title = g.name.ifBlank { g.provider }, subtitle = g.provider) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (m in g.models) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(m.name, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                                Text(m.id, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (m.efforts.isNotEmpty()) Text("思考: ${m.efforts.joinToString("/")}", fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NewSessionDialog(onDismiss: () -> Unit) {
    val st = DshClient.state
    val workspaces = remember(st.sessions) {
        (st.sessions.map { it.workspace } + st.directory.map { it.workspace }).filter { it.isNotBlank() }.distinct()
    }
    var ws by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("新建 DSH 会话") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = ws, onValueChange = { ws = it }, label = { Text("工作区（可留空）") }, singleLine = true)
                if (workspaces.isNotEmpty()) {
                    Text("现有工作区：", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        for (w in workspaces.take(6)) {
                            OutlinedButton(onClick = { ws = w }, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)) {
                                Text(w, fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { Button(onClick = { DshClient.createSession(ws); onDismiss() }) { Text("创建") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DshChatScreen(activity: MainActivity, sessionId: String) {
    val st = DshClient.state
    val session = st.mergedSessions(includeArchived = true).firstOrNull { it.id == sessionId }
    val messages = st.messages[sessionId].orEmpty()
    val approvals = st.approvals.filter { it.sessionId == sessionId }
    val context = LocalContext.current
    var input by remember(sessionId) { mutableStateOf("") }
    var steerMode by remember(sessionId) { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var attachMenu by remember { mutableStateOf(false) }
    var preparing by remember { mutableStateOf(false) }
    var preparingLabel by remember { mutableStateOf("") }
    var cameraUri by remember { mutableStateOf<Uri?>(null) }
    var cameraName by remember { mutableStateOf("") }
    var showRename by remember { mutableStateOf(false) }
    var showModel by remember { mutableStateOf(false) }
    var showArchive by remember { mutableStateOf(false) }
    var showCancel by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val busy = preparing || st.uploading

    fun toast(text: String) {
        Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
    }

    // Compress / read off the main thread, then hand base64 to DshClient.uploadFile.
    fun startUpload(uri: Uri, image: Boolean, label: String, preferredName: String? = null) {
        if (preparing || DshClient.state.uploading) {
            toast("已有附件正在处理，请稍候")
            return
        }
        preparing = true
        preparingLabel = label
        scope.launch {
            val prepared = runCatching {
                withContext(Dispatchers.IO) {
                    if (image) DshAttachment.prepareImage(context, uri, preferredName)
                    else DshAttachment.prepareFile(context, uri)
                }
            }
            preparing = false
            preparingLabel = ""
            prepared.onSuccess { p ->
                DshClient.uploadFile(sessionId, p.name, p.base64) { ok, path, err ->
                    if (ok) {
                        val finalPath = path.ifBlank { p.name }
                        val ref = DshAttachment.referenceText(p, finalPath)
                        val base = input.trimEnd()
                        input = if (base.isEmpty()) "$ref\n" else "$base\n$ref\n"
                        toast("已上传到 $finalPath")
                    } else {
                        toast("上传失败：${err.ifBlank { "未知错误" }}")
                    }
                }
            }.onFailure { e ->
                toast("处理失败：${e.message ?: "无法读取所选内容"}")
            }
        }
    }

    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val uri = cameraUri
        cameraUri = null
        if (ok && uri != null) {
            startUpload(uri, image = true, label = "正在处理照片…", preferredName = cameraName.ifBlank { null })
        } else if (ok) {
            toast("没有拿到照片，请重试")
        }
    }
    val galleryLauncher = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) startUpload(uri, image = true, label = "正在压缩图片…")
    }
    val fileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            val image = DshAttachment.isImage(context, uri)
            startUpload(uri, image = image, label = if (image) "正在压缩图片…" else "正在读取文件…")
        }
    }

    // System camera only (no CAMERA permission): write into cacheDir/camera via FileProvider.
    fun openCamera() {
        if (busy) return
        runCatching {
            val dir = File(context.cacheDir, "camera").apply { mkdirs() }
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val file = File(dir, "photo_$stamp.jpg")
            val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
            cameraUri = uri
            cameraName = file.name
            cameraLauncher.launch(uri)
        }.onFailure { toast("无法打开相机：${it.message ?: "没有可用的相机应用"}") }
    }

    LaunchedEffect(messages.size, sessionId) {
        if (messages.isNotEmpty()) runCatching { listState.animateScrollToItem(messages.size) }
    }
    LaunchedEffect(sessionId) { DshClient.openSession(sessionId) }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            Column {
                TopAppBar(
                    navigationIcon = { IconButton(onClick = { DshClient.closeSession() }) { Icon(Icons.Rounded.ArrowBack, "返回") } },
                    title = {
                        Column {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(session?.title ?: "会话", fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                                if (session?.working == true) {
                                    Spacer(Modifier.width(8.dp))
                                    CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 2.dp)
                                }
                            }
                            Text(session?.workspace?.ifBlank { "未指定工作区" }.orEmpty(), fontSize = 10.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    },
                    actions = {
                        if (session != null) StatePill(session.stateLabel, stateColor(session.state))
                        Box {
                            IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, "更多") }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                DropdownMenuItem(text = { Text("重命名") }, onClick = { menu = false; showRename = true })
                                DropdownMenuItem(text = { Text("切换模型 / 思考") }, onClick = { menu = false; showModel = true })
                                DropdownMenuItem(text = { Text(if (session?.working == true) "停止运行" else "停止（无运行也发送）") },
                                    onClick = { menu = false; showCancel = true })
                                DropdownMenuItem(text = { Text(if (session?.pinned == true) "取消置顶" else "置顶") }, onClick = {
                                    menu = false
                                    DshClient.sessionAction(sessionId, if (session?.pinned == true) "session.unpin" else "session.pin")
                                })
                                DropdownMenuItem(text = { Text("归档会话") }, onClick = { menu = false; showArchive = true })
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.22f))
            }
        },
        bottomBar = {
            Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).imePadding()) {
                if (approvals.isNotEmpty()) {
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        for (a in approvals) {
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = Color(0xFFFFB020).copy(alpha = 0.12f),
                                border = BorderStroke(1.dp, Color(0xFFFFB020).copy(alpha = 0.35f)),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(Modifier.padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text("待审批 · ${a.tool}", fontSize = 11.sp, color = Color(0xFFFFB020), fontWeight = FontWeight.SemiBold)
                                        Text(a.summary, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    TextButton(onClick = { DshClient.respondApproval(a.id, "allow_once") },
                                        contentPadding = PaddingValues(horizontal = 8.dp)) { Text("允许", fontSize = 12.sp) }
                                    TextButton(onClick = { DshClient.respondApproval(a.id, "deny") },
                                        contentPadding = PaddingValues(horizontal = 8.dp)) {
                                        Text("拒绝", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                    }
                }
                val statusLine = when {
                    preparing -> preparingLabel.ifBlank { "正在处理附件…" }
                    st.uploading -> st.uploadStatus.ifBlank { "正在上传…" }
                    else -> ""
                }
                if (statusLine.isNotBlank()) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text(statusLine, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                // DSH-Go style composer: one pill = attach button + input + mode chip + send.
                Surface(
                    shape = RoundedCornerShape(26.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                ) {
                    Row(Modifier.padding(horizontal = 6.dp, vertical = 6.dp), verticalAlignment = Alignment.Bottom) {
                        Box {
                            Surface(
                                onClick = { attachMenu = true },
                                enabled = !busy,
                                shape = RoundedCornerShape(50),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = if (busy) 0.45f else 0.9f),
                                modifier = Modifier.size(40.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                                    else Icon(Icons.Rounded.AttachFile, "添加附件", Modifier.size(21.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            DropdownMenu(expanded = attachMenu, onDismissRequest = { attachMenu = false }) {
                                AttachMenuItem("拍照", "系统相机 · 自动压缩到 ≤1600px / JPEG 82%",
                                    Icons.Rounded.PhotoCamera) { attachMenu = false; openCamera() }
                                AttachMenuItem("从相册选图", "自动压缩后再上传，base64 ≤ 2MB",
                                    Icons.Rounded.PhotoLibrary) {
                                    attachMenu = false
                                    galleryLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                                }
                                AttachMenuItem("发送文件", "≤10MB，非图片不压缩直接上传",
                                    Icons.Rounded.Description) {
                                    attachMenu = false
                                    fileLauncher.launch("*/*")
                                }
                            }
                        }
                        Spacer(Modifier.width(4.dp))
                        BasicTextField(
                            value = input,
                            onValueChange = { input = it },
                            modifier = Modifier.weight(1f).padding(vertical = 9.dp),
                            textStyle = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, color = MaterialTheme.colorScheme.onSurface),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            maxLines = 5,
                            decorationBox = { inner ->
                                Box(contentAlignment = Alignment.CenterStart) {
                                    if (input.isEmpty()) {
                                        Text("给 DSH 发消息…", fontSize = 14.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f))
                                    }
                                    inner()
                                }
                            },
                        )
                        Spacer(Modifier.width(4.dp))
                        Surface(
                            onClick = { steerMode = !steerMode },
                            shape = RoundedCornerShape(50),
                            color = if (steerMode) MaterialTheme.colorScheme.tertiary.copy(alpha = 0.18f)
                            else MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.padding(bottom = 5.dp),
                        ) {
                            Row(Modifier.padding(horizontal = 8.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(6.dp).background(
                                    if (steerMode) Color(0xFFFFB86B) else Color(0xFF60A5FA), RoundedCornerShape(50)))
                                Spacer(Modifier.width(4.dp))
                                Text(if (steerMode) "插入" else "排队", fontSize = 10.sp, fontWeight = FontWeight.SemiBold,
                                    color = if (steerMode) Color(0xFFFFB86B) else MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        Spacer(Modifier.width(6.dp))
                        Surface(
                            onClick = {
                                val text = input.trim()
                                if (text.isNotEmpty() && DshClient.sendPrompt(sessionId, text, if (steerMode) "steer" else "queue")) input = ""
                            },
                            enabled = input.isNotBlank(),
                            shape = RoundedCornerShape(50),
                            color = if (input.isNotBlank()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.padding(bottom = 1.dp).size(38.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(Icons.Rounded.Send, "发送", Modifier.size(18.dp),
                                    tint = if (input.isNotBlank()) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        },
    ) { pad ->
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().padding(pad),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val hasMore = st.historyHasMore[sessionId] == true || (st.historyBefore[sessionId] ?: 0L) > 0L
            if (hasMore) {
                item("older") {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                        if (sessionId in st.historyLoading) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        else TextButton(onClick = { DshClient.loadOlder(sessionId) }) { Text("加载更早的消息", fontSize = 12.sp) }
                    }
                }
            }
            if (messages.isEmpty()) {
                item("empty") {
                    Column(
                        Modifier.fillMaxWidth().padding(vertical = 44.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Surface(shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)) {
                            Icon(Icons.Rounded.ChatBubbleOutline, null, Modifier.padding(14.dp).size(26.dp),
                                tint = MaterialTheme.colorScheme.secondary)
                        }
                        Spacer(Modifier.height(12.dp))
                        Text(if (st.status == DshStatus.CONNECTED) "还没有消息" else "DSH 未连接",
                            fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            if (st.status == DshStatus.CONNECTED) "发条消息，或用输入栏左侧的附件按钮拍照 / 选图上传到当前会话工作区。"
                            else "请先到 DSH 页连接网关后再聊天。",
                            fontSize = 11.sp, lineHeight = 17.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 28.dp),
                        )
                    }
                }
            }
            items(messages, key = { it.id }) { m -> DshMessageCard(m) }
            item("bottom") { Spacer(Modifier.height(2.dp)) }
        }
    }
    if (showRename) {
        var title by remember { mutableStateOf(session?.title.orEmpty()) }
        AlertDialog(onDismissRequest = { showRename = false }, title = { Text("重命名会话") },
            text = { OutlinedTextField(value = title, onValueChange = { title = it }, singleLine = true) },
            confirmButton = { Button(onClick = { DshClient.renameSession(sessionId, title); showRename = false }) { Text("保存") } },
            dismissButton = { TextButton(onClick = { showRename = false }) { Text("取消") } })
    }
    if (showModel) {
        ModelPickerDialog(sessionId = sessionId, currentProvider = session?.provider.orEmpty(),
            currentModel = session?.model.orEmpty(), currentEffort = session?.effort.orEmpty(), onDismiss = { showModel = false })
    }
    if (showArchive) {
        AlertDialog(onDismissRequest = { showArchive = false }, title = { Text("归档会话？") },
            text = { Text("归档后会话会从列表隐藏，可稍后在 DSH 中恢复。") },
            confirmButton = { Button(onClick = { DshClient.sessionAction(sessionId, "session.archive"); showArchive = false; DshClient.closeSession() }) { Text("归档") } },
            dismissButton = { TextButton(onClick = { showArchive = false }) { Text("取消") } })
    }
    if (showCancel) {
        AlertDialog(onDismissRequest = { showCancel = false }, title = { Text("停止当前运行？") },
            text = { Text("会向 DSH 发送停止信号，已生成的回复会保留。") },
            confirmButton = { Button(onClick = { DshClient.cancelSession(sessionId); showCancel = false }) { Text("停止") } },
            dismissButton = { TextButton(onClick = { showCancel = false }) { Text("取消") } })
    }
}

@Composable
private fun AttachMenuItem(title: String, subtitle: String, icon: ImageVector, onClick: () -> Unit) {
    DropdownMenuItem(
        onClick = onClick,
        leadingIcon = { Icon(icon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary) },
        text = {
            Column {
                Text(title, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Text(subtitle, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
    )
}

@Composable
private fun DshMessageCard(m: DshMessage) {
    val isUser = m.isUser
    val isSystem = m.isSystem
    var expanded by remember { mutableStateOf(false) }
    val hasMeta = m.thinking.isNotBlank() || m.tools.isNotEmpty()
    if (m.text.isBlank() && !hasMeta) return
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start,
        verticalAlignment = Alignment.Top,
    ) {
        if (!isUser) {
            Surface(
                shape = RoundedCornerShape(50),
                color = if (isSystem) Color(0xFF64748B).copy(alpha = 0.25f) else MaterialTheme.colorScheme.primary.copy(alpha = 0.2f),
                modifier = Modifier.padding(top = 2.dp).size(24.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = if (isSystem) "S" else "D",
                        fontSize = 10.sp, fontWeight = FontWeight.Bold,
                        color = if (isSystem) Color(0xFFCBD5E1) else Color(0xFFB9AEFF),
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
        }
        Surface(
            shape = RoundedCornerShape(
                topStart = 18.dp, topEnd = 18.dp,
                bottomStart = if (isUser) 18.dp else 6.dp,
                bottomEnd = if (isUser) 6.dp else 18.dp,
            ),
            color = when {
                isUser -> MaterialTheme.colorScheme.primaryContainer
                isSystem -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                else -> MaterialTheme.colorScheme.surface
            },
            border = if (isUser) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.28f)),
            modifier = Modifier.fillMaxWidth(if (isUser) 0.86f else 0.95f),
        ) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 9.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (isUser) "我" else if (isSystem) "系统" else "DSH",
                        fontSize = 10.sp, fontWeight = FontWeight.SemiBold,
                        color = if (isUser) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.75f)
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (m.time.isNotBlank()) {
                        Spacer(Modifier.width(6.dp))
                        Text(m.time, fontSize = 10.sp,
                            color = if (isUser) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.55f)
                            else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Spacer(Modifier.weight(1f))
                    if (hasMeta) {
                        Text(if (expanded) "收起过程 ▴" else "思考/工具 ▾", fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.clickable { expanded = !expanded })
                    }
                }
                if (expanded && hasMeta) {
                    if (m.thinking.isNotBlank()) {
                        Spacer(Modifier.height(4.dp))
                        Text(m.thinking.take(1200), fontSize = 11.sp, lineHeight = 16.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (m.tools.isNotEmpty()) {
                        Spacer(Modifier.height(4.dp))
                        Text("工具：${m.tools.joinToString(" · ")}", fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (m.text.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        m.text, fontSize = 14.sp, lineHeight = 20.sp,
                        color = if (isUser) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}

@Composable
private fun ModelPickerDialog(
    sessionId: String,
    currentProvider: String,
    currentModel: String,
    currentEffort: String,
    onDismiss: () -> Unit,
) {
    val models = DshClient.state.models
    var selected by remember { mutableStateOf<Pair<String, DshModel>?>(null) }
    var effort by remember { mutableStateOf(currentEffort) }
    val flat = models.flatMap { g -> g.models.map { g.provider to it } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("切换模型 / 思考强度") },
        text = {
            Column(Modifier.height(360.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                if (flat.isEmpty()) Text("还没有模型列表，请先在 DSH 页刷新模型。", fontSize = 12.sp)
                for ((provider, m) in flat) {
                    val sel = (selected?.second?.id == m.id && selected?.first == provider) ||
                        (selected == null && provider == currentProvider && m.id == currentModel)
                    Row(Modifier.fillMaxWidth().clickable { selected = provider to m; effort = "" }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = sel, onClick = { selected = provider to m; effort = "" })
                        Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
                            Text(m.name, fontSize = 13.sp)
                            Text("$provider · ${m.id}", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    val chosen = selected?.second
                    if (chosen != null && chosen.id == m.id && chosen.efforts.isNotEmpty()) {
                        Row(Modifier.padding(start = 36.dp, bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            for (e in chosen.efforts) {
                                FilterChip(selected = effort == e, onClick = { effort = e }, label = { Text(e, fontSize = 10.sp) })
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                val pick = selected ?: if (currentProvider.isNotBlank() && currentModel.isNotBlank()) {
                    flat.firstOrNull { it.first == currentProvider && it.second.id == currentModel }?.let { it.first to it.second }
                } else null
                if (pick != null) {
                    DshClient.setModel(sessionId, pick.first, pick.second.id, effort)
                }
                onDismiss()
            }, enabled = flat.isNotEmpty()) { Text("应用") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
fun StatusDot(color: Color) {
    Box(Modifier.size(10.dp).background(color, RoundedCornerShape(50)))
}

@Composable
fun StatePill(text: String, color: Color) {
    Surface(shape = RoundedCornerShape(8.dp), color = color.copy(alpha = 0.16f)) {
        Text(text, fontSize = 10.sp, color = color, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
    }
}

fun stateColor(state: String): Color = when (state.lowercase()) {
    "working", "running" -> Color(0xFF4ADE80)
    "waiting_approval", "waiting", "approval" -> Color(0xFFFFB020)
    "error", "failed" -> Color(0xFFF87171)
    "offline" -> Color(0xFF94A3B8)
    else -> Color(0xFF60A5FA)
}
