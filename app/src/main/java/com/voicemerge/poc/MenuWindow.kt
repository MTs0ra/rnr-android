// Copyright 2026 MTs0ra, GPL-3.0-or-later
package com.voicemerge.poc

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.provider.Settings
import android.text.SpannableString
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.ImageSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import kotlin.math.hypot
import kotlin.math.roundToInt

private class Pal(val panel: Int, val panel2: Int, val line: Int, val text: Int, val text2: Int, val acc: Int)

// Concept-art shapes: chamfered window (all four corners cut) and the hexagonal "lozenge" (points left and right).
internal class Loz(private val fill: Int, private val stroke: Int, private val pt: Float, private val sw: Float, private val chamfer: Boolean = false) : Drawable() {
    private val path = Path()
    private val f = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = fill }
    private val s = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = stroke; strokeWidth = sw }

    override fun onBoundsChange(b: android.graphics.Rect) {
        val l = b.left + sw / 2; val t = b.top + sw / 2; val r = b.right - sw / 2; val bt = b.bottom - sw / 2
        val m = (t + bt) / 2
        path.reset()
        if (chamfer) {
            path.moveTo(l + pt, t); path.lineTo(r - pt, t); path.lineTo(r, t + pt); path.lineTo(r, bt - pt)
            path.lineTo(r - pt, bt); path.lineTo(l + pt, bt); path.lineTo(l, bt - pt); path.lineTo(l, t + pt)
        } else {
            val p = minOf(pt, (r - l) / 2)
            path.moveTo(l + p, t); path.lineTo(r - p, t); path.lineTo(r, m); path.lineTo(r - p, bt); path.lineTo(l + p, bt); path.lineTo(l, m)
        }
        path.close()
    }

    override fun draw(c: Canvas) { c.drawPath(path, f); c.drawPath(path, s) }
    override fun setAlpha(a: Int) { f.alpha = a }
    override fun setColorFilter(cf: ColorFilter?) {}
    @Deprecated("required override") override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/**
 * Build 56: the voice list inside the scrolling Settings page. A finger that lands on it scrolls only the list; anywhere else scrolls the page.
 * (The old touch listener never ran for a finger on a tile, because the tile takes the touch first, so the page behind won the drag.)
 * Its own bar on the right is always visible and gets thicker while the list is held.
 */
private class ListScroll(ctx: Context, private val k: Float, private val bar: Int, private val track: Int) : ScrollView(ctx) {
    private val bp = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private var held = false

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { parent.requestDisallowInterceptTouchEvent(true); held = true; invalidate() }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { held = false; invalidate() }
        }
        return super.dispatchTouchEvent(e)
    }

    override fun dispatchDraw(c: Canvas) {
        super.dispatchDraw(c)
        val all = (getChildAt(0)?.height ?: 0) + paddingTop + paddingBottom
        if (all <= height) return
        val m = 22f * k; val x = width - 14f * k; val len = height - 2 * m
        val th = maxOf(44f * k, len * height / all)
        val top = scrollY + m + (len - th) * (scrollY.toFloat() / (all - height)).coerceIn(0f, 1f) // the canvas moves with the content
        bp.strokeWidth = 4f * k; bp.color = track; c.drawLine(x, scrollY + m, x, scrollY + m + len, bp)
        bp.strokeWidth = (if (held) 11f else 7f) * k; bp.color = bar; c.drawLine(x, top, x, top + th, bp)
    }
}

/**
 * Settings / History window (Build 36). Sized in the scene's concept-art units: [k] pixels per unit.
 * Settings: Voice (28 English voices, scrolling list, per-voice sample with word highlight), Speed 0.8x-2.0x,
 * Languages (English active), Read clipboard, Allow floating widget (only while not granted).
 * History: placeholder until Build 37.
 */
class MenuWindow(ctx: Context, private val k: Float, private val onClose: () -> Unit, private val onTheme: (Boolean) -> Unit = {}, private val onShowToggle: (Boolean) -> Unit = {}, private val onShowInfo: (Boolean) -> Unit = {}, private val onOpenTutorial: () -> Unit = {}) : FrameLayout(ctx) {
    private val night = Theme.isNight(ctx) // MainActivity rebuilds this window after a theme change
    private val p = if (night) Pal(0xFF262B39.toInt(), 0xFF1B2030.toInt(), 0xFF3A4055.toInt(), 0xFFEEF1F8.toInt(), 0xFF9AA3BB.toInt(), 0xFF4FA79A.toInt())
        else Pal(0xFFFDF4E8.toInt(), 0xFFF6E4D0.toInt(), 0xFFC98A5E.toInt(), 0xFF2E241E.toInt(), 0xFF7A6050.toInt(), 0xFF2F8C80.toInt())
    private val edge = if (night) 0xFF72C7BA.toInt() else 0xFF2F8C80.toInt()
    private val ui = Handler(Looper.getMainLooper())

    private fun u(v: Float) = (v * k).roundToInt()
    private fun tv(text: String, size: Float, color: Int, bold: Boolean = false) = TextView(context).apply {
        this.text = text; setTextSize(TypedValue.COMPLEX_UNIT_PX, size * k); setTextColor(color)
        if (bold) typeface = android.graphics.Typeface.DEFAULT_BOLD
        includeFontPadding = false
    }
    private fun loz(fill: Int, pt: Float = 36f, stroke: Int = p.line) = Loz(fill, stroke, pt * k, 2f * k)

    private val tabs = arrayOfNulls<TextView>(2)
    private val historyPage = FrameLayout(ctx)
    private val settingsPage = ScrollView(ctx)
    private val voiceName: TextView
    private val voiceList = ListScroll(ctx, k, edge, p.line)
    private val voiceTiles = ArrayList<LinearLayout>()
    private val voiceChev: TextView
    private val voiceRow: LinearLayout
    private val voicePlays = ArrayList<TextView>() // the tiles' play buttons, by sid
    private val rowPlay: TextView
    private var loadingSid = -1 // the sample asked for and not yet audible; -1 = none
    private var previewSid = -1 // Build 56: the voice being tried out; -1 = none. Only lockIn() saves a voice
    private var lockFx: VoiceLockFx? = null
    private val speedValue: TextView
    private val speedRow: View // the speed box: taps inside it never close it
    private val speedOpts: View // the slider part; visible = the box is open
    private val speedSeek: View
    private var speedFx: VoiceLockFx? = null // separate from lockFx: neither animation cancels the other
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var outTap = false // this gesture is still a tap outside the open speed box
    private var touchCancelled = false
    private val langList = LinearLayout(ctx)
    private val langRow: View
    private val themeRow: View
    private val showRow: View // tutorial highlights: "Theme button on home screen", "Show info button", "Open tutorial"
    private val infoRow: View
    private val tutorialRow: View
    private var voiceTarget = false // what voicesOpen() reports, also while the list is still sliding
    private var voiceAnim: ValueAnimator? = null
    private var partTop: View? = null // showPart: the row to bring to the page top (null = page top)
    private var partPending = false // showPart: scroll once the slide and the layout are done
    private var partTries = 0
    private val allowRow: View
    private val strip: TextView
    private var tab = 1
    private var closeView: View? = null
    /** Screen centre of the X, for the close animation. */
    fun closeCenterOnScreen(): FloatArray? = closeView?.let { val l = IntArray(2); it.getLocationOnScreen(l); floatArrayOf(l[0] + it.width / 2f, l[1] + it.height / 2f) }

