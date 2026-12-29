package com.scarlet.watchagent.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.sp

enum class MdLineStyle { NORMAL, HEADING, CODE, QUOTE }

data class MdLine(val text: String, val style: MdLineStyle = MdLineStyle.NORMAL)

/**
 * Small, watch-friendly Markdown renderer for DSH assistant replies.
 *
 * DSH message text is Markdown (headings, bold, inline code, fence blocks,
 * lists, links, tables). Raw markers look messy on a 226dp round screen, so
 * the watch removes them and maps structure to compact readable output:
 * - headings -> bold line (no leading #)
 * - bullets/tasks -> "• " / "☐ " / "☑ "
 * - quotes -> "│ " prefix
 * - links -> visible label, images -> "[图片：alt]"
 * - fenced code -> monospace block (no fence / language tag)
 * - tables -> header line + "列名：值 · 列名：值" rows (no pipes/dashes)
 */
object MarkdownFormat {

    private val CODE_SPAN = SpanStyle(
        fontFamily = FontFamily.Monospace,
        fontSize = 13.5.sp,
        background = Color(0x14000000),
    )
    private val BOLD_SPAN = SpanStyle(fontWeight = FontWeight.Bold)
    private val BOLD_ITALIC_SPAN = SpanStyle(fontWeight = FontWeight.Bold, fontStyle = FontStyle.Italic)
    private val ITALIC_SPAN = SpanStyle(fontStyle = FontStyle.Italic)
    private val STRIKE_SPAN = SpanStyle(textDecoration = TextDecoration.LineThrough)
    private val QUOTE_SPAN = SpanStyle(color = Color(0xFF37373F))

    private val FENCE = Regex("^\\s{0,3}(`{3,}|~{3,})(.*)$")
    private val TABLE_SEP = Regex("^\\s*\\|?\\s*:?-{3,}:?\\s*(\\|\\s*:?-{3,}:?\\s*)+\\|?\\s*$")
    private val HR = Regex("^\\s{0,3}([-*_])(?:\\s*\\1){2,}\\s*$")
    private val HEADING = Regex("^\\s{0,3}(#{1,6})\\s+(.*?)\\s*#*\\s*$")
    private val QUOTE = Regex("^\\s{0,3}(?:>\\s?)+")
    private val BULLET = Regex("^(\\s*)[-*+]\\s+(.*)$")
    private val ORDERED = Regex("^(\\s*)(\\d+)[.)]\\s+(.*)$")
    private val HTML_TAG = Regex("^/?[a-zA-Z][a-zA-Z0-9-]*(?:\\s[^>]*)?/?$")
    private val ENTITY_NUM = Regex("&#(\\d+);")
    private val ENTITY_HEX = Regex("&#[xX]([0-9a-fA-F]+);")
    private val BR = Regex("(?i)<br\\s*/?>")

    private data class BlockLine(val raw: String, val style: MdLineStyle, val code: Boolean = false)
    private data class ParsedLink(val label: String, val url: String, val end: Int)

    /** Compose rich text used by chat bubbles: markers stripped, structure styled. */
    fun toAnnotated(source: String): AnnotatedString {
        val blocks = parseBlocks(source)
        return buildAnnotatedString {
            for (index in blocks.indices) {
                if (index > 0) append('\n')
                val line = blocks[index]
                when {
                    line.code -> {
                        pushStyle(CODE_SPAN)
                        append(line.raw)
                        pop()
                    }
                    line.raw.isEmpty() -> Unit
                    else -> {
                        val base = when (line.style) {
                            MdLineStyle.HEADING -> BOLD_SPAN
                            MdLineStyle.QUOTE -> QUOTE_SPAN
                            else -> SpanStyle()
                        }
                        pushStyle(base)
                        parseInlineInto(this, line.raw)
                        pop()
                    }
                }
            }
        }
    }

    /** Line list for the custom circular reader (uniform plain text after cleanup). */
    fun toReaderLines(source: String): List<MdLine> {
        val blocks = parseBlocks(source)
        return blocks.map { line ->
            when {
                line.code -> MdLine(line.raw, MdLineStyle.CODE)
                line.raw.isEmpty() -> MdLine("", MdLineStyle.NORMAL)
                line.style == MdLineStyle.HEADING -> MdLine(plainInline(line.raw), MdLineStyle.HEADING)
                line.style == MdLineStyle.QUOTE -> MdLine(plainInline(line.raw), MdLineStyle.QUOTE)
                else -> MdLine(plainInline(line.raw), MdLineStyle.NORMAL)
            }
        }
    }

