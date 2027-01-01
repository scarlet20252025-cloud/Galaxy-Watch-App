package com.scarlet.watchagent.link

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * DSH Go style chat chrome: capsule top bar, clean markdown replies, message action
 * bar, "本轮过程" / attachment / "本对话" bottom sheets and the floating composer pill.
 *
 * This file is UI-only: every state change is delegated through callbacks so the chat
 * screen (DshScreens.kt) stays the single owner of DshClient calls.
 */

// A few semantic accents (attachment tiles, online dot, mode dot). Everything else
// comes from MaterialTheme.colorScheme so the theme stays owned by HubUi.kt.
private val DshOnlineGreen = Color(0xFF4ADE80)
private val DshTileBlue = Color(0xFF60A5FA)
private val DshTileViolet = Color(0xFFA78BFA)
private val DshTileAmber = Color(0xFFF59E0B)
private val DshTileGreen = Color(0xFF34D399)

// ---------------------------------------------------------------------------
// Top bar
// ---------------------------------------------------------------------------

@Composable
internal fun DshChatTopBar(
    title: String,
    workspace: String,
    working: Boolean,
    online: Boolean,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    onNewSession: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(top = 8.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        DshCircleIcon(
            icon = Icons.AutoMirrored.Rounded.ArrowBack,
            description = "返回会话列表",
            onClick = onBack,
            enabled = true,
            background = scheme.surface,
            iconTint = scheme.onSurface,
            size = 42.dp,
            borderColor = scheme.outline.copy(alpha = 0.5f),
        )
        // Center capsule: title + "本机 · workspace" and opens the "本对话" sheet.
        Box(
            Modifier.weight(1f).clip(RoundedCornerShape(26.dp)).background(scheme.surface)
                .border(1.dp, scheme.outline.copy(alpha = 0.5f), RoundedCornerShape(26.dp))
                .clickable(onClick = onOpenSettings),
        ) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        title.ifBlank { "未命名会话" },
                        fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = scheme.onSurface,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                    )
                    if (working) {
                        Spacer(Modifier.width(6.dp))
                        CircularProgressIndicator(Modifier.size(11.dp), strokeWidth = 1.6.dp, color = scheme.primary)
                    }
                }
                Spacer(Modifier.height(2.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(6.dp)
                            .background(if (online) DshOnlineGreen else scheme.outline, CircleShape),
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        "本机 · ${workspace.ifBlank { "未指定工作区" }}",
                        fontSize = 11.sp, color = scheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        DshCircleIcon(
            icon = Icons.Rounded.Edit,
            description = "新建会话",
            onClick = onNewSession,
            enabled = true,
            background = scheme.surface,
            iconTint = scheme.onSurface,
            size = 42.dp,
            borderColor = scheme.outline.copy(alpha = 0.5f),
        )
    }
}

// ---------------------------------------------------------------------------
// Markdown (lightweight, selectable, no external parser)
// ---------------------------------------------------------------------------

private sealed interface DshMdBlock {
    data class Heading(val level: Int, val text: String) : DshMdBlock
    data class Bullet(val text: String) : DshMdBlock
    data class Ordered(val number: String, val text: String) : DshMdBlock
    data class Quote(val text: String) : DshMdBlock
    data class Code(val language: String, val code: String) : DshMdBlock
    data class Paragraph(val text: String) : DshMdBlock
    object Rule : DshMdBlock
}

private val DshMdHeading = Regex("^(#{1,6})\\s+(.+)$")
private val DshMdBullet = Regex("^([-*+•])\\s+(.+)$")
private val DshMdOrdered = Regex("^(\\d{1,3})[.)]\\s+(.+)$")