    // Build 50 History
    private val histScroll = ScrollView(ctx)
    private val histCol = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val histEmpty = LinearLayout(ctx)
    private lateinit var histEmptyIcon: View
    private lateinit var histEmptyTitle: TextView
    private lateinit var histEmptyLine: TextView
    private var histKind = HistoryStore.READING
    private var unlocked = false // older entries (beyond FREE_ENTRIES) are open until the window closes
    private val subA: TextView // History sub-tabs: Reading, Dictation (tutorial highlight)
    private val subB: TextView
    private var pickSub: (Boolean) -> Unit = {} // true = Reading; set in init (declared before it, so this default does not overwrite it)
    private var lockRow: View? = null // the "older, tap to unlock" row of the current render; null = none

    // Build 68 Licences page; declared before init so the defaults do not overwrite what init sets
    private var licPage: FrameLayout? = null
    private lateinit var licHome: ScrollView
    private lateinit var licText: ScrollView
    private lateinit var licTextBody: TextView
    private lateinit var licTextTitle: TextView
    private lateinit var licUrlLine: TextView

    private val sampleText = "Hello, this is my voice."
    private var sampleReq = 0
    private var sampleWaitUntil = 0L
    private var sampleSes: ReadSession? = null
    private val poll = object : Runnable { override fun run() { tickSample() } }