    /** Normalized plain text for readers / previews / notifications. */
    fun toPlainText(source: String): String =
        toReaderLines(source).joinToString("\n") { it.text }.trim()

    /** One-line preview for session rows and other compact surfaces. */
    fun toPreview(source: String): String =
        toAnnotated(source).text.replace('\u00a0', ' ').replace('\n', ' ').replace(Regex("\\s+"), " ").trim()

    private fun plainInline(raw: String): String = buildAnnotatedString {
        parseInlineInto(this, raw)
    }.text

    private fun parseBlocks(source: String): List<BlockLine> {
        var text = source.replace("\r\n", "\n").replace('\r', '\n')
        text = BR.replace(text, "\n")
        text = decodeEntities(text)
        val src = text.split('\n')
        val out = ArrayList<BlockLine>()
        var lastBlank = true
        fun addBlank() {
            if (!lastBlank) {
                out.add(BlockLine("", MdLineStyle.NORMAL))
                lastBlank = true
            }
        }
        fun addLine(raw: String, style: MdLineStyle, code: Boolean = false) {
            out.add(BlockLine(raw, style, code))
            lastBlank = false
        }

        var i = 0
        while (i < src.size) {
            val line = src[i]
            val trimmed = line.trim()

            // Fenced code block
            val fence = FENCE.matchEntire(line)
            if (fence != null) {
                val marker = fence.groupValues[1]
                val ch = marker[0]
                val minLen = marker.length
                i++
                val codeLines = ArrayList<String>()
                while (i < src.size) {
                    val t = src[i].trim()
                    if (t.length >= minLen && t.all { it == ch }) {
                        i++
                        break
                    }
                    codeLines.add(src[i].trimEnd())
                    i++
                }
                while (codeLines.isNotEmpty() && codeLines.first().isBlank()) codeLines.removeAt(0)
                while (codeLines.isNotEmpty() && codeLines.last().isBlank()) codeLines.removeAt(codeLines.size - 1)
                if (codeLines.isNotEmpty()) {
                    addBlank()
                    for (cl in codeLines) addLine(cl, MdLineStyle.CODE, code = true)
                    addBlank()
                }
                continue
            }

            if (trimmed.isEmpty()) {
                addBlank()
                i++
                continue
            }

            // Table (header + separator + data rows)
            val next = if (i + 1 < src.size) src[i + 1] else ""
            if (line.contains('|') && TABLE_SEP.matches(next.trim())) {
                val header = splitTableRow(line)
                val dataRows = ArrayList<List<String>>()
                i += 2
                while (i < src.size && src[i].contains('|') && src[i].trim().isNotEmpty()) {
                    dataRows.add(splitTableRow(src[i]))
                    i++
                }
                addBlank()
                addLine(header.filter { it.isNotBlank() }.joinToString(" · "), MdLineStyle.HEADING)
                for (row in dataRows) {
                    val pairs = ArrayList<String>()
                    for (idx in header.indices) {
                        val value = row.getOrElse(idx) { "" }
                        if (value.isNotBlank()) {
                            val h = header[idx]
                            pairs.add(if (h.isNotBlank()) "$h：$value" else value)
                        }
                    }
                    for (idx in header.size until row.size) {
                        if (row[idx].isNotBlank()) pairs.add(row[idx])
                    }
                    if (pairs.isNotEmpty()) addLine(pairs.joinToString(" · "), MdLineStyle.NORMAL)
                }
                addBlank()
                continue
            }

            if (HR.matches(line)) {
                addBlank()
                i++
                continue
            }

            val heading = HEADING.matchEntire(line)
            if (heading != null) {
                val content = heading.groupValues[2].trim()
                addBlank()
                addLine(content, MdLineStyle.HEADING)
                i++
                continue
            }

            val quoteMatch = QUOTE.find(line)
            if (quoteMatch != null && quoteMatch.range.first == 0) {
                val rest = line.substring(quoteMatch.range.last + 1).trimStart()
                if (rest.isNotEmpty()) addLine("│ $rest", MdLineStyle.QUOTE) else addBlank()
                i++
                continue
            }

            val bullet = BULLET.matchEntire(line)
            if (bullet != null) {
                val indent = (bullet.groupValues[1].length / 2).coerceAtMost(3)
                val rest = bullet.groupValues[2].trimStart()
                val body = when {
                    rest.startsWith("[ ] ") -> "☐ " + rest.substring(4)
                    rest.length >= 4 && rest[0] == '[' && (rest[1] == 'x' || rest[1] == 'X') &&
                        rest[2] == ']' && rest[3] == ' ' -> "☑ " + rest.substring(4)
                    else -> "• " + rest
                }
                addLine("  ".repeat(indent) + body, MdLineStyle.NORMAL)
                i++
                continue
            }

            val ordered = ORDERED.matchEntire(line)
            if (ordered != null) {
                val indent = (ordered.groupValues[1].length / 2).coerceAtMost(3)
                val rest = ordered.groupValues[3].trimStart()
                addLine("  ".repeat(indent) + ordered.groupValues[2] + ". " + rest, MdLineStyle.NORMAL)
                i++
                continue
            }

            addLine(line.trimEnd(), MdLineStyle.NORMAL)
            i++
        }
        while (out.isNotEmpty() && out.last().raw.isEmpty() && !out.last().code) out.removeAt(out.size - 1)
        while (out.isNotEmpty() && out.first().raw.isEmpty() && !out.first().code) out.removeAt(0)
        return out
    }

