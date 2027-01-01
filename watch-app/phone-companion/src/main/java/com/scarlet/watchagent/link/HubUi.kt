package com.scarlet.watchagent.link

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Chat
import androidx.compose.material.icons.rounded.Dashboard
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Watch
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

private val HubColors = darkColorScheme(
    primary = Color(0xFF8B7CFF),
    onPrimary = Color.White,
    primaryContainer = Color(0xFF2A2455),
    onPrimaryContainer = Color(0xFFE9E4FF),
    secondary = Color(0xFF5EE7FF),
    onSecondary = Color(0xFF00343D),
    secondaryContainer = Color(0xFF173B4D),
    onSecondaryContainer = Color(0xFFCFF8FF),
    tertiary = Color(0xFFFFB86B),
    background = Color(0xFF0E1020),
    onBackground = Color(0xFFE8E9F5),
    surface = Color(0xFF171A2E),
    onSurface = Color(0xFFE8E9F5),
    surfaceVariant = Color(0xFF23263F),
    onSurfaceVariant = Color(0xFFAEB3D6),
    outline = Color(0xFF3C4060),
    error = Color(0xFFFF6B7A),
)

@Composable
fun HubTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = HubColors, content = content)
}

@Composable
fun HubCard(
    title: String,
    subtitle: String? = null,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(title, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                    if (!subtitle.isNullOrBlank()) Text(subtitle, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            content()
        }
    }
}

@Composable
fun HubApp(activity: MainActivity) {
    var tab by remember { mutableIntStateOf(0) }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                NavigationBarItem(selected = tab == 0, onClick = { tab = 0 }, icon = { Icon(Icons.Rounded.Dashboard, "总览") }, label = { Text("总览", fontSize = 11.sp) })
                NavigationBarItem(selected = tab == 1, onClick = { tab = 1 }, icon = { Icon(Icons.Rounded.Chat, "DSH") }, label = { Text("DSH", fontSize = 11.sp) })
                NavigationBarItem(selected = tab == 2, onClick = { tab = 2 }, icon = { Icon(Icons.Rounded.Favorite, "健康") }, label = { Text("健康", fontSize = 11.sp) })
                NavigationBarItem(selected = tab == 3, onClick = { tab = 3 }, icon = { Icon(Icons.Rounded.Settings, "设置") }, label = { Text("设置", fontSize = 11.sp) })
            }
        },
    ) { pad ->
        Box(Modifier.fillMaxSize().padding(pad)) {
            when (tab) {
                0 -> OverviewScreen(activity, onOpenDsh = { tab = 1 }, onOpenHealth = { tab = 2 })
                1 -> DshScreen(activity)
                2 -> HealthScreen(activity)
                else -> SettingsScreen(activity)
            }
        }
    }
}

@Composable
private fun OverviewScreen(activity: MainActivity, onOpenDsh: () -> Unit, onOpenHealth: () -> Unit) {
    val tick = activity.resumeTick
    val dsh = DshClient.state
    val bridgeRunning = remember(tick) { activity.isBridgeRunning() }
    val hasBt = remember(tick) { activity.hasBtPermission() }
    val hasLoc = remember(tick) { activity.hasFineLocation() }
    val hasBgLoc = remember(tick) { activity.hasBackgroundLocation() }
    val hasNoti = remember(tick) { activity.hasNotificationPermission() }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(46.dp).clip(CircleShape).background(Color(0xFF2A2455)),
                contentAlignment = Alignment.Center,
            ) { Text("腕", color = Color(0xFFB9AEFF), fontWeight = FontWeight.Bold, fontSize = 22.sp) }
            Spacer(Modifier.width(12.dp))
            Column {
                Text("小腕中枢", fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Text("手表桥接 · 三星健康 · 远程 DSH", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        HubCard(title = "远程 DSH", subtitle = if (dsh.backend.isNotBlank()) "后端 ${dsh.backend}" else null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(
                    when (dsh.status) {
                        DshStatus.CONNECTED -> Color(0xFF4ADE80)
                        DshStatus.CONNECTING, DshStatus.RECONNECTING -> Color(0xFFFFB020)
                        DshStatus.ERROR -> Color(0xFFF87171)
                        else -> Color(0xFF94A3B8)
                    }
                )
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        when (dsh.status) {
                            DshStatus.CONNECTED -> "已连接"
                            DshStatus.CONNECTING -> "正在连接…"
                            DshStatus.RECONNECTING -> "重连中…"
                            DshStatus.ERROR -> "连接失败"
                            else -> "未连接"
                        },
                        fontWeight = FontWeight.Medium,
                    )
                    Text(dsh.detail.ifBlank { dsh.endpoint }, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MetricBox("会话", dsh.mergedSessions().size.toString(), Modifier.weight(1f))
                MetricBox("待审批", dsh.approvals.size.toString(), Modifier.weight(1f))
                MetricBox("模型", dsh.models.sumOf { it.models.size }.toString(), Modifier.weight(1f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onOpenDsh, modifier = Modifier.weight(1f)) { Text("管理 DSH") }
                OutlinedButton(onClick = { DshClient.connect() }, modifier = Modifier.weight(1f)) {
                    Text(if (dsh.status == DshStatus.CONNECTED) "重连" else "连接")
                }
            }
        }

        HubCard(title = "手表桥接", subtitle = "按手表请求响应，无常驻监听；手表不连时不耗电") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Watch, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.secondary)
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(if (bridgeRunning) "手机桥服务运行中" else "手机桥服务未启动", fontWeight = FontWeight.Medium)
                    Text("定位流 · 睡眠/健康按需读取 · 蓝牙 RFCOMM", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                PermChip("蓝牙", hasBt)
                PermChip("定位", hasLoc)
                PermChip("后台定位", hasBgLoc)
                PermChip("通知", hasNoti)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (bridgeRunning) OutlinedButton(onClick = { activity.stopBridge() }, modifier = Modifier.weight(1f)) { Text("停止桥接") }
                else Button(onClick = { activity.startBridge() }, modifier = Modifier.weight(1f)) { Text("启动桥接") }
                OutlinedButton(onClick = { activity.requestBasePermissions() }, modifier = Modifier.weight(1f)) { Text("补齐权限") }
            }
            TextButton(onClick = { activity.openAppSettings() }) { Text("应用设置（始终允许定位 / 电池不限制）", fontSize = 12.sp) }
        }

        HubCard(title = "三星健康", subtitle = "睡眠、步数、心率等经由手机三星健康读取") {
            Text("健康数据在「健康」页查看和刷新；睡眠与摘要会按手表请求经蓝牙发送，不常驻监听。", fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onOpenHealth, modifier = Modifier.weight(1f)) { Text("打开健康") }
                OutlinedButton(onClick = { activity.openHealthApp() }, modifier = Modifier.weight(1f)) { Text("打开三星健康") }
            }
        }
    }
}

