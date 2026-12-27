// Copyright 2026 MTs0ra, GPL-3.0-or-later
package com.voicemerge.poc

import android.content.Context
import android.graphics.PixelFormat
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import java.util.concurrent.CopyOnWriteArrayList

private fun isEmojiCp(c: Int) = c >= 0x1F000 || c in 0x2600..0x27BF || c in 0x2B00..0x2BFF ||
    c == 0xFE0F || c == 0x200D || c == 0x20E3 || c == 0x2B50 || c == 0x203C || c == 0x2049

/** Text without emoji (and their joiners), for the speech engine only; the display text keeps them. */
fun stripEmoji(s: String): String {
    if (s.none { it.code >= 0x200D }) return s
    val b = StringBuilder()
    var i = 0
    while (i < s.length) {
        val cp = s.codePointAt(i)
        if (!isEmojiCp(cp)) b.appendCodePoint(cp)
        i += Character.charCount(cp)
    }
    return b.toString().replace(Regex("[ \\t]+([.,!?;:])"), "$1").replace(Regex("[ \\t]{2,}"), " ")
}

/** Build 53: splits at emoji runs. Text pieces are spoken; null = one emoji run (any length, spaces between emoji included) = one short pause; an emoji inside a word is dropped and the word joined.
 *  Letterless leftovers next to an emoji (a lone ".") are dropped. Text without emoji comes back as one piece, untouched. */
fun emojiSegments(s: String): List<String?> {
    if (s.none { it.code >= 0x200D } || s.codePoints().noneMatch { isEmojiCp(it) }) return listOf(s)
    val out = ArrayList<String?>()
    val b = StringBuilder()
    fun flush() { val t = b.toString().trim(); if (t.any { it.isLetterOrDigit() }) out.add(t); b.setLength(0) }
    var i = 0
    while (i < s.length) {
        val cp = s.codePointAt(i)
        if (isEmojiCp(cp)) {
            var j = i
            while (j < s.length && isEmojiCp(s.codePointAt(j))) j += Character.charCount(s.codePointAt(j))
            // Mid-word (letter/digit on both sides, no space): no pause, no split; the emoji is just removed and the word joined.
            val midWord = b.isNotEmpty() && b.last().isLetterOrDigit() && j < s.length && Character.isLetterOrDigit(s.codePointAt(j))
            if (!midWord) { flush(); if (out.isEmpty() || out.last() != null) out.add(null) } // spaced emoji ("😂 😂") fold into one run: the space piece is letterless and dropped
            i = j
            continue
        }
        b.appendCodePoint(cp)
        i += Character.charCount(cp)
    }
    flush()
    return out
}

/** Build 53 debug self-check (adb: --ez emoji_selfcheck true): the 4 emoji cases, PASS/FAIL to logcat, no read text. */
fun emojiSelfCheck(): List<Boolean> = listOf(
    emojiSegments("Hello 😀 world") == listOf("Hello", null, "world"),        // single emoji
    emojiSegments("Done.😀") == listOf("Done.", null),                        // emoji right after a full stop
    emojiSegments("A 😀😀😀😀😀 B") == listOf("A", null, "B"), // run of 5
    emojiSegments("sun😀shine") == listOf("sunshine"),                        // mid-word: joined, no pause
    emojiSegments("A 😂 😂 😂 B") == listOf("A", null, "B"),                // spaced run = one run
)

/** Share of speech time a displayed word gets: its spoken characters + 1; an emoji-only word is not spoken, so 0. */
fun wordWeight(w: String): Int { val n = stripEmoji(w).length; return if (n == 0) 0 else n + 1 }

