// Copyright 2026 MTs0ra, GPL-3.0-or-later
package com.voicemerge.poc

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.SystemClock
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT

/** Build 55: a chamfered pop-up on the scene grid ([k] pixels per unit) with the shared close X and the info / tutorial palette. */
open class PopWindow(ctx: Context, protected val k: Float, onClose: () -> Unit) : FrameLayout(ctx) {
    protected val night = Theme.isNight(ctx) // MainActivity rebuilds the pop-up after a theme change
    protected val ink = if (night) 0xFFECF0F8.toInt() else 0xFF322016.toInt()
    protected val ink2 = if (night) 0xFFACC0D0.toInt() else 0xFF68442E.toInt()
    protected val acc = if (night) 0xFF4FA79A.toInt() else 0xFF1E7468.toInt()
    protected val edge = if (night) 0xFF72C7BA.toInt() else 0xFFB06C42.toInt()
    private val panel = if (night) 0xFF262B39.toInt() else 0xFFFAEEDA.toInt()
    private var closeView: View? = null

    protected fun u(v: Float) = (v * k).roundToInt()
    protected fun tv(text: String, size: Float, color: Int, bold: Boolean = false) = TextView(context).apply {
        this.text = text; setTextSize(TypedValue.COMPLEX_UNIT_PX, size * k); setTextColor(color)
        if (bold) typeface = android.graphics.Typeface.DEFAULT_BOLD
        includeFontPadding = false
    }

    /** Screen centre of the X, for the close animation. */
    fun closeCenterOnScreen(): FloatArray? = closeView?.let { val l = IntArray(2); it.getLocationOnScreen(l); floatArrayOf(l[0] + it.width / 2f, l[1] + it.height / 2f) }

    init {
        background = Loz((panel and 0x00FFFFFF) or 0xE8000000.toInt(), edge, 40f * k, 3f * k, true)
        isClickable = true // swallow touches so the scene underneath does not react
        val dens = ctx.resources.displayMetrics.density
        val hex = Path(); val pt = Paint(Paint.ANTI_ALIAS_FLAG)
        val close = object : View(ctx) {
            override fun onDraw(c: Canvas) {
                val cx = width / 2f; val cy = height / 2f; val r = CloseX.R_DP * dens
                CloseX.hexPath(hex, cx, cy, r)
                pt.style = Paint.Style.FILL; pt.color = if (night) 0xFF1B2030.toInt() else 0xFFF6E4D0.toInt(); c.drawPath(hex, pt)
                pt.style = Paint.Style.STROKE; pt.strokeWidth = 1.4f * dens; pt.color = edge; c.drawPath(hex, pt)
                pt.strokeCap = Paint.Cap.ROUND; pt.strokeWidth = 1.6f * dens; pt.color = ink
                CloseX.drawCross(c, cx, cy, r, pt)
            }
        }.apply { setOnClickListener { onClose() } }
        closeView = close
        val hit = (CloseX.HIT_DP * dens).roundToInt()
        addView(close, LayoutParams(hit, hit, Gravity.TOP or Gravity.END).apply { topMargin = u(14f); rightMargin = u(10f) })
    }
}

/** Nearest-neighbour bitmap (pixel art), filling its bounds; optional outline. */
private class PixView(ctx: Context, private val bmp: Bitmap, private val border: Int = 0, private val bw: Float = 0f) : View(ctx) {
    private val p = Paint().apply { isFilterBitmap = false }
    private val bp = Paint().apply { style = Paint.Style.STROKE; color = border; strokeWidth = bw }
    override fun onDraw(c: Canvas) {
        c.drawBitmap(bmp, null, Rect(0, 0, width, height), p)
        if (bw > 0f) c.drawRect(bw / 2, bw / 2, width - bw / 2, height - bw / 2, bp)
    }
}

internal fun loadPix(c: Context, id: Int): Bitmap = BitmapFactory.decodeResource(c.resources, id, BitmapFactory.Options().apply { inScaled = false })