private fun parseDshMarkdown(raw: String): List<DshMdBlock> {
    val blocks = ArrayList<DshMdBlock>()
    val paragraph = StringBuilder()
    val code = StringBuilder()
    var inCode = false
    var codeLang = ""

    fun flushParagraph() {
        if (paragraph.isNotEmpty()) {
            blocks.add(DshMdBlock.Paragraph(paragraph.toString().trimEnd()))
            paragraph.setLength(0)
        }
    }

    val lines = raw.replace("\r\n", "\n").replace('\r', '\n').split('\n')
    for (line in lines) {
        if (inCode) {
            if (line.trim().startsWith("```")) {
                blocks.add(DshMdBlock.Code(codeLang, code.toString().trimEnd('\n')))
                code.setLength(0)
                codeLang = ""
                inCode = false
            } else {
                code.append(line).append('\n')
            }
            continue
        }
        val trimmed = line.trim()
        if (trimmed.isEmpty()) {
            flushParagraph()
            continue
        }
        if (trimmed.startsWith("```")) {
            flushParagraph()
            inCode = true
            codeLang = trimmed.removePrefix("```").trim()
            continue
        }
        if (trimmed == "---" || trimmed == "***" || trimmed == "___") {
            flushParagraph()
            blocks.add(DshMdBlock.Rule)
            continue
        }
        val heading = DshMdHeading.matchEntire(trimmed)
        if (heading != null) {
            flushParagraph()
            blocks.add(DshMdBlock.Heading(heading.groupValues[1].length, heading.groupValues[2].trim()))
            continue
        }
        if (trimmed.startsWith(">")) {
            flushParagraph()
            blocks.add(DshMdBlock.Quote(trimmed.removePrefix(">").trimStart()))
            continue
        }
        val bullet = DshMdBullet.matchEntire(trimmed)
        if (bullet != null) {
            flushParagraph()
            blocks.add(DshMdBlock.Bullet(bullet.groupValues[2].trim()))
            continue
        }
        val ordered = DshMdOrdered.matchEntire(trimmed)
        if (ordered != null) {
            flushParagraph()
            blocks.add(DshMdBlock.Ordered(ordered.groupValues[1], ordered.groupValues[2].trim()))
            continue
        }
        if (trimmed.startsWith("|") && trimmed.endsWith("|")) {
            // Tables are not rendered as grids; keep the raw text readable without pipes.
            val cells = trimmed.trim('|').split('|').map { it.trim() }
            if (cells.all { it.matches(Regex("^:?-{2,}:?$")) }) continue
            if (paragraph.isNotEmpty()) paragraph.append('\n')
            paragraph.append(cells.joinToString("   "))
            continue
        }
        if (paragraph.isNotEmpty()) paragraph.append('\n')
        paragraph.append(line.trimEnd())
    }
    if (inCode) blocks.add(DshMdBlock.Code(codeLang, code.toString().trimEnd('\n')))
    flushParagraph()
    return blocks
}

private fun buildInlineDshMarkdown(
    text: String,
    codeBg: Color,
    codeFg: Color,
    linkColor: Color,
): AnnotatedString {
    val out = AnnotatedString.Builder()

    fun appendPlain(s: String, bold: Boolean, code: Boolean, link: Boolean) {
        if (s.isEmpty()) return
        if (!bold && !code && !link) {
            out.append(s)
            return
        }
        out.pushStyle(
            SpanStyle(
                fontWeight = if (bold) FontWeight.SemiBold else null,
                fontFamily = if (code) FontFamily.Monospace else null,
                fontSize = if (code) 13.5.sp else TextUnit.Unspecified,
                background = if (code) codeBg else Color.Unspecified,
                color = when {
                    code -> codeFg
                    link -> linkColor
                    else -> Color.Unspecified
                },
                textDecoration = if (link) TextDecoration.Underline else null,
            ),
        )
        out.append(s)
        out.pop()
    }

    fun appendMarked(s: String, bold: Boolean, code: Boolean, link: Boolean) {
        var i = 0
        val plain = StringBuilder()
        fun flush() {
            if (plain.isNotEmpty()) {
                appendPlain(plain.toString(), bold, code, link)
                plain.setLength(0)
            }
        }
        while (i < s.length) {
            if (s[i] == '`' && !code) {
                val end = s.indexOf('`', i + 1)
                if (end > i + 1) {
                    flush()
                    appendPlain(s.substring(i + 1, end), bold, true, link)
                    i = end + 1
                    continue
                }
            }
            if (!code && (s.startsWith("**", i) || s.startsWith("__", i))) {
                val marker = s.substring(i, i + 2)
                val end = s.indexOf(marker, i + 2)
                if (end > i + 2) {
                    flush()
                    appendMarked(s.substring(i + 2, end), true, code, link)
                    i = end + 2
                    continue
                }
            }
            if (s[i] == '[' && !code) {
                val close = s.indexOf(']', i + 1)
                if (close > i + 1 && close + 1 < s.length && s[close + 1] == '(') {
                    val closeParen = s.indexOf(')', close + 2)
                    if (closeParen > close + 1) {
                        flush()
                        appendMarked(s.substring(i + 1, close), bold, code, true)
                        i = closeParen + 1
                        continue
                    }
                }
            }
            if (s.startsWith("![", i) && !code) {
                val close = s.indexOf("](", i + 2)
                if (close > i + 2) {
                    val closeParen = s.indexOf(')', close + 2)
                    if (closeParen > close + 1) {
                        flush()
                        appendMarked(s.substring(i + 2, close), bold, code, true)
                        i = closeParen + 1
                        continue
                    }
                }
            }
            plain.append(s[i])
            i++
        }
        flush()
    }

    appendMarked(text, false, false, false)
    return out.toAnnotatedString()
}