    init {
        background = Loz((p.panel and 0x00FFFFFF) or 0xE8000000.toInt(), edge, 56f * k, 3f * k, true)
        isClickable = true // swallow touches so the scene underneath does not react

        // Tabs
        for (i in 0..1) {
            val t = tv(if (i == 0) "History" else "Settings", 30f, p.text2, true).apply {
                gravity = Gravity.CENTER
                setOnClickListener { showTab(i); if (i == 1) setVoiceList(false) } // switching to Settings from History is not the boombox: collapsed
            }
            tabs[i] = t
            // 150 wide, same centre as before: keeps the tab clear of the X's 48dp touch box
            addView(t, LayoutParams(u(150f), u(76f), Gravity.TOP or Gravity.START).apply { leftMargin = u(35f + 270f * i + 55f); topMargin = u(52f) })
        }
        val dens = ctx.resources.displayMetrics.density
        val closeHex = Path(); val closePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        val close = object : View(ctx) {
            override fun onDraw(c: Canvas) {
                val cx = width / 2f; val cy = height / 2f; val r = CloseX.R_DP * dens
                CloseX.hexPath(closeHex, cx, cy, r)
                closePaint.style = Paint.Style.FILL; closePaint.color = p.panel2; c.drawPath(closeHex, closePaint)
                closePaint.style = Paint.Style.STROKE; closePaint.strokeWidth = 1.4f * dens; closePaint.color = edge; c.drawPath(closeHex, closePaint)
                closePaint.strokeCap = Paint.Cap.ROUND; closePaint.strokeWidth = 1.6f * dens; closePaint.color = p.text
                CloseX.drawCross(c, cx, cy, r, closePaint)
            }
        }.apply { setOnClickListener { onClose() } }
        closeView = close
        val hit = (CloseX.HIT_DP * dens).roundToInt()
        addView(close, LayoutParams(hit, hit, Gravity.TOP or Gravity.END).apply { topMargin = u(14f); rightMargin = u(10f) })

        // History page (Build 50): Reading / Dictation sub-tabs over the saved reads of the last 24 h
        val sub = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_HORIZONTAL }
        subA = tv("Reading", 28f, 0xFFFFFFFF.toInt(), true).apply { gravity = Gravity.CENTER; background = loz(p.acc, 26f, p.acc) }
        subB = tv("Dictation", 28f, p.text2, true).apply { gravity = Gravity.CENTER; background = loz(p.panel2, 26f) }
        sub.addView(subA, LinearLayout.LayoutParams(u(230f), u(64f)).apply { rightMargin = u(10f) })
        sub.addView(subB, LinearLayout.LayoutParams(u(230f), u(64f)))
        fun pick(a: Boolean) {
            subA.background = loz(if (a) p.acc else p.panel2, 26f, if (a) p.acc else p.line); subA.setTextColor(if (a) 0xFFFFFFFF.toInt() else p.text2)
            subB.background = loz(if (a) p.panel2 else p.acc, 26f, if (a) p.line else p.acc); subB.setTextColor(if (a) p.text2 else 0xFFFFFFFF.toInt())
            histKind = if (a) HistoryStore.READING else HistoryStore.DICTATION
            renderHistory()
        }
        pickSub = { a -> pick(a) }
        subA.setOnClickListener { pick(true) }
        subB.setOnClickListener { pick(false) }
        historyPage.addView(sub, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, u(64f)).apply { topMargin = u(10f) })
        histScroll.addView(histCol)
        histScroll.isVerticalScrollBarEnabled = false
        histScroll.setOnTouchListener { v, _ -> v.parent.requestDisallowInterceptTouchEvent(true); false }
        historyPage.addView(histScroll, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT).apply { topMargin = u(88f); leftMargin = u(40f); rightMargin = u(40f) })
        // Empty state: icon, title, one line on what will appear. The Dictation tab stays in this state until a dictation feature exists.
        histEmpty.orientation = LinearLayout.VERTICAL; histEmpty.gravity = Gravity.CENTER
        histEmptyIcon = object : View(ctx) { // Build 51: a drawn pointy-top hexagon instead of the emoji box
            private val hp = Paint(Paint.ANTI_ALIAS_FLAG)
            private val hpath = Path()
            override fun onDraw(c: Canvas) {
                val r = minOf(width / 2f, height / 2f) - 3f * k
                val cx = width / 2f; val cy = height / 2f
                hpath.rewind()
                for (i in 0 until 6) { // first corner straight up
                    val a = Math.toRadians(-90.0 + 60.0 * i)
                    val x = cx + r * Math.cos(a).toFloat(); val y = cy + r * Math.sin(a).toFloat()
                    if (i == 0) hpath.moveTo(x, y) else hpath.lineTo(x, y)
                }
                hpath.close()
                hp.style = Paint.Style.FILL; hp.color = p.panel2; c.drawPath(hpath, hp)
                hp.style = Paint.Style.STROKE; hp.strokeWidth = 3f * k; hp.strokeJoin = Paint.Join.ROUND; hp.color = p.acc; c.drawPath(hpath, hp)
            }
        }
        histEmptyTitle = tv("", 32f, p.text, true).apply { gravity = Gravity.CENTER }
        histEmptyLine = tv("", 24f, p.text2).apply { gravity = Gravity.CENTER }
        histEmpty.addView(histEmptyIcon, LinearLayout.LayoutParams(u(120f), u(130f)))
        histEmpty.addView(histEmptyTitle, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = u(22f) })
        histEmpty.addView(histEmptyLine, LinearLayout.LayoutParams(u(440f), ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = u(10f) })
        historyPage.addView(histEmpty, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))

        // Settings page
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        fun rowLp(h: Float) = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, if (h > 0) u(h) else ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { leftMargin = u(40f); rightMargin = u(40f); topMargin = u(14f) }

        // Build 49: Light / Dark and show / hide the on-screen toggle, at the top
        val trow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(u(40f), 0, u(18f), 0); background = loz(p.panel2) }
        trow.addView(tv("Theme", 30f, p.text, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        // Item 14: left / right switch (Light left, Dark right); a tap flips it, no swiping
        val sw = FrameLayout(ctx).apply { background = loz(p.panel, 22f, p.line) }
        val knob = View(ctx).apply { background = loz(p.acc, 22f, p.acc); translationX = if (night) u(110f).toFloat() else 0f }
        sw.addView(knob, LayoutParams(u(110f), u(56f)))
        for (i in 0..1) sw.addView(tv(if (i == 0) "Light" else "Dark", 26f, if ((i == 1) == night) 0xFFFFFFFF.toInt() else p.text2, true).apply { gravity = Gravity.CENTER },
            LayoutParams(u(110f), u(56f)).apply { leftMargin = u(110f) * i })
        trow.addView(sw, LinearLayout.LayoutParams(u(220f), u(56f)))
        var flipped = false
        val flip = {
            if (!flipped) {
                flipped = true
                knob.animate().translationX(if (night) 0f else u(110f).toFloat()).setDuration(160).start()
                (sw.getChildAt(1) as TextView).setTextColor(if (night) 0xFFFFFFFF.toInt() else p.text2)
                (sw.getChildAt(2) as TextView).setTextColor(if (night) p.text2 else 0xFFFFFFFF.toInt())
                onTheme(!night)
            }
        }
        sw.setOnClickListener { flip() }
        trow.setOnClickListener { flip() }
        col.addView(trow, rowLp(84f))
        themeRow = trow
        var showT = Prefs.showToggle(ctx)
        val shrow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(u(40f), 0, u(18f), 0); background = loz(p.panel2) }
        shrow.addView(tv("Theme button on home screen", 26f, p.text, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val spill = tv("", 28f, 0xFFFFFFFF.toInt(), true).apply { gravity = Gravity.CENTER }
        fun paintShow() { spill.text = if (showT) "On" else "Off"; spill.background = loz(if (showT) p.acc else p.panel, 22f, if (showT) p.acc else p.line); spill.setTextColor(if (showT) 0xFFFFFFFF.toInt() else p.text2) }
        paintShow()
        shrow.addView(spill, LinearLayout.LayoutParams(u(150f), u(56f)))
        shrow.setOnClickListener { showT = !showT; paintShow(); onShowToggle(showT) }
        col.addView(shrow, rowLp(84f))
        showRow = shrow
        // Step 5: show / hide the (i) hexagon on the home screen (default Show), and a small way back to the tutorial for when it is hidden
        var showI = Prefs.showInfo(ctx)
        val irow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(u(40f), 0, u(18f), 0); background = loz(p.panel2) }
        irow.addView(tv("Show info button", 26f, p.text, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val ipill = tv("", 28f, 0xFFFFFFFF.toInt(), true).apply { gravity = Gravity.CENTER }
        fun paintInfo() { ipill.text = if (showI) "On" else "Off"; ipill.background = loz(if (showI) p.acc else p.panel, 22f, if (showI) p.acc else p.line); ipill.setTextColor(if (showI) 0xFFFFFFFF.toInt() else p.text2) }
        paintInfo()
        irow.addView(ipill, LinearLayout.LayoutParams(u(150f), u(56f)))
        irow.setOnClickListener { showI = !showI; paintInfo(); onShowInfo(showI) }
        col.addView(irow, rowLp(84f))
        infoRow = irow
        val tutRow = tv("Open tutorial", 26f, p.acc, true).apply { gravity = Gravity.CENTER; background = loz(p.panel2, 28f, edge); setOnClickListener { onOpenTutorial() } }
        col.addView(tutRow, rowLp(64f))
        tutorialRow = tutRow

        // Voice row
        val vrow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(u(40f), 0, u(18f), 0); background = loz(p.panel2) }
        voiceRow = vrow
        vrow.addView(tv("Voice", 30f, p.text, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        voiceName = tv("", 28f, p.acc, true)
        voiceChev = tv("▸", 28f, p.text2) // Build 49 fix: starts collapsed; open(1, expandVoices = true) (boombox tap only) expands it
        vrow.addView(voiceName)
        vrow.addView(voiceChev, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = u(12f); rightMargin = u(14f) })
        val vplay = tv("▶", 24f, p.acc).apply { gravity = Gravity.CENTER; background = loz(p.panel, 14f, edge) }
        vrow.addView(vplay, LinearLayout.LayoutParams(u(64f), u(52f)))
        vplay.setOnClickListener { tryVoice(Prefs.voiceSid(context)) }
        rowPlay = vplay
        vrow.setOnClickListener { toggleVoiceList() }
        col.addView(vrow, rowLp(84f))

        // Voice list: all 28 voices, about three tiles tall, scrolls inside the page
        val vcol = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(u(18f), u(8f), u(34f), u(8f)); clipChildren = false; clipToPadding = false }
        for (v in Voices.all) {
            val tile = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(u(40f), 0, u(14f), 0) }
            tile.addView(tv(v.name, 34f, p.text, true).apply { tag = "n" }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            tile.addView(tv(v.sub, 21f, p.text2).apply { tag = "s" }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = u(14f) })
            val pb = tv("▶", 24f, p.acc).apply { gravity = Gravity.CENTER; background = loz(p.panel, 14f, edge); setOnClickListener { tryVoice(v.sid) } }
            val lb = tv("", 25f, 0xFFFFFFFF.toInt(), true).apply { tag = "l"; text = lockLabel("Lock in", 28f); gravity = Gravity.CENTER; background = loz(p.acc, 16f, p.acc); visibility = View.GONE; setOnClickListener { lockIn(v.sid) } }
            tile.addView(lb, LinearLayout.LayoutParams(u(168f), u(60f)).apply { rightMargin = u(12f) })
            tile.addView(pb, LinearLayout.LayoutParams(u(64f), u(52f)))
            voicePlays.add(pb)
            tile.setOnClickListener { tryVoice(v.sid) } // Build 56: a tap only plays the voice; Lock in chooses it
            voiceTiles.add(tile)
            vcol.addView(tile, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, u(84f)).apply { bottomMargin = u(12f) })
        }
        voiceList.addView(vcol)
        voiceList.isVerticalScrollBarEnabled = false // ListScroll draws its own
        voiceList.background = Loz(p.panel, p.line, 14f * k, 2f * k, true) // a frame, so it reads as its own scrolling box
        voiceList.setPadding(0, u(4f), 0, u(4f))
        voiceList.visibility = View.GONE
        col.addView(voiceList, rowLp(316f).apply { leftMargin = u(50f); rightMargin = u(50f) })

        // Speed row
        // Build 51: a compact chip with the current speed (x1); a tap opens / closes the slider.
        val srow = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL; setPadding(u(44f), u(8f), u(40f), u(8f)); background = loz(p.panel2, 44f) }
        val stop = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        stop.addView(tv("Speed", 30f, p.text, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        speedValue = tv("", 28f, p.acc, true).apply { gravity = Gravity.CENTER; background = loz(p.panel, 22f, p.acc) }
        stop.addView(speedValue, LinearLayout.LayoutParams(u(130f), u(56f)))
        srow.addView(stop)
        val sopts = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        srow.addView(sopts)
        speedRow = srow; speedOpts = sopts
        speedValue.setOnClickListener { setSpeedBox(sopts.visibility != View.VISIBLE) }
        val seek = SeekBar(ctx).apply {
            max = Prefs.SPEED_STEPS
            progress = Prefs.speedPos(ctx)
            progressTintList = ColorStateList.valueOf(p.acc); thumbTintList = ColorStateList.valueOf(p.acc)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, pr: Int, fromUser: Boolean) {
                    Prefs.setSpeedPos(context, pr); paintSpeed()
                }
                override fun onStartTrackingTouch(s: SeekBar) { s.parent.requestDisallowInterceptTouchEvent(true) }
                override fun onStopTrackingTouch(s: SeekBar) { // a release, or a tap on the track; not a cancelled gesture or a box already closed
                    if (!touchCancelled && speedOpts.visibility == View.VISIBLE) playSpeedFx()
                }
            })
        }
        speedSeek = seek
        sopts.addView(seek, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, u(52f)))
        val ends = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        ends.addView(tv("0.8x", 21f, p.text2), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        ends.addView(tv("2.0x", 21f, p.text2))
        sopts.addView(ends)
        col.addView(srow, rowLp(84f))

        // Languages row + list
        val lrow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(u(44f), 0, u(40f), 0); background = loz(p.panel2, 36f) }
        lrow.addView(tv("Languages", 30f, p.text, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        lrow.addView(tv("English ▾", 28f, p.acc, true))
        lrow.setOnClickListener { langList.visibility = if (langList.visibility == View.VISIBLE) View.GONE else View.VISIBLE }
        col.addView(lrow, rowLp(84f))
        langRow = lrow
        langList.orientation = LinearLayout.VERTICAL
        langList.visibility = View.GONE
        for ((name, soon) in listOf("English" to false, "Hebrew" to true, "German" to true)) {
            val lt = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(u(40f), 0, u(40f), 0) }
            lt.background = loz(if (soon) p.panel2 else p.acc, 34f, if (soon) p.line else p.acc)
            lt.addView(tv(name, 32f, if (soon) p.text2 else 0xFFFFFFFF.toInt(), true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            lt.addView(tv(if (soon) "coming soon" else "✓", if (soon) 22f else 30f, if (soon) p.text2 else 0xFFFFFFFF.toInt(), !soon))
            if (soon) lt.alpha = .55f
            langList.addView(lt, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, u(76f)).apply { topMargin = u(10f) })
        }
        col.addView(langList, rowLp(0f).apply { leftMargin = u(50f); rightMargin = u(50f); topMargin = 0 })

        // Bottom: Read clipboard, Allow floating widget (only while not granted)
        val clip = tv("Read clipboard", 30f, p.acc, true).apply { gravity = Gravity.CENTER; background = loz(p.panel2, 36f, edge) }
        clip.setOnClickListener { readClipboard() }
        col.addView(clip, rowLp(84f))
        val allow = tv("Allow floating widget", 30f, p.acc, true).apply { gravity = Gravity.CENTER; background = loz(p.panel2, 36f, edge) }
        allow.setOnClickListener {
            context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        allowRow = allow
        col.addView(allow, rowLp(84f))
        // Build 68: the Licences page (GPL-3.0-or-later, source link, third-party list)
        val lic = tv("Licences", 30f, p.acc, true).apply { gravity = Gravity.CENTER; background = loz(p.panel2, 36f, edge); setOnClickListener { licPage?.let { it.visibility = View.VISIBLE; showLicenceHome() } } }
        col.addView(lic, rowLp(84f))
        col.addView(View(ctx), LinearLayout.LayoutParams(1, u(20f)))
        settingsPage.addView(col)
        settingsPage.isVerticalScrollBarEnabled = false

        val pageLp = { LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT).apply { topMargin = u(150f); bottomMargin = u(110f) } }
        addView(historyPage, pageLp())
        addView(settingsPage, pageLp())

        // Sample strip: the sample sentence, the spoken word highlighted
        strip = tv(sampleText, 28f, p.text, true).apply { gravity = Gravity.CENTER; background = loz(p.panel2, 28f) }
        addView(strip, LayoutParams(u(440f), u(64f), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = u(33f) })

        buildLicencePage()

        paintVoices()
        paintSpeed()
        showTab(1)
        refresh()
    }

    // ---- Build 68: Licences page. Own X closes only this page. No INTERNET permission: the source link opens the browser.
    private fun showLicenceHome() { licHome.visibility = View.VISIBLE; licText.visibility = View.GONE; licUrlLine.visibility = View.GONE; licHome.scrollTo(0, 0) }

    private fun showLicenceText(title: String, file: String) {
        val raw = try { context.assets.open("licences/$file").bufferedReader().use { it.readText() } } catch (e: Exception) { "Licence text not found." }
        licTextTitle.text = title
        licTextBody.text = raw.replace("\r\n", "\n").replace(Regex("(?<=\\S)\n(?=\\S)"), " ") // un-wrap hard-wrapped lines; blank lines and indented lines stay
        licHome.visibility = View.GONE; licText.visibility = View.VISIBLE; licText.scrollTo(0, 0)
    }

    private fun buildLicencePage() {
        val ctx = context
        val dens = ctx.resources.displayMetrics.density
        val page = FrameLayout(ctx).apply {
            background = Loz(p.panel, edge, 56f * k, 3f * k, true)
            isClickable = true
            visibility = View.GONE
        }
        page.addView(tv("Licences", 30f, p.text, true).apply { gravity = Gravity.CENTER_VERTICAL },
            LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, u(76f), Gravity.TOP or Gravity.START).apply { leftMargin = u(60f); topMargin = u(52f) })
        val hex = Path(); val pt = Paint(Paint.ANTI_ALIAS_FLAG)
        val x = object : View(ctx) {
            override fun onDraw(c: Canvas) {
                val cx = width / 2f; val cy = height / 2f; val r = CloseX.R_DP * dens
                CloseX.hexPath(hex, cx, cy, r)
                pt.style = Paint.Style.FILL; pt.color = p.panel2; c.drawPath(hex, pt)
                pt.style = Paint.Style.STROKE; pt.strokeWidth = 1.4f * dens; pt.color = edge; c.drawPath(hex, pt)
                pt.strokeCap = Paint.Cap.ROUND; pt.strokeWidth = 1.6f * dens; pt.color = p.text
                CloseX.drawCross(c, cx, cy, r, pt)
            }
        }.apply { setOnClickListener { page.visibility = View.GONE } }
        val hit = (CloseX.HIT_DP * dens).roundToInt()
        page.addView(x, LayoutParams(hit, hit, Gravity.TOP or Gravity.END).apply { topMargin = u(14f); rightMargin = u(10f) })

        fun lp(h: Float, top: Float = 14f) = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, if (h > 0) u(h) else ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { leftMargin = u(40f); rightMargin = u(40f); topMargin = u(top) }
        fun button(label: String, onClick: () -> Unit) = tv(label, 28f, p.acc, true).apply {
            gravity = Gravity.CENTER; background = loz(p.panel2, 36f, edge); setOnClickListener { onClick() }
        }

        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        col.addView(tv("R&R, © 2026 MTs0ra", 32f, p.text, true), lp(0f, 6f))
        col.addView(tv("Free software under the GNU GPL, version 3 or later. It comes with no warranty.", 25f, p.text2), lp(0f))
        col.addView(button("Get the source code") {
            try {
                ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(SOURCE_URL)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (e: Exception) { licUrlLine.visibility = View.VISIBLE } // no browser: show the address as text
        }, lp(76f, 22f))
        licUrlLine = tv(SOURCE_URL, 24f, p.text, true).apply { visibility = View.GONE; setTextIsSelectable(true) }
        col.addView(licUrlLine, lp(0f, 10f))
        col.addView(button("Read the full licence") { showLicenceText("GNU GPL, version 3", "gpl-3.0.txt") }, lp(76f))
        col.addView(tv("Made with", 28f, p.text, true), lp(0f, 26f))
        val items = listOf(
            Triple("Kokoro voices", "Apache 2.0", "apache-2.0.txt"),
            Triple("sherpa-onnx 1.13.6", "Apache 2.0", "apache-2.0.txt"),
            Triple("eSpeak NG", "GPL 3", "gpl-3.0.txt"),
            Triple("piper-phonemize", "MIT", "piper-phonemize-MIT.txt"),
            Triple("ONNX Runtime", "MIT", "onnxruntime-MIT.txt"),
            Triple("Selawik font", "OFL 1.1", "selawik-OFL-1.1.txt"))
        for ((name, lic, file) in items) {
            val r = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(u(32f), 0, u(24f), 0); background = loz(p.panel2, 30f) }
            r.addView(tv(name, 26f, p.text, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            r.addView(tv(lic, 24f, p.acc, true))
            r.setOnClickListener { showLicenceText("$name, $lic", file) }
            col.addView(r, lp(68f, 10f))
        }
        col.addView(tv("The R&R name and logo are not part of the licence.", 23f, p.text2), lp(0f, 24f))
        col.addView(View(ctx), LinearLayout.LayoutParams(1, u(30f)))
        licHome = ScrollView(ctx).apply { isVerticalScrollBarEnabled = false; addView(col) }
        page.addView(licHome, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT).apply { topMargin = u(140f); bottomMargin = u(40f) })

        // Text viewer: a licence text, scrollable, with a back row
        val tcol = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        licTextTitle = tv("", 28f, p.text, true)
        tcol.addView(button("‹ Back") { showLicenceHome() }, lp(64f, 6f))
        tcol.addView(licTextTitle, lp(0f, 14f))
        licTextBody = tv("", 21f, p.text).apply { includeFontPadding = true; setTextIsSelectable(false) }
        tcol.addView(licTextBody, lp(0f, 12f))
        tcol.addView(View(ctx), LinearLayout.LayoutParams(1, u(30f)))
        licText = ScrollView(ctx).apply { isVerticalScrollBarEnabled = false; visibility = View.GONE; addView(tcol) }
        page.addView(licText, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT).apply { topMargin = u(140f); bottomMargin = u(40f) })

        licPage = page
        addView(page, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun showTab(i: Int) {
        setSpeedBox(false) // a tab change, and open()
        tab = i
        for (j in 0..1) {
            val sel = j == i
            tabs[j]!!.background = loz(if (sel) p.acc else p.panel2, 30f, if (sel) p.acc else p.line)
            tabs[j]!!.setTextColor(if (sel) 0xFFFFFFFF.toInt() else p.text2)
        }
        historyPage.visibility = if (i == 0) View.VISIBLE else View.GONE
        settingsPage.visibility = if (i == 1) View.VISIBLE else View.GONE
        strip.visibility = if (i == 1) View.VISIBLE else View.GONE
        if (i == 0) renderHistory()
    }

    fun tab() = tab
    fun voicesOpen() = voiceTarget

    // ---- History (Build 50)
    private fun renderHistory() {
        histCol.removeAllViews()
        lockRow = null
        val items = samples?.filter { it.kind == histKind } ?: HistoryStore.list(context, histKind)
        val dict = histKind == HistoryStore.DICTATION
        histEmpty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        histScroll.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
        if (items.isEmpty()) {
            histEmptyTitle.text = if (dict) "No dictations yet" else "No readings yet"
            histEmptyLine.text = if (dict) "Your dictations stay on record for 24 hours." else "Texts you have read aloud appear here for 24 hours."
            return
        }
        fun lp() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = u(12f) }
        for ((i, e) in items.withIndex()) {
            if (i >= FREE_ENTRIES && !unlocked) {
                val lock = tv("🔒  ${items.size - FREE_ENTRIES} older — tap to unlock", 28f, p.acc, true).apply {
                    gravity = Gravity.CENTER; background = loz(p.panel2, 30f, edge); setOnClickListener { if (samples == null) unlock() } // the tutorial's samples never ask for a real unlock
                }
                histCol.addView(lock, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, u(84f)).apply { topMargin = u(12f) })
                lockRow = lock
                break
            }
            val tile = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(u(34f), u(14f), u(34f), u(14f)); background = loz(p.panel2, 30f) }
            tile.addView(tv(e.text.replace(Regex("\\s+"), " ").take(160), 26f, p.text).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END })
            tile.addView(tv("${ago(e.ts)} · ${e.text.length} chars" + if (samples == null) " · tap to copy" else "", 20f, p.text2),LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = u(6f) })
            tile.setOnClickListener { if (samples == null) copy(e.text) }
            histCol.addView(tile, lp())
        }
        histCol.addView(tv("Saved on this phone, encrypted, deleted after 24 hours.", 20f, p.text2).apply { gravity = Gravity.CENTER },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = u(18f); bottomMargin = u(10f) })
    }

    private fun ago(ts: Long): String {
        val m = (System.currentTimeMillis() - ts) / 60000
        return if (m < 1) "just now" else if (m < 60) "$m min ago" else "${m / 60} h ago"
    }

    private fun copy(text: String) {
        val clip = android.content.ClipData.newPlainText("R&R", text)
        clip.description.extras = android.os.PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) } // Android 13+: no preview bubble
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
    }

    // The prompt is a UI gate (the data is protected by the Keystore key). Biometric or the phone PIN / pattern / password.
    private fun unlock() {
        val act = context as? android.app.Activity ?: return
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            val bp = android.hardware.biometrics.BiometricPrompt.Builder(act).setTitle("Older history").setSubtitle("Confirm it's you")
                .setAllowedAuthenticators(android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG or android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL)
                .build()
            bp.authenticate(android.os.CancellationSignal(), act.mainExecutor, object : android.hardware.biometrics.BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: android.hardware.biometrics.BiometricPrompt.AuthenticationResult?) { unlocked = true; renderHistory() }
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                    if (errorCode == 14) Toast.makeText(context, "Set a screen lock to open older history.", Toast.LENGTH_LONG).show() // NO_DEVICE_CREDENTIAL
                }
            })
        } else {
            val kg = context.getSystemService(android.app.KeyguardManager::class.java)
            val i = kg.createConfirmDeviceCredentialIntent("Older history", "Confirm it's you")
            if (i == null) Toast.makeText(context, "Set a screen lock to open older history.", Toast.LENGTH_LONG).show()
            else act.startActivityForResult(i, REQ_CREDENTIAL)
        }
    }

    /** Result of the pre-Android-11 screen-lock check (called from MainActivity.onActivityResult). */
    fun credentialResult(requestCode: Int, resultCode: Int) {
        if (requestCode == REQ_CREDENTIAL && resultCode == android.app.Activity.RESULT_OK) { unlocked = true; renderHistory() }
    }

    /** Called when the window is closed: decrypted texts leave the views, older entries lock again. */
    fun clearHistory() { histCol.removeAllViews(); lockRow = null; unlocked = false }

    /** 0 = History, 1 = Settings. [slide] = the voice list slides open (the boombox); a rebuild after a theme change passes false. */
    fun open(i: Int, expandVoices: Boolean = false, slide: Boolean = false) {
        licPage?.visibility = View.GONE
        unlocked = false
        dropOffer()
        showTab(i)
        refresh()
        val expand = i == 1 && expandVoices
        setVoiceList(expand, slide && expand) // a collapse here is always instant
        if (expand) post { voiceList.scrollTo(0, maxOf(0, Prefs.voiceSid(context) * u(96f) - u(96f))) }
    }

    /** Opens / closes the voice list. [slide]: its height and top margin animate (open 240 ms decelerating, close 180 ms), so the
     * rows below slide instead of jumping; instant with "Remove animations" or when nothing has to move. */
    private fun setVoiceList(open: Boolean, slide: Boolean = false) {
        voiceAnim?.let { voiceAnim = null; it.cancel() } // its end listener sees it is no longer current and does nothing
        voiceTarget = open
        voiceChev.text = if (open) "▾" else "▸"
        val lp = voiceList.layoutParams as LinearLayout.LayoutParams
        val from = if (voiceList.visibility != View.VISIBLE) 0f else (lp.height.toFloat() / u(316f)).coerceIn(0f, 1f)
        val to = if (open) 1f else 0f
        if (!slide || from == to || !ValueAnimator.areAnimatorsEnabled()) {
            voiceList.visibility = if (open) View.VISIBLE else View.GONE
            sizeVoiceList(1f)
            slideDone()
            return
        }
        voiceList.visibility = View.VISIBLE
        sizeVoiceList(from)
        val a = ValueAnimator.ofFloat(from, to)
        a.duration = maxOf(1L, ((if (open) 240f else 180f) * kotlin.math.abs(to - from)).toLong())
        if (open) a.interpolator = DecelerateInterpolator()
        a.addUpdateListener { if (voiceAnim === it) sizeVoiceList(it.animatedValue as Float) }
        a.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(an: Animator) {
                if (voiceAnim !== an) return // cancelled by a newer call
                voiceAnim = null
                if (!open) voiceList.visibility = View.GONE
                sizeVoiceList(1f)
                slideDone()
            }
        })
        voiceAnim = a // before start(): start() runs the first update at once
        a.start()
    }

    /** [f] 0 = no height, 1 = the list's full height and top margin. */
    private fun sizeVoiceList(f: Float) {
        val lp = voiceList.layoutParams as LinearLayout.LayoutParams
        lp.height = (u(316f) * f).roundToInt(); lp.topMargin = (u(14f) * f).roundToInt()
        voiceList.layoutParams = lp
    }

    // ---- tutorial parts: open sections, scroll and highlight targets. Never changes a preference.
    enum class Part { THEME, SHOW_TOGGLE, SHOW_INFO, TUTORIAL, VOICES, SPEED, LANGUAGES, HISTORY_TAB }

    /** Set by the tutorial: called when a voice preview starts, so the guide stops talking. */
    var onPreview: ((Int) -> Unit)? = null
    /** Set by the tutorial: a voice was locked in. */
    var onLockIn: ((Int) -> Unit)? = null
    /** Tutorial voice step: the voice already in use can be tried and locked in too (keeping it is a choice). */
    var offerCurrent = false

    /** The bottom strip while it offers Lock in, else null. */
    fun lockOffer(): View? = if (previewSid >= 0) strip else null

    /** A voice that was tried but not locked in is dropped. */
    fun dropOffer() {
        if (previewSid >= 0) { previewSid = -1; paintVoices(); if (sampleDone()) idleStrip() }
    }

    /** The History list on screen (it scrolls). */
    fun histView(): View = histScroll

    private var samples: List<HistoryStore.Entry>? = null // tutorial: shown instead of the real History; never stored

    /** Shows [list] as History until resetParts / the window goes. The real History is not read or written. */
    fun showSamples(list: List<HistoryStore.Entry>) {
        samples = list; unlocked = false
        if (tab == 0) renderHistory()
    }

    /** Opens exactly the section [part] needs (voices slide), scrolls the Settings page (top for the first three rows, the
     * part's row to the page top for voices / speed / languages, after the slide and layout) and returns the views to highlight. */
    fun showPart(part: Part): List<View> {
        if (tab != 1) showTab(1)
        settingsPage.removeCallbacks(partScroll)
        partTop = when (part) { Part.VOICES -> voiceRow; Part.SPEED -> speedRow; Part.LANGUAGES -> langRow; else -> null }
        partPending = true // the History tab part scrolls back to the top, so closing Settings does not jump
        if (part != Part.SPEED) setSpeedBox(false) else if (speedOpts.visibility != View.VISIBLE) setSpeedBox(true)
        langList.visibility = if (part == Part.LANGUAGES) View.VISIBLE else View.GONE
        setVoiceList(part == Part.VOICES, true) // calls slideDone at once when nothing has to move
        return when (part) {
            Part.THEME -> listOf(themeRow)
            Part.SHOW_TOGGLE -> listOf(showRow)
            Part.SHOW_INFO -> listOf(infoRow)
            Part.TUTORIAL -> listOf(tutorialRow)
            Part.VOICES -> listOf(voiceList)
            Part.SPEED -> listOf(speedRow)
            Part.LANGUAGES -> listOf(langRow, langList)
            Part.HISTORY_TAB -> listOf(tabs[0]!!)
        }
    }

    /** All sections closed, page at the top, at once. Leaves the voice and speed preferences alone. */
    fun resetParts() {
        partPending = false; partTop = null
        samples = null; offerCurrent = false; onLockIn = null
        settingsPage.removeCallbacks(partScroll)
        setVoiceList(false)
        setSpeedBox(false)
        langList.visibility = View.GONE
        settingsPage.scrollTo(0, 0)
        settingsPage.smoothScrollBy(0, 0) // replaces a smooth scroll still running, so it cannot carry the page back down
        histScroll.removeCallbacks(histScrollRun) // the History tour's list scroll, the same way
        histTarget = null
        histScroll.scrollTo(0, 0)
        histScroll.smoothScrollBy(0, 0)
    }

    // ---- tutorial History tour. Never unlocks (no fingerprint / PIN prompt) and never adds, changes or clears an entry.
    enum class HistPart { TOP, LOCK, SUB_TABS }

    private var histTarget: View? = null // History tour: the row to bring into view at the list bottom; null = list top
    private var histTries = 0

    /** History tab on the Reading sub-tab (the window may remember Dictation), the list scrolled (LOCK: the lock row into view at the
     * list bottom; otherwise the top, after the layout) and the views to highlight: LOCK = the lock row (more than FREE_ENTRIES),
     * the list (1..FREE_ENTRIES) or the empty state; SUB_TABS = both sub-tabs; TOP = the list or the empty state. */
    fun showHistPart(part: HistPart): List<View> {
        if (tab != 0) showTab(0)
        if (histKind != HistoryStore.READING) pickSub(true)
        val lock = lockRow
        histTarget = if (part == HistPart.LOCK) lock else null
        histTries = 0
        histScroll.removeCallbacks(histScrollRun)
        histScroll.post(histScrollRun)
        return when (part) {
            HistPart.TOP -> listOf(if (histScroll.visibility != View.VISIBLE) histEmpty else histScroll)
            HistPart.LOCK -> listOf(if (histScroll.visibility != View.VISIBLE) histEmpty else lock ?: histCol)
            HistPart.SUB_TABS -> listOf(subA, subB)
        }
    }

    // Waits (a frame at a time, at most 10) for the layout, so the list has its rows and its height.
    private val histScrollRun = object : Runnable {
        override fun run() {
            if (histScroll.isLayoutRequested && histTries++ < 10) { histScroll.postOnAnimation(this); return }
            val t = histTarget
            val y = if (t != null && t.parent === histCol) maxOf(0, t.bottom + u(24f) - histScroll.height) else 0
            if (ValueAnimator.areAnimatorsEnabled()) histScroll.smoothScrollTo(0, y) else histScroll.scrollTo(0, y)
        }
    }

    /** Cancels a playing or loading voice sample and puts the strip and play buttons back at rest (a tried voice stays offered). */
    fun stopPreview() {
        if (sampleDone() && loadingSid < 0) return
        if (sampleReq != 0) TtsService.cancelSample(sampleReq)
        ui.removeCallbacks(poll)
        sampleWaitUntil = 0L; sampleSes = null
        stopLoading()
        idleStrip()
    }

    private fun slideDone() {
        if (!partPending) return
        partPending = false; partTries = 0
        settingsPage.removeCallbacks(partScroll)
        settingsPage.post(partScroll)
    }

    // Waits (a frame at a time, at most 10) for the layout, so the scroll range already includes the opened section.
    private val partScroll = object : Runnable {
        override fun run() {
            if (settingsPage.isLayoutRequested && partTries++ < 10) { settingsPage.postOnAnimation(this); return }
            val y = partTop?.let { maxOf(0, it.top - u(14f)) } ?: 0
            if (ValueAnimator.areAnimatorsEnabled()) settingsPage.smoothScrollTo(0, y) else settingsPage.scrollTo(0, y)
        }
    }

    /** Re-check what can change while the app is away (the overlay permission is granted in system settings). */
    fun refresh() {
        allowRow.visibility = if (Settings.canDrawOverlays(context)) View.GONE else View.VISIBLE
    }

    private fun toggleVoiceList() {
        setVoiceList(!voiceTarget, true)
    }

    private fun paintVoices() {
        val sel = Prefs.voiceSid(context)
        for ((i, tile) in voiceTiles.withIndex()) {
            // Item 13: the active voice is a little bigger with a thick bright outline
            val trying = i == previewSid
            val on = i == sel && !trying
            tile.background = if (trying) Loz(p.panel2, edge, 34f * k, 4.5f * k) else if (on) Loz(p.acc, if (night) 0xFFEEF1F8.toInt() else 0xFF14463F.toInt(), 34f * k, 4.5f * k) else loz(p.panel2, 34f, p.line)
            tile.scaleX = if (on) 1.06f else 1f; tile.scaleY = if (on) 1.12f else 1f
            tile.translationZ = if (on) 1f else 0f
            (tile.findViewWithTag<TextView>("n")).setTextColor(if (on) 0xFFFFFFFF.toInt() else p.text)
            (tile.findViewWithTag<TextView>("s")).setTextColor(if (on) 0xFFFFFFFF.toInt() else p.text2)
            (tile.findViewWithTag<TextView>("s")).visibility = if (trying) View.GONE else View.VISIBLE // makes room for Lock in
            (tile.findViewWithTag<TextView>("l")).visibility = if (trying) View.VISIBLE else View.GONE
        }
        voiceName.text = Voices.bySid(sel).name
    }

    // ---- Build 56: try a voice, then lock it in
    private fun lockLabel(text: String, icon: Float): SpannableString = SpannableString("  $text").apply {
        setSpan(ImageSpan(PadlockIcon(u(icon), 0xFFFFFFFF.toInt(), p.acc), ImageSpan.ALIGN_BASELINE), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    private fun tryVoice(sid: Int) {
        if (sid == loadingSid) { Log.i("VoiceMergePoc", "sample tap sid=$sid ignored: already loading"); return }
        Log.i("VoiceMergePoc", "sample tap sid=$sid")
        previewSid = if (sid == Prefs.voiceSid(context) && !offerCurrent) -1 else sid // the voice already in use has nothing to lock in
        paintVoices()
        playSample(sid)
    }

    /** Tutorial voice step, answered Yes: locks in the voice just tried, else keeps the one in use. */
    fun lockOffered() = lockIn(if (previewSid >= 0) previewSid else Prefs.voiceSid(context))

    private fun lockIn(sid: Int) {
        Prefs.setVoiceSid(context, sid)
        previewSid = -1
        paintVoices()
        paintLoading() // the Voice row's button follows the saved voice
        if (sampleDone()) idleStrip() // a sample still playing resets the strip itself when it ends
        val row = if (voicesOpen()) voiceTiles[sid] else voiceRow
        if (voicesOpen()) voiceList.smoothScrollTo(0, maxOf(0, row.top - u(96f)))
        lockFx?.cancel()
        val fx = VoiceLockFx(k, (if (row === voiceRow) 36f else 34f) * k) { f -> if (row.foreground === f) row.foreground = null; if (lockFx === f) lockFx = null }
        lockFx = fx
        row.foreground = fx
        fx.start()
        onLockIn?.invoke(sid)
    }

    /** Strip at rest: asks about the voice being tried (always on screen, even when its tile is scrolled away), else the sample sentence. */
    private fun idleStrip() {
        val sid = previewSid
        if (sid < 0) { plainStrip(); return }
        strip.background = loz(p.acc, 28f, p.acc); strip.setTextColor(0xFFFFFFFF.toInt())
        strip.text = lockLabel("Lock in ${Voices.bySid(sid).name}", 32f)
        strip.setOnClickListener { lockIn(sid) }
    }

    private fun plainStrip() {
        strip.setOnClickListener(null); strip.isClickable = false
        strip.background = loz(p.panel2, 28f); strip.setTextColor(p.text)
        strip.text = sampleText
    }

    private fun paintSpeed() { speedValue.text = "x" + String.format(java.util.Locale.US, "%.1f", Prefs.speed(context)).removeSuffix(".0") }

    // ---- speed box: open / close, lock-in on the chip, tap outside
    private fun setSpeedBox(open: Boolean) {
        stopSpeedFx()
        speedOpts.visibility = if (open) View.VISIBLE else View.GONE
        speedRow.layoutParams = (speedRow.layoutParams as ViewGroup.LayoutParams).apply { height = u(if (open) 170f else 84f) }
    }

    private fun playSpeedFx() {
        stopSpeedFx()
        val fx = VoiceLockFx(k, 22f * k, "Speed set") { f ->
            if (speedValue.foreground === f) speedValue.foreground = null
            if (speedFx === f) { speedFx = null; setSpeedBox(false) } // only a run that finished by itself closes the box
        }
        speedFx = fx
        speedValue.foreground = fx
        // the animation only runs while it is drawn, so bring the chip into view
        speedValue.requestRectangleOnScreen(android.graphics.Rect(0, 0, speedValue.width, speedValue.height))
        fx.start()
    }

    private fun stopSpeedFx() {
        val fx = speedFx ?: return
        speedFx = null // before cancel(), which calls the end callback: a stopped run must not close the box
        fx.cancel()
    }

    /** Is the pointer that caused [e] over [v]? */
    private fun under(v: View, e: MotionEvent): Boolean {
        val a = IntArray(2); val b = IntArray(2); v.getLocationInWindow(a); getLocationInWindow(b)
        val x = e.getX(e.actionIndex) - (a[0] - b[0]); val y = e.getY(e.actionIndex) - (a[1] - b[1])
        return x >= 0 && x < v.width && y >= 0 && y < v.height
    }

    /** A tap outside the open speed box closes it; the event still goes where it always did. */
    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        touchCancelled = e.actionMasked == MotionEvent.ACTION_CANCEL
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val inBox = under(settingsPage, e) && under(speedRow, e) // the page test: a row scrolled out of sight is not there
                // a finger on the chip or slider stops the running animation now, so it cannot close the box under that finger
                if (inBox && (under(speedValue, e) || under(speedSeek, e))) stopSpeedFx()
                outTap = e.actionMasked == MotionEvent.ACTION_DOWN && speedOpts.visibility == View.VISIBLE && !inBox
                downX = e.x; downY = e.y
            }
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> if (hypot(e.x - downX, e.y - downY) > slop) outTap = false
            MotionEvent.ACTION_CANCEL -> outTap = false
        }
        val handled = super.dispatchTouchEvent(e)
        if (e.actionMasked == MotionEvent.ACTION_UP && outTap) setSpeedBox(false)
        return handled
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != View.VISIBLE) setSpeedBox(false) // the window was closed
    }

    private fun readClipboard() {
        val clip = context.getSystemService(ClipboardManager::class.java).primaryClip
        val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty()
        if (text.isEmpty()) Toast.makeText(context, "Clipboard has no text.", Toast.LENGTH_SHORT).show()
        else TtsService.speak(context, text)
    }

    // ---- voice sample ("Hello, this is my voice."), word highlight from the playback head
    private fun playSample(sid: Int) {
        sampleSes = null
        sampleWaitUntil = System.currentTimeMillis() + 8000
        loadingSid = sid
        plainStrip()
        strip.text = "Loading ${Voices.bySid(sid).name}..."
        paintLoading()
        onPreview?.invoke(sid) // the tutorial's guide stops (and does not start) while a preview plays
        sampleReq = TtsService.speakSample(context, sampleText, sid)
        ui.removeCallbacks(poll)
        ui.postDelayed(poll, 60)
    }

    /** The loading voice's play button shows a pulsing hexagon; every other one shows the play triangle. */
    private fun paintLoading() {
        val wave = 0.5 + 0.5 * Math.cos(SystemClock.uptimeMillis() % 800 / 800.0 * 2 * Math.PI)
        val pulse = ((70 + 185 * wave).toInt() shl 24) or (p.acc and 0x00FFFFFF)
        fun paint(b: TextView, on: Boolean) { b.text = if (on) "⬢" else "▶"; b.setTextColor(if (on) pulse else p.acc) }
        for ((i, b) in voicePlays.withIndex()) paint(b, i == loadingSid)
        paint(rowPlay, loadingSid >= 0 && loadingSid == Prefs.voiceSid(context))
    }

    private fun stopLoading() { loadingSid = -1; paintLoading() }

    private fun tickSample() {
        val s = TtsService.sample
        if (sampleSes == null && s != null && s.req == sampleReq) sampleSes = s
        val ses = sampleSes
        if (ses == null) {
            if (System.currentTimeMillis() < sampleWaitUntil) { paintLoading(); ui.postDelayed(poll, 60) } else { sampleWaitUntil = 0L; stopLoading(); idleStrip() }
            return
        }
        if (loadingSid >= 0) {
            if (ses.started || ses.done) stopLoading() else { paintLoading(); ui.postDelayed(poll, 60); return }
        }
        val w = wordAt(ses)
        if (ses.done || w < 0) strip.text = sampleText else paintWord(w)
        if (!ses.done) ui.postDelayed(poll, 60)
        else { sampleWaitUntil = 0L; idleStrip() }
    }

    private fun sampleDone() = sampleWaitUntil == 0L

    private fun wordAt(s: ReadSession): Int {
        val ws = Regex("\\S+").findAll(s.text).toList()
        val h = try { s.head?.invoke() } catch (_: Throwable) { null } ?: return -1
        val cs = s.chunks
        if (cs.isEmpty() || ws.isEmpty()) return -1
        var c = cs[0]
        for (x in cs) { if (h >= x.frameStart) c = x else break }
        val inC = ws.indices.filter { ws[it].range.first >= c.charStart && ws[it].range.first < c.charEnd }
        if (inC.isEmpty()) return -1
        val frac = ((h - c.frameStart).toDouble() / maxOf(1, c.frames)).coerceIn(0.0, 1.0)
        val total = inC.sumOf { ws[it].value.length + 1 }
        var acc = 0
        for (i in inC) { acc += ws[i].value.length + 1; if (acc >= frac * total) return i }
        return inC.last()
    }

    private fun paintWord(w: Int) {
        val r = Regex("\\S+").findAll(sampleText).toList().getOrNull(w) ?: return
        val sp = SpannableString(sampleText)
        sp.setSpan(BackgroundColorSpan(0xFFD0E286.toInt()), r.range.first, r.range.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sp.setSpan(ForegroundColorSpan(0xFF282818.toInt()), r.range.first, r.range.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        strip.text = sp
    }

    companion object {
        const val SOURCE_URL = "https://github.com/MTs0ra/rnr-android"
        const val REQ_CREDENTIAL = 5050
        const val FREE_ENTRIES = 7 // newest per tab, shown without the biometric / PIN prompt (the tutorial's History line says this number)
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); if (!sampleDone()) ui.post(poll) } // else a loading state could stick
    override fun onDetachedFromWindow() { ui.removeCallbacks(poll); setSpeedBox(false); super.onDetachedFromWindow() }
}
