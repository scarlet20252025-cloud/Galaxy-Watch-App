package com.scarlet.watchagent.link

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Chat
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Dashboard
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Watch
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// ---------------------------------------------------------------------------
// Shared building blocks
// ---------------------------------------------------------------------------

/**
 * One card style for every tab: 20dp corners, 1dp slate hairline, 16dp padding.
 * `icon` is optional so DshScreens / HealthUi keep their existing call sites.
 */
@Composable
fun HubCard(
    title: String,
    subtitle: String? = null,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    iconTint: Color = MaterialTheme.colorScheme.primary,
    content: @Composable () -> Unit,
) {
    Surface(
        shape = HubCardShape,
        color = MaterialTheme.colorScheme.surface,
        border = hubCardBorder(),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (icon != null) {
                    Box(
                        Modifier.size(34.dp).clip(RoundedCornerShape(11.dp)).background(iconTint.copy(alpha = 0.13f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(icon, null, Modifier.size(18.dp), tint = iconTint)
                    }
                    Spacer(Modifier.width(10.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        title,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.1.sp,
                    )
                    if (!subtitle.isNullOrBlank()) {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            subtitle,
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            content()
        }
    }
}

@Composable
private fun HubStatusDot(color: Color) {
    Box(contentAlignment = Alignment.Center) {
        Box(Modifier.size(14.dp).clip(CircleShape).background(color.copy(alpha = 0.18f)))
        Box(Modifier.size(7.dp).clip(CircleShape).background(color))
    }
}

/** Soft tinted pill (broadcast running state, etc.). */
@Composable
private fun SoftPill(text: String, color: Color) {
    Surface(
        shape = HubPillShape,
        color = color.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, color.copy(alpha = 0.28f)),
    ) {
        Text(
            text,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            color = color,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun tonalColors() = ButtonDefaults.filledTonalButtonColors(
    containerColor = MaterialTheme.colorScheme.primaryContainer,
    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
)

@Composable
private fun outlinedColors() = ButtonDefaults.outlinedButtonColors(
    contentColor = MaterialTheme.colorScheme.onSurface,
)

@Composable
private fun hubOutlinedBorder() = BorderStroke(
    1.dp,
    MaterialTheme.colorScheme.outline.copy(alpha = 0.9f),
)

// ---------------------------------------------------------------------------
// Root shell: edge-to-edge scaffold + bottom navigation
// ---------------------------------------------------------------------------

@Composable
fun HubApp(activity: MainActivity) {
    var tab by remember { mutableIntStateOf(0) }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets.safeDrawing,
        bottomBar = { HubBottomBar(selected = tab, onSelect = { tab = it }) },
    ) { pad ->
        // Consume the inset padding we already applied here so nested Scaffolds
        // inside DshScreens do not get an extra status-bar padding.
        Box(Modifier.fillMaxSize().padding(pad).consumeWindowInsets(pad)) {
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
private fun HubBottomBar(selected: Int, onSelect: (Int) -> Unit) {
    val items = listOf(
        Triple("总览", Icons.Rounded.Dashboard, 0),
        Triple("DSH", Icons.Rounded.Chat, 1),
        Triple("健康", Icons.Rounded.Favorite, 2),
        Triple("设置", Icons.Rounded.Settings, 3),
    )
    Column(Modifier.fillMaxWidth()) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.45f))
        NavigationBar(
            containerColor = HubPalette.NavBar,
            tonalElevation = 0.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            for ((label, icon, index) in items) {
                val isSelected = selected == index
                NavigationBarItem(
                    selected = isSelected,
                    onClick = { onSelect(index) },
                    icon = { Icon(icon, label, Modifier.size(22.dp)) },
                    label = {
                        Text(
                            label,
                            fontSize = 11.sp,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        )
                    },
                    alwaysShowLabel = true,
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = MaterialTheme.colorScheme.primary,
                        selectedTextColor = MaterialTheme.colorScheme.primary,
                        indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        disabledIconColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                        disabledTextColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                    ),
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Overview tab
// ---------------------------------------------------------------------------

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
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(top = 12.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        BrandHeader()

        DshStatusCard(dsh = dsh, onOpenDsh = onOpenDsh)

        BridgeCard(
            activity = activity,
            bridgeRunning = bridgeRunning,
            hasBt = hasBt,
            hasLoc = hasLoc,
            hasBgLoc = hasBgLoc,
            hasNoti = hasNoti,
        )

        HealthEntryCard(onOpenHealth = onOpenHealth, onOpenSamsungHealth = { activity.openHealthApp() })
    }
}

@Composable
private fun BrandHeader() {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
    ) {
        Box(
            Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(
                    Brush.linearGradient(
                        listOf(HubPalette.IndigoSoft, HubPalette.IndigoDeep),
                    ),
                ),
            contentAlignment = Alignment.Center,
        ) {
            Text("腕", color = HubPalette.OnIndigo, fontWeight = FontWeight.Bold, fontSize = 19.sp)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text("小腕中枢", fontSize = 22.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.2.sp)
            Spacer(Modifier.height(2.dp))
            Text(
                "手表桥接 · 三星健康 · 远程 DSH",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun dshStatusLabel(status: DshStatus): String = when (status) {
    DshStatus.CONNECTED -> "已连接"
    DshStatus.CONNECTING -> "正在连接…"
    DshStatus.RECONNECTING -> "重连中…"
    DshStatus.ERROR -> "连接失败"
    DshStatus.DISCONNECTED -> "未连接"
}

private fun dshStatusColor(status: DshStatus): Color = when (status) {
    DshStatus.CONNECTED -> HubPalette.Green
    DshStatus.CONNECTING, DshStatus.RECONNECTING -> HubPalette.Amber
    DshStatus.ERROR -> HubPalette.Red
    DshStatus.DISCONNECTED -> HubPalette.TextFaint
}

/** Drops the scheme and trailing slash so the row reads "后端 · 主机:端口". */
private fun endpointSummary(endpoint: String): String {
    val raw = endpoint.trim()
        .removePrefix("https://")
        .removePrefix("http://")
        .removePrefix("wss://")
        .removePrefix("ws://")
        .trimEnd('/')
    return if (raw.length > 32) raw.take(30) + "…" else raw
}

@Composable
private fun DshStatusCard(dsh: DshState, onOpenDsh: () -> Unit) {
    val statusLabel = dshStatusLabel(dsh.status)
    val statusColor = dshStatusColor(dsh.status)
    // Show the state exactly once: green dot + "已连接" + backend / endpoint.
    // DshClient.detail often repeats "已连接", so it is only used as a fallback
    // for non-connected states where it carries the real error/progress text.
    val summary = if (dsh.status == DshStatus.CONNECTED) {
        listOf(dsh.backend, endpointSummary(dsh.endpoint))
            .filter { it.isNotBlank() }
            .joinToString(" · ")
    } else {
        dsh.detail.takeIf { it.isNotBlank() && it != statusLabel } ?: endpointSummary(dsh.endpoint)
    }

    HubCard(
        title = "远程 DSH",
        subtitle = "DeepSeek Harness 网关",
        icon = Icons.Rounded.Chat,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            HubStatusDot(statusColor)
            Spacer(Modifier.width(8.dp))
            Text(statusLabel, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            if (summary.isNotBlank()) {
                Spacer(Modifier.width(8.dp))
                Text(
                    summary,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MetricTile("会话", dsh.mergedSessions().size.toString(), Modifier.weight(1f))
            MetricTile("待审批", dsh.approvals.size.toString(), Modifier.weight(1f))
            MetricTile("模型", dsh.models.sumOf { it.models.size }.toString(), Modifier.weight(1f))
        }

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
                onClick = onOpenDsh,
                modifier = Modifier.weight(1f).height(HubButtonHeight),
                shape = HubButtonShape,
                contentPadding = PaddingValues(horizontal = 12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
            ) {
                Text("管理 DSH", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
            OutlinedButton(
                onClick = { DshClient.connect() },
                modifier = Modifier.weight(1f).height(HubButtonHeight),
                shape = HubButtonShape,
                contentPadding = PaddingValues(horizontal = 12.dp),
                border = hubOutlinedBorder(),
                colors = outlinedColors(),
            ) {
                Text(
                    if (dsh.status == DshStatus.CONNECTED) "重连" else "连接",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
    }
}

@Composable
private fun MetricTile(label: String, value: String, modifier: Modifier = Modifier) {
    Surface(
        shape = HubTileShape,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)),
        modifier = modifier,
    ) {
        Column(
            Modifier.padding(vertical = 12.dp, horizontal = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                value,
                fontSize = 22.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                label,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun PermPill(name: String, ok: Boolean) {
    val tint = if (ok) HubPalette.Green else HubPalette.TextMuted
    Surface(
        shape = HubPillShape,
        color = if (ok) HubPalette.Green.copy(alpha = 0.13f) else HubPalette.SurfaceVariant.copy(alpha = 0.9f),
        border = BorderStroke(
            1.dp,
            if (ok) HubPalette.Green.copy(alpha = 0.28f) else HubPalette.Outline.copy(alpha = 0.55f),
        ),
    ) {
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(6.dp).clip(CircleShape).background(tint))
            Spacer(Modifier.width(6.dp))
            Text(name, fontSize = 11.sp, fontWeight = FontWeight.Medium, color = tint, maxLines = 1)
        }
    }
}

@Composable
private fun BridgeCard(
    activity: MainActivity,
    bridgeRunning: Boolean,
    hasBt: Boolean,
    hasLoc: Boolean,
    hasBgLoc: Boolean,
    hasNoti: Boolean,
) {
    HubCard(
        title = "手表桥接",
        subtitle = "按手表请求响应，无常驻监听；手表不连时不耗电",
        icon = Icons.Rounded.Watch,
        iconTint = MaterialTheme.colorScheme.secondary,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Box(
                Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(
                        if (bridgeRunning) HubPalette.Green.copy(alpha = 0.13f)
                        else MaterialTheme.colorScheme.surfaceVariant,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Rounded.Watch,
                    null,
                    Modifier.size(20.dp),
                    tint = if (bridgeRunning) HubPalette.Green else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    if (bridgeRunning) "手机桥服务运行中" else "手机桥服务未启动",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    "定位流 · 睡眠/健康按需读取 · 蓝牙 RFCOMM",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(8.dp))
            SoftPill(
                if (bridgeRunning) "运行中" else "未启动",
                if (bridgeRunning) HubPalette.Green else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PermPill("蓝牙", hasBt)
            PermPill("定位", hasLoc)
            PermPill("后台定位", hasBgLoc)
            PermPill("通知", hasNoti)
        }

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (bridgeRunning) {
                OutlinedButton(
                    onClick = { activity.stopBridge() },
                    modifier = Modifier.weight(1f).height(HubButtonHeight),
                    shape = HubButtonShape,
                    contentPadding = PaddingValues(horizontal = 12.dp),
                    border = hubOutlinedBorder(),
                    colors = outlinedColors(),
                ) {
                    Text("停止桥接", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                }
            } else {
                FilledTonalButton(
                    onClick = { activity.startBridge() },
                    modifier = Modifier.weight(1f).height(HubButtonHeight),
                    shape = HubButtonShape,
                    contentPadding = PaddingValues(horizontal = 12.dp),
                    colors = tonalColors(),
                ) {
                    Text("启动桥接", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                }
            }
            OutlinedButton(
                onClick = { activity.requestBasePermissions() },
                modifier = Modifier.weight(1f).height(HubButtonHeight),
                shape = HubButtonShape,
                contentPadding = PaddingValues(horizontal = 12.dp),
                border = hubOutlinedBorder(),
                colors = outlinedColors(),
            ) {
                Text("补齐权限", fontSize = 14.sp, fontWeight = FontWeight.Medium)
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))

        // Low-emphasis settings entry with a chevron instead of a heavy button.
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .clickable { activity.openAppSettings() }
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    "应用设置",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    "始终允许定位 · 电池不限制",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(
                Icons.Rounded.ChevronRight,
                null,
                Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun HealthEntryCard(onOpenHealth: () -> Unit, onOpenSamsungHealth: () -> Unit) {
    HubCard(
        title = "三星健康",
        subtitle = "睡眠、步数、心率经手机三星健康读取",
        icon = Icons.Rounded.Favorite,
        iconTint = MaterialTheme.colorScheme.tertiary,
    ) {
        Text(
            "健康数据在「健康」页查看和刷新；睡眠与摘要按手表请求经蓝牙发送，不常驻监听。",
            fontSize = 12.sp,
            lineHeight = 17.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            FilledTonalButton(
                onClick = onOpenHealth,
                modifier = Modifier.weight(1f).height(HubButtonHeight),
                shape = HubButtonShape,
                contentPadding = PaddingValues(horizontal = 12.dp),
                colors = tonalColors(),
            ) {
                Text("打开健康", fontSize = 14.sp, fontWeight = FontWeight.Medium)
            }
            OutlinedButton(
                onClick = onOpenSamsungHealth,
                modifier = Modifier.weight(1f).height(HubButtonHeight),
                shape = HubButtonShape,
                contentPadding = PaddingValues(horizontal = 12.dp),
                border = hubOutlinedBorder(),
                colors = outlinedColors(),
            ) {
                Text("打开三星健康", fontSize = 14.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Settings tab
// ---------------------------------------------------------------------------

@Composable
private fun SettingsScreen(activity: MainActivity) {
    val tick = activity.resumeTick
    val st = DshClient.state
    var endpoint by remember { mutableStateOf(st.endpoint) }
    var token by remember { mutableStateOf(st.token) }
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(top = 12.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Column(Modifier.padding(top = 4.dp, bottom = 2.dp)) {
            Text("设置", fontSize = 22.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.2.sp)
            Spacer(Modifier.height(2.dp))
            Text(
                "连接、权限与后台策略",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        HubCard(title = "DSH 远程连接", icon = Icons.Rounded.Chat) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { endpoint = DshClient.DEFAULT_ENDPOINT },
                        modifier = Modifier.height(36.dp),
                        shape = HubPillShape,
                        contentPadding = PaddingValues(horizontal = 14.dp),
                        border = hubOutlinedBorder(),
                        colors = outlinedColors(),
                    ) { Text("公网 Hub", fontSize = 12.sp) }
                    OutlinedButton(
                        onClick = { endpoint = DshClient.LAN_ENDPOINT },
                        modifier = Modifier.height(36.dp),
                        shape = HubPillShape,
                        contentPadding = PaddingValues(horizontal = 14.dp),
                        border = hubOutlinedBorder(),
                        colors = outlinedColors(),
                    ) { Text("局域网", fontSize = 12.sp) }
                }
                OutlinedTextField(
                    value = endpoint,
                    onValueChange = { endpoint = it },
                    label = { Text("网关地址") },
                    singleLine = true,
                    shape = HubButtonShape,
                    textStyle = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = token,
                    onValueChange = { token = it },
                    label = { Text("Bearer 令牌（私有存储）") },
                    singleLine = true,
                    shape = HubButtonShape,
                    textStyle = MaterialTheme.typography.bodyMedium,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = { DshClient.connect(endpoint, token) },
                        modifier = Modifier.weight(1f).height(HubButtonHeight),
                        shape = HubButtonShape,
                        contentPadding = PaddingValues(horizontal = 12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                    ) { Text("保存并连接", fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
                    OutlinedButton(
                        onClick = { DshClient.disconnect() },
                        modifier = Modifier.weight(1f).height(HubButtonHeight),
                        shape = HubButtonShape,
                        contentPadding = PaddingValues(horizontal = 12.dp),
                        border = hubOutlinedBorder(),
                        colors = outlinedColors(),
                    ) { Text("断开", fontSize = 14.sp, fontWeight = FontWeight.Medium) }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    HubStatusDot(dshStatusColor(st.status))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (st.status == DshStatus.CONNECTED) "已连接 · ${endpointSummary(st.endpoint)}"
                        else st.detail.ifBlank { "未连接" },
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        HubCard(title = "权限与后台", icon = Icons.Rounded.Notifications) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                PermPill("蓝牙", remember(tick) { activity.hasBtPermission() })
                PermPill("定位", remember(tick) { activity.hasFineLocation() })
                PermPill("后台定位", remember(tick) { activity.hasBackgroundLocation() })
                PermPill("通知", remember(tick) { activity.hasNotificationPermission() })
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(
                    onClick = { activity.requestBasePermissions() },
                    modifier = Modifier.fillMaxWidth().height(HubButtonHeight),
                    shape = HubButtonShape,
                    contentPadding = PaddingValues(horizontal = 12.dp),
                    colors = tonalColors(),
                ) { Text("授予蓝牙 / 定位 / 通知", fontSize = 14.sp, fontWeight = FontWeight.Medium) }
                OutlinedButton(
                    onClick = { activity.openAppSettings() },
                    modifier = Modifier.fillMaxWidth().height(HubButtonHeight),
                    shape = HubButtonShape,
                    contentPadding = PaddingValues(horizontal = 12.dp),
                    border = hubOutlinedBorder(),
                    colors = outlinedColors(),
                ) { Text("应用设置：始终允许定位 · 电池不限制", fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                OutlinedButton(
                    onClick = { activity.openBatterySettings() },
                    modifier = Modifier.fillMaxWidth().height(HubButtonHeight),
                    shape = HubButtonShape,
                    contentPadding = PaddingValues(horizontal = 12.dp),
                    border = hubOutlinedBorder(),
                    colors = outlinedColors(),
                ) { Text("电池优化白名单", fontSize = 14.sp) }
                OutlinedButton(
                    onClick = { activity.openNotificationSettings() },
                    modifier = Modifier.fillMaxWidth().height(HubButtonHeight),
                    shape = HubButtonShape,
                    contentPadding = PaddingValues(horizontal = 12.dp),
                    border = hubOutlinedBorder(),
                    colors = outlinedColors(),
                ) { Text("通知设置", fontSize = 14.sp) }
            }
        }

        HubCard(title = "三星健康读取", icon = Icons.Rounded.Favorite, iconTint = MaterialTheme.colorScheme.tertiary) {
            Text(
                "睡眠、步数、心率等由 Samsung Health Data SDK 读取。请先在三星健康 App → 关于/版本号连点开启「数据读取开发者模式」，再回到本应用的健康页点授权。",
                fontSize = 12.sp,
                lineHeight = 18.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(
                onClick = { activity.openHealthApp() },
                modifier = Modifier.fillMaxWidth().height(HubButtonHeight),
                shape = HubButtonShape,
                contentPadding = PaddingValues(horizontal = 12.dp),
                border = hubOutlinedBorder(),
                colors = outlinedColors(),
            ) { Text("打开三星健康", fontSize = 14.sp) }
        }

        HubCard(title = "关于", icon = Icons.Rounded.Watch) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("小腕中枢 2.0.0", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("• 手表桥：手表需要时经蓝牙获取手机定位/睡眠，无常驻手表监听", fontSize = 12.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("• 远程 DSH：通过公共 Hub 或局域网网关连接 DeepSeek Harness，支持会话、聊天、审批、模型与通知", fontSize = 12.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("• 三星健康：手机侧读取睡眠等多维数据，供手表语音查询与健康提醒", fontSize = 12.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("• 令牌仅保存在本机私有存储，不写入日志；网关默认走 TLS 指纹校验（公网 Hub）。", fontSize = 12.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.height(4.dp))
    }
}

fun MainActivity.openHealthApp() {
    val launch = packageManager.getLaunchIntentForPackage("com.sec.android.app.shealth")
    runCatching {
        if (launch != null) startActivity(launch)
        else openAppSettings()
    }
}