/** Lightweight Markdown: headings, bullets / ordered lists, bold, inline code, fenced code, quotes, links. */
@Composable
internal fun DshMarkdown(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onSurface,
) {
    val scheme = MaterialTheme.colorScheme
    val blocks = remember(text) { parseDshMarkdown(text) }
    val codeBg = scheme.surfaceVariant.copy(alpha = 0.65f)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (block in blocks) {
            when (block) {
                is DshMdBlock.Heading -> Text(
                    text = buildInlineDshMarkdown(block.text, codeBg, color, scheme.primary),
                    fontSize = when {
                        block.level <= 1 -> 17.sp
                        block.level == 2 -> 16.sp
                        else -> 15.sp
                    },
                    lineHeight = if (block.level <= 2) 24.sp else 23.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = color,
                )
                is DshMdBlock.Bullet -> Row(Modifier.fillMaxWidth()) {
                    Text("•", fontSize = 15.sp, lineHeight = 24.sp, color = scheme.onSurfaceVariant,
                        modifier = Modifier.width(18.dp))
                    Text(
                        text = buildInlineDshMarkdown(block.text, codeBg, color, scheme.primary),
                        fontSize = 15.sp, lineHeight = 24.sp, color = color, modifier = Modifier.weight(1f),
                    )
                }
                is DshMdBlock.Ordered -> Row(Modifier.fillMaxWidth()) {
                    Text("${block.number}.", fontSize = 14.sp, lineHeight = 24.sp,
                        color = scheme.onSurfaceVariant, modifier = Modifier.width(24.dp))
                    Text(
                        text = buildInlineDshMarkdown(block.text, codeBg, color, scheme.primary),
                        fontSize = 15.sp, lineHeight = 24.sp, color = color, modifier = Modifier.weight(1f),
                    )
                }
                is DshMdBlock.Quote -> Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                    Box(
                        Modifier.width(3.dp).fillMaxHeight()
                            .background(scheme.outline.copy(alpha = 0.6f), RoundedCornerShape(50)),
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = buildInlineDshMarkdown(block.text, codeBg, color, scheme.primary),
                        fontSize = 14.5.sp, lineHeight = 22.sp, color = scheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                }
                is DshMdBlock.Code -> Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = scheme.surfaceVariant.copy(alpha = 0.5f),
                    border = BorderStroke(1.dp, scheme.outline.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                        if (block.language.isNotBlank()) {
                            Text(block.language, fontSize = 10.5.sp, fontWeight = FontWeight.Medium,
                                color = scheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 6.dp))
                        }
                        Text(
                            block.code.ifBlank { " " },
                            fontSize = 13.sp, lineHeight = 19.sp, fontFamily = FontFamily.Monospace,
                            color = color,
                        )
                    }
                }
                is DshMdBlock.Paragraph -> Text(
                    text = buildInlineDshMarkdown(block.text, codeBg, color, scheme.primary),
                    fontSize = 15.sp, lineHeight = 24.sp, color = color,
                )
                DshMdBlock.Rule -> HorizontalDivider(color = scheme.outline.copy(alpha = 0.4f))
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Message row + action bar
// ---------------------------------------------------------------------------

@Composable
internal fun DshMessageItem(m: DshMessage, onOpenProcess: (DshMessage) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val hasMeta = m.thinking.isNotBlank() || m.tools.isNotEmpty()
    if (m.text.isBlank() && !hasMeta) return

    when {
        m.isUser -> Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopEnd) {
                Surface(
                    shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp, bottomStart = 22.dp, bottomEnd = 8.dp),
                    color = scheme.primaryContainer,
                    border = BorderStroke(1.dp, scheme.primary.copy(alpha = 0.28f)),
                    modifier = Modifier.widthIn(max = 300.dp),
                ) {
                    SelectionContainer {
                        Text(
                            m.text,
                            fontSize = 15.sp, lineHeight = 22.sp, color = scheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        )
                    }
                }
            }
            if (m.time.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(m.time, fontSize = 11.sp, color = scheme.onSurfaceVariant.copy(alpha = 0.7f),
                    modifier = Modifier.padding(end = 4.dp))
            }
        }

        m.isSystem -> Column(Modifier.fillMaxWidth()) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = scheme.surfaceVariant.copy(alpha = 0.35f),
                border = BorderStroke(1.dp, scheme.outline.copy(alpha = 0.22f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(Modifier.padding(horizontal = 12.dp, vertical = 9.dp), verticalAlignment = Alignment.Top) {
                    Icon(Icons.Rounded.Info, null, Modifier.padding(top = 2.dp).size(13.dp),
                        tint = scheme.onSurfaceVariant.copy(alpha = 0.7f))
                    Spacer(Modifier.width(8.dp))
                    SelectionContainer(Modifier.weight(1f)) {
                        Text(
                            m.text.ifBlank { "（空消息）" },
                            fontSize = 12.5.sp, lineHeight = 18.sp, color = scheme.onSurfaceVariant,
                        )
                    }
                }
            }
            if (m.time.isNotBlank() || hasMeta) {
                Spacer(Modifier.height(2.dp))
                DshMessageActionRow(m, onOpenProcess)
            }
        }

        else -> Column(Modifier.fillMaxWidth()) {
            if (m.text.isNotBlank()) {
                SelectionContainer { DshMarkdown(m.text) }
                Spacer(Modifier.height(2.dp))
            }
            DshMessageActionRow(m, onOpenProcess)
        }
    }
}