    private fun splitTableRow(row: String): List<String> {
        var s = row.trim()
        if (s.startsWith("|")) s = s.substring(1)
        if (s.endsWith("|")) s = s.substring(0, s.length - 1)
        return s.split('|').map { it.trim() }
    }

    private fun decodeEntities(s: String): String {
        var out = s
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&#39;", "'")
            .replace("&mdash;", "—")
            .replace("&ndash;", "–")
            .replace("&hellip;", "…")
        out = ENTITY_HEX.replace(out) { m ->
            val code = m.groupValues[1].toIntOrNull(16)
            if (code != null && code in 1..0x10FFFF) String(Character.toChars(code)) else m.value
        }
        out = ENTITY_NUM.replace(out) { m ->
            val code = m.groupValues[1].toIntOrNull()
            if (code != null && code in 1..0x10FFFF) String(Character.toChars(code)) else m.value
        }
        return out
    }

    // ---------------------------------------------------------------------
    // Inline Markdown
    // ---------------------------------------------------------------------

    private fun parseInlineInto(b: AnnotatedString.Builder, s: String) {
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length && s[i + 1] in "\\`*_{}[]()#+-.!~|<>") {
                b.append(s[i + 1])
                i += 2
                continue
            }

            // Inline code
            if (c == '`') {
                var n = 1
                while (i + n < s.length && s[i + n] == '`') n++
                val fence = "`".repeat(n)
                val end = s.indexOf(fence, i + n)
                if (end >= 0) {
                    val code = s.substring(i + n, end).replace('\n', ' ').trim()
                    if (code.isNotEmpty()) {
                        b.pushStyle(CODE_SPAN)
                        b.append(code)
                        b.pop()
                    }
                    i = end + n
                    continue
                }
                b.append('`')
                i++
                continue
            }

            // Image ![alt](url)
            if (c == '!' && i + 1 < s.length && s[i + 1] == '[') {
                val link = parseLink(s, i + 1)
                if (link != null) {
                    val alt = plainInline(link.label).trim()
                    b.append(if (alt.isEmpty()) "[图片]" else "[图片：$alt]")
                    i = link.end
                    continue
                }
            }

            // Task checkbox written inline: [ ] / [x] / [X]
            if (c == '[' && i + 2 < s.length && s[i + 2] == ']' &&
                (s[i + 1] == ' ' || s[i + 1] == 'x' || s[i + 1] == 'X') &&
                (i + 3 >= s.length || s[i + 3].isWhitespace())
            ) {
                b.append(if (s[i + 1] == ' ') "☐" else "☑")
                i += 3
                continue
            }

            // Link [label](url) -> label only
            if (c == '[') {
                val link = parseLink(s, i)
                if (link != null) {
                    val label = link.label.ifBlank { link.url }
                    parseInlineInto(b, label)
                    i = link.end
                    continue
                }
            }

            // Autolink <https://...> / <mailto:...>, strip other HTML-like tags
            if (c == '<') {
                val close = s.indexOf('>', i + 1)
                if (close > i) {
                    val inside = s.substring(i + 1, close).trim()
                    val lower = inside.lowercase()
                    if (lower.startsWith("http://") || lower.startsWith("https://") || lower.startsWith("mailto:")) {
                        b.append(if (lower.startsWith("mailto:")) inside.substring(7) else inside)
                        i = close + 1
                        continue
                    }
                    if (inside.startsWith("!--") || HTML_TAG.matches(inside)) {
                        i = close + 1
                        continue
                    }
                }
                b.append('<')
                i++
                continue
            }

