// Copyright 2026 MTs0ra, GPL-3.0-or-later
package com.voicemerge.poc

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

internal fun sprite(rows: Array<String>, pal: Map<Char, Int>): Bitmap {
    val w = rows[0].length
    val h = rows.size
    val px = IntArray(w * h)
    for (y in 0 until h) for (x in 0 until w) px[y * w + x] = pal[rows[y][x]] ?: 0
    return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
}

// Opaque bounding box (x0, y0, x1 exclusive, y1 exclusive) of a sprite, used to stand it on the ground.
/** Build 51: one-pixel dark outline ('o') around the music notes ('N') so they show against the sun. */
internal fun outlineNotes(rows: Array<String>): Array<String> = Array(rows.size) { y ->
    String(CharArray(rows[y].length) { x ->
        val ch = rows[y][x]
        if (ch != '.') ch
        else if (arrayOf(0 to -1, 0 to 1, -1 to 0, 1 to 0).any { (dx, dy) -> rows.getOrNull(y + dy)?.getOrNull(x + dx) == 'N' }) 'o' else ch
    })
}

internal fun opaqueBox(b: Bitmap): IntArray {
    var x0 = b.width; var y0 = b.height; var x1 = 0; var y1 = 0
    for (y in 0 until b.height) for (x in 0 until b.width) if ((b.getPixel(x, y) ushr 24) != 0) {
        x0 = min(x0, x); y0 = min(y0, y); x1 = max(x1, x + 1); y1 = max(y1, y + 1)
    }
    return intArrayOf(x0, y0, x1, y1)
}

/**
 * Home screen scene (Build 36): the concept-art hill scene (baked to a WebP by gen_assets.py, day or night to
 * match the system theme), the head text, the boombox and the cassette. Everything is laid out in the 720x1560
 * concept-art units and scaled to the screen. Boombox animates while R&R reads; the intro (drop, cassette fly-out)
 * plays once per launch. Tap the boombox = Settings, tap the cassette = History.
 */
class SceneView(ctx: Context, private val labelText: String, private val onProp: (Int) -> Unit, private val onBackground: () -> Unit = {}, private val onTheme: (Boolean, Long) -> Unit = { _, _ -> }, private val onInfo: () -> Unit = {}) : View(ctx) {
    companion object {
        private const val TILE_W = 98f
        private const val TILE_HOME = 407f // the one rest position, both modes (tile centre y, scene units; 814 px)
        private const val TRAVEL = 231f // finger/tile travel that covers the whole day<->night range = 407 - 176 (the subtitle line); 462 px
        private const val FLICK_V = 1200f // px/s along the swipe (a full-range drag in 1 s is ~460 px/s; 1200 px/s crosses the range in under 0.4 s)
        private const val FLICK_MS = 1700L // a flick plays the whole transition in exactly this time, whatever the finger speed
        private const val TRIG = .3f // fraction of the range the scene must have moved from its starting mode for release to commit (69 units = 139 px)
        const val W = 720f
        const val H = 1560f
        internal const val GY = 1445f
        internal const val MARGIN = 52f // Build 45: equal gap from the screen edge to the cassette (left) and to the boombox (right)
        internal const val BBX_F = 4
        internal const val CAS_F = 3
        internal const val FRAME_MS = 350L
        internal const val CYCLE = 6
        private val DOOR = intArrayOf(34, 19, 52, 32) // cassette door rect in boombox sprite pixels
        const val BOOMBOX = 0
        const val CASSETTE = 1
        const val INFO = 3 // Build 55: the (i) hexagon, top left
        private const val INFO_X = 70f
        private const val INFO_Y = 128f
        private const val INFO_R = 50f
        private const val GUIDE_FLY = 1.2f // firefly guide timeline, seconds (MainActivity GUIDE_ARRIVE_MS = GUIDE_END)
        private const val GUIDE_CIRCLE = 2.6f
        private const val GUIDE_END = 3.2f
        private const val GUIDE_HX = 150f // hover point, right of and below the (i); the caption sits under it
        private const val GUIDE_HY = 205f
        const val NOTEBOOK = 2 // Build 41: the hexagon prop between the cassette and the boombox opens the Notebook
        private var launchMs = SystemClock.elapsedRealtime() // class load = first scene of this process
        private const val HEX_R = 44f
        const val BOOK_S = 3.6f // scene units per book-sprite pixel
        const val BOOK_W = 43 // book sheet frame size in sprite pixels (16 frames side by side); Build 54 D1: 43x34, regridded from the 48x38 originals in concept-art/book-src
        const val BOOK_H = 34
        const val BOOK_CX = 32.5f // closed book centre inside the frame (the open book's centre is BOOK_W / 2 = 21.5, 11 px to the left)
        // Build 54 step 2: what each prop stands on. Lifts are scene units above the ground line GY.
        // Build 54 step 5a (D1): the stump + boombox sit STUMP_DROP lower (boombox bottom level with the cassette bottom); the stone + book are pushed
        // back BOOK_BACK units toward the horizon and drawn on a ~90 % grid (stone 25x17 cells, book frames 43x34, same cell sizes as before).
        private const val STUMP_DROP = 62f
        private const val BOOK_BACK = 26f
        internal const val BBX_LIFT = 78f - STUMP_DROP // boombox feet on the stump top (stump 83x26 cells of 4, top-centre row 8, feet 3 rows below it, 6 under GY, then dropped)
        internal const val CAS_LIFT = 16f // cassette bottom on the picnic blanket
        internal const val BOOK_LIFT = 36f + BOOK_BACK - 3f // closed book on the flat basalt stone (25x17 cells of 3, top-face centre row 5 = 36 above the stone's base, base at GY+3-BOOK_BACK)
        private const val STUMP_CX = 38 // stump sprite column under the boombox centre        // Build 50 cassette opening, seconds after the tap (concept art times minus its .4 s tap lead-in)
        // Build 52 step 3: two rattles (left, right) instead of four; everything else compressed to fit
        private const val RAT0 = .2f; private const val BAD0 = .3f; internal const val SPIN0 = .4f; private const val SL0 = .4f
        internal const val SPIN_END = 1.0f // the reels have stopped again (the ease-out below ends here)

        /** Degrees the reels have wound back [tp] seconds after the cassette tap: 630 deg/s top speed, eased in over .3 s from SPIN0 and out until SPIN_END. */
        internal fun reelAngle(tp: Float): Float {
            fun sm(u: Float): Float { val c = u.coerceIn(0f, 1f); return c * c * (3 - 2 * c) }
            var a = 0f; var x = SPIN0
            while (x < tp) {
                val d = min(.02f, tp - x)
                a += 630f * sm((x - SPIN0) / .3f) * (1f - sm((x - .7f) / .3f)) * d
                x += d
            }
            return a
        }

        /** The two reels of a CAS_IDLE cassette whose bitmap is drawn at [cl], [ct] with [f] units per sprite pixel, turned back by [a] degrees. */
        internal fun drawReels(c: Canvas, pal: Map<Char, Int>, a: Float, cl: Float, ct: Float, f: Float, fill: Paint, line: Paint) {
            for (wx in floatArrayOf(17.5f, 48.5f)) { // reel centres in sprite pixels (read off Sprites.CAS_IDLE)
                val x0 = cl + wx * f; val y0 = ct + 23.5f * f
                fill.color = pal['w'] ?: 0; c.drawCircle(x0, y0, 3.6f * f, fill)
                line.color = pal['r'] ?: 0; line.strokeWidth = 1.1f * f
                for (i in 0..2) {
                    val r = Math.toRadians((-a + 120f * i).toDouble())
                    c.drawLine(x0, y0, x0 + 3.2f * f * kotlin.math.cos(r).toFloat(), y0 + 3.2f * f * sin(r).toFloat(), line)
                }
                fill.color = pal['o'] ?: 0; c.drawCircle(x0, y0, .9f * f, fill)
            }
        }
        const val PAN0 = .8f // the window starts growing here, in the middle of the second rattle (MainActivity); rattling goes on until CAS_END
        private const val CAS_END = 1.0f
        private const val HOR = 1326f // horizon, scene units
        private const val SUN_X = 360f
        private const val SUN_R = 345f
        private const val MOON_X = 636f
        private const val MOON_Y = 150f

        /** Build 49: during the boot the props stay out of sight; startIntro() then starts the drop-in clock. */
        private const val DAWN_S = .56f
        /** 0 = boot sunrise not started (sun below the horizon, dawn sky) .. 1 = done; BootView drives it. */
        @Volatile var dawn = 1f
        /** Build 51: dark boot only. 0 = moon not in yet .. 1 = settled; plays the toggle's moon arc while the theme is already night. */
        @Volatile var moonIn = 1f
        fun holdIntro() { launchMs = SystemClock.elapsedRealtime() + 1_000_000_000L }
        fun startIntro() { launchMs = SystemClock.elapsedRealtime() }
        /** Build 51: Skip - jump to the finished home scene. */
        fun skipIntro() { launchMs = SystemClock.elapsedRealtime() - 10_000L }
        /** Build 51: seconds after the intro start when the cassette leaves the bay = the second boombox bounce (fall .3 + .72, bounce .34 -> 1.36 s). */
        internal const val CAS0 = 1.36f
        @Volatile var darkIntro = false
        @Volatile var moonLandMs = 0L // dark boot: when the moon reached its corner (0 = no wobble)
        private const val DK_T0 = .15f; private const val DK_FALL = .9f; private const val DK_ROCK = .34f
        private val DK_AMP = floatArrayOf(8f, 11f)
    }