@Composable
private fun DshMessageActionRow(m: DshMessage, onOpenProcess: (DshMessage) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val context = LocalContext.current
    val hasMeta = m.thinking.isNotBlank() || m.tools.isNotEmpty()
    Row(
        Modifier.fillMaxWidth().padding(top = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DshMiniAction(Icons.Rounded.ContentCopy, "复制", enabled = m.text.isNotBlank()) {
            copyDshMessage(context, m.text)
        }
        Spacer(Modifier.width(2.dp))
        DshMiniAction(Icons.Rounded.Share, "分享", enabled = m.text.isNotBlank()) {
            shareDshMessage(context, m.text)
        }
        if (m.time.isNotBlank()) {
            Spacer(Modifier.width(6.dp))
            Text(m.time, fontSize = 11.sp, color = scheme.onSurfaceVariant.copy(alpha = 0.75f), maxLines = 1)
        }
        Spacer(Modifier.weight(1f))
        if (hasMeta) {
            val steps = m.tools.size
            val label = when {
                steps > 0 && m.thinking.isNotBlank() -> "思考 · $steps 步 >"
                steps > 0 -> "$steps 步 >"
                else -> "思考过程 >"
            }
            Box(
                Modifier.clip(RoundedCornerShape(50))
                    .background(scheme.surfaceVariant.copy(alpha = 0.42f))
                    .border(1.dp, scheme.outline.copy(alpha = 0.28f), RoundedCornerShape(50))
                    .clickable { onOpenProcess(m) }
                    .padding(horizontal = 10.dp, vertical = 5.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Lightbulb, null, Modifier.size(12.dp),
                        tint = scheme.onSurfaceVariant.copy(alpha = 0.85f))
                    Spacer(Modifier.width(4.dp))
                    Text(label, fontSize = 11.5.sp, fontWeight = FontWeight.Medium,
                        color = scheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun DshMiniAction(icon: ImageVector, description: String, enabled: Boolean = true, onClick: () -> Unit) {
    val tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (enabled) 0.85f else 0.3f)
    Box(
        Modifier.size(32.dp).clip(CircleShape).clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, description, Modifier.size(17.dp), tint = tint)
    }
}

private fun copyDshMessage(context: Context, raw: String) {
    val text = raw.trim()
    if (text.isEmpty()) return
    runCatching {
        val cm = context.getSystemService(ClipboardManager::class.java)
        cm?.setPrimaryClip(ClipData.newPlainText("DSH 消息", text))
    }.onSuccess {
        // Android 13+ shows its own copy confirmation; older devices get a toast.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            Toast.makeText(context, "已复制", Toast.LENGTH_SHORT).show()
        }
    }.onFailure {
        Toast.makeText(context, "复制失败", Toast.LENGTH_SHORT).show()
    }
}

private fun shareDshMessage(context: Context, raw: String) {
    val text = raw.trim()
    if (text.isEmpty()) return
    runCatching {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        val chooser = Intent.createChooser(send, "分享消息")
        if (context !is Activity) chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(chooser)
    }.onFailure {
        Toast.makeText(context, "没有可用于分享的应用", Toast.LENGTH_SHORT).show()
    }
}

// ---------------------------------------------------------------------------
// "本轮过程" sheet
// ---------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DshProcessSheet(message: DshMessage, onDismiss: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = scheme.surface,
        contentColor = scheme.onSurface,
        dragHandle = { BottomSheetDefaults.DragHandle(color = scheme.outline.copy(alpha = 0.7f)) },
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp).padding(top = 4.dp, bottom = 24.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = scheme.primary.copy(alpha = 0.14f),
                    modifier = Modifier.size(40.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.Lightbulb, null, Modifier.size(20.dp), tint = scheme.primary)
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("本轮过程", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = scheme.onSurface)
                    val meta = buildList {
                        if (message.time.isNotBlank()) add(message.time)
                        if (message.seq > 0) add("seq ${message.seq}")
                        if (message.tools.isNotEmpty()) add("${message.tools.size} 个工具步骤")
                    }.joinToString(" · ")
                    if (meta.isNotBlank()) {
                        Text(meta, fontSize = 11.5.sp, color = scheme.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                Box(
                    Modifier.size(32.dp).clip(CircleShape)
                        .background(scheme.surfaceVariant.copy(alpha = 0.6f))
                        .clickable(onClick = onDismiss),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Close, "关闭", Modifier.size(17.dp), tint = scheme.onSurfaceVariant)
                }
            }
            Spacer(Modifier.height(16.dp))

            if (message.thinking.isNotBlank()) {
                DshSectionLabel("思考摘要")
                Spacer(Modifier.height(8.dp))
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = scheme.surfaceVariant.copy(alpha = 0.42f),
                    border = BorderStroke(1.dp, scheme.outline.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    val thought = message.thinking.trim()
                    val clipped = if (thought.length > 6000) {
                        thought.take(6000) + "\n…（已截断，仅显示前 6000 字）"
                    } else thought
                    SelectionContainer {
                        Text(
                            clipped, fontSize = 14.sp, lineHeight = 21.sp,
                            color = scheme.onSurfaceVariant, modifier = Modifier.padding(14.dp),
                        )
                    }
                }
                Spacer(Modifier.height(14.dp))
            }

            if (message.tools.isNotEmpty()) {
                DshSectionLabel("工具步骤")
                Spacer(Modifier.height(8.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    message.tools.forEachIndexed { index, tool ->
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = scheme.surfaceVariant.copy(alpha = 0.42f),
                            border = BorderStroke(1.dp, scheme.outline.copy(alpha = 0.35f)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                Modifier.padding(horizontal = 12.dp, vertical = 11.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = scheme.primary.copy(alpha = 0.14f),
                                    modifier = Modifier.size(30.dp),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text("${index + 1}", fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold, color = scheme.primary)
                                    }
                                }
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        tool.ifBlank { "工具" },
                                        fontSize = 14.sp, fontWeight = FontWeight.Medium,
                                        color = scheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                    )
                                    val stepMeta = buildList {
                                        add("步骤 ${index + 1}")
                                        if (message.seq > 0) add("seq ${message.seq}")
                                    }.joinToString(" · ")
                                    Text(stepMeta, fontSize = 11.sp, color = scheme.onSurfaceVariant)
                                }
                                if (message.time.isNotBlank()) {
                                    Spacer(Modifier.width(8.dp))
                                    Text(message.time, fontSize = 11.5.sp, color = scheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    "仅展示网关消息记录里的真实字段（工具名、消息时间、seq）；未提供每步耗时与 Token 用量时不做估算。",
                    fontSize = 11.sp, lineHeight = 16.sp,
                    color = scheme.onSurfaceVariant.copy(alpha = 0.8f),
                )
                Spacer(Modifier.height(14.dp))
            }

            if (message.text.isNotBlank()) {
                DshSectionLabel("回复")
                Spacer(Modifier.height(8.dp))
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = scheme.surfaceVariant.copy(alpha = 0.32f),
                    border = BorderStroke(1.dp, scheme.outline.copy(alpha = 0.25f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.Info, null, Modifier.size(14.dp),
                            tint = scheme.onSurfaceVariant.copy(alpha = 0.8f))
                        Spacer(Modifier.width(8.dp))
                        Text("已生成本轮回复 · ${message.text.length} 字", fontSize = 12.sp,
                            color = scheme.onSurfaceVariant)
                    }
                }
            }
            if (message.thinking.isBlank() && message.tools.isEmpty() && message.text.isBlank()) {
                Text("这条消息没有可展示的过程记录。", fontSize = 13.sp, color = scheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun DshSectionLabel(text: String) {
    Text(text, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

// ---------------------------------------------------------------------------
// Attachment sheet (DSH Go style colored tiles)
// ---------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DshAttachSheet(
    busy: Boolean,
    modelLabel: String,
    steerMode: Boolean,
    workspace: String,
    onDismiss: () -> Unit,
    onGallery: () -> Unit,
    onCamera: () -> Unit,
    onFile: () -> Unit,
    onVoice: () -> Unit,
    onOpenModel: () -> Unit,
    onToggleMode: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = scheme.surface,
        contentColor = scheme.onSurface,
        dragHandle = { BottomSheetDefaults.DragHandle(color = scheme.outline.copy(alpha = 0.7f)) },
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp).padding(top = 4.dp, bottom = 24.dp),
        ) {
            Text("添加到对话", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = scheme.onSurface)
            Spacer(Modifier.height(3.dp))
            Text("上传到当前会话工作区 · 图片自动压缩", fontSize = 12.sp, color = scheme.onSurfaceVariant)
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                DshAttachTile("相册", Icons.Rounded.PhotoLibrary, DshTileBlue, Modifier.weight(1f), enabled = !busy, onClick = onGallery)
                DshAttachTile("拍照", Icons.Rounded.PhotoCamera, DshTileViolet, Modifier.weight(1f), enabled = !busy, onClick = onCamera)
                DshAttachTile("文件", Icons.Rounded.Folder, DshTileAmber, Modifier.weight(1f), enabled = !busy, onClick = onFile)
                DshAttachTile("语音", Icons.Rounded.Mic, DshTileGreen, Modifier.weight(1f), enabled = !busy, onClick = onVoice)
            }
            if (busy) {
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 2.dp, color = scheme.primary)
                    Spacer(Modifier.width(8.dp))
                    Text("已有附件正在处理，完成前不可继续添加", fontSize = 11.5.sp, color = scheme.onSurfaceVariant)
                }
            }
            Spacer(Modifier.height(22.dp))
            Text("本对话", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = scheme.onSurfaceVariant)
            Spacer(Modifier.height(8.dp))
            DshSheetCard {
                DshSettingRow("模型与思考", modelLabel, onClick = onOpenModel)
                HorizontalDivider(Modifier.padding(vertical = 2.dp), color = scheme.outline.copy(alpha = 0.25f))
                DshSettingRow(
                    title = "发送方式",
                    value = if (steerMode) "插入" else "排队",
                    subtitle = if (steerMode) "插入当前运行（steer）· 点击切换" else "等当前回合结束（queue）· 点击切换",
                    onClick = onToggleMode,
                )
            }
            Spacer(Modifier.height(10.dp))
            Text(
                "当前工作区：${workspace.ifBlank { "未指定工作区" }}",
                fontSize = 11.sp, color = scheme.onSurfaceVariant.copy(alpha = 0.85f),
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun DshAttachTile(
    label: String,
    icon: ImageVector,
    accent: Color,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(1f)
                .clip(RoundedCornerShape(18.dp))
                .background(accent.copy(alpha = if (enabled) 0.2f else 0.08f))
                .border(
                    1.dp,
                    accent.copy(alpha = if (enabled) 0.36f else 0.16f),
                    RoundedCornerShape(18.dp),
                )
                .clickable(enabled = enabled, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, label, Modifier.size(26.dp), tint = accent.copy(alpha = if (enabled) 1f else 0.4f))
        }
        Spacer(Modifier.height(7.dp))
        Text(
            label, fontSize = 12.sp, maxLines = 1,
            color = if (enabled) scheme.onSurface else scheme.onSurfaceVariant.copy(alpha = 0.5f),
        )
    }
}

// ---------------------------------------------------------------------------
// "本对话" settings sheet
// ---------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DshChatSettingsSheet(
    session: DshSession?,
    messageCount: Int,
    approvalCount: Int,
    steerMode: Boolean,
    onDismiss: () -> Unit,
    onOpenModel: () -> Unit,
    onToggleMode: () -> Unit,
    onNewSession: () -> Unit,
    onRename: () -> Unit,
    onCancelRun: () -> Unit,
    onTogglePin: () -> Unit,
    onArchive: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = scheme.surface,
        contentColor = scheme.onSurface,
        dragHandle = { BottomSheetDefaults.DragHandle(color = scheme.outline.copy(alpha = 0.7f)) },
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp).padding(top = 4.dp, bottom = 24.dp),
        ) {
            Text("本对话", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = scheme.onSurface)
            Spacer(Modifier.height(2.dp))
            Text(
                session?.title?.ifBlank { "未命名会话" } ?: "会话",
                fontSize = 12.sp, color = scheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(16.dp))

            // Session info (real fields only)
            DshSheetCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("会话状态", fontSize = 12.5.sp, color = scheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f))
                    StatePill(session?.stateLabel ?: "未知", stateColor(session?.state ?: "idle"))
                }
                Spacer(Modifier.height(10.dp))
                DshInfoRow("工作区", session?.workspace?.ifBlank { "未指定工作区" } ?: "未指定工作区")
                DshInfoRow("模型", session?.model?.ifBlank { "默认模型" } ?: "默认模型")
                DshInfoRow("思考强度", session?.effort?.ifBlank { "默认" } ?: "默认")
                DshInfoRow("消息", "$messageCount 条")
                if (approvalCount > 0) DshInfoRow("待审批", "$approvalCount 条")
            }
            Spacer(Modifier.height(12.dp))

            DshSheetCard {
                DshSettingRow("模型与思考", dshModelLabel(session), onClick = onOpenModel)
                HorizontalDivider(Modifier.padding(vertical = 2.dp), color = scheme.outline.copy(alpha = 0.25f))
                Column(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                    Text("发送方式", fontSize = 14.5.sp, fontWeight = FontWeight.Medium, color = scheme.onSurface)
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DshModeOption(
                            title = "排队", subtitle = "等当前回合结束（queue）",
                            selected = !steerMode, modifier = Modifier.weight(1f),
                        ) { if (steerMode) onToggleMode() }
                        DshModeOption(
                            title = "插入", subtitle = "插入当前运行（steer）",
                            selected = steerMode, modifier = Modifier.weight(1f),
                        ) { if (!steerMode) onToggleMode() }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))

            DshSheetCard {
                DshActionRow(Icons.Rounded.Add, "新建会话", onNewSession)
                HorizontalDivider(color = scheme.outline.copy(alpha = 0.2f))
                DshActionRow(Icons.Rounded.Edit, "重命名会话", onRename)
                HorizontalDivider(color = scheme.outline.copy(alpha = 0.2f))
                DshActionRow(
                    Icons.Rounded.Star,
                    if (session?.pinned == true) "取消置顶" else "置顶会话",
                    onTogglePin,
                )
                HorizontalDivider(color = scheme.outline.copy(alpha = 0.2f))
                DshActionRow(
                    Icons.Rounded.Stop,
                    if (session?.working == true) "停止运行" else "停止（无运行也发送）",
                    onCancelRun,
                )
                HorizontalDivider(color = scheme.outline.copy(alpha = 0.2f))
                DshActionRow(Icons.Rounded.Delete, "归档会话", onArchive)
            }
            Spacer(Modifier.height(10.dp))
            Text(
                "模型、思考强度与发送方式均通过网关会话指令下发。",
                fontSize = 11.sp, lineHeight = 16.sp,
                color = scheme.onSurfaceVariant.copy(alpha = 0.8f),
            )
        }
    }
}