            // *** / ___ bold+italic
            if ((c == '*' || c == '_') && i + 3 < s.length && s.startsWith("$c$c$c", i)) {
                val marker = "$c$c$c"
                if (c != '_' || leftWordBoundary(s, i)) {
                    val end = findClosing(s, i + 3, marker, wordBoundary = c == '_')
                    if (end > i + 3) {
                        val inner = s.substring(i + 3, end)
                        b.pushStyle(BOLD_ITALIC_SPAN)
                        parseInlineInto(b, inner)
                        b.pop()
                        i = end + 3
                        continue
                    }
                }
            }

            // ** / __ bold
            if ((c == '*' || c == '_') && i + 3 < s.length && s[i + 1] == c) {
                val marker = "$c$c"
                if (c != '_' || leftWordBoundary(s, i)) {
                    val end = findClosing(s, i + 2, marker, wordBoundary = c == '_')
                    if (end > i + 2) {
                        val inner = s.substring(i + 2, end)
                        b.pushStyle(BOLD_SPAN)
                        parseInlineInto(b, inner)
                        b.pop()
                        i = end + 2
                        continue
                    }
                }
            }

            // ~~ strikethrough
            if (c == '~' && i + 3 < s.length && s[i + 1] == '~') {
                val end = s.indexOf("~~", i + 2)
                if (end > i + 2) {
                    val inner = s.substring(i + 2, end)
                    b.pushStyle(STRIKE_SPAN)
                    parseInlineInto(b, inner)
                    b.pop()
                    i = end + 2
                    continue
                }
            }

            // * / _ italic
            if ((c == '*' || c == '_') && i + 1 < s.length && s[i + 1] != c && !s[i + 1].isWhitespace()) {
                if (c != '_' || leftWordBoundary(s, i)) {
                    val end = findClosing(s, i + 1, c.toString(), wordBoundary = c == '_', skipDouble = true)
                    if (end > i + 1) {
                        val inner = s.substring(i + 1, end)
                        b.pushStyle(ITALIC_SPAN)
                        parseInlineInto(b, inner)
                        b.pop()
                        i = end + 1
                        continue
                    }
                }
            }

            b.append(c)
            i++
        }
    }

    private fun leftWordBoundary(s: String, i: Int): Boolean =
        i == 0 || !s[i - 1].isLetterOrDigit()

    private fun findClosing(
        s: String,
        from: Int,
        marker: String,
        wordBoundary: Boolean,
        skipDouble: Boolean = false,
    ): Int {
        var j = from
        while (j <= s.length - marker.length) {
            if (s.startsWith(marker, j)) {
                if (skipDouble && marker.length == 1 && s.startsWith(marker + marker, j)) {
                    j += 2
                    continue
                }
                val prev = s[j - 1]
                val afterIdx = j + marker.length
                val after = if (afterIdx < s.length) s[afterIdx] else ' '
                if (!prev.isWhitespace() && (!wordBoundary || afterIdx >= s.length || !after.isLetterOrDigit())) {
                    return j
                }
            }
            j++
        }
        return -1
    }

    private fun parseLink(s: String, start: Int): ParsedLink? {
        if (start >= s.length || s[start] != '[') return null
        var depth = 0
        var close = -1
        var j = start
        while (j < s.length) {
            val c = s[j]
            if (c == '\\') {
                j += 2
                continue
            }
            if (c == '[') depth++
            else if (c == ']') {
                depth--
                if (depth == 0) {
                    close = j
                    break
                }
            }
            j++
        }
        if (close < 0) return null
        if (close + 1 >= s.length || s[close + 1] != '(') return null
        var paren = 1
        var k = close + 2
        while (k < s.length && paren > 0) {
            when (s[k]) {
                '\\' -> k++
                '(' -> paren++
                ')' -> paren--
            }
            if (paren > 0) k++
        }
        if (paren != 0) return null
        val dest = s.substring(close + 2, k).trim()
        val label = s.substring(start + 1, close)
        val url = dest.substringBefore(' ').trim().trim('<', '>')
        return ParsedLink(label, url, k + 1)
    }
}