// One generated chunk: its character range in the read text and where its speech sits in the AudioTrack (frames).
// segs = absolute AudioTrack frames of the SPEECH inside the chunk as start,end pairs (pause padding and inner
// pauses >= 120 ms are not in it). Word timing runs on speech time only, so pauses hold the highlight.
class Chunk(val charStart: Int, val charEnd: Int, val frameStart: Long, val frames: Int, val segs: LongArray) {
    var w0 = -1 // first / last word index of the chunk, filled in by WidgetView
    var w1 = -1
    val speech: Long = (0 until segs.size / 2).sumOf { segs[2 * it + 1] - segs[2 * it] }

    /** Speech frames played up to playback position `head`. */
    fun speechAt(head: Long): Long {
        var t = 0L
        for (i in 0 until segs.size / 2) t += head.coerceIn(segs[2 * i], segs[2 * i + 1]) - segs[2 * i]
        return t
    }

    /** Playback position where speech time `t` is reached (inverse of speechAt). */
    fun frameAt(t: Long): Long {
        var left = t
        for (i in 0 until segs.size / 2) {
            val len = segs[2 * i + 1] - segs[2 * i]
            if (left <= len) return segs[2 * i] + left
            left -= len
        }
        return if (segs.isEmpty()) frameStart else segs[segs.size - 1]
    }
}

// State of one read, written by TtsService (worker/player threads), read by the widget (main thread).
class ReadSession(val text: String) {
    val chunks = CopyOnWriteArrayList<Chunk>()

    @Volatile var head: (() -> Long)? = null // AudioTrack playback head in frames while playing

    @Volatile var done = false // playback ended, was stopped, or was dropped

    @Volatile var started = false // the first audio has been written
    var req = 0 // > 0: a voice sample, matches the request Settings made
}

// Floating reading widget: a WindowManager overlay owned by TtsService (no second notification, no second service).
// Not focusable and not touch-modal, so touches outside the widget reach the app underneath.
class ReadingWidget(
    private val ctx: Context,
    private val onStop: () -> Unit,
    private val onPlay: (String) -> Unit,
    private val onClose: () -> Unit,
) {
    private val wm = ctx.getSystemService(WindowManager::class.java)
    private val prefs = ctx.getSharedPreferences("widget", Context.MODE_PRIVATE)
    private var view: WidgetView? = null
    private var params: WindowManager.LayoutParams? = null

    // Shows the widget for this read; does nothing without the "Display over other apps" permission.
    fun show(session: ReadSession) {
        if (!Settings.canDrawOverlays(ctx)) return
        val v = view ?: create() ?: return // no widget (addView refused): the read goes on without it
        v.setSession(session)
    }

    fun hide() {
        view?.let { try { wm.removeView(it) } catch (_: Exception) { } }
        view = null
    }

    private fun create(): WidgetView? {
        val dm = ctx.resources.displayMetrics
        val w = (WidgetView.WIDTH_DP * dm.density).toInt()
        val h = (WidgetView.HEIGHT_DP * dm.density).toInt()
        val p = WindowManager.LayoutParams(
            w, h, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        )
        p.gravity = Gravity.TOP or Gravity.START
        p.x = prefs.getInt("x", (dm.widthPixels - w) / 2).coerceIn(0, maxOf(0, dm.widthPixels - w))
        p.y = prefs.getInt("y", dm.heightPixels / 6).coerceIn(0, maxOf(0, dm.heightPixels - h))
        val v = WidgetView(
            ctx, onStop, onPlay, onClose,
            onDragBy = { dx, dy ->
                p.x = (p.x + dx).coerceIn(0, maxOf(0, dm.widthPixels - w))
                p.y = (p.y + dy).coerceIn(0, maxOf(0, dm.heightPixels - h))
                wm.updateViewLayout(view, p)
            },
            onDragEnd = { prefs.edit().putInt("x", p.x).putInt("y", p.y).apply() } // remember the last position
        )
        try { wm.addView(v, p) } catch (e: Exception) { // permission revoked meanwhile, bad token, etc.
            Log.w("VoiceMergePoc", "widget addView failed: ${e.javaClass.simpleName}")
            return null
        }
        params = p
        view = v
        return v
    }
}