internal fun dshModelLabel(session: DshSession?): String {
    val model = session?.model?.takeIf { it.isNotBlank() } ?: "默认模型"
    val effort = session?.effort.orEmpty()
    return if (effort.isNotBlank()) "$model · $effort" else model
}

@Composable
private fun DshSheetCard(content: @Composable ColumnScope.() -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = scheme.surfaceVariant.copy(alpha = 0.42f),
        border = BorderStroke(1.dp, scheme.outline.copy(alpha = 0.4f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), content = content)
    }
}

@Composable
private fun DshInfoRow(label: String, value: String) {
    val scheme = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.Top) {
        Text(label, fontSize = 12.5.sp, color = scheme.onSurfaceVariant, modifier = Modifier.width(68.dp))
        Text(
            value, fontSize = 13.sp, color = scheme.onSurface, modifier = Modifier.weight(1f),
            maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun DshSettingRow(
    title: String,
    value: String,
    subtitle: String? = null,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, color = scheme.onSurface)
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(subtitle, fontSize = 11.sp, lineHeight = 15.sp, color = scheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.width(8.dp))
        Text(
            value, fontSize = 12.5.sp, color = scheme.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 160.dp),
        )
        Spacer(Modifier.width(2.dp))
        Icon(Icons.Rounded.ChevronRight, null, Modifier.size(18.dp),
            tint = scheme.onSurfaceVariant.copy(alpha = 0.7f))
    }
}