    // Build 45: sprite and hexagon x (bbox centres, scene units) come from the real sprite widths, so both props sit the same
    // distance from their screen edge and the hexagon is centred in the gap between them.
    private val casW get() = CAS_F * (casBox[2] - casBox[0]).toFloat()
    private val bbxW get() = BBX_F * (bbxBox[2] - bbxBox[0]).toFloat()
    private val casX get() = MARGIN + casW / 2
    private val bbxX get() = W - MARGIN - bbxW / 2
    private val hexX get() = ((casX + casW / 2) + (bbxX - bbxW / 2)) / 2

    /** Centre of the Notebook hexagon prop in scene units (the Notebook window grows out of it). */
    fun hexCx() = hexX
    fun hexCy() = GY - BOOK_LIFT - HEX_R // Build 53: pointy-top, so the bottom point rests on the hill (centre = R above it); Build 54: the hill is the basalt stone

    // Build 47: the Notebook's Paste / Play buttons sit right above the cassette and the boombox (centre x and top y, scene units).
    fun casCx() = casX
    fun bbxCx() = bbxX
    fun casTop() = GY - CAS_LIFT - CAS_F * (casBox[3] - casBox[1]).toFloat()
    fun bbxTop() = GY - BBX_LIFT - BBX_F * (bbxBox[3] - bbxBox[1]).toFloat()

    /** 0 = head text shown, 1 = hidden (set by the Notebook's open / close progress). */
    var headFade = 0f
    var hexAway = 0f // Build 53: 1 = the Notebook hexagon has popped away (the book is shown instead); the shadow stays
        set(v) { if (v != field) { field = v; invalidate() } }

