package com.scarlet.watchagent.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Immersive reader for a single chat message on a round watch screen.
 *
 * Text is paginated with a circular-safe width per line (circle chord at each
 * line's centre), so it uses far more of the 480x480 display than a rectangular
 * chat bubble while never clipping under the bezel. Left aligned, fixed 15sp
 * font; swipe left/right or tap a side to turn pages. No reflow while reading.
 */
class CircularReaderView(
    context: Context,
    text: String,
) : View(context) {

    private val density = resources.displayMetrics.density
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#0C0C10")
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 15f, resources.displayMetrics)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
    }
    private val indicatorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#0C0C10")
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 9f, resources.displayMetrics)
        textAlign = Paint.Align.CENTER
    }
    // Clean Markdown into watch-friendly plain text before pagination: no raw
    // **, #, backticks, link syntax, table pipes or fenced code markers.
    private val sourceText = MarkdownFormat.toPlainText(text)
    private var pages: List<List<String>> = listOf(listOf(sourceText))
    private var pageIndex = 0
    private var laidOut = false
    private var downX = 0f
    private var downY = 0f
    private var moved = false
    private var sidePad = 3f * density
    private var contentTop = 58f * density
    private var contentBottom = 0f
    private var lineHeight = 0f
    private var pageCount = 1

    private fun chordWidthAt(y: Float, w: Float, h: Float, safeRadius: Float): Float {
        val dy = y - h * 0.5f
        val sq = safeRadius * safeRadius - dy * dy
        if (sq <= 0f) return w * 0.3f
        return (2f * sqrt(sq)).coerceIn(w * 0.25f, w * 0.95f)
    }

    private fun textWidthAt(slot: Int, w: Float, h: Float, safeRadius: Float): Float {
        val cy = contentTop + (slot + 0.5f) * lineHeight
        return (chordWidthAt(cy, w, h, safeRadius) - sidePad * 2f).coerceAtLeast(textPaint.textSize * 2.2f)
    }

    private fun buildPages(w: Float, h: Float) {
        lineHeight = textPaint.textSize * 1.38f
        contentTop = 58f * density
        contentBottom = h - 14f * density
        val safeRadius = minOf(w, h) * 0.5f - 5f * density
        val maxLines = ((contentBottom - contentTop) / lineHeight).toInt().coerceAtLeast(1)
        val result = ArrayList<List<String>>()
        var page = ArrayList<String>()
        if (sourceText.isEmpty()) {
            pages = listOf(listOf(""))
            pageCount = 1
            pageIndex = 0
            return
        }
        var line = StringBuilder()
        var slot = 0
        fun maxW(): Float = textWidthAt(slot, w, h, safeRadius)
        fun flushLine() {
            page.add(line.toString())
            line = StringBuilder()
            slot++
            if (slot >= maxLines) {
                result.add(page)
                page = ArrayList()
                slot = 0
            }
        }
        val noLineStart = "，。、！？；：）》」』】”’,.!?;:"
        var i = 0
        while (i < sourceText.length) {
            val ch = sourceText[i]
            if (ch == '\n') {
                flushLine()
                i++
                continue
            }
            line.append(ch)
            if (line.length > 1 && textPaint.measureText(line.toString()) > maxW()) {
                if (ch in noLineStart) {
                    i++
                    continue
                }
                line.deleteCharAt(line.length - 1)
                flushLine()
                if (i < sourceText.length && line.isEmpty()) {
                    // re-process current char on the next slot (it may not fit? loop handles)
                    line.append(ch)
                    i++
                }
                continue
            }
            i++
        }
        if (line.isNotEmpty() || page.isNotEmpty()) {
            if (line.isNotEmpty() || page.isEmpty()) page.add(line.toString())
        }
        if (page.isNotEmpty()) result.add(page)
        pages = if (result.isEmpty()) listOf(listOf("")) else result
        pageCount = pages.size
        pageIndex = pageIndex.coerceIn(0, pageCount - 1)
    }

    private fun nextPage() {
        if (pageIndex < pageCount - 1) {
            pageIndex++
            invalidate()
        }
    }

    private fun prevPage() {
        if (pageIndex > 0) {
            pageIndex--
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        if (!laidOut) {
            buildPages(w, h)
            laidOut = true
        }
        val safeRadius = minOf(w, h) * 0.5f - 5f * density
        val cx = w * 0.5f
        val fm = textPaint.fontMetrics
        val lines = pages.getOrElse(pageIndex) { emptyList() }
        for (slot in lines.indices) {
            val lineY = contentTop + slot * lineHeight
            val cy = lineY + lineHeight * 0.5f
            if (cy < contentTop - lineHeight || cy > contentBottom + lineHeight) continue
            val chord = chordWidthAt(cy, w, h, safeRadius)
            val maxW = (chord - sidePad * 2f).coerceAtLeast(textPaint.textSize * 2.2f)
            val x = cx - maxW * 0.5f
            val baseline = lineY + (lineHeight - (fm.descent - fm.ascent)) * 0.5f - fm.ascent
            canvas.drawText(lines[slot], x, baseline, textPaint)
        }
        if (pageCount > 1) {
            if (pageCount <= 7) {
                // Small dots above the bottom bezel; also acts as a page hint.
                val dotY = h - 8.5f * density
                val gap = 7f * density
                val startX = cx - (pageCount - 1) * gap * 0.5f
                val paint = Paint(Paint.ANTI_ALIAS_FLAG)
                for (i in 0 until pageCount) {
                    paint.color = if (i == pageIndex) Color.parseColor("#0C0C10") else Color.parseColor("#8A8A95")
                    canvas.drawCircle(startX + i * gap, dotY, if (i == pageIndex) 2.1f * density else 1.5f * density, paint)
                }
            } else {
                // Long messages can produce many pages; text is compact and
                // cannot overflow the curved bottom of the display.
                canvas.drawText("${pageIndex + 1} / $pageCount", cx, h - 8f * density, indicatorPaint)
            }
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x; downY = event.y; moved = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (abs(event.x - downX) > 8f * density || abs(event.y - downY) > 8f * density) moved = true
                return true
            }
            MotionEvent.ACTION_UP -> {
                val dx = event.x - downX
                val dy = event.y - downY
                if (dy < -18f * density || dx > 26f * density) nextPage()
                else if (dy > 18f * density || dx < -26f * density) prevPage()
                else if (!moved) {
                    if (event.x > width * 0.58f) nextPage() else if (event.x < width * 0.42f) prevPage()
                }
                performClick()
                return true
            }
            MotionEvent.ACTION_CANCEL -> return true
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}
