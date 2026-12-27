// Copyright 2026 MTs0ra, GPL-3.0-or-later
package com.voicemerge.poc

import android.content.ClipboardManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.Toast
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin

// Build 46: the Notebook has NO window. This transparent full-screen view sits over the home scene and draws only the text (with
// band and word), the Paste / Play-Pause hexagons, the X and "Catch up". Open: the buttons pop out of the Notebook hexagon and fan
// to their places, then the text fades in; close plays the same thing backwards. (The file keeps its old name.)
// A touch that hits none of the Notebook's own controls is NOT taken (returns false on DOWN), so the scene underneath gets it:
// tap the hexagon again / another prop / empty scene closes or switches.
// [k] = pixels per concept-art unit; (hexX, hexY) = centre of the Notebook hexagon prop in scene units.
class NotebookWindow(
    ctx: Context, private val k: Float, private val hexX: Float, private val hexY: Float,
    private val props: FloatArray, // cassette x, boombox x, top of the taller... higher of the two props (scene units)
    private val save: Boolean = true, // false = this book's reads never go to History (the tutorial's sample text)
    private val onProgress: (Float) -> Unit, private val onClose: () -> Unit,
) : View(ctx) {
    private val d = resources.displayMetrics.density
    private fun dp(v: Float) = v * d

    private val night = Theme.isNight(ctx) // MainActivity rebuilds this window after a theme change (it is hidden then)

    /** Called once the close has fully played and the view went GONE (the tutorial's book is then removed from the tree). */
    var onGone: (() -> Unit)? = null
    /** Called right before this book asks for a read (the tutorial quiets its guide first, so two voices never overlap). */
    var onRead: (() -> Unit)? = null
    /** Tutorial: only the text area reacts (scroll, tap a word, 3..5 rows are read) and Pause / Play during that read. */
    var rowsOnly = false
    /** Tutorial book only: scene units the text area starts lower, leaving room for the tutorial's caption. Set before the text. */
    var textDrop = 0f
    private val btnFill = if (night) 0xFF1B2030.toInt() else 0xFFF6E4D0.toInt()
    private val line = if (night) 0xFF3A4055.toInt() else 0xFFC98A5E.toInt()
    private val ink = if (night) 0xFFEEF1F8.toInt() else 0xFF2E241E.toInt()
    private val ink2 = if (night) 0xFF9AA3BB.toInt() else 0xFF7A6050.toInt()
    private val edge = if (night) 0xFF72C7BA.toInt() else 0xFF2F8C80.toInt()

    // Build 47: the concept's reading look: Selawik (OFL, bundled; the free Segoe UI twin) at 40 units, line 1.8 em, pill band.
    private val reader = ReadingRenderer(k, 40f, 1.5f, Typeface.createFromAsset(ctx.assets, "fonts/selawik.ttf"), 1.8f, true)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = dp(15f); typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER }
    private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = dp(10.5f); typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER }
    private val hint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = dp(16f); textAlign = Paint.Align.CENTER }
    private val path = Path()
    private val maskPaint = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT) }
    private val pagePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var pageBmp: Bitmap? = null
    private var pageKey = 0

    // Build 48, light mode: a soft, slightly translucent sepia page with blurred edges (built once per size at half resolution).
    private fun page(): Bitmap {
        val key = width * 31 + height
        pageBmp?.let { if (pageKey == key) return it }
        val bw = width / 2; val bh = height / 2
        val b = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        val s = kk / 2f
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xD8E8D2AC.toInt(); maskFilter = BlurMaskFilter(26f * s, BlurMaskFilter.Blur.NORMAL) }
        val r = RectF(ox / 2 + 28f * s, oy / 2 + 70f * s, ox / 2 + 692f * s, rowCy() / 2 - ph() / 2 - 10f * s)
        Canvas(b).drawRoundRect(r, 30f * s, 30f * s, p)
        pageBmp = b; pageKey = key
        return b
    }
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop

    private var text = ""
    private var session: ReadSession? = null
    private var loading = false // pasted text is being laid out
    private var pendingBefore: ReadSession? = null // set while a read was requested and its session has not appeared yet
    private var pending = false
    private var pendingStart = 0
    private var sent = "" // what the last read asked the engine to say: the whole text, or the tutorial's few rows of it

    // Open / close progress 0..1 (time driven, so it is smooth at any refresh rate). Buttons use 0..~.7, the text fades in .6..1.
    private var p = 0f
    private var q = 0f // Build 53: book + page progress 0..1 (open 1.0 s, close 0.56 s); p keeps driving the buttons at their old speed
    private var target = 0f
    private var lastNs = 0L

    private var hit = 0 // 1 close, 2 paste, 3 start/pause, 4 text (scroll / tap a word), 5 catch up, 0 elsewhere
    private var downX = 0f
    private var downY = 0f
    private var lastY = 0f
    private var moved = false

    private val running get() = pending || (session?.done == false)
    private val paused get() = !pending && TtsService.paused && running

    /** True while a read is running or paused (closing the Notebook ends it). */
    fun busy() = running

    private var xHidden = false // the close overlay draws the X while the Notebook shrinks away
    /** [instant] = no opening motion ("Remove animations"): the book is open at once. */
    fun open(instant: Boolean = false) { target = 1f; lastNs = 0L; xHidden = false; if (instant) { p = 1f; q = 1f }; visibility = VISIBLE; invalidate() }
    fun close(instant: Boolean = false) { TtsService.dropHeads(); target = 0f; lastNs = 0L; xHidden = true; if (instant) { p = 0f; q = 0f }; invalidate() }
    /** Open or opening (not closing or closed). */
    fun shown() = target == 1f
    /** Fully open: every control and the text area take touches. */
    fun ready() = target == 1f && q >= 1f
    /** Screen centre of the X (this view fills the screen, so view-local == window coords). */
    fun closeCenterOnScreen(): FloatArray { val l = IntArray(2); getLocationOnScreen(l); return floatArrayOf(l[0] + closeT()[0], l[1] + closeT()[1]) }

    // Geometry (px, view-local = screen). Scene units map as ox + u*kk.
    private val kk get() = max(width / 720f, height / 1560f)
    private val ox get() = (width - 720f * kk) / 2
    private val oy get() = height - 1560f * kk
    private fun pw() = dp(40f) // half width of the elongated hexagon buttons
    private fun ph() = dp(21f) // half height
    private fun rowCy() = oy + (props[2] - 14f) * kk - ph() // Paste / Play sit right above the cassette and the boombox
    private fun hexC() = floatArrayOf(ox + hexX * kk, oy + hexY * kk)
    private fun pasteT() = floatArrayOf(ox + props[0] * kk, rowCy()) // above the cassette
    private fun playT() = floatArrayOf(ox + props[1] * kk, rowCy()) // above the boombox
    private fun closeT() = floatArrayOf(ox + 654f * kk, oy + 150f * kk) // inside the dark hollow of the crescent moon (right of its centre)
    private fun closeR() = dp(CloseX.R_DP)
    private fun catchR() = dp(34f)
    private fun catchC() = floatArrayOf(width / 2f, rowCy() - ph() - dp(10f) - catchR() * .866f)
    private fun textL() = ox + 50f * kk // concept column x 50..670
    private fun textT() = oy + (95f + textDrop) * kk // starts high; the first lines are shorter so they stay clear of the moon
    private fun textW() = (620f * kk).toInt()
    private fun textH() = rowCy() - ph() - dp(14f) - textT()
    private fun applyIndent() { // moon spans x 573..679, y 86..211 units
        reader.indentLines = if (textDrop > 0f) 0 else Math.ceil(((215f - 95f) / 72f).toDouble()).toInt() // dropped text starts below the moon
        reader.indentPx = ((670f - 559f) * kk).toInt()
    }

    private fun ease(u: Float): Float { val c = u.coerceIn(0f, 1f); val v = 1f - c; return 1f - v * v * v }
    private fun btnE(i: Float) = ease((p - i * .4f) / .2f) // i = stagger (paste first, then play, then X); Build 52: pop-in about 0.3 s faster
    private fun textA() = ease((q - .65f) / .35f) // Build 53: the page grows out of the open book (Paste / Play / X pop from p = 0 as before)

    /** Build 53: the hexagon pops away (0 = there, 1 = gone) as soon as the closed book appears, and comes back as it vanishes. */
    fun hexAway() = if (q > 0f) 1f else 0f // the scene book hides the moment this window's book takes over

    // Build 53: the book is a hand-authored pixel sprite sheet (res/drawable-nodpi/book_day|night.png, 16 frames of 43x34, nearest neighbour).
    // q (0..1 over 1.0 s): closed 0..0.1, cover swings open frames 1..8 over 0.1..0.4, riffle frames 10..15 over 0.4..0.65, then the page
    // grows out while the open book (frame 9) stays behind it. Closing plays q backwards (0.56 s).
    private val pxp = Paint().apply { isFilterBitmap = false } // nearest neighbour (filtering is on by default since Android 10)
    private val HEX_R_U = 44f // = SceneView.HEX_R: the scene book's bottom rests 2 units into the basalt stone's top (hexCy already includes BOOK_LIFT)
    private val sheetOpts = android.graphics.BitmapFactory.Options().apply { inScaled = false }
    private val bookDay by lazy { android.graphics.BitmapFactory.decodeResource(resources, R.drawable.book_day, sheetOpts) }
    private val bookNight by lazy { android.graphics.BitmapFactory.decodeResource(resources, R.drawable.book_night, sheetOpts) }
    private val srcR = android.graphics.Rect()
    private val dstR = RectF()
    // Round 4: 43x34 frames, 16 in the sheet: 0 closed, 1..8 cover lifts and turns (eased), 9 open, 10..15 riffle. One fixed box:
    // the closed book is the right half (spine 12 art px left of the box centre) and slides to the box centre as it opens.
    private fun turnU() = ((q - .1f) / .3f).coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }
    private fun bookFrame(): Int = when {
        q < .1f -> 0
        q < .4f -> 1 + (turnU() * 8f).toInt().coerceAtMost(7)
        q < .65f -> 10 + ((q - .4f) / .25f * 6f).toInt().coerceAtMost(5)
        else -> 9
    }
    private var settle = 0 // after the close finishes the closed book is drawn for 2 more frames so the scene's own copy takes over with no blink
    private fun drawBook(c: Canvas) {
        val hc = hexC()
        val s = SceneView.BOOK_S * kk
        val bottom = hc[1] + (HEX_R_U + 2f + 3f * SceneView.BOOK_S) * kk
        val f = bookFrame()
        val bw = SceneView.BOOK_W; val bh = SceneView.BOOK_H
        val left = hc[0] - (SceneView.BOOK_CX - (SceneView.BOOK_CX - bw / 2f) * turnU()) * s
        srcR.set(f * bw, 0, f * bw + bw, bh)
        dstR.set(left, bottom - bh * s, left + bw * s, bottom)
        c.drawBitmap(if (night) bookNight else bookDay, srcR, dstR, pxp)
    }

    private fun pos(from: FloatArray, to: FloatArray, e: Float, arc: Float) =
        floatArrayOf(from[0] + (to[0] - from[0]) * e, from[1] + (to[1] - from[1]) * e - arc * sin(PI.toFloat() * e))

    private fun pastePos() = pos(hexC(), pasteT(), btnE(0f), dp(26f))
    private fun playPos() = pos(hexC(), playT(), btnE(.05f), dp(26f))
    private fun closePos() = pos(hexC(), closeT(), btnE(.12f), dp(26f))

    /** Debug hook: set the text (and optionally start reading it). */
    fun load(t: String, autostart: Boolean) {
        if (width == 0) { post { load(t, autostart) }; return }
        if (running) TtsService.end(context)
        setText(t, 0L) { if (autostart) startAt(0) }
    }

    private fun adopt() {
        val before = pendingBefore // null is valid: the first read after the process started has no earlier session
        val cur = TtsService.current
        if (cur != null && cur !== before && cur.text == sent) {
            session = cur
            reader.set(cur, text, null, if (pendingStart > 0) pendingStart else -1)
            pending = false
            pendingBefore = null
        }
    }

    // One button: fades and scales in from the hexagon (e = 0..1), drawn by [body] around its centre.
    private inline fun button(c: Canvas, at: FloatArray, e: Float, body: () -> Unit) {
        if (e <= 0f) return
        c.save()
        c.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), (e * 255).toInt())
        val s = .25f + .75f * e
        c.scale(s, s, at[0], at[1])
        body()
        c.restore()
        c.restore()
    }

    override fun onDraw(c: Canvas) {
        val now = SystemClock.elapsedRealtime() * 1_000_000L
        if (lastNs != 0L && (p != target || q != target)) {
            val dt = (now - lastNs) / 1e9f
            p = if (target > p) minOf(target, p + dt / .66f) else maxOf(target, p - dt / .56f)
            q = if (target > q) minOf(target, q + dt / 1.0f) else maxOf(target, q - dt / .56f)
        }
        lastNs = now
        onProgress(p)
        if (p == 0f && q == 0f && target == 0f) {
            if (settle < 2) { settle++; drawBook(c); postInvalidateOnAnimation(); return }
            settle = 0; visibility = GONE; onGone?.invoke(); return
        }
        if (pending) adopt()
        val w = width.toFloat()
        val h = height.toFloat()

        var more = pending || loading || TtsService.playing() || p != target || q != target
        drawBook(c) // behind the reading page

        val ta = textA()
        if (ta > 0f) {
            c.save()
            val hc = hexC(); val ps = .3f + .7f * ta
            c.scale(ps, ps, hc[0], hc[1]) // the page grows out of the book
            if (!night) { pagePaint.alpha = (ta * 255).toInt(); c.drawBitmap(page(), null, RectF(0f, 0f, w, h), pagePaint) } // light mode only: sepia page behind the text
            c.saveLayerAlpha(0f, 0f, w, h, (ta * 255).toInt())
            if (loading) {
                hint.color = ink
                c.drawText("Loading…", w / 2, textT() + dp(40f), hint)
            } else if (text.isEmpty()) {
                hint.color = ink2
                c.drawText("Tap Paste to bring in text", w / 2, h / 2 - dp(30f), hint)
            } else {
                reader.autoScroll = !paused
                more = reader.draw(c, textL(), textT(), textW(), textH(), night) || more
            }
            if (pending) {
                hint.color = ink2
                c.drawText("Preparing the voice…", w / 2, textT() - dp(6f), hint)
            }
            // Moon: text and band fade out softly before they reach the moon's height, on the strip the moon occupies.
            // At the top of the text the first lines are already shortened around the moon, so no fade; the moment the text scrolls,
            // everything at the moon's height fades out (full width, never cutting a word at a hard edge).
            val s = if (text.isEmpty()) 0f else reader.scrollPos().coerceIn(0f, 1f)
            if (s > 0f) {
                maskPaint.shader = LinearGradient(0f, oy + 205f * kk, 0f, oy + 255f * kk, ((s * 255).toInt() shl 24), 0, Shader.TileMode.CLAMP)
                c.drawRect(0f, oy + 40f * kk, w, oy + 255f * kk, maskPaint)
            }
            // Catch up: only when the reader scrolled away from the line being read.
            val dir = if (text.isEmpty()) 0 else reader.catchUpDir()
            if (dir != 0) {
                val cc = catchC()
                hexagon(c, cc[0], cc[1], catchR(), (btnFill and 0x00FFFFFF) or 0xE6000000.toInt(), edge and 0x00FFFFFF or 0x99000000.toInt(), dp(1.8f))
                fill.color = ink2
                val ay = cc[1] - dp(13f)
                val a = dp(6f)
                path.rewind()
                if (dir < 0) { path.moveTo(cc[0], ay - a * .7f); path.lineTo(cc[0] - a, ay + a * .7f); path.lineTo(cc[0] + a, ay + a * .7f) }
                else { path.moveTo(cc[0], ay + a * .7f); path.lineTo(cc[0] - a, ay - a * .7f); path.lineTo(cc[0] + a, ay - a * .7f) }
                path.close()
                c.drawPath(path, fill)
                small.color = ink2
                c.drawText("Catch up", cc[0], cc[1] + dp(14f), small)
            }
            c.restore()
            c.restore()
        }
        // X: small dim hexagon that sits wholly inside the dark hollow of the crescent moon.
        val x = closePos()
        if (!xHidden) button(c, x, btnE(.12f)) {
            hexagon(c, x[0], x[1], closeR(), (btnFill and 0x00FFFFFF) or 0xB0000000.toInt(), line, dp(1.4f), -90.0)
            stroke.color = ink2; stroke.strokeWidth = dp(1.6f)
            val q = closeR() * .36f
            c.drawLine(x[0] - q, x[1] - q, x[0] + q, x[1] + q, stroke)
            c.drawLine(x[0] - q, x[1] + q, x[0] + q, x[1] - q, stroke)
        }

        val pc = pastePos()
        button(c, pc, btnE(.05f)) { // same stagger as Play, so both hexagons are the same size at every frame
            pillHex(c, pc[0], pc[1], btnFill, edge, dp(2f))
            label.color = ink
            c.drawText("Paste", pc[0], pc[1] + dp(5f), label)
        }

        val pl = playPos()
        button(c, pl, btnE(.05f)) {
            pillHex(c, pl[0], pl[1], btnFill, edge, dp(2f))
            val cx = pl[0]
            val cy = pl[1]
            fill.color = ink
            if (running && !paused) { // Pause: two bars
                c.drawRect(cx - dp(9f), cy - dp(11f), cx - dp(2.5f), cy + dp(11f), fill)
                c.drawRect(cx + dp(2.5f), cy - dp(11f), cx + dp(9f), cy + dp(11f), fill)
            } else { // Start: triangle (idle, finished or paused)
                path.rewind()
                path.moveTo(cx - dp(7.5f), cy - dp(12f)); path.lineTo(cx + dp(12f), cy); path.lineTo(cx - dp(7.5f), cy + dp(12f))
                path.close()
                c.drawPath(path, fill)
            }
        }
        if (more) postInvalidateOnAnimation()
    }

    // Regular flat-top hexagon (points left and right, like the home screen's prop): fill, then outline.
    private fun hexagon(c: Canvas, cx: Float, cy: Float, r: Float, fillCol: Int, lineCol: Int, lw: Float, startDeg: Double = 0.0) {
        path.rewind()
        for (i in 0 until 6) {
            val a = Math.toRadians(startDeg + 60.0 * i)
            val px = cx + r * Math.cos(a).toFloat(); val py = cy + r * Math.sin(a).toFloat()
            if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        path.close()
        fill.color = fillCol
        c.drawPath(path, fill)
        stroke.color = lineCol; stroke.strokeWidth = lw
        c.drawPath(path, stroke)
    }

    // Elongated flat hexagon (pointed left and right): the Paste / Play buttons.
    private fun pillHex(c: Canvas, cx: Float, cy: Float, fillCol: Int, lineCol: Int, lw: Float) {
        val w = pw(); val h = ph(); val i = h * .85f
        path.rewind()
        path.moveTo(cx - w, cy); path.lineTo(cx - w + i, cy - h); path.lineTo(cx + w - i, cy - h)
        path.lineTo(cx + w, cy); path.lineTo(cx + w - i, cy + h); path.lineTo(cx - w + i, cy + h)
        path.close()
        fill.color = fillCol
        c.drawPath(path, fill)
        stroke.color = lineCol; stroke.strokeWidth = lw
        c.drawPath(path, stroke)
    }

    // Build 49 fix: touch target is invisible padding around the unchanged hexagon: 104 x 56 dp (was ~84 x 52), well over 48 dp each way.
    private fun inPill(x: Float, y: Float, c: FloatArray) = kotlin.math.abs(x - c[0]) <= pw() + dp(12f) && kotlin.math.abs(y - c[1]) <= ph() + dp(7f)
    private fun inHex(x: Float, y: Float, c: FloatArray, r: Float) = hypot(x - c[0], y - c[1]) <= r * 1.1f

    private fun hitAt(x: Float, y: Float): Int {
        if (target < 1f) return 0 // closing: nothing is tappable, the scene gets the touch
        if (rowsOnly) return when {
            running && inPill(x, y, playT()) -> 3
            q >= 1f && x >= textL() && x <= textL() + textW() && y >= textT() && y <= textT() + textH() -> 4
            else -> 0
        }
        // Build 52: each button is tappable as soon as it has popped in (it used to wait for the whole 0.66 s opening)
        if (btnE(.12f) > .3f && hypot(x - closeT()[0], y - closeT()[1]) <= dp(26f)) return 1
        if (btnE(0f) > .3f && inPill(x, y, pasteT())) return 2
        if (btnE(.05f) > .3f && inPill(x, y, playT())) return 3
        if (q < 1f) return 0
        if (text.isNotEmpty() && reader.catchUpDir() != 0 && inHex(x, y, catchC(), catchR())) return 5
        if (x >= textL() && x <= textL() + textW() && y >= textT() && y <= textT() + textH()) return 4
        return 0
    }

    // Build 51: Android only lets a focused window read the clipboard, so wait for focus (and retry an empty read) up to 4 x 60 ms.
    // Pasting while a read runs ends it and starts the new text. Logs: ms and counts only, never text.
    private fun paste(tries: Int = 0, tapMs: Long = SystemClock.elapsedRealtime()) {
        val c0 = SystemClock.elapsedRealtime()
        val focus = hasWindowFocus()
        val clip = if (focus) context.getSystemService(ClipboardManager::class.java).primaryClip else null
        val t = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty()
        val clipMs = SystemClock.elapsedRealtime() - c0
        Log.i("VoiceMergePoc", "paste: try=$tries focus=$focus clipMs=$clipMs chars=${t.length}")
        if (t.isEmpty()) {
            if (tries < 4) { postDelayed({ paste(tries + 1, tapMs) }, 60); return }
            Toast.makeText(context, "Clipboard has no text.", Toast.LENGTH_SHORT).show(); return
        }
        val again = running // a read is running or paused: it ends, the new text starts
        if (again) TtsService.end(context)
        TtsService.dropHeads() // the last paste's prepared start
        setText(t, tapMs) { if (again) startAt(0) else TtsService.prepareStart(context, t) } // so Play starts at once; History only on Play
    }

    /** Tutorial book: prepares the first sentence or two from the start of every visible row, so a tapped row starts at once. */
    fun prepareRows() {
        if (text.isEmpty() || loading) return
        val first = reader.lineOf(0)
        for (row in first until first + visLines()) {
            val start = reader.lineStart(row)
            if (text.substring(start, maxOf(start, reader.lineEnd(row))).isBlank()) continue
            TtsService.prepareStart(context, text.substring(0, tourEnd(start)).trim(), start, chars = 1)
        }
    }

    private fun setText(t: String, tapMs: Long = 0L, then: (() -> Unit)? = null) {
        loading = true
        invalidate()
        applyIndent()
        val w = textW()
        Thread {
            val p0 = SystemClock.elapsedRealtime()
            val pre = reader.prepare(t, w)
            val prepMs = SystemClock.elapsedRealtime() - p0
            post {
                if (tapMs > 0L) Log.i("VoiceMergePoc", "paste: prepareMs=$prepMs tap->shown ms=${SystemClock.elapsedRealtime() - tapMs} chars=${t.length}")
                text = t
                session = null
                reader.set(null, t, pre)
                loading = false
                invalidate()
                then?.invoke()
            }
        }.start()
    }

    // Reads the text from char offset `start` (0 = from the beginning). Drops a running, paused or finished read.
    private fun startAt(start: Int) {
        pendingBefore = TtsService.current
        pendingStart = start
        pending = true
        session = null
        reader.set(null, text, null, if (start > 0) start else -1)
        onRead?.invoke()
        sent = if (rowsOnly) text.substring(0, tourEnd(start)).trim() else text // the service trims what it gets
        TtsService.speak(context, sent, start, save)
        invalidate()
    }

    // Tutorial: a tap reads 3 to 5 rows, never the whole story. Ends at the first sentence end in rows 3..5, else after row 4.
    private fun tourEnd(start: Int): Int {
        val first = reader.lineOf(start)
        val from = reader.lineStart(first + 2)
        val limit = reader.lineEnd(first + 4)
        for (i in max(from, start) until minOf(limit, text.length)) if (text[i] in ".!?") return i + 1
        return reader.lineEnd(first + 3).coerceIn(minOf(start + 1, text.length), text.length)
    }

    // ---- Tutorial book only (MainActivity's own Notebook never calls these). Rects are view-local px.
    fun pasteRect(): RectF = pasteT().let { RectF(it[0] - pw(), it[1] - ph(), it[0] + pw(), it[1] + ph()) }
    fun closeRect(): RectF = closeT().let { val r = closeR(); RectF(it[0] - r, it[1] - r, it[0] + r, it[1] + r) }
    fun textRect(): RectF = RectF(textL(), textT(), textL() + textW(), textT() + textH())
    fun playRect(): RectF = playT().let { RectF(it[0] - pw(), it[1] - ph(), it[0] + pw(), it[1] + ph()) }
    /** The last read this book asked for has been said to its end. */
    fun readFinished() = !pending && session?.done == true
    private fun visLines() = max(1, (textH() / reader.lineHeight()).toInt())
    /** Bottom of the rows the page shows (the text area's top while it is empty). */
    fun rowsBottom(): Float = if (text.isEmpty()) textT() else textT() + minOf(textH(), visLines() * reader.lineHeight())

    /** Shows [t] as plain text (empty = the empty page), nothing read; [then] runs once it is laid out. Never touches the clipboard. */
    fun tourText(t: String, then: (() -> Unit)? = null) {
        if (loading || (t.isNotEmpty() && width == 0)) { postDelayed({ tourText(t, then) }, 16L); return }
        if (t == text) { then?.invoke(); return }
        if (t.isEmpty()) { text = ""; session = null; reader.set(null, ""); invalidate(); then?.invoke(); return }
        setText(t, 0L, then)
    }

    /** The story stands still with its first row and first word highlighted: a made-up, already finished session at frame 0
     * (the voice engine is not used, nothing moves). */
    fun tourMark() {
        if (text.isEmpty() || loading) return
        endTourRead()
        val ses = ReadSession(text)
        ses.chunks.add(Chunk(0, text.length, 0L, 1, longArrayOf(0L, 1L)))
        ses.head = { 0L }
        ses.done = true
        session = null
        reader.set(ses, text)
        invalidate()
    }

    /** Ends this book's read at once, also one still being prepared. Sends no intent, so it is safe from onStop. */
    fun endTourRead() {
        if (running) TtsService.endNow()
        pending = false
        pendingBefore = null
        invalidate()
    }

    private fun startPause() {
        when {
            pending -> {} // the voice is being prepared: nothing to pause yet
            paused -> TtsService.pause(context, false)
            running -> TtsService.pause(context, true)
            text.isNotEmpty() && !loading -> startAt(0) // idle, or the text finished: read again from the beginning
        }
        invalidate()
    }

    private fun canScroll() = text.isNotEmpty() && !loading // drag works idle, paused and while reading
    private fun canTap() = text.isNotEmpty() && !loading && !pending // a clean tap on a word reads from it (also during a read: the new read replaces it)

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                hit = hitAt(e.x, e.y)
                if (hit == 0) return false // not ours: the scene underneath handles it (hexagon again, props, empty scene)
                downX = e.x; downY = e.y; lastY = e.y; moved = false
            }
            MotionEvent.ACTION_MOVE -> {
                if (!moved && hypot(e.x - downX, e.y - downY) > slop) {
                    moved = true // past the touch slop: this gesture is a drag and can never become a tap
                    if (hit == 4 && canScroll()) reader.dragStart()
                }
                if (moved && hit == 4 && canScroll()) {
                    reader.scrollBy(-(e.y - lastY) / reader.lineHeight())
                    lastY = e.y
                    invalidate()
                }
            }
            MotionEvent.ACTION_CANCEL -> { if (moved && hit == 4) reader.dragEnd(); moved = true; invalidate() }
            MotionEvent.ACTION_UP -> if (moved) { if (hit == 4) reader.dragEnd(); invalidate() } else when (hit) {
                1 -> onClose()
                2 -> if (!loading) paste() // Build 51: also while a read runs (it ends, the pasted text starts)
                3 -> startPause()
                5 -> { reader.catchUp(); invalidate() }
                4 -> {
                    val ch = if (text.isEmpty()) -1 else reader.charAt(e.x, e.y)
                    // The tutorial's book starts a tapped row at the row's beginning (those starts are prepared); the real one at the word.
                    if (ch >= 0) { if (canTap()) startAt(if (rowsOnly) reader.lineStart(reader.lineOf(ch)) else ch) } else if (!loading) onClose() // empty space: close
                }
            }
        }
        return true
    }
}
