// Copyright 2026 MTs0ra, GPL-3.0-or-later
package com.voicemerge.poc

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.Log
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Build 41: the ONE reading / highlight component, used by the floating widget and by the Notebook.
 * Draws the text of a read in a window of `lines` lines (or as many as fit the height), a band on the current line and the
 * current word in yellow-green. The word is an ESTIMATE: each chunk's SPEECH time (pauses excluded) is spread over its
 * words by spoken character count, driven by the AudioTrack playback head (the engine gives no word timestamps).
 * Every y comes from the layout's real line tops (topAt), never from a fixed line height times an index.
 * The owner view calls draw() from onDraw and invalidates again while it returns true.
 */
class ReadingRenderer(
    private val d: Float, textDp: Float, private val spacing: Float = 1.25f,
    typeface: android.graphics.Typeface? = null,
    private val lineEm: Float = 0f, // > 0: line height = lineEm x text size (overrides spacing)
    private val pill: Boolean = false, // Build 47: concept-art band (wide rounded pill, soft frame) and word highlight
) {
    class Prepared(val text: String, val width: Int, val layout: StaticLayout, val starts: IntArray, val ends: IntArray)

    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = d * textDp; if (typeface != null) this.typeface = typeface }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = if (pill) 2f * d else d }

    /** The first [indentLines] lines are [indentPx] narrower on the right (text wrapping around the moon). */
    var indentLines = 0
    var indentPx = 0
    private val rect = RectF()

    private var session: ReadSession? = null
    private var text = ""
    private var p: Prepared? = null
    private var lastHead = 0L // furthest playback position seen in this session (survives flush / release)
    private var curWord = 0
    private var scrollLine = 0f
    private var bandLine = 0f
    private var lastNs = 0L
    private var lastLogged = -1
    private var scrollTop = 0
    private var lastVis = 3

    /** Words and layout for `text` at `width` px. Safe to call off the main thread. */
    fun prepare(text: String, width: Int): Prepared {
        val ws = Regex("\\S+").findAll(text).toList()
        val fm = textPaint.fontMetrics
        val mult = if (lineEm > 0f) lineEm * textPaint.textSize / (fm.bottom - fm.top) else spacing
        val b = StaticLayout.Builder.obtain(text, 0, text.length, textPaint, width)
            .setLineSpacing(0f, mult).setAlignment(Layout.Alignment.ALIGN_NORMAL)
        if (indentLines > 0 && indentPx > 0) b.setIndents(null, IntArray(indentLines + 1) { if (it < indentLines) indentPx else 0 })
        val lay = b.build()
        return Prepared(text, width, lay, IntArray(ws.size) { ws[it].range.first }, IntArray(ws.size) { ws[it].range.last + 1 })
    }

    /** New text and/or session (null = plain text, no band or word). Scroll and word state restart at the top. */
    fun set(s: ReadSession?, text: String, pre: Prepared? = null, startChar: Int = -1) {
        session = s
        if (text != this.text) { this.text = text; p = null }
        if (pre != null && pre.text == text) p = pre
        lastHead = 0L; lastLogged = -1; lastNs = 0L; anchorLine = -1; dragging = false; detached = false
        val pr = p
        if (startChar >= 0 && pr != null && pr.starts.isNotEmpty()) {
            // Build 43, tap on a word: the band and word jump there, the scroll stays where the reader is looking.
            curWord = pr.starts.indexOfLast { it <= startChar }.coerceAtLeast(0)
            bandOn = true
        } else {
            curWord = 0; scrollLine = 0f; bandLine = 0f; scrollTop = 0; bandOn = false
        }
    }

    private var bandOn = false // band shown before the first word of a tapped read is spoken
    private var dLeft = 0f
    private var dTop = 0f
    private var dWin = 0f

    /** Current scroll position in lines (smoothed). */
    fun scrollPos() = scrollLine

    /** False = the window does not follow the spoken word (paused: the reader may scroll). */
    var autoScroll = true

    /** Start offset of the word under screen point (px, py) as last drawn, or -1. */
    fun charAt(px: Float, py: Float): Int {
        val pr = p ?: return -1
        if (pr.starts.isEmpty()) return -1
        val y = py - dTop + dWin
        if (y < 0f || y >= pr.layout.height) return -1
        val line = pr.layout.getLineForVertical(y.toInt())
        if (px - dLeft > pr.layout.getLineRight(line) + textPaint.textSize * .6f) return -1 // empty space right of the line: no word
        val off = pr.layout.getOffsetForHorizontal(line, (px - dLeft).coerceIn(0f, pr.width.toFloat()))
        return pr.starts[pr.starts.indexOfLast { it <= off }.coerceAtLeast(0)]
    }

    /** Manual scroll (Notebook): works idle, paused and while reading. */
    fun scrollBy(dLines: Float) {
        val lay = p?.layout ?: return
        val v = (scrollLine + dLines).coerceIn(0f, max(0, lay.lineCount - lastVis).toFloat())
        scrollLine = v; scrollTop = v.roundToInt()
    }

    // Build 44: while a finger drags, the window does not follow the read. On release the current line is held at the height
    // the reader dragged it to (anchorLine = lines below the window top); off-screen = back to the default follow rule.
    private var dragging = false
    private var anchorLine = -1
    private var lastCurLine = 0
    private var lastFollowing = false

    fun dragStart() { dragging = true }

    // Build 45: a drag that leaves the current line on screen holds it at that height (anchorLine); a drag that leaves it
    // off screen stops the auto-follow (detached) until catchUp() or a drag that brings the line back.
    var detached = false
        private set

    fun dragEnd() {
        dragging = false
        val a = lastCurLine - scrollTop
        if (lastFollowing && a in 0 until lastVis) { anchorLine = a; detached = false }
        else { anchorLine = -1; detached = lastFollowing }
    }

    /** -1 = the line being read is above the window, 1 = below, 0 = visible or not detached (no "Catch up" needed). */
    fun catchUpDir(): Int = when {
        !detached || !lastFollowing -> 0
        lastCurLine < scrollTop -> -1
        lastCurLine >= scrollTop + lastVis -> 1
        else -> 0
    }

    /** Jump back to the line being read (to the middle of the window) and follow again. */
    fun catchUp() {
        detached = false; anchorLine = -1
        val lay = p?.layout ?: return
        scrollTop = (lastCurLine - (lastVis - 1) / 2).coerceIn(0, max(0, lay.lineCount - lastVis))
    }

    /** Char offset where layout line [line] starts (clamped), 0 before the text is laid out. */
    fun lineStart(line: Int): Int {
        val lay = p?.layout ?: return 0
        return lay.getLineStart(line.coerceIn(0, max(0, lay.lineCount - 1)))
    }

    /** Layout line of char offset [off], 0 before the text is laid out. */
    fun lineOf(off: Int): Int = p?.layout?.let { it.getLineForOffset(off.coerceIn(0, it.text.length)) } ?: 0

    /** Char offset where layout line [line] ends (clamped), 0 before the text is laid out. */
    fun lineEnd(line: Int): Int {
        val lay = p?.layout ?: return 0
        return lay.getLineEnd(line.coerceIn(0, max(0, lay.lineCount - 1)))
    }

    /** Start offset of the word the highlight is on, -1 without words. */
    fun currentChar(): Int = p?.starts?.getOrNull(curWord) ?: -1

    fun lineHeight(): Float = p?.layout?.let { it.height.toFloat() / max(1, it.lineCount) } ?: (textPaint.textSize * 1.4f)

    private fun weight(pr: Prepared, i: Int) = wordWeight(pr.text.substring(pr.starts[i], pr.ends[i]))

    // y of (fractional) line position f, interpolated between the layout's real line tops; f = lineCount is the bottom.
    private fun topAt(lay: StaticLayout, f: Float): Float {
        val i = f.toInt().coerceIn(0, lay.lineCount - 1)
        val t = (f - i).coerceIn(0f, 1f)
        val a = lay.getLineTop(i).toFloat()
        return a + t * (lay.getLineBottom(i) - a)
    }

    // Word being spoken now, from the playback head and the chunk table. -1 until a chunk exists.
    private fun currentWord(s: ReadSession, pr: Prepared): Int {
        val h = try { s.head?.invoke() } catch (_: Throwable) { null }
        if (h != null && h > lastHead) lastHead = h
        val cs = s.chunks
        val starts = pr.starts
        if (cs.isEmpty() || starts.isEmpty()) return -1
        var c = cs[0]
        for (x in cs) { if (lastHead >= x.frameStart) c = x else break }
        if (c.w0 < 0) {
            val a = starts.indexOfFirst { it >= c.charStart }.let { if (it < 0) starts.size - 1 else it }
            var b = a
            while (b + 1 < starts.size && starts[b + 1] < c.charEnd) b++
            c.w0 = a; c.w1 = b
        }
        // Speech time only: pauses add nothing, so the highlight holds through them. The head is the frame being written
        // out; the sound reaches the ear ~OUT_LAG_MS later, so look slightly back. Emoji words weigh 0 (not spoken).
        val sr = 24000
        val frac = (c.speechAt(lastHead - OUT_LAG_MS * sr / 1000).toDouble() / maxOf(1L, c.speech)).coerceIn(0.0, 1.0)
        var total = 0
        for (i in c.w0..c.w1) total += weight(pr, i)
        var acc = 0
        var w = c.w1
        for (i in c.w0..c.w1) {
            acc += weight(pr, i)
            if (weight(pr, i) > 0 && acc >= frac * total) { w = i; break }
        }
        if (w != lastLogged && (w == c.w0 || w == c.w1)) { // observed: when the highlight reached the chunk's first / last word
            lastLogged = w
            var before = 0
            for (i in c.w0 until w) before += weight(pr, i)
            val model = c.frameAt((before.toDouble() / maxOf(1, total) * c.speech).toLong())
            Log.i("VoiceMergePoc", "sync shown ${if (w == c.w0) "first" else "last"} word of chunk@${c.charStart}: head-model=${(lastHead - model) * 1000L / sr} ms (head at chunk start +${(lastHead - c.frameStart) * 1000L / sr} ms)")
        }
        return w
    }

    /**
     * Draws into the box (left, top, width px x height px). lines = visible lines (0 = as many as fit the height).
     * Returns true while it is still animating or following a read (the caller should invalidate again).
     */
    fun draw(c: Canvas, left: Float, top: Float, width: Int, height: Float, night: Boolean, lines: Int = 0): Boolean {
        if (text.isEmpty()) return false
        val pr = p?.takeIf { it.width == width } ?: prepare(text, width).also { p = it }
        val lay = pr.layout
        val starts = pr.starts
        val ends = pr.ends
        // Colours and shapes taken from make_preview.py reading(): ink, translucent band with a soft frame, yellow-green word.
        val ink = if (night) 0xFFEEF1F8.toInt() else 0xFF3A2618.toInt()
        val band = if (night) 0x2682C8B2 else 0x34966434
        val bandEdge = if (night) 0x6E96D6BE else 0x8C8C5C30.toInt()
        val word = if (night) 0xFFD0E286.toInt() else 0xFFCED670.toInt()
        val wordInk = if (night) 0xFF282818.toInt() else 0xFF2C220E.toInt()

        val s = session
        val following = s != null && !s.done
        val w = if (s != null) currentWord(s, pr) else -1
        if (w >= 0) curWord = w
        val curLine = if (starts.isEmpty()) 0 else lay.getLineForOffset(starts[curWord])
        // The band leads while reading: it moves to the next line as soon as the last word of the current line starts.
        val bandTarget = if (following && starts.isNotEmpty() && curWord + 1 < starts.size) lay.getLineForOffset(starts[curWord + 1]).toFloat() else curLine.toFloat()
        val vis = if (lines > 0) lines else max(1, (height / lineHeight()).toInt())
        lastVis = vis
        // The window follows the spoken word, never leads it: it stays put while the word is on a visible line and scrolls
        // (current line to the middle) only when the word reaches the last visible one.
        val maxTop = max(0, lay.lineCount - vis)
        lastCurLine = curLine; lastFollowing = following
        if (following && autoScroll && !dragging && !detached) {
            if (anchorLine >= 0) scrollTop = (curLine - anchorLine).coerceIn(0, maxTop) // held where the reader dragged it
            else if (curLine >= scrollTop + vis - 1 || curLine < scrollTop) scrollTop = (curLine - (vis - 1) / 2).coerceIn(0, maxTop)
        }
        val target = scrollTop.toFloat()
        val now = System.nanoTime()
        val k = if (lastNs == 0L) 1f else 1f - exp(-(now - lastNs) / 1e9f / 0.12f)
        lastNs = now
        scrollLine += (target - scrollLine) * k
        bandLine += (bandTarget - bandLine) * k

        val winTop = topAt(lay, scrollLine)
        dLeft = left; dTop = top; dWin = winTop
        c.save()
        val cp = if (pill) 20f * d else 0f // the pill band reaches past the column
        c.clipRect(left - cp, top - cp / 2, left + width + cp, top + minOf(height, topAt(lay, scrollLine + vis) - winTop))
        c.translate(left, top - winTop)
        if (s != null || bandOn) {
            val bp = if (pill) 18f * d else 6f * d
            val br = if (pill) 18f * d else 9f * d
            // Build 48: next to the moon (the indented lines) the band stops where the text stops.
            val bi = bandLine.toInt(); val bf = bandLine - bi
            val r0 = if (bi < indentLines) -indentPx.toFloat() else bp
            val r1 = if (bi + 1 < indentLines) -indentPx.toFloat() else bp
            rect.set(-bp, topAt(lay, bandLine) - (if (pill) 4f else 2f) * d, width + r0 + (r1 - r0) * bf, topAt(lay, bandLine + 1) + (if (pill) 4f else 2f) * d)
            fill.color = band
            c.drawRoundRect(rect, br, br, fill)
            edge.color = bandEdge
            c.drawRoundRect(rect, br, br, edge)
        }
        textPaint.color = ink
        if (w >= 0 && starts.isNotEmpty()) {
            val a = starts[curWord]
            val e = ends[curWord]
            val line = lay.getLineForOffset(a)
            val x0 = lay.getPrimaryHorizontal(a)
            val x1 = if (lay.getLineForOffset(e - 1) == line) lay.getPrimaryHorizontal(e) else lay.getLineRight(line)
            fill.color = word
            val wp = if (pill) 6f * d else 3f * d
            val wv = if (pill) 4f * d else 2f * d
            rect.set(x0 - wp, lay.getLineTop(line) + wv, x1 + wp, lay.getLineBottom(line) - wv)
            c.drawRoundRect(rect, (if (pill) 10f else 5f) * d, (if (pill) 10f else 5f) * d, fill)
        }
        lay.draw(c)
        if (w >= 0 && starts.isNotEmpty()) { // current word again in its own ink, so it stays legible on yellow-green
            val a = starts[curWord]
            val e = ends[curWord]
            val line = lay.getLineForOffset(a)
            if (lay.getLineForOffset(e - 1) == line) {
                c.save()
                c.clipRect(lay.getPrimaryHorizontal(a), lay.getLineTop(line).toFloat(), lay.getPrimaryHorizontal(e), lay.getLineBottom(line).toFloat())
                textPaint.color = wordInk
                lay.draw(c)
                c.restore()
            }
        }
        c.restore()
        return following || abs(target - scrollLine) > 0.01f || abs(curLine - bandLine) > 0.01f
    }

    companion object {
        const val OUT_LAG_MS = 60L // estimated output latency between the head and the speaker
    }
}