@Composable
private fun DshModeOption(
    title: String,
    subtitle: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier.clip(shape)
            .background(if (selected) scheme.primary.copy(alpha = 0.16f) else scheme.surface.copy(alpha = 0.5f))
            .border(
                1.dp,
                if (selected) scheme.primary.copy(alpha = 0.5f) else scheme.outline.copy(alpha = 0.35f),
                shape,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 9.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(7.dp).background(if (selected) scheme.primary else scheme.outline, CircleShape))
            Spacer(Modifier.width(6.dp))
            Text(title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                color = if (selected) scheme.primary else scheme.onSurface)
        }
        Spacer(Modifier.height(3.dp))
        Text(subtitle, fontSize = 10.5.sp, lineHeight = 15.sp, color = scheme.onSurfaceVariant)
    }
}

@Composable
private fun DshActionRow(icon: ImageVector, title: String, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick)
            .padding(vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(18.dp), tint = scheme.onSurfaceVariant)
        Spacer(Modifier.width(12.dp))
        Text(title, fontSize = 14.sp, color = scheme.onSurface, modifier = Modifier.weight(1f))
        Icon(Icons.Rounded.ChevronRight, null, Modifier.size(17.dp),
            tint = scheme.onSurfaceVariant.copy(alpha = 0.6f))
    }
}