@Composable
private fun MetricBox(label: String, value: String, modifier: Modifier = Modifier) {
    Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f), modifier = modifier) {
        Column(Modifier.padding(vertical = 8.dp, horizontal = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(value, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text(label, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun PermChip(name: String, ok: Boolean) {
    Surface(shape = RoundedCornerShape(8.dp), color = if (ok) Color(0xFF173B32) else Color(0xFF3B1F2A)) {
        Text("$name ${if (ok) "✓" else "!"}", fontSize = 10.sp, color = if (ok) Color(0xFF6EE7B7) else Color(0xFFFDA4AF),
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp))
    }
}

@Composable
private fun SettingsScreen(activity: MainActivity) {
    val tick = activity.resumeTick
    val st = DshClient.state
    var endpoint by remember { mutableStateOf(st.endpoint) }
    var token by remember { mutableStateOf(st.token) }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("设置", fontSize = 24.sp, fontWeight = FontWeight.Bold)

        HubCard(title = "DSH 远程连接") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { endpoint = DshClient.DEFAULT_ENDPOINT }, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp)) { Text("公网 Hub", fontSize = 12.sp) }
                    OutlinedButton(onClick = { endpoint = DshClient.LAN_ENDPOINT }, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp)) { Text("局域网", fontSize = 12.sp) }
                }
                OutlinedTextField(value = endpoint, onValueChange = { endpoint = it }, label = { Text("网关地址") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = token, onValueChange = { token = it }, label = { Text("Bearer 令牌（私有存储）") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { DshClient.connect(endpoint, token) }, modifier = Modifier.weight(1f)) { Text("保存并连接") }
                    OutlinedButton(onClick = { DshClient.disconnect() }, modifier = Modifier.weight(1f)) { Text("断开") }
                }
                Text(if (st.status == DshStatus.CONNECTED) "已连接 · ${st.endpoint}" else st.detail.ifBlank { "未连接" },
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        HubCard(title = "权限与后台") {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                PermChip("蓝牙", remember(tick) { activity.hasBtPermission() })
                PermChip("定位", remember(tick) { activity.hasFineLocation() })
                PermChip("后台定位", remember(tick) { activity.hasBackgroundLocation() })
                PermChip("通知", remember(tick) { activity.hasNotificationPermission() })
            }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                FilledTonalButton(onClick = { activity.requestBasePermissions() }, modifier = Modifier.fillMaxWidth()) { Text("授予蓝牙 / 定位 / 通知") }
                OutlinedButton(onClick = { activity.openAppSettings() }, modifier = Modifier.fillMaxWidth()) { Text("应用设置：位置改「始终允许」、电池不限制") }
                OutlinedButton(onClick = { activity.openBatterySettings() }, modifier = Modifier.fillMaxWidth()) { Text("电池优化白名单") }
                OutlinedButton(onClick = { activity.openNotificationSettings() }, modifier = Modifier.fillMaxWidth()) { Text("通知设置") }
            }
        }

        HubCard(title = "三星健康读取") {
            Text("睡眠、步数、心率等由 Samsung Health Data SDK 读取。请先在三星健康 App → 关于/版本号连点开启「数据读取开发者模式」，再回到本应用的健康页点授权。",
                fontSize = 12.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedButton(onClick = { activity.openHealthApp() }, modifier = Modifier.fillMaxWidth()) { Text("打开三星健康") }
        }

        HubCard(title = "关于") {
            Text("小腕中枢 2.0.0\n" +
                "• 手表桥：手表需要时经蓝牙获取手机定位/睡眠，无常驻手表监听\n" +
                "• 远程 DSH：通过公共 Hub 或局域网网关连接 DeepSeek Harness，支持会话、聊天、审批、模型与通知\n" +
                "• 三星健康：手机侧读取睡眠等多维数据，供手表语音查询与健康提醒\n" +
                "• 令牌仅保存在本机私有存储，不写入日志；网关默认走 TLS 指纹校验（公网 Hub）。",
                fontSize = 12.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.height(8.dp))
    }
}

fun MainActivity.openHealthApp() {
    val launch = packageManager.getLaunchIntentForPackage("com.sec.android.app.shealth")
    runCatching {
        if (launch != null) startActivity(launch)
        else openAppSettings()
    }
}
