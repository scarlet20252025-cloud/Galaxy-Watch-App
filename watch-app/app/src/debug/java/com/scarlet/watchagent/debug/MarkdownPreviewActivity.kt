package com.scarlet.watchagent.debug

import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.wear.compose.material.Text
import com.scarlet.watchagent.ui.CircularReaderView
import com.scarlet.watchagent.ui.MarkdownFormat

/** Debug-only rendering harness for MarkdownFormat (bubble and full-screen reader). */
class MarkdownPreviewActivity : ComponentActivity() {
    private val sample = """
## 1. 消息同步：发完退出再回来仍有记录

查下来是**三层原因**叠加，已一起修掉：

- **DSH 只返回最新批次消息**：中继 `/api/session` 不带 `through` 时只返回最新一页，会话运行中甚至只有一条空的助手占位。
- [docs/93-watchagent-message-sync-reading.md](docs/93-watchagent-message-sync-reading.md) 是完整记录。
- [x] 修好同步
- [ ] 还没做

> 引用：`through` 参数很关键

```kotlin
val x = 1 + 2
if (x > 0) {
    println("ok")
}
```

| 项目 | 状态 |
| --- | --- |
| 同步 | 完成 |
| 阅读 | 已优化 |
""".trimIndent()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val mode = intent.getStringExtra("mode") ?: "bubble"
        val plain = MarkdownFormat.toPlainText(sample)
        Log.i("MarkdownPreview", "PLAIN:\n$plain")
        Log.i("MarkdownPreview", "RAW_LEFT=" + listOf("**", "`", "##", "](" , "```", "| ---").filter { plain.contains(it) })
        setContent {
            when (mode) {
                "reader" -> AndroidView(
                    factory = { ctx -> CircularReaderView(ctx, sample) },
                    modifier = Modifier.fillMaxSize().background(Color(0xFFEDEDF2)),
                )
                else -> Box(Modifier.fillMaxSize().background(Color(0xFFEDEDF2))) {
                    Text(
                        MarkdownFormat.toAnnotated(sample),
                        color = Color(0xFF0C0C10),
                        fontSize = 15.sp,
                        lineHeight = 20.sp,
                        fontWeight = FontWeight.Normal,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(6.dp)
                            .background(Color(0xD6F7F7FA), RoundedCornerShape(15.dp))
                            .padding(horizontal = 8.dp, vertical = 5.dp),
                    )
                }
            }
        }
    }
}