/** The info (i) window: the note from the maker (large, left-aligned, roomy lines for a dyslexic reader) and the raised Start tutorial button. 600 x 462 units. */
class InfoWindow(ctx: Context, k: Float, onClose: () -> Unit, onTutorial: () -> Unit) : PopWindow(ctx, k, onClose) {
    init {
        // Starts below the close X's touch area (top right), so the first line runs the full width.
        val body = tv("Hi, I made this app for the dyslexic community. I hope you like it as much as I do.", 34f, ink)
        body.gravity = Gravity.START
        body.setLineSpacing(0f, 1.5f)
        addView(body, LayoutParams(u(512f), WRAP, Gravity.TOP or Gravity.START).apply { leftMargin = u(44f); topMargin = u(112f) })

        // Raised Start tutorial button: a darker plate under the face; the face sinks onto it while pressed. Carries the 12x8 cassette.
        val bw = 380f // button width, units
        val plate = Color.rgb((Color.red(acc) * .6f).toInt(), (Color.green(acc) * .6f).toInt(), (Color.blue(acc) * .6f).toInt())
        val box = FrameLayout(ctx)
        box.addView(View(ctx).apply { background = Loz(plate, edge, 26f * k, 2f * k) }, LayoutParams(u(bw), u(64f), Gravity.TOP or Gravity.START).apply { topMargin = u(7f) })
        val face = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            background = Loz(acc, edge, 26f * k, 2f * k)
            val s = maxOf(1, (3f * k).toInt()) // whole pixels per sprite pixel
            addView(PixView(ctx, loadPix(ctx, R.drawable.tutorial_cassette)), LinearLayout.LayoutParams(12 * s, 8 * s))
            addView(tv("Start tutorial", 30f, 0xFFFFFFFF.toInt(), true).apply { maxLines = 1 }, LinearLayout.LayoutParams(WRAP, WRAP).apply { leftMargin = u(14f) })
            contentDescription = "Start tutorial"
            setOnClickListener { onTutorial() }
            setOnTouchListener { v, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> v.translationY = 5f * k
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> v.translationY = 0f
                }
                false
            }
        }
        box.addView(face, LayoutParams(u(bw), u(64f), Gravity.TOP or Gravity.START))
        addView(box, LayoutParams(u(bw), u(71f), Gravity.TOP or Gravity.START).apply { leftMargin = u(44f); topMargin = u(376f) }) // same left edge as the text
    }
}

// 5x7 pixel font for the dialogue (the same glyphs as the approved concept art)
private val FONT = mapOf(
    'I' to "11111 00100 00100 00100 00100 00100 11111", 'T' to "11111 00100 00100 00100 00100 00100 00100",
    'S' to "01111 10000 10000 01110 00001 00001 11110", 'D' to "11110 10001 10001 10001 10001 10001 11110",
    'A' to "01110 10001 10001 11111 10001 10001 10001", 'N' to "10001 11001 10101 10011 10001 10001 10001",
    'G' to "01110 10001 10000 10111 10001 10001 01110", 'E' to "11111 10000 10000 11110 10000 10000 11111",
    'R' to "11110 10001 10001 11110 10100 10010 10001", 'O' to "01110 10001 10001 10001 10001 10001 01110",
    'U' to "10001 10001 10001 10001 10001 10001 01110", 'H' to "10001 10001 10001 11111 10001 10001 10001",
    'L' to "10000 10000 10000 10000 10000 10000 11111", 'K' to "10001 10010 10100 11000 10100 10010 10001",
    '\'' to "00100 00100 01000 00000 00000 00000 00000", '!' to "00100 00100 00100 00100 00100 00000 00100",
    ',' to "00000 00000 00000 00000 00000 00100 01000", '.' to "00000 00000 00000 00000 00000 00000 00100",
    'B' to "11110 10001 10001 11110 10001 10001 11110", 'C' to "01110 10001 10000 10000 10000 10001 01110",
    'F' to "11111 10000 10000 11110 10000 10000 10000", 'J' to "00111 00010 00010 00010 00010 10010 01100",
    'M' to "10001 11011 10101 10101 10001 10001 10001", 'P' to "11110 10001 10001 11110 10000 10000 10000",
    'Q' to "01110 10001 10001 10001 10101 10010 01101", 'V' to "10001 10001 10001 10001 10001 01010 00100",
    'W' to "10001 10001 10001 10101 10101 10101 01010", 'X' to "10001 10001 01010 00100 01010 10001 10001",
    'Y' to "10001 10001 01010 00100 00100 00100 00100", 'Z' to "11111 00001 00010 00100 01000 10000 11111",
    '0' to "01110 10001 10011 10101 11001 10001 01110", '1' to "00100 01100 00100 00100 00100 00100 01110",
    '2' to "01110 10001 00001 00010 00100 01000 11111", '3' to "11110 00001 00001 01110 00001 00001 11110",
    '4' to "00010 00110 01010 10010 11111 00010 00010", '5' to "11111 10000 11110 00001 00001 10001 01110",
    '6' to "00110 01000 10000 11110 10001 10001 01110", '7' to "11111 00001 00010 00100 01000 01000 01000",
    '8' to "01110 10001 10001 01110 10001 10001 01110", '9' to "01110 10001 10001 01111 00001 00010 01100",
    '?' to "01110 10001 00001 00010 00100 00000 00100", '"' to "01010 01010 01010 00000 00000 00000 00000",
    ':' to "00000 00000 00100 00000 00000 00100 00000", ';' to "00000 00000 00100 00000 00000 00100 01000",
    '-' to "00000 00000 00000 11111 00000 00000 00000", '(' to "00010 00100 01000 01000 01000 00100 00010",
    ')' to "01000 00100 00010 00010 00010 00100 01000", '/' to "00000 00001 00010 00100 01000 10000 00000",
)