// ---------------------------------------------------------------------------
// Floating composer pill
// ---------------------------------------------------------------------------

@Composable
internal fun DshComposerPill(
    value: String,
    onValueChange: (String) -> Unit,
    busy: Boolean,
    steerMode: Boolean,
    onToggleMode: () -> Unit,
    onAttach: () -> Unit,
    onSend: () -> Unit,
    onVoice: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(30.dp),
        color = scheme.surface,
        border = BorderStroke(1.dp, scheme.outline.copy(alpha = 0.5f)),
        shadowElevation = 6.dp,
        tonalElevation = 0.dp,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(top = 4.dp, bottom = 8.dp),
    ) {
        Row(
            Modifier.padding(horizontal = 6.dp, vertical = 6.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            DshCircleIcon(
                icon = if (busy) null else Icons.Rounded.Add,
                description = if (busy) "正在处理附件" else "添加附件",
                onClick = onAttach,
                enabled = !busy,
                background = scheme.surfaceVariant.copy(alpha = 0.6f),
                iconTint = scheme.onSurfaceVariant,
                size = 40.dp,
                showSpinner = busy,
            )
            Spacer(Modifier.width(4.dp))
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                modifier = Modifier.weight(1f).padding(vertical = 8.dp),
                textStyle = TextStyle(fontSize = 15.sp, lineHeight = 21.sp, color = scheme.onSurface),
                cursorBrush = SolidColor(scheme.primary),
                maxLines = 5,
                decorationBox = { inner ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (value.isEmpty()) {
                            Text(
                                "给小腕中枢发消息…", fontSize = 15.sp,
                                color = scheme.onSurfaceVariant.copy(alpha = 0.7f),
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                        inner()
                    }
                },
            )
            Spacer(Modifier.width(4.dp))
            // Mode chip: queue / steer, kept from the old composer.
            Row(
                Modifier.padding(bottom = 9.dp)
                    .clip(RoundedCornerShape(50))
                    .background(
                        if (steerMode) scheme.tertiary.copy(alpha = 0.16f)
                        else scheme.surfaceVariant.copy(alpha = 0.55f),
                    )
                    .clickable(enabled = !busy, onClick = onToggleMode)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(6.dp).background(
                        if (steerMode) scheme.tertiary else DshTileBlue,
                        CircleShape,
                    ),
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    if (steerMode) "插入" else "排队",
                    fontSize = 10.sp, fontWeight = FontWeight.SemiBold,
                    color = if (steerMode) scheme.tertiary else scheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(6.dp))
            if (value.isNotBlank()) {
                DshCircleIcon(
                    icon = Icons.Rounded.ArrowUpward,
                    description = "发送",
                    onClick = onSend,
                    enabled = !busy && value.isNotBlank(),
                    background = if (busy) scheme.surfaceVariant else scheme.primary,
                    iconTint = if (busy) scheme.onSurfaceVariant.copy(alpha = 0.6f) else scheme.onPrimary,
                    size = 40.dp,
                )
            } else {
                DshCircleIcon(
                    icon = Icons.Rounded.Mic,
                    description = "语音输入",
                    onClick = onVoice,
                    enabled = !busy,
                    background = scheme.surfaceVariant.copy(alpha = 0.6f),
                    iconTint = scheme.onSurfaceVariant,
                    size = 40.dp,
                )
            }
        }
    }
}

@Composable
private fun DshCircleIcon(
    icon: ImageVector?,
    description: String,
    onClick: () -> Unit,
    enabled: Boolean,
    background: Color,
    iconTint: Color,
    size: Dp,
    borderColor: Color? = null,
    showSpinner: Boolean = false,
) {
    val scheme = MaterialTheme.colorScheme
    var base = Modifier.size(size).clip(CircleShape).background(
        if (enabled) background else background.copy(alpha = 0.55f),
    )
    if (borderColor != null) {
        base = base.border(1.dp, borderColor.copy(alpha = if (enabled) borderColor.alpha else 0.25f), CircleShape)
    }
    Box(base.clickable(enabled = enabled, onClick = onClick), contentAlignment = Alignment.Center) {
        if (showSpinner) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = scheme.primary)
        } else if (icon != null) {
            Icon(icon, description, Modifier.size(20.dp), tint = iconTint)
        }
    }
}