    private val hexShadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x55000000 }
    private val hexPath = Path()
    private val rHex = RectF()

    // Build 49: everything that differs between day and night lives in a Look; both are built once and the view cross-fades
    // between them from the shared Theme progress (no recreate, no flash).
    private inner class Look(val night: Boolean) {
        val bbxPal = if (night) Sprites.BBX_NIGHT else Sprites.BBX_DAY
        val casPal = if (night) Sprites.CAS_NIGHT else Sprites.CAS_DAY
        val bbxIdle = sprite(Sprites.BBX_IDLE, bbxPal)
        val bbxTicks = Array(CYCLE) { sprite(outlineNotes(Sprites.BBX_TICKS[it]), bbxPal) }
        val casIdle = sprite(Sprites.CAS_IDLE, casPal)
        private fun res(id: Int) = BitmapFactory.decodeResource(resources, id, BitmapFactory.Options().apply { inScaled = false })
        val book: Bitmap = res(if (night) R.drawable.book_night else R.drawable.book_day) // Build 53/54: 16 frames of 43x34, frame 0 = closed
        val stump: Bitmap = res(if (night) R.drawable.stump_night else R.drawable.stump_day)
        val basalt: Bitmap = res(if (night) R.drawable.basalt_night else R.drawable.basalt_day)
        val blanket: Bitmap = res(if (night) R.drawable.blanket_night else R.drawable.blanket_day)
        val hexFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = if (night) 0xFF1C1914.toInt() else 0xFFF2E4C8.toInt() }
        val hexLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (night) 0xFF8A8272.toInt() else 0xFF4A3520.toInt()
            style = Paint.Style.STROKE; strokeWidth = 6f; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        }
        val title = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = if (night) 0xFFA9B2C8.toInt() else 0xFFFFFFFF.toInt(); typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER; textSize = 96f } // Build 45: dimmer at night
        val sub = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = if (night) 0xFF7F889E.toInt() else 0xFFE8E4F4.toInt(); textAlign = Paint.Align.CENTER; textSize = 26f }
    }
    private val dayLook = Look(false)
    private val nightLook = Look(true)
    private val bbxBox = opaqueBox(dayLook.bbxIdle) // both looks share the same sprite shapes
    private val casBox = opaqueBox(dayLook.casIdle)
    private val firefly = fireflySprite()

    private val smooth = Paint(Paint.FILTER_BITMAP_FLAG)
    private val crisp = Paint().apply { isFilterBitmap = false } // nearest neighbour: pixel art
    private val alpha = Paint(Paint.FILTER_BITMAP_FLAG)
    private val themeListener: () -> Unit = { postInvalidateOnAnimation() }
    override fun onAttachedToWindow() {
        super.onAttachedToWindow(); Theme.addListener(themeListener); TtsService.onReadingChanged = themeListener
        if (BuildConfig.DEBUG) { drawMark = SystemClock.elapsedRealtime(); postDelayed(rateLog, 10_000L) }
    }
    override fun onDetachedFromWindow() { Theme.removeListener(themeListener); if (TtsService.onReadingChanged === themeListener) TtsService.onReadingChanged = null; removeCallbacks(rateLog); super.onDetachedFromWindow() }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF000000.toInt(); textSize = 11f * resources.displayMetrics.scaledDensity }
    private val labelBg = Paint().apply { color = BuildConfig.BUILD_COLOR }
    private val bay = Paint().apply { color = 0xFF0A0C12.toInt() }
    private val bayEdge = Paint().apply { color = 0xFF343A4C.toInt() }
    private val doorShade = Paint().apply { color = 0xFF000000.toInt() }
    private val doorM = Matrix()
    private val doorPath = Path()
    private var bottomInset = 0

    private val t0 get() = launchMs // Build 44: shared by every SceneView, so the intro (boombox fall) plays once per app launch, not per view
    private var tapT = -10f
    private var tapWho = -1
    // Build 50: cassette tap = 4 rattles (L R L R), reels wind back, a rewind hexagon spins up on the cassette and rises to its top edge;
    // MainActivity grows the History window from that point at PAN0. Times are seconds after the tap (concept art, clock shifted so the tap is 0).
    private var casPlay = false
    var canRattle: () -> Boolean = { false } // set by MainActivity: false while a window is open or the opening is already running
    private val ovFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ovLine = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val badgePath = Path()
    private var k = 1f
    private var ox = 0f
    private var oy = 0f
    private var down = -1
    private val rBbx = RectF()
    private val rCas = RectF()

    private fun fireflySprite(): Bitmap {
        val n = 41
        val px = IntArray(n * n)
        for (y in 0 until n) for (x in 0 until n) {
            val r = hypot((x - 20).toDouble(), (y - 20).toDouble())
            val a = (exp(-(r / 6.5) * (r / 6.5)) * .85 + (if (r < 2.2) 1.0 else 0.0)).coerceIn(0.0, 1.0)
            px[y * n + x] = ((a * 255).toInt() shl 24) or 0xD6FF7C
        }
        return Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888)
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        @Suppress("DEPRECATION")
        bottomInset = insets.systemWindowInsetBottom
        return insets
    }

    /** Scale of one concept-art unit in pixels (the window uses the same grid). */
    fun unit(): Float = max(width / W, height / H)

    /** A copy of a prop's tap box in scene units ([BOOMBOX], [NOTEBOOK] or [CASSETTE]); empty while that prop is not on screen yet. */
    fun propRect(which: Int): RectF = RectF(when (which) {
        BOOMBOX -> rBbx
        NOTEBOOK -> rHex
        CASSETTE -> rCas
        else -> RectF()
    })

    // Fix 3 (dark boot): the boombox falls once (no bounces), then rocks on landing; the cassette pops at the peak of the 2nd lean toward it.
    private val cas0 get() = if (darkIntro) DK_T0 + DK_FALL + 1.5f * DK_ROCK else CAS0 // the peak of tilt 2
    private fun leanDeg(t: Float): Float {
        val r = (t - DK_T0 - DK_FALL) / DK_ROCK
        if (!darkIntro || r < 0f || r >= 2f) return 0f
        val i = r.toInt()
        val v = sin(Math.PI * (r - i)).toFloat() * DK_AMP[i]
        return if (i == 0) v else -v // clockwise = right = away from the cassette (it is on the left); tilt 2 leans toward it
    }

    private fun dropH(t: Float, t0: Float, fall: Float, hs: Float): Float {
        if (t < t0) return hs
        if (t < t0 + fall) { val u = (t - t0) / fall; return hs * (1 - u * u) }
        if (darkIntro) return 0f
        var r = t - t0 - fall
        for ((hgt, dur) in arrayOf(52f to .34f, 16f to .2f)) {
            if (r < dur) { val s = r / dur; return hgt * 4 * s * (1 - s) }
            r -= dur
        }
        return 0f
    }

    private fun vib(t: Float, at: Float): Float {
        val u = (t - at) / .8f
        return if (u in 0f..1f) 4f * (1 - u) * sin((t - at) * 70f) else 0f
    }

    // Door angle in degrees: opens to 45 at DO0, closes from DC0 (same timing as the concept art).
    private fun doorAngle(t: Float): Float {
        val open = cas0 - .46f; val close = cas0 + .55f // Build 51: door fully open as the second bounce starts; the cassette pops out on it
        return when {
            t < open -> 0f
            t < close -> { val u = ((t - open) / .45f).coerceIn(0f, 1f); 45f * (1 - (1 - u) * (1 - u) * (1 - u)) }
            else -> 45f * (1 - smoothstep((t - close) / .4f))
        }
    }

    /** Build 51: scene-unit size of one sprite pixel rounded to a whole number of device pixels. */
    private fun snapF(f: Int): Float = max(1, Math.round(f * k)) / k
    /** Aligns a scene-unit coordinate to a whole device pixel ([o] = the scene origin offset in device pixels). */
    private fun snapV(v: Float, o: Float): Float = (Math.round(o + v * k) - o) / k

    private fun smoothstep(u: Float): Float { val c = u.coerceIn(0f, 1f); return c * c * (3 - 2 * c) }

    override fun onDraw(c: Canvas) {
        val t = (SystemClock.elapsedRealtime() - t0) / 1000f
        k = unit()
        ox = (width - W * k) / 2
        oy = height - H * k
        val p = Theme.eased()
        c.save()
        c.translate(ox, oy)
        c.scale(k, k)
        // Build 49 patch 5: boot sunrise = the toggle's sunset played backwards from "sun just below the horizon" (s .56) to day; only the sun, sky and light colours move
        drawBackground(c, if (dawn < 1f) DAWN_S * (1f - smoothstep(dawn)) else p)
        if (p < 1f) drawLook(c, dayLook, t)
        if (p > 0f) {
            if (p < 1f) c.saveLayerAlpha(-400f, -1800f, W + 400f, H + 300f, (p * 255).toInt())
            drawLook(c, nightLook, t)
            if (p < 1f) c.restore()
        }
        c.restore()

        // Build label, bottom-left (screen pixels)
        val tw = label.measureText(labelText)
        val pad = 6f * resources.displayMetrics.density
        val lx = 8f * resources.displayMetrics.density
        val lb = height - bottomInset - 8f * resources.displayMetrics.density
        c.drawRect(lx, lb - label.textSize - pad, lx + tw + 2 * pad, lb + pad / 2, labelBg)
        c.drawText(labelText, lx + pad, lb - pad / 2, label)

        // Item 15: the full scene redraws only while it really changes (theme change, intro, a read, a tap vibration). The
        // fireflies and the tile are in fx. One trailing redraw after the last busy frame, then nothing until the next invalidate().
        val busy = Theme.animating || dawn < 1f || moonIn < 1f || t < cas0 + 2.3f || SystemClock.elapsedRealtime() - moonLandMs < 900 || TtsService.reading || t - tapT < (if (casPlay) 2.2f else 1f)
        if (BuildConfig.DEBUG) countDraw(busy)
        if (busy) { postInvalidateOnAnimation(); wasBusy = true }
        else if (wasBusy) { wasBusy = false; postInvalidateDelayed(450L) }
    }

    private var wasBusy = false
    private var lastPlaying = false
    private var drawN = 0
    private var drawMark = 0L
    private fun countDraw(busy: Boolean) { drawN++; lastBusy = busy }
    private var lastBusy = false
    private val rateLog = object : Runnable { // debug proof of the redraw rates: one line per 10 s, printed even when nothing draws
        override fun run() {
            val now = SystemClock.elapsedRealtime()
            val ms = now - drawMark
            android.util.Log.i("VoiceMergePoc", "redraw: scene $drawN onDraw / fx $fxDraws onDraw in $ms ms (scene ${"%.1f".format(drawN * 1000f / ms)}/s fx ${"%.1f".format(fxDraws * 1000f / ms)}/s theme=${"%.2f".format(Theme.progress)} busy=$lastBusy)")
            drawN = 0; fxDraws = 0; drawMark = now
            postDelayed(this, 10_000L)
        }
    }

    // ---- Build 49 fix: layered sky. s = Theme.eased() (0 day .. 1 night). No day/night image crossfade: the sky is a gradient that
    // runs day -> sunset -> dusk -> night, the sun is its own disc that sinks behind the pasture, the moon arcs in from the left.
    private fun ly(id: Int) = BitmapFactory.decodeResource(resources, id)
    private val lyGroundDay = ly(R.drawable.ly_ground_day)
    private val lyGroundNight = ly(R.drawable.ly_ground_night)
    private val lyBeams = ly(R.drawable.ly_beams)
    private val lyCloudsDay = ly(R.drawable.ly_clouds_day)
    private val lyCloudsNight = ly(R.drawable.ly_clouds_night)
    private val lyStars = ly(R.drawable.ly_stars)
    private val lyGlow = ly(R.drawable.ly_glow)
    // Fix 4: the moon art has a faint round warm halo that fills the crescent's cut-out (reads as a sun behind it); keep only the solid crescent
    private val lyMoon = ly(R.drawable.ly_moon).let { src ->
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val m = android.graphics.ColorMatrix(floatArrayOf(1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 6f, -2.2f * 255f))
        Canvas(out).drawBitmap(src, 0f, 0f, Paint().apply { colorFilter = android.graphics.ColorMatrixColorFilter(m) })
        out
    }
    private val skyPos = floatArrayOf(0f, 380f / HOR, 700f / HOR, 900f / HOR, 1060f / HOR, 1200f / HOR, 1f)
    private val skyKeys = arrayOf( // 7 stops each: day, sunset, dusk, night
        intArrayOf(0x262A68, 0x48468A, 0x805A98, 0xD47C70, 0xF4B258, 0xE87034, 0xC03A26),
        intArrayOf(0x2E2462, 0x68347E, 0xB04070, 0xEC5846, 0xFF8432, 0xFF5C1E, 0xE8321C),
        intArrayOf(0x100E30, 0x26184C, 0x4E2058, 0x70264E, 0x882E40, 0x802C34, 0x5C2028),
        intArrayOf(0x020307, 0x030409, 0x04050B, 0x05060C, 0x06070D, 0x06070E, 0x07080F))
    private val keyS = floatArrayOf(0f, .38f, .72f, 1f)
    // Fix 5: dithered gradients. The sky is an 8-bit gradient; at night it spans only ~5 levels (2..7 of 255), so without dither it shows as steps/blocks.
    private val skyPaint = Paint(Paint.DITHER_FLAG)
    private val skyCols = IntArray(7)
    private val bgPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val addPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply { xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.ADD) }
    private val sunPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    private val scrimPaint = Paint(Paint.DITHER_FLAG)
    private val dstR = RectF()

    private fun lerpC(a: Int, b: Int, u: Float): Int {
        fun ch(sh: Int): Int { val x = a shr sh and 255; val y = b shr sh and 255; return (x + (y - x) * u).toInt().coerceIn(0, 255) }
        return ch(16) shl 16 or (ch(8) shl 8) or ch(0)
    }

    /** Colour of a 4-key track (day, sunset, dusk, night) at s. */
    private fun track(s: Float, k: IntArray): Int {
        var i = 0
        while (i < 2 && s > keyS[i + 1]) i++
        return lerpC(k[i], k[i + 1], smoothstep((s - keyS[i]) / (keyS[i + 1] - keyS[i])))
    }

    private fun drawBackground(c: Canvas, s: Float) {
        // Sky gradient
        for (i in 0 until 7) skyCols[i] = 0xFF000000.toInt() or track(s, intArrayOf(skyKeys[0][i], skyKeys[1][i], skyKeys[2][i], skyKeys[3][i]))
        skyPaint.shader = android.graphics.LinearGradient(0f, 0f, 0f, HOR, skyCols, skyPos, android.graphics.Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, W, HOR + 2f, skyPaint)
        // Sun: sinks behind the pasture over the first 55 % of the change (sunrise = the same in reverse)
        val e = smoothstep(s / .55f)
        val cy = HOR + (SUN_R + 24f) * e
        val vis = ((HOR + SUN_R - cy) / SUN_R).coerceIn(0f, 1f)
        if (vis > 0f) {
            val glowCol = lerpC(0xF8924A, 0xFF4E24, e)
            val ga = { f: Float -> ((.5f * Math.pow((1f - f).toDouble(), 2.2).toFloat()) * vis * 255).toInt() shl 24 or glowCol }
            glowPaint.shader = android.graphics.RadialGradient(SUN_X, cy, 2.1f * SUN_R, intArrayOf(ga(0f), ga(.25f), ga(.5f), ga(.75f), ga(1f)), floatArrayOf(0f, .25f, .5f, .75f, 1f), android.graphics.Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, W, HOR, glowPaint)
            addPaint.alpha = (vis * 255).toInt()
            c.save(); c.translate(0f, cy - HOR); c.drawBitmap(lyBeams, 0f, 0f, addPaint); c.restore()
            val hi = lerpC(0xF99C58, 0xFF5A28, e); val gold = lerpC(0xE8763A, 0xE83C18, e)
            sunPaint.shader = android.graphics.RadialGradient(SUN_X, cy, SUN_R, intArrayOf(0xFF000000.toInt() or hi, 0xFF000000.toInt() or lerpC(hi, gold, .25f), 0xFF000000.toInt() or gold), floatArrayOf(0f, .5f, 1f), android.graphics.Shader.TileMode.CLAMP)
            c.drawCircle(SUN_X, cy, SUN_R, sunPaint)
        }
        // Day clouds pick up the sunset light, then go dark and fade out
        val cm = track(s, intArrayOf(0xFFFFFF, 0xFFBEA0, 0x6E4664, 0x14141E))
        bgPaint.colorFilter = android.graphics.LightingColorFilter(0xFF000000.toInt() or cm, 0)
        bgPaint.alpha = ((1f - smoothstep((s - .6f) / .4f)) * 255).toInt()
        if (bgPaint.alpha > 0) c.drawBitmap(lyCloudsDay, 0f, 0f, bgPaint)
        bgPaint.colorFilter = null
        // Night: dark clouds, stars, thin horizon glow (all fade in late)
        val na = smoothstep((s - .55f) / .4f)
        if (na > 0f) {
            bgPaint.alpha = (na * 255).toInt(); c.drawBitmap(lyCloudsNight, 0f, 0f, bgPaint)
            bgPaint.alpha = (smoothstep((s - .62f) / .34f) * 255).toInt(); c.drawBitmap(lyStars, 0f, 0f, bgPaint)
        }
        val ga2 = smoothstep((s - .5f) / .4f)
        if (ga2 > 0f) { addPaint.alpha = (ga2 * 255).toInt(); dstR.set(0f, HOR - 199f, W, HOR + 1f); c.drawBitmap(lyGlow, null, dstR, addPaint) }
        // Status-bar scrim (day only)
        val sa = (1f - s)
        if (sa > 0f) {
            fun al(f: Float) = ((.38f * Math.pow((1f - f).toDouble(), 1.5).toFloat()) * sa * 255).toInt() shl 24
            scrimPaint.shader = android.graphics.LinearGradient(0f, 0f, 0f, 140f, intArrayOf(al(0f), al(.25f), al(.5f), al(.75f), al(1f)), floatArrayOf(0f, .25f, .5f, .75f, 1f), android.graphics.Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, W, 140f, scrimPaint)
        }
        // Moon (item 4): enters from the left and arcs to its spot top right; eased over the second half of the change
        val mu = smoothstep(((if (moonIn < 1f) .45f + .55f * moonIn else s) - .45f) / .55f)
        if (mu > 0f) {
            val v = 1f - mu
            val mx = v * v * -130f + 2f * v * mu * 250f + mu * mu * MOON_X
            val my = v * v * 420f + 2f * v * mu * -60f + mu * mu * MOON_Y
            bgPaint.alpha = (min(1f, mu * 4f) * 255).toInt()
            // Fix 4: on landing one tilt clockwise to ~2 o'clock (55 deg, fast ease-out), then a slower ease back to rest, about the moon's centre (.8 s)
            val wu = if (moonLandMs > 0L) (SystemClock.elapsedRealtime() - moonLandMs) / 800f else 1f
            c.save()
            if (wu in 0f..1f) {
                val up = if (wu < .3f) { val q = 1f - wu / .3f; 1f - q * q * q } else 1f - smoothstep((wu - .3f) / .7f)
                c.rotate(55f * up, mx, my)
            }
            c.drawBitmap(lyMoon, mx - lyMoon.width / 2f, my - lyMoon.height / 2f, bgPaint)
            c.restore()
        }
        // Pasture on top of everything (hides the sinking sun); it darkens with the light, the night grass fades in at the end
        val gm = track(s, intArrayOf(0xFFFFFF, 0xFFCCB2, 0x735973, 0x1E2633))
        bgPaint.colorFilter = android.graphics.LightingColorFilter(0xFF000000.toInt() or gm, 0)
        bgPaint.alpha = 255
        dstR.set(0f, HOR, W, H)
        c.drawBitmap(lyGroundDay, null, dstR, bgPaint)
        bgPaint.colorFilter = null
        val gn = smoothstep((s - .6f) / .4f)
        if (gn > 0f) { bgPaint.alpha = (gn * 255).toInt(); c.drawBitmap(lyGroundNight, null, dstR, bgPaint) }
    }

    /** Where the History window starts growing (scene units): just above the cassette's top edge, its exposed tape area. */
    fun stripY() = casTop() - 20f

    // Two rattles of .4 s from RAT0: left, right, leaning about the cassette's bottom edge.
    private fun rattle(c: Canvas, tp: Float, px: Float, py: Float) {
        var s = 0f
        for (i in 0..1) {
            val u = ((tp - RAT0 - .4f * i) / .4f).coerceIn(0f, 1f)
            val v = sin(Math.PI * u).toFloat()
            s += if (i % 2 == 0) v else -v
        }
        var lean = 8f * s // degrees, positive = leaning left
        val env = kotlin.math.abs(lean) / 8f
        lean += 1.5f * env * sin(tp * 39f)
        c.translate(7f * env * sin(tp * 46.5f + .5f), -2f * env * kotlin.math.abs(sin(tp * 25.5f)))
        c.rotate(-lean, px, py)
    }

    // Reels wound backwards (counterclockwise) and the rewind hexagon: spins up on the cassette, then rises to its top edge and shrinks.
    private fun cassetteFx(c: Canvas, L: Look, tp: Float, cl: Float, ct: Float, f: Float, cx: Float, cy: Float) {
        if (tp >= SPIN0) drawReels(c, L.casPal, reelAngle(tp), cl, ct, f, ovFill, ovLine) // shared with the tutorial's cave cassette
        if (tp < BAD0 || tp >= PAN0 + .15f) return
        val u = ((tp - BAD0) / .5f).coerceIn(0f, 1f)
        val oc = 1f - (1f - u) * (1f - u) * (1f - u)
        val ob = 1f + 2.3f * (u - 1f) * (u - 1f) * (u - 1f) + 1.3f * (u - 1f) * (u - 1f)
        val s = smoothstep(((tp - SL0) / (PAN0 - SL0)).coerceIn(0f, 1f))
        val r = (92f * ob * (1f - s) + 44f * s) / 2f
        val by = cy + (stripY() - cy) * s
        val al = 1f - ((tp - PAN0) / .15f).coerceIn(0f, 1f)
        c.save(); c.translate(cx, by); c.rotate(-720f * (1f - oc))
        badgePath.rewind()
        for (i in 0 until 6) { val ang = Math.toRadians(60.0 * i); val px = r * kotlin.math.cos(ang).toFloat(); val py = r * sin(ang).toFloat(); if (i == 0) badgePath.moveTo(px, py) else badgePath.lineTo(px, py) }
        badgePath.close()
        ovFill.color = L.hexFill.color; ovFill.alpha = (255 * al).toInt(); c.drawPath(badgePath, ovFill)
        ovLine.color = L.hexLine.color; ovLine.alpha = (255 * al).toInt(); ovLine.strokeWidth = 6f; c.drawPath(badgePath, ovLine)
        ovFill.color = L.hexLine.color; ovFill.alpha = (255 * al).toInt()
        for (kk in 0..1) { // two left-pointing triangles = rewind
            val tip = -.5f * r + kk * .5f * r
            badgePath.rewind(); badgePath.moveTo(tip, 0f); badgePath.lineTo(tip + .5f * r, -.3f * r); badgePath.lineTo(tip + .5f * r, .3f * r); badgePath.close()
            c.drawPath(badgePath, ovFill)
        }
        c.restore()
    }

    // Soft ground shadow: three nested ovals, no blur filter (stays cheap on the hardware canvas).
    private fun stoneShadow(c: Canvas, cx: Float, cy: Float, w: Float, h: Float) {
        hexShadow.alpha = 30
        for (i in 0..2) { val s = 1f - .17f * i; c.drawOval(cx - w * s / 2, cy - h * s / 2, cx + w * s / 2, cy + h * s / 2, hexShadow) }
    }

    // One complete look (head, props, fireflies) in scene units; the canvas is already translated and scaled.
    private fun drawLook(c: Canvas, L: Look, t: Float) {
        val night = L.night
        val hexFill = L.hexFill; val hexLine = L.hexLine; val title = L.title; val sub = L.sub
        val bbxIdle = L.bbxIdle; val bbxTicks = L.bbxTicks; val casIdle = L.casIdle
        // Head
        if (headFade < 1f) { // Build 46: title and subtitle fade out while the Notebook is open
            title.alpha = ((1f - headFade) * 255).toInt(); sub.alpha = title.alpha
            c.drawText("R&R", W / 2, 108f + title.textSize * .35f, title)
            c.drawText("Reading and writing for dyslexia", W / 2, 176f + sub.textSize * .35f, sub)
        }

        // Build 54 step 2: scenery under the props: stump (boombox), blanket (cassette only), basalt stone (book)
        val pf = snapF(4)
        stoneShadow(c, hexX + 6f, GY + 2f - BOOK_BACK, L.basalt.width * 3f * 1.1f, 12f) // farthest back: drawn first
        stoneShadow(c, bbxX + 20f, GY + 2f + STUMP_DROP, L.stump.width * 4f * .95f, 16f)
        stoneShadow(c, casX, GY + 9f, L.blanket.width * 4f * 1.02f, 14f)
        val sl = snapV(bbxX - STUMP_CX * pf, ox); val st = snapV(GY + 6f + STUMP_DROP - L.stump.height * pf, oy)
        c.drawBitmap(L.stump, null, RectF(sl, st, sl + L.stump.width * pf, st + L.stump.height * pf), crisp)
        val kl = snapV(casX - L.blanket.width * pf / 2f, ox); val kt = snapV(GY + 10f - L.blanket.height * pf, oy)
        c.drawBitmap(L.blanket, null, RectF(kl, kt, kl + L.blanket.width * pf, kt + L.blanket.height * pf), crisp)
        val bsf = snapF(3)
        val ql = snapV(hexX - L.basalt.width * bsf / 2f, ox); val qt = snapV(GY + 3f - BOOK_BACK - L.basalt.height * bsf, oy)
        c.drawBitmap(L.basalt, null, RectF(ql, qt, ql + L.basalt.width * bsf, qt + L.basalt.height * bsf), crisp)

        val reading = TtsService.reading
        val playing = reading && TtsService.playing()
        if (BuildConfig.DEBUG && playing != lastPlaying) { lastPlaying = playing; android.util.Log.i("VoiceMergePoc", "rays: ${if (playing) "on" else "off"} (reading=$reading)") }
        // Boombox: drops in, then idle; animates only while R&R is reading
        val bh = if (darkIntro) dropH(t, DK_T0, DK_FALL, GY + 260f) else dropH(t, .3f, .72f, GY + 260f)
        val lean = leanDeg(t)
        val bb = bbxBox
        val bmp = if (playing) bbxTicks[((SystemClock.elapsedRealtime() / FRAME_MS) % CYCLE).toInt()] else bbxIdle
        val bx = bbxX + (if (tapWho == BOOMBOX) vib(t, tapT) else 0f)
        // Build 51: whole device pixels per sprite pixel (bf) and a device-pixel-aligned origin, so every sprite pixel is the same size (sharper)
        val bf = snapF(BBX_F)
        val bl = snapV(bx - bf * (bb[0] + bb[2]) / 2f, ox)
        val feetY = GY - BBX_LIFT // Build 54: the feet stand on the stump top
        val btop = snapV(feetY - bh - bf * bb[3], oy)
        c.save()
        if (lean != 0f) c.rotate(lean, bx, feetY - bh) // rocks about its feet
        c.drawBitmap(bmp, null, RectF(bl, btop, bl + bmp.width * bf, btop + bmp.height * bf), crisp)
        rBbx.set(bl + bf * bb[0], btop + bf * bb[1], bl + bf * bb[2], btop + bf * bb[3])

        // Cassette door (bottom-hinged, opens 45 deg at most): dark bay, the small cassette waiting inside, then the door
        val cb = casBox
        val ang = doorAngle(t)
        if (ang > 2f) {
            val x0 = bl + bf * DOOR[0]; val y0 = btop + bf * DOOR[1]; val x1 = bl + bf * DOOR[2]; val y1 = btop + bf * DOOR[3]
            c.drawRect(x0 + 4f, y0 + 4f, x1 - 5f, y1 - 5f, bay)
            c.drawRect(x0 + 4f, y1 - 6f, x1 - 5f, y1 - 4f, bayEdge)
            if (t < cas0) {
                val f0 = 62f / 66f
                val cx0 = bl + 43f * bf - f0 * (cb[0] + cb[2]) / 2f
                val cy0 = btop + 25.5f * bf - f0 * (cb[1] + cb[3]) / 2f
                c.drawBitmap(casIdle, null, RectF(cx0, cy0, cx0 + casIdle.width * f0, cy0 + casIdle.height * f0), crisp)
            }
            val a = Math.toRadians(ang.toDouble())
            val cs = Math.cos(a).toFloat(); val sn = Math.sin(a).toFloat()
            val dw = x1 - x0; val dh = y1 - y0
            val fe = y1 - dh * cs
            val ex = dw * .11f * sn
            val src = floatArrayOf(DOOR[0].toFloat(), DOOR[1].toFloat(), DOOR[2].toFloat(), DOOR[1].toFloat(), DOOR[2].toFloat(), DOOR[3].toFloat(), DOOR[0].toFloat(), DOOR[3].toFloat())
            val dst = floatArrayOf(x0 - ex, fe, x1 + ex, fe, x1, y1, x0, y1)
            doorM.setPolyToPoly(src, 0, dst, 0, 4)
            c.save()
            c.concat(doorM)
            c.clipRect(DOOR[0].toFloat(), DOOR[1].toFloat(), DOOR[2].toFloat(), DOOR[3].toFloat())
            c.drawBitmap(bbxIdle, 0f, 0f, crisp)
            c.restore()
            doorShade.alpha = (255 * .32f * sn).toInt()
            doorPath.rewind(); doorPath.moveTo(dst[0], dst[1]); doorPath.lineTo(dst[2], dst[3]); doorPath.lineTo(dst[4], dst[5]); doorPath.lineTo(dst[6], dst[7]); doorPath.close()
            c.drawPath(doorPath, doorShade)
        }
        c.restore() // end of the boombox's rock

        // Cassette: leaves the boombox bay at FLY0 on an arc, lands with a small hop
        val ch = (cb[3] - cb[1]).toFloat()
        val cf = snapF(CAS_F)
        val landCy = GY - CAS_LIFT - cf * ch / 2
        val u = (t - cas0) / 1.0f
        var show = u >= 0f
        val casXv = casX
        var ccx = casXv
        var ccy = landCy
        var f = cf
        if (u in 0f..1f) {
            val e = smoothstep(u)
            var sx = bl + 43f * bf
            var sy = btop + 25.5f * bf
            if (lean != 0f) { // the bay moves with the rocking boombox
                val ra = Math.toRadians(lean.toDouble()); val rc = Math.cos(ra).toFloat(); val rs = Math.sin(ra).toFloat()
                val pyv = feetY - bh; val dx = sx - bx; val dy = sy - pyv
                sx = bx + dx * rc - dy * rs; sy = pyv + dx * rs + dy * rc
            }
            f =(62f / 66f) + (cf - 62f / 66f) * e
            ccx = sx + (casXv - sx) * e
            val ey = GY - CAS_LIFT - f * ch / 2
            ccy = sy + (ey - sy) * e - 200f * 4f * u * (1 - u)
        } else if (u > 1f) {
            val s = (u - 1f) / .3f
            if (s in 0f..1f) ccy -= 22f * 4f * s * (1 - s)
        }
        if (show) {
            val tp = if (casPlay && tapWho == CASSETTE) t - tapT else -1f
            val fx = tp >= 0f && tp < CAS_END
            if (!fx) ccx += if (tapWho == CASSETTE) vib(t, tapT) else 0f
            var cl = ccx - f * (cb[0] + cb[2]) / 2f
            var ct = ccy - f * (cb[1] + cb[3]) / 2f
            if (f == cf) { cl = snapV(cl, ox); ct = snapV(ct, oy) } // settled: device-pixel aligned
            c.save()
            if (fx) rattle(c, tp, ccx, ct + f * cb[3])
            c.drawBitmap(casIdle, null, RectF(cl, ct, cl + casIdle.width * f, ct + casIdle.height * f), crisp)
            if (fx) cassetteFx(c, L, tp, cl, ct, f, ccx, ccy)
            c.restore()
            if (u > 1.3f) rCas.set(cl + f * cb[0], ct + f * cb[1], cl + f * cb[2], ct + f * cb[3]) else rCas.setEmpty()
        } else rCas.setEmpty()

        // Notebook hexagon: appears after the cassette has landed, small hop, then stands on the hill
        val hu = ((t - (cas0 + 1.2f)) / .5f).coerceIn(0f, 1f)
        if (hu > 0f) {
            val hop = if (hu < 1f) 30f * 4f * hu * (1 - hu) else 0f
            val hx = hexX // Build 53 round 4: no tap wiggle
            val bs = BOOK_S; val bw = BOOK_W * bs; val bh = BOOK_H * bs
            val bt = GY - BOOK_LIFT + 2f + 3f * bs - bh - hop // the closed sprite book stands on the basalt stone (frame 0, right half of the 43x34 box; spine 11 px left of the box centre)
            val bl = hx - BOOK_CX * bs
            if (hexAway <= 0f) { crisp.alpha = (hu * 255).toInt(); c.drawBitmap(L.book, Rect(0, 0, BOOK_W, BOOK_H), RectF(bl, bt, bl + bw, bt + bh), crisp); crisp.alpha = 255 }
            if (hu >= 1f) rHex.set(hx - 15f * bs, bt + 4f * bs, hx + 15f * bs, bt + 32f * bs) else rHex.setEmpty()
        } else rHex.setEmpty()

    }

    // ---- Item 15: the fireflies and the theme tile live in their own overlay view (fx), so the full scene redraws only when the
    // scene itself changes. fx sits right above this view in MainActivity's root and passes touches through (the tile's touch
    // handling stays in onTouchEvent here).
    val fx: View = object : View(ctx) {
        override fun onAttachedToWindow() { super.onAttachedToWindow(); Theme.addListener(fxListener) }
        override fun onDetachedFromWindow() { Theme.removeListener(fxListener); super.onDetachedFromWindow() }
        override fun onTouchEvent(e: MotionEvent) = false
        override fun onDraw(c: Canvas) {
            val kk = max(width / W, height / H)
            c.save(); c.translate((width - W * kk) / 2, height - H * kk); c.scale(kk, kk)
            val t = (SystemClock.elapsedRealtime() - t0) / 1000f
            drawFireflies(c, t)
            drawToggle(c)
            drawInfo(c)
            val flying = drawGuide(c)
            c.restore()
            if (BuildConfig.DEBUG) fxDraws++
            // full rate only while the tile moves / fades or the theme runs; otherwise a 20 fps tick, and none at all when there is
            // nothing to animate (light mode with the tile hidden)
            if (tileDown || togMoving || infoMoving || Theme.animating || tileY != TILE_HOME || flying) postInvalidateOnAnimation()
            else if (togA > 0f || Theme.progress > 0f || hintOn || blinkOn || guideAt >= 0L) postInvalidateDelayed(50L) // blinkOn: keeps the (i) blink running; guideAt: the hovering firefly glows
        }
    }
    private val fxListener: () -> Unit = { fx.postInvalidateOnAnimation() }
    private var fxDraws = 0
    override fun invalidate() { super.invalidate(); (fx as View?)?.invalidate() } // null while View's own constructor runs

    private fun drawFireflies(c: Canvas, t: Float) { // night only, around the boombox and around the cassette once it is out
        val p = Theme.eased()
        if (p <= 0f) return
        for (ff in Sprites.FIREFLIES) {
            val grpA = if (ff[0] > .5f) ((t - cas0) / 1f).coerceIn(0f, 1f) else 1f
            if (grpA <= 0f) continue
            val x = ff[1] + ff[3] * sin(ff[5] * t + ff[8])
            val y = min(ff[2] + ff[4] * sin(ff[6] * t + ff[9]) + 8f * sin(.6f * t + ff[8]), GY + 4f)
            val a = p * grpA * (.45f + .65f * sin(ff[7] * t + ff[10])).coerceIn(0f, 1f)
            alpha.alpha = (a * 255).toInt()
            c.drawBitmap(firefly, x - 20f, y - 20f, alpha)
        }
    }

    // ---- Build 49: theme toggle tile (right edge, home screen only). Press shows chevrons in the swipe direction; swipe up = light, down = dark.
    /** Shown only after the boot, and never while the Notebook is open. */
    var toggleOn = false
        set(v) { field = v; invalidate() }
    var windowOpen = false // set by MainActivity while Settings / History is open
        set(v) { field = v; invalidate() }
    private var togA = 0f
    private var togMoving = false
    private var tileDown = false
    private var tilePressAt = -10f // press time, seconds (elapsedRealtime)
    // Patch 4: the tile has ONE home (TILE_HOME) in both modes. While a finger is down, tile and scene move with the finger 1:1
    // (tile by dy units, progress by dy / TRAVEL), nothing else moves them; on release the tile glides home and the scene finishes
    // (past TRIG) or rewinds.
    private var tileY = TILE_HOME
    private var lastTileMs = 0L
    private var grabY = 0f // finger y at the press (scene units)
    private var grabP = 0f // Theme.progress at the press
    private var grabTile = 0f // tile y at the press
    private var originNight = false // the settled mode when the press began (the mode being left)
    private var vel: VelocityTracker? = null
    private val tileFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tileEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f }
    private val tileText = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER; textSize = 22f }
    private val chevP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 5f; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val tilePath = Path()
    private val tileC = floatArrayOf(662f, 810f) // x, current y (scene units)
    private fun mix(a: Int, b: Int, p: Float): Int {
        fun ch(s: Int) = (((a shr s) and 255) + (((b shr s) and 255) - ((a shr s) and 255)) * p).toInt()
        return (ch(24) shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }
    private fun tileHexR() = TILE_W / 1.7320508f

    private fun drawToggle(c: Canvas) {
        val want = toggleOn && Prefs.showToggle(context) && headFade < .5f && !windowOpen // hidden while Settings / History is open
        togA += ((if (want) 1f else 0f) - togA) * .12f
        togMoving = kotlin.math.abs((if (want) 1f else 0f) - togA) > .01f // still fading in / out: needs full-rate frames
        if (togA < .01f) { togA = 0f; tileDown = false; return }
        val now = SystemClock.elapsedRealtime() / 1000f
        val toLight = Theme.isNight(context) // the tile offers the mode you would switch TO
        val dirn = if (toLight) 1f else -1f // up = light, down = dark
        val p = Theme.eased() // 0 day .. 1 night
        val pulse = if (tileDown) 1f else 1f + .035f * sin(now * 2.6f)
        val nowMs = SystemClock.elapsedRealtime()
        if (!tileDown && tileY != TILE_HOME) { // glide home (time-based, ~170 ms time constant)
            val dt = ((nowMs - lastTileMs) / 1000f).coerceIn(0f, .05f)
            tileY += (TILE_HOME - tileY) * (1f - Math.exp(-6.0 * dt).toFloat())
            if (kotlin.math.abs(TILE_HOME - tileY) < .3f) tileY = TILE_HOME
        }
        lastTileMs = nowMs
        val ty = tileY
        tileC[1] = ty
        val edge = mix(0xFFC98A5E.toInt(), 0xFF72C7BA.toInt(), p) // day .. night
        val fill = mix(0xFFFDF4E8.toInt(), 0xFF262B39.toInt(), p)
        val lab = mix(0xFF6E5242.toInt(), 0xFFBED6D2.toInt(), p)
        val acc = mix(0xFFD65C38.toInt(), 0xFF4FA79A.toInt(), p)
        val a = togA * (1f - headFade)
        val r = tileHexR() * pulse
        tilePath.rewind()
        for (i in 0 until 6) {
            val ang = Math.toRadians(90.0 + 60.0 * i)
            val px = 662f + r * Math.cos(ang).toFloat(); val py = ty + r * Math.sin(ang).toFloat()
            if (i == 0) tilePath.moveTo(px, py) else tilePath.lineTo(px, py)
        }
        tilePath.close()
        tileFill.color = fill; tileFill.alpha = (95 * a * (if (tileDown) 1.5f else 1f)).toInt().coerceAtMost(255)
        tileEdge.color = edge; tileEdge.alpha = (210 * a).toInt()
        c.drawPath(tilePath, tileFill)
        c.drawPath(tilePath, tileEdge)
        tileText.color = lab; tileText.alpha = (240 * a).toInt()
        c.drawText(if (toLight) "Light" else "Dark", 662f, ty + tileText.textSize * .35f, tileText)
        val fa = if (tileDown) ((now - tilePressAt) / .25f).coerceIn(0f, 1f) else 0f // chevrons only while a finger is on it
        if (fa > 0f) for (i in 0 until 3) {
            val pa = .35f + .65f * (.5f + .5f * sin(now * 5f - i * 1.3f))
            val y = ty - dirn * (r + 26f + 24f * i) // outside the tile, ahead of it
            val s = -dirn
            chevP.color = acc; chevP.alpha = (235 * pa * fa * a).toInt()
            c.drawLine(662f - 20f, y - s * 8f, 662f, y + s * 8f, chevP)
            c.drawLine(662f, y + s * 8f, 662f + 20f, y - s * 8f, chevP)
        }
    }

    // ---- Build 55: the info (i) hexagon (top left, same look as the theme tile, fades with it and with the head)
    private var infoA = 0f
    private var infoMoving = false
    private val infoPath = Path()
    private val infoText = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD); textAlign = Paint.Align.CENTER; textSize = 62f }

    // Step 5: until the tutorial has been opened once, a small "Start here" pill points at the (i) and a ring pulses around it.
    private val hintRect = RectF(142f, 104f, 262f, 152f)
    private val hintPath = Path()
    private var hintOn = false
    private val hintText = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER; textSize = 25f }
    private val hintRing = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 4f; strokeJoin = Paint.Join.ROUND }

    /** Step 3: set by MainActivity on the very first launch until the info window has opened; the (i) hexagon blinks meanwhile. */
    var infoBlink = false
        set(v) { field = v; invalidate() }
    private var blinkOn = false
    /** Step 3: true for the whole first-launch process; no "Start here" pill (drawn or tappable), the firefly guide points instead. */
    var noPill = false
        set(v) { field = v; invalidate() }

    // Step 3: the first-launch firefly guide. Flies in (1.2 s), circles the (i) once (1.4 s), settles next to it (0.6 s), then hovers and glows.
    private var guideAt = -1L // elapsedRealtime when it started, -1 = off
    private var guideStill = false // Remove animations / a recreated activity: it is just there, hovering
    private val guideP = Paint(Paint.FILTER_BITMAP_FLAG)
    private val guideXY = FloatArray(2)
    fun guideStart(animate: Boolean) { guideAt = SystemClock.elapsedRealtime(); guideStill = !animate; invalidate() }
    fun guideOff() { guideAt = -1L; invalidate() }

    /** Returns true while it is still flying (needs full-rate frames). */
    private fun drawGuide(c: Canvas): Boolean {
        if (guideAt < 0L) return false
        val t = (SystemClock.elapsedRealtime() - guideAt) / 1000f
        val hx = GUIDE_HX + 4f * sin(1.3f * t); val hy = GUIDE_HY + 6f * sin(.9f * t) // the hover bob
        val cx = INFO_X + 72f; val cy = INFO_Y // where the circle starts and ends
        if (guideStill || t >= GUIDE_END) { guideXY[0] = hx; guideXY[1] = hy }
        else if (t < GUIDE_FLY) { // cubic bezier in from the lower left edge
            val u = smoothstep(t / GUIDE_FLY); val v = 1f - u
            guideXY[0] = v * v * v * -40f + 3f * v * v * u * 40f + 3f * v * u * u * 230f + u * u * u * cx
            guideXY[1] = v * v * v * 420f + 3f * v * v * u * 440f + 3f * v * u * u * 300f + u * u * u * cy
        } else if (t < GUIDE_CIRCLE) { // one full turn round the (i)
            val ang = 2f * Math.PI.toFloat() * smoothstep((t - GUIDE_FLY) / (GUIDE_CIRCLE - GUIDE_FLY))
            guideXY[0] = INFO_X + 72f * kotlin.math.cos(ang); guideXY[1] = INFO_Y + 80f * sin(ang)
        } else {
            val u = smoothstep((t - GUIDE_CIRCLE) / (GUIDE_END - GUIDE_CIRCLE))
            guideXY[0] = cx + (hx - cx) * u; guideXY[1] = cy + (hy - cy) * u
        }
        val glow = .75f + .25f * sin(2.2f * t)
        val x = guideXY[0]; val y = guideXY[1]
        guideP.alpha = (90 * glow).toInt() // soft halo
        c.drawBitmap(firefly, null, RectF(x - 60f, y - 60f, x + 60f, y + 60f), guideP)
        guideP.alpha = (255 * glow).toInt()
        c.drawBitmap(firefly, null, RectF(x - 30f, y - 30f, x + 30f, y + 30f), guideP)
        return !guideStill && t < GUIDE_END
    }

    private fun drawInfo(c: Canvas) {
        val want = toggleOn && Prefs.showInfo(context) && headFade < .5f && !windowOpen
        hintOn = want && !Prefs.tutorialSeen(context)
        blinkOn = want && infoBlink // first launch only
        infoA += ((if (want) 1f else 0f) - infoA) * .12f
        infoMoving = kotlin.math.abs((if (want) 1f else 0f) - infoA) > .01f
        if (infoA < .01f) { infoA = 0f; return }
        val p = Theme.eased()
        val a0 = infoA * (1f - headFade)
        // Blink: mostly on / mostly off with quick edges, 1.1 s period (the ring and the pill below keep a0)
        val a = if (blinkOn) a0 * (.2f + .8f * smoothstep((sin(SystemClock.elapsedRealtime() / 1000f * 2f * Math.PI.toFloat() / 1.1f) + .35f) / .7f)) else a0
        infoPath.rewind()
        for (i in 0 until 6) {
            val ang = Math.toRadians(90.0 + 60.0 * i)
            val px = INFO_X + INFO_R * Math.cos(ang).toFloat(); val py = INFO_Y + INFO_R * Math.sin(ang).toFloat()
            if (i == 0) infoPath.moveTo(px, py) else infoPath.lineTo(px, py)
        }
        infoPath.close()
        tileFill.color = mix(0xFFFDF4E8.toInt(), 0xFF262B39.toInt(), p); tileFill.alpha = (120 * a).toInt()
        tileEdge.color = mix(0xFFC98A5E.toInt(), 0xFF72C7BA.toInt(), p); tileEdge.alpha = (210 * a).toInt()
        c.drawPath(infoPath, tileFill)
        c.drawPath(infoPath, tileEdge)
        infoText.color = mix(0xFFD65C38.toInt(), 0xFFAAE4D8.toInt(), p); infoText.alpha = (240 * a).toInt()
        c.drawText("i", INFO_X, INFO_Y + infoText.textSize * .33f, infoText)
        if (hintOn) {
            val now = SystemClock.elapsedRealtime() / 1000f
            val acc = mix(0xFFD65C38.toInt(), 0xFF4FA79A.toInt(), p)
            val ph = (now % 1.8f) / 1.8f // ring grows and fades, repeating
            c.save(); c.scale(1f + .35f * ph, 1f + .35f * ph, INFO_X, INFO_Y)
            hintRing.color = acc; hintRing.alpha = (200 * (1f - ph) * a0).toInt()
            c.drawPath(infoPath, hintRing)
            c.restore()
        }
        if (hintOn && !noPill) {
            val acc = mix(0xFFD65C38.toInt(), 0xFF4FA79A.toInt(), p)
            hintPath.rewind()
            hintPath.addRoundRect(hintRect, 24f, 24f, Path.Direction.CW)
            hintPath.moveTo(hintRect.left + 4f, INFO_Y - 14f); hintPath.lineTo(hintRect.left - 16f, INFO_Y); hintPath.lineTo(hintRect.left + 4f, INFO_Y + 14f); hintPath.close()
            tileFill.color = acc; tileFill.alpha = (235 * a0).toInt()
            c.drawPath(hintPath, tileFill)
            hintText.color = 0xFFFFFFFF.toInt(); hintText.alpha = (255 * a0).toInt()
            c.drawText("Start here", hintRect.centerX(), hintRect.centerY() + hintText.textSize * .35f, hintText)
        }
    }

    private fun tileHit(e: MotionEvent): Boolean {
        if (togA < .5f) return false
        val x = (e.x - ox) / k; val y = (e.y - oy) / k
        return hypot(x - 662f, y - tileC[1]) < tileHexR() + 26f
    }

    private fun hit(e: MotionEvent): Int {
        val x = (e.x - ox) / k
        val y = (e.y - oy) / k
        val pad = 14f
        return when {
            infoA > .5f && (hypot(x - INFO_X, y - INFO_Y) < INFO_R + pad || (hintOn && !noPill && RectF(hintRect).apply { inset(-pad, -pad) }.contains(x, y))) -> INFO
            rBbx.width() > 0 && RectF(rBbx).apply { inset(-pad, -pad) }.contains(x, y) -> BOOMBOX
            rCas.width() > 0 && RectF(rCas).apply { inset(-pad, -pad) }.contains(x, y) -> CASSETTE
            rHex.width() > 0 && RectF(rHex).apply { inset(-pad, -pad) }.contains(x, y) -> NOTEBOOK
            else -> -1
        }
    }

    private var downX = 0f
    private var downY = 0f
    private var flicked = false

    /** Finger speed along the swipe axis in px/s, positive when moving away from the settled mode (down toward night, up toward day). */
    private fun flickSpeed(e: MotionEvent): Float {
        val v = vel ?: return 0f
        v.computeCurrentVelocity(1000)
        return if (originNight) -v.yVelocity else v.yVelocity
    }

    private fun startFlick() {
        flicked = true; tileDown = false
        android.util.Log.i("VoiceMergePoc", "theme flick: speed>=${FLICK_V.toInt()} px/s from p=${"%.2f".format(Theme.progress)} -> ${if (originNight) "light" else "dark"} in $FLICK_MS ms")
        onTheme(originNight, FLICK_MS) // light = true when leaving night
        invalidate()
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val nowS = SystemClock.elapsedRealtime() / 1000f
        if (e.actionMasked == MotionEvent.ACTION_DOWN && tileHit(e)) { // theme tile: press, then swipe
            tileDown = true; tilePressAt = nowS
            grabY = (e.y - oy) / k; grabP = Theme.progress; grabTile = tileY; downX = e.x; downY = e.y; down = -1
            originNight = Theme.resolve(context) // the settled mode: also right when grabbing a running transition or rewind
            vel?.recycle(); vel = VelocityTracker.obtain(); vel?.addMovement(e); flicked = false
            parent?.requestDisallowInterceptTouchEvent(true)
            Theme.scrub(Theme.progress) // grab: a running transition stops at once, the finger now owns the scene
            invalidate()
            return true
        }
        if (flicked && !tileDown) { // the flick is playing; the rest of that touch is ignored
            if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) flicked = false
            return true
        }
        if (tileDown) {
            when (e.actionMasked) {
                // the finger always controls the scene: no timer, no snapping, any point of the travel. dy moves the tile dy units
                // and the scene dy / TRAVEL (down = toward night); clamped where the scene runs out (day 0 / night 1).
                MotionEvent.ACTION_MOVE -> {
                    vel?.addMovement(e)
                    if (flicked) return true // the transition plays by itself now; the finger no longer drives it
                    // Patch 5 F: a fast stroke away from the settled mode is a FLICK: the whole transition plays by itself at FLICK_MS, so
                    // the length can never shrink with finger speed. Needs a little travel first (the velocity estimate is noisy at touch-down).
                    if (flickSpeed(e) >= FLICK_V && kotlin.math.abs(Theme.progress - (if (originNight) 1f else 0f)) >= .06f) { startFlick(); return true }
                    val dy = ((e.y - oy) / k - grabY).coerceIn(-grabP * TRAVEL, (1f - grabP) * TRAVEL)
                    tileY = (grabTile + dy).coerceIn(TILE_HOME - TRAVEL, TILE_HOME + TRAVEL)
                    Theme.scrub(grabP + dy / TRAVEL)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    vel?.addMovement(e)
                    val moved = kotlin.math.abs(Theme.progress - (if (originNight) 1f else 0f))
                    if (e.actionMasked == MotionEvent.ACTION_UP && moved >= .06f && flickSpeed(e) >= FLICK_V) { startFlick(); flicked = false; vel?.recycle(); vel = null; return true } // fast lift-off = flick too
                    tileDown = false
                    vel?.recycle(); vel = null
                    // past TRIG of the range away from the mode it started in: finish by itself at the flick's pace, else rewind
                    val night = if (e.actionMasked == MotionEvent.ACTION_UP && moved >= TRIG) !originNight else originNight
                    // the theme is saved only when it settles (MainActivity.applyTheme); going back to the settled theme saves nothing
                    if (night != Theme.resolve(context)) onTheme(!night, (FLICK_MS * (1f - moved)).toLong().coerceIn(600L, FLICK_MS)) else Theme.animateTo(night, 1500L)
                    invalidate()
                }
            }
            return true
        }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { down = hit(e); downX = e.x; downY = e.y }
            MotionEvent.ACTION_UP -> {
                if (down == INFO && hit(e) == INFO) onInfo()
                else if (down >= 0 && hit(e) == down) {
                    casPlay = down == CASSETTE && canRattle()
                    tapWho = down
                    tapT = (SystemClock.elapsedRealtime() - t0) / 1000f
                    invalidate() // starts the tap vibration (the scene redraws at full rate for 1 s)
                    onProp(down)
                } else if (down < 0 && hypot(e.x - downX, e.y - downY) < ViewConfiguration.get(context).scaledTouchSlop) onBackground() // tap on empty scene
                down = -1
            }
            MotionEvent.ACTION_CANCEL -> down = -1
        }
        return true
    }
}