/** Upper-cases and word-wraps [text] to at most [maxChars] per line; '\n' always breaks, a longer word is split. */
private fun wrapText(text: String, maxChars: Int): List<String> {
    val out = ArrayList<String>()
    val plain = text.uppercase().replace('‘', '\'').replace('’', '\'').replace('“', '"').replace('”', '"')
        .replace('–', '-').replace('—', '-').replace("…", "...")
    for (para in plain.split('\n')) {
        var line = ""
        for (word in para.split(' ')) {
            if (word.isEmpty()) continue
            var w = word
            while (w.length > maxChars) {
                if (line.isNotEmpty()) { out.add(line); line = "" }
                out.add(w.substring(0, maxChars)); w = w.substring(maxChars)
            }
            line = if (line.isEmpty()) w else if (line.length + 1 + w.length <= maxChars) "$line $w" else { out.add(line); w }
        }
        if (line.isNotEmpty()) out.add(line)
    }
    return out
}

/** The black dialogue box: white pixel-font text, revealed letter by letter ([shown] characters over all lines), blinking block when done.
 * A character without a glyph leaves a blank cell. */
internal class TypeView(ctx: Context, private val k: Float, private val cell: Int) : View(ctx) {
    var shown = 0
    var lit = -1 // index of a highlighted word (the tutorial's spoken word), drawn even before it is typed; -1 = none
    private var lines: List<String> = emptyList()
    /** The characters to type, in order (the space at a wrap point is not one of them). */
    var letters = ""
        private set
    fun setText(text: String, maxChars: Int = Int.MAX_VALUE) {
        lines = wrapText(text, maxOf(1, maxChars)); letters = lines.joinToString(""); shown = 0
        invalidate()
    }
    /** Pixel height that fits all the lines. */
    fun boxHeight(): Int = (44f * k + maxOf(0, lines.size - 1) * 40f * k + 7 * cell).roundToInt()
    private val p = Paint().apply { style = Paint.Style.FILL; color = Color.WHITE }
    private val bp = Paint().apply { style = Paint.Style.STROKE; color = Color.WHITE; strokeWidth = 3f * k }
    override fun onDraw(c: Canvas) {
        p.color = 0xFF08080C.toInt(); c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), p)
        c.drawRect(1.5f * k, 1.5f * k, width - 1.5f * k, height - 1.5f * k, bp)
        p.color = Color.WHITE
        var left = shown
        var word = -1
        lines.forEachIndexed { i, line ->
            val x0 = (width - (line.length * 6 - 1) * cell) / 2
            val y0 = (22f * k + i * 40f * k).roundToInt()
            val n = left.coerceIn(0, line.length); left -= line.length
            for (j in line.indices) {
                if (line[j] != ' ' && (j == 0 || line[j - 1] == ' ')) word++
                val on = line[j] != ' ' && word == lit
                if (on) { p.color = 0xFFD0E286.toInt(); c.drawRect(x0 + (j * 6 - .5f) * cell, (y0 - cell).toFloat(), x0 + (j * 6 + 5.5f) * cell, (y0 + 8 * cell).toFloat(), p) }
                if (!on && j >= n) continue
                p.color = if (on) 0xFF282818.toInt() else Color.WHITE
                FONT[line[j]]?.split(' ')?.forEachIndexed { ry, row ->
                    row.forEachIndexed { rx, bit ->
                        if (bit == '1') c.drawRect((x0 + (j * 6 + rx) * cell).toFloat(), (y0 + ry * cell).toFloat(), (x0 + (j * 6 + rx + 1) * cell).toFloat(), (y0 + (ry + 1) * cell).toFloat(), p)
                    }
                }
            }
            p.color = Color.WHITE
            if (i == lines.size - 1 && shown >= letters.length) { // done: the cursor block blinks after the last letter
                if ((SystemClock.uptimeMillis() / 450) % 2 == 0L) { val cx = x0 + line.length * 6 * cell; c.drawRect(cx.toFloat(), y0.toFloat(), (cx + 2 * cell).toFloat(), (y0 + 7 * cell).toFloat(), p) }
                postInvalidateDelayed(450)
            }
        }
    }
}

/** Generated blip: a 28 ms square-wave burst with a falling envelope, one per letter, peak [amp] of 32767. Silent / vibrate ringer mode = no blip at all. */
internal class Blip(ctx: Context, private val amp: Int) {
    private val audio = ctx.getSystemService(AudioManager::class.java)
    private var track: AudioTrack? = null

    fun audible(): Boolean = audio?.ringerMode == AudioManager.RINGER_MODE_NORMAL

    private fun makeTrack(): AudioTrack? = try {
        val rate = 22050; val n = rate * 28 / 1000
        val buf = ShortArray(n) { i -> ((if ((i * 880.0 / rate) % 1.0 < .5) 1 else -1) * amp * (1.0 - i.toDouble() / n)).toInt().toShort() }
        AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(n * 2).setTransferMode(AudioTrack.MODE_STATIC).build().also { it.write(buf, 0, n) }
    } catch (e: Exception) { Log.w("VoiceMergePoc", "tutorial blip unavailable: ${e.javaClass.simpleName}"); null }

    fun play() {
        if (!audible()) return
        val t = track ?: makeTrack().also { track = it } ?: return
        try { t.stop(); t.reloadStaticData(); t.play() } catch (e: Exception) { t.release(); track = null }
    }

    fun release() { track?.release(); track = null }
}
