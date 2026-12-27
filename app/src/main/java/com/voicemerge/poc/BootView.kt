// Copyright 2026 MTs0ra, GPL-3.0-or-later
package com.voicemerge.poc

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Shader
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.MotionEvent
import android.view.View
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Build 49 boot (cold start only), drawn in the scene's 720x1560 units over the home scene:
 * black basalt hexagons pop in along a 45 degree front, light runs through the gaps (slowly), everything holds fully lit, dims
 * slowly to full dark, only then the hexagons fall; the home scene underneath (fixed dawn background, SceneView.dawn) shows the sun
 * rising while the sky brightens. Then the caption: "Setting up to match your device preferences" -> "Light mode" / "Dark mode". Dark: the scene
 * fades very slowly to night. The wordmark is drawn here too, identical to the home scene's, so the hand-over has no jump.
 * No audio, no dependency on the TTS warm-up: the timeline below is fixed.
 */
class BootView(ctx: Context, private val skippable: Boolean, private val dark: Boolean,private val onReveal: () -> Unit, private val onDone: (skipped: Boolean) -> Unit) : View(ctx) {
    private companion object {
        const val TAG = "VoiceMergePoc"
        const val W = SceneView.W
        const val H = SceneView.H
        const val TILT = 45.0
        const val HW = 240f // grid cell width
        const val POP = .5f; const val SINK = .45f
        // Timeline, seconds. Patch 5: front fills .75 -> 2.4, peak ramp 2.4 -> 3.0, steady hold 3.0 -> 3.85 (all as patch 4), then the light dims
        // slowly (1400 ms) to full dark; ONLY THEN (R0 = FL2 + DIM) the hexagons fall, quickly, and the sun rises in the fixed dawn scene.
        // Build 51: everything after LT0 is 25 % faster than Build 50 (x .75); no caption, the boombox drop starts at REVEAL and overlaps the sunrise.
        // Fix 3: the lava light (flow, peak ramp, hold, dim) is 25 % longer than the first Build 51 timing, stretched evenly from LT0; the pop-in (before LT0) is unchanged.
        const val LT0 = .75f; const val LTD = 1.55f; const val EDGE = .18f
        const val FL0 = 2.30f; const val FL1 = 2.8625f; const val FL2 = 3.6625f; const val DIM = 1.3125f
        const val R0 = FL2 + DIM // 4.975
        const val RW = .56f
        const val REV_END = R0 + RW + SINK // 5.03
        const val SUN0 = R0 + .26f // the sun starts while the last hexagons are still sinking
        const val SUN_T = 1.2f
        const val MOON_T = 1.0f // dark boot: the moon's arc, from SUN0
        const val SUN_END = SUN0 + SUN_T // 5.59: sunrise complete
        const val REVEAL = R0 + .3f // boombox starts falling (visible as the black cover lifts)
        const val DONE = SUN_END + .05f
        const val SKIP_AT = 1.0f // real seconds: the Skip pill appears (Fix 4: was 2.5; the model warm-up runs on in the background either way)
        const val SS = 1.5f // column bitmap resolution (px per scene unit)
    }

    private class Hx(val x: Float, val y: Float, val dl: Float, val rd: Float)

    private val hexes = ArrayList<Hx>()
    // Patch 5: every column has its OWN bitmap, built on background threads (wave order). A column is drawn once its bitmap is ready;
    // readyT[i] = seconds since t0 when it was ready (its pop-in starts at max(dl, readyT)).
    private lateinit var bms: java.util.concurrent.atomic.AtomicReferenceArray<Bitmap?>
    private lateinit var readyT: FloatArray
    private val buildPool = java.util.concurrent.Executors.newFixedThreadPool(3) { r -> Thread { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); r.run() } }
    private val body = Paint(Paint.FILTER_BITMAP_FLAG)
    private val seam = Paint(Paint.DITHER_FLAG)
    private val dim = Paint().apply { color = 0xFF000000.toInt() }
    private val cap = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt(); textAlign = Paint.Align.CENTER; textSize = 38f; setShadowLayer(8f, 0f, 2f, 0x99000000.toInt()) }
    private val skipFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x66000000 }
    private val skipTx = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt(); textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD; textSize = 14f * resources.displayMetrics.density }
    private val skipR = RectF()
    private var k = 1f; private var ox = 0f; private var oy = 0f

    private val t0 = SystemClock.elapsedRealtime()
    private val builtN = java.util.concurrent.atomic.AtomicInteger(0)
    private var initMs = 0L
    private var shift = -1f // patch 6: set once every column is built; -1 = light timeline not started
    private var revealed = false
    private var finished = false

    // Frame-time statistics (Choreographer): the boot must not stutter while the model warms up.
    private var lastNs = 0L
    private var frames = 0
    private var maxMs = 0f
    private var maxAt = 0f
    private var over20 = 0
    private var over33 = 0
    private val cb = object : Choreographer.FrameCallback {
        override fun doFrame(ns: Long) {
            if (lastNs != 0L) {
                val ms = (ns - lastNs) / 1e6f
                frames++
                if (ms > maxMs) { maxMs = ms; maxAt = (SystemClock.elapsedRealtime() - t0) / 1000f }
                if (ms > 20f) over20++
                if (ms > 33f) over33++
            }
            lastNs = ns
            if (!finished) Choreographer.getInstance().postFrameCallback(this)
        }
    }

    init {
        isClickable = true // the boot swallows touches
        val rnd = java.util.Random(9)
        val hh = HW / 0.8660254f
        val step = hh * .75f
        val ca = cos(Math.toRadians(TILT)).toFloat(); val sa = sin(Math.toRadians(TILT)).toFloat()
        val raw = ArrayList<FloatArray>()
        for (kk in -6..15) for (j in -8..8) {
            var x = (if (kk % 2 == 0) 120f + 240f * j else 240f * j) - W / 2
            var y = H - kk * step - H / 2
            val rx = W / 2 + x * ca - y * sa; val ry = H / 2 + x * sa + y * ca
            x = rx; y = ry
            if (x > -150 && x < W + 150 && y > -150 && y < H + 150) raw.add(floatArrayOf(x, y))
        }
        val proj = raw.map { it[0] + (H - it[1]) }
        val lo = proj.min(); val hi = proj.max()
        for ((i, c) in raw.withIndex()) {
            val w = (proj[i] - lo) / (hi - lo)
            hexes.add(Hx(c[0] + rnd.nextFloat() * 2 - 1, c[1] + rnd.nextFloat() * 2 - 1, .05f + .85f * w, R0 + RW * w))
        }
        hexes.sortBy { it.dl } // build in wave order: the first columns to appear are the first built
        bms = java.util.concurrent.atomic.AtomicReferenceArray(hexes.size)
        readyT = FloatArray(hexes.size) { 1e9f }
        for (i in hexes.indices) buildPool.execute {
            val b = basaltBitmap(1000L + i)
            readyT[i] = (SystemClock.elapsedRealtime() - t0) / 1000f
            bms.set(i, b)
            if (builtN.incrementAndGet() == hexes.size) {
                val late = hexes.indices.count { readyT[it] > hexes[it].dl }
                Log.i(TAG, "boot: all ${hexes.size} unique columns built in ${SystemClock.elapsedRealtime() - t0 - initMs} ms after init (background, 3 threads); late vs their pop-in time: $late; last ready at ${"%.2f".format(readyT.max())}s")
            }
        }
        buildPool.shutdown()
        Choreographer.getInstance().postFrameCallback(cb)
        initMs = SystemClock.elapsedRealtime() - t0
        Log.i(TAG, "boot: ${hexes.size} hexagons, main-thread init $initMs ms (before patch 5: 693 ms hold building 8 shared variants); sunrise complete at ${SUN_END}s")
    }

    private fun clamp(v: Float) = v.coerceIn(0f, 1f)
    private fun sm(v: Float): Float { val c = clamp(v); return c * c * (3 - 2 * c) }
    private fun outCubic(v: Float): Float { val c = 1 - clamp(v); return 1 - c * c * c }
    private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
    private fun rgb(r: Float, g: Float, b: Float, a: Float) = (a.coerceIn(0f, 1f) * 255).toInt().shl(24) or (r.toInt().coerceIn(0, 255) shl 16) or (g.toInt().coerceIn(0, 255) shl 8) or b.toInt().coerceIn(0, 255)

    override fun onDraw(c: Canvas) {
        val rt = (SystemClock.elapsedRealtime() - t0) / 1000f // real time: drives only the column pop-in
        // Patch 6: the light (LT0) and everything after it start only once EVERY column has fully popped in; late bitmaps delay it all.
        if (shift < 0f && builtN.get() == hexes.size) {
            var pd = 0f
            for (i in hexes.indices) pd = max(pd, max(hexes[i].dl, readyT[i]) + POP)
            shift = max(pd + .05f, rt) - LT0
            Log.i(TAG, "boot: all columns fully in at ${"%.2f".format(pd)}s (real); light starts at ${"%.2f".format(shift + LT0)}s real; timeline shift ${"%.2f".format(shift)}s")
        }
        val t = if (shift < 0f) 0f else rt - shift // timeline time: LT0 = light start, then fill, hold, dim, fall, sun, caption
        k = max(width / W, height / H); ox = (width - W * k) / 2; oy = height - H * k

        // Dark: the boombox waits until the moon has reached its corner (the moon then wobbles while the boombox starts to fall)
        if (shift >= 0f && t >= (if (dark) SUN0 + MOON_T else REVEAL) && !revealed) {
            revealed = true
            if (dark) SceneView.moonLandMs = SystemClock.elapsedRealtime()
            onReveal() // the boombox starts to fall
        }
        if (shift >= 0f && t >= DONE && !finished) { finish("done"); return }
        // Patch 5 A: the home scene underneath draws the fixed dawn background; only its sun moves (SceneView.dawn 0 -> 1)
        // Build 51: saved dark = no sunrise; the scene is already the starry night and only the crescent moon arcs in (1 s, from where the sun would start)
        if (dark) SceneView.moonIn = clamp((t - SUN0) / MOON_T) else SceneView.dawn = clamp((t - SUN0) / SUN_T)
        val gone = t > REV_END // the hexagons are gone; the scene shows the rest of the sunrise
        c.save(); c.translate(ox, oy); c.scale(k, k)
        if (!gone) drawBoot(c, t, rt)
        c.restore()
        if (skippable && rt >= SKIP_AT) { // small Skip pill, top right (screen pixels)
            val d = resources.displayMetrics.density
            skipR.set(width - 92f * d, 52f * d, width - 16f * d, 90f * d)
            skipFill.alpha = (sm((rt - SKIP_AT) / .4f) * 102).toInt(); skipTx.alpha = (sm((rt - SKIP_AT) / .4f) * 255).toInt()
            c.drawRoundRect(skipR, 19f * d, 19f * d, skipFill)
            c.drawText("Skip", skipR.centerX(), skipR.centerY() + skipTx.textSize * .35f, skipTx)
        }
        postInvalidateOnAnimation()
    }

    private fun finish(why: String) {
        if (finished) return
        finished = true
        SceneView.dawn = 1f; SceneView.moonIn = 1f
        Log.i(TAG, "boot: $why at ${"%.2f".format((SystemClock.elapsedRealtime() - t0) / 1000f)}s since launch; frames=$frames maxFrameMs=${"%.1f".format(maxMs)} at t=${"%.1f".format(maxAt)}s over20ms=$over20 over33ms=$over33")
        onDone(why == "skipped")
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_UP && skippable && !finished && (SystemClock.elapsedRealtime() - t0) / 1000f >= SKIP_AT && skipR.contains(e.x, e.y)) {
            if (!revealed) { revealed = true; onReveal() }
            SceneView.skipIntro()
            SceneView.moonLandMs = 0L // skip: the moon is already at rest, no wobble
            finish("skipped")
        }
        return true
    }

    private val sinkF = Array(9) { val m = 1f - .8f * it / 8f; android.graphics.LightingColorFilter(rgb(m * 255, m * 255, m * 255, 0f) or 0xFF000000.toInt(), 0) }

    private fun drawBoot(c: Canvas, t: Float, rt: Float) {
        c.save(); c.clipRect(-1000f, -1000f, W + 1000f, H + 1000f)
        if (t < R0) c.drawColor(0xFF000000.toInt()) else drawBlackWave(c, t) // black until the fall; it then lifts along the same wave as the columns sink
        // light in the gaps, then the black columns on top
        val amp = 1 - sm((t - FL2) / DIM)
        val flash = sm((t - FL0) / (FL1 - FL0)) * amp // fully lit plateau (all seams white)
        if (t > LT0 && amp > 0f) drawSeamLight(c, t, amp, flash)
        val items = ArrayList<FloatArray>()
        for ((i, h) in hexes.withIndex()) {
            val dl = max(h.dl, readyT[i]) // a column whose bitmap is not ready yet simply starts its pop-in when it is
            if (rt <= dl) continue
            val u = clamp((rt - dl) / POP)
            val s = sm(clamp((t - h.rd) / SINK))
            val sc = lerp(.3f, 1f, outCubic(u)) * (1 - .55f * s)
            val al = 1 - s
            if (al <= 0f) continue
            items.add(floatArrayOf(sc, h.x, h.y, i.toFloat(), al, s))
        }
        items.sortBy { it[0] }
        for (it in items) { // each column is its own bitmap (own edges, chips, size, rotation, bevel, grain, cracks), scaled about its centre
            val bm = bms.get(it[3].toInt()) ?: continue
            body.alpha = (it[4] * 255).toInt()
            // Fix 4 (dark): a sinking column (grey 11-28) would show as a lighter block on the near-black night sky; it darkens to the sky's tone as it fades
            body.colorFilter = if (dark && it[5] > 0f) sinkF[(it[5] * (sinkF.size - 1)).toInt()] else null
            c.save(); c.translate(it[1], it[2]); c.scale(it[0] / SS, it[0] / SS)
            c.drawBitmap(bm, -bm.width / 2f, -bm.height / 2f, body)
            c.restore()
        }
        c.restore()
    }

    /** Black cover that lifts along the same position-only wave as the columns sink (the scene underneath is revealed with them). */
    private fun drawBlackWave(c: Canvas, t: Float) {
        if (t > REV_END) return
        val n = 17
        val cols = IntArray(n) { rgb(0f, 0f, 0f, 1 - sm((t - (R0 + RW * (it / (n - 1f)))) / SINK)) }
        val pos = FloatArray(n) { it / (n - 1f) }
        val half = (W + H) / 2f
        seam.shader = LinearGradient(0f, H, half, H - half, cols, pos, Shader.TileMode.CLAMP)
        c.drawRect(-1000f, -1000f, W + 1000f, H + 1000f, seam)
    }

    private fun hash01(x: Int, y: Int, s: Int): Float {
        var h = x * 374761393 + y * 668265263 + s * 1274126177
        h = (h xor (h ushr 13)) * 1274126177
        h = h xor (h ushr 16)
        return (h and 0xFFFF) / 65535f
    }

    /**
     * Patch 5 C: one UNIQUE basalt column top per seed (nothing is reused). Own six edge angles (+-4 deg) and offsets, own size (95-100 %) and
     * rotation (+-3 deg), 0-2 chipped corners at random places and sizes, own bevel width and per-edge bevel strength, own face tilt and tone,
     * soft low-frequency blotches, fine stone grain and 0-2 hairline cracks. Dark values so it still reads black. Alpha = coverage of the
     * half-plane intersection. Pure function of the seed, safe to run on any thread.
     */
    private fun basaltBitmap(seed: Long): Bitmap {
        val r = java.util.Random(seed)
        fun u(a: Float, b: Float) = a + (b - a) * r.nextFloat()
        val rot = TILT + u(-3f, 3f)
        val ap0 = HW * .93f / 2 * u(.95f, 1f)
        val ang = ArrayList<Float>(); val off = ArrayList<Float>(); val gain = ArrayList<Float>()
        for (kk in 0 until 6) { ang.add(Math.toRadians(kk * 60 + rot + u(-4f, 4f)).toFloat()); off.add(ap0 * u(.955f, 1f)); gain.add(u(.65f, 1.3f)) }
        val chips = intArrayOf(0, 1, 1, 2)[r.nextInt(4)]
        for (v in (0 until 6).shuffled(kotlin.random.Random(seed)).take(chips)) {
            ang.add(Math.toRadians(v * 60 + 30 + rot + u(-10f, 10f)).toFloat()); off.add(ap0 * 1.1547f - u(6f, 17f)); gain.add(u(.7f, 1.2f))
        }
        val np = ang.size
        val nx = FloatArray(np) { cos(ang[it]) }; val ny = FloatArray(np) { sin(ang[it]) }; val of = FloatArray(np) { off[it] * SS }
        val n = Math.round(off.max() * 2.4f * SS) + 4
        val half = n / 2f
        val cover = FloatArray(n * n); val v = FloatArray(n * n)
        val b = u(12f, 18f) * SS; val ap = ap0 * SS
        val tone = u(-2f, 2f); val sx = u(-2.5f, 2.5f) / half; val sy = u(-2.5f, 2.5f) / half
        for (y in 0 until n) for (x in 0 until n) {
            val px = x - half + .5f; val py = y - half + .5f
            var dmin = 1e9f; var km = 0
            for (i in 0 until np) { val d = of[i] - (px * nx[i] + py * ny[i]); if (d < dmin) { dmin = d; km = i } }
            val lit = nx[km] * -.45f + ny[km] * -.89f
            val tt = (1 - dmin / b).coerceIn(0f, 1f)
            val rim = tt * tt * (3 - 2 * tt)
            val rr = Math.hypot(px.toDouble(), py.toDouble()).toFloat() / ap
            v[y * n + x] = 11 + tone + 9 * (.5f - py / n) - 5 * rr * rr + rim * lit * 17 * gain[km] - rim * 3 + px * sx + py * sy
            cover[y * n + x] = (dmin + .5f).coerceIn(0f, 1f)
        }
        val sh = blur(v, n, 1.2f * SS)
        // low-frequency blotches: bilinear value noise on a lattice of about 16 scene units
        val cell = 16f * SS; val gn = (n / cell).toInt() + 3
        val lat = FloatArray(gn * gn) { r.nextFloat() * 2 - 1 }
        // hairline cracks: random walks that start at an edge and run inwards, darkening a thin line that fades out
        val crack = FloatArray(n * n)
        val cracks = intArrayOf(0, 1, 1, 2)[r.nextInt(4)]
        for (cn in 0 until cracks) {
            val a0 = r.nextFloat() * 6.2832f
            var cx = half + cos(a0) * ap * .93f; var cy = half + sin(a0) * ap * .93f
            var dir = a0 + 3.1416f + u(-.7f, .7f)
            val segs = 4 + r.nextInt(4)
            for (sg in 0 until segs) {
                val len = u(8f, 17f) * SS
                val ex = cx + cos(dir) * len; val ey = cy + sin(dir) * len
                val w = 1f - sg / segs.toFloat() * .75f
                val x0 = (min(cx, ex) - 4).toInt().coerceAtLeast(0); val x1 = (max(cx, ex) + 4).toInt().coerceAtMost(n - 1)
                val y0 = (min(cy, ey) - 4).toInt().coerceAtLeast(0); val y1 = (max(cy, ey) + 4).toInt().coerceAtMost(n - 1)
                val dx = ex - cx; val dy = ey - cy; val l2 = dx * dx + dy * dy
                val sig = .7f * SS
                for (y in y0..y1) for (x in x0..x1) {
                    val tp = (((x + .5f - cx) * dx + (y + .5f - cy) * dy) / l2).coerceIn(0f, 1f)
                    val ddx = x + .5f - (cx + dx * tp); val ddy = y + .5f - (cy + dy * tp)
                    val d2 = ddx * ddx + ddy * ddy
                    if (d2 < 16f * SS * SS) { val dk = 6.5f * w * Math.exp((-d2 / (2 * sig * sig)).toDouble()).toFloat(); if (dk > crack[y * n + x]) crack[y * n + x] = dk }
                }
                cx = ex; cy = ey; dir += u(-.6f, .6f)
            }
        }
        val sd = (seed * 2654435761L).toInt()
        val px = IntArray(n * n)
        for (y in 0 until n) for (x in 0 until n) {
            val i = y * n + x
            val fx = x / cell; val fy = y / cell
            val ix = fx.toInt(); val iy = fy.toInt()
            var ux = fx - ix; var uy = fy - iy
            ux = ux * ux * (3 - 2 * ux); uy = uy * uy * (3 - 2 * uy)
            val l0 = lat[iy * gn + ix] + (lat[iy * gn + ix + 1] - lat[iy * gn + ix]) * ux
            val l1 = lat[(iy + 1) * gn + ix] + (lat[(iy + 1) * gn + ix + 1] - lat[(iy + 1) * gn + ix]) * ux
            val blot = (l0 + (l1 - l0) * uy) * 1.6f
            val grain = (hash01(x, y, sd) - .5f) * 3f
            val g = (sh[i] + blot + grain - crack[i]).toInt().coerceIn(0, 255)
            px[i] = ((cover[i] * 255).toInt() shl 24) or (g shl 16) or (g shl 8) or g
        }
        return Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888)
    }

    private fun blur(src: FloatArray, n: Int, sigma: Float): FloatArray {
        val rad = (sigma * 3).toInt().coerceAtLeast(1)
        val kern = FloatArray(2 * rad + 1) { Math.exp(-((it - rad) * (it - rad)) / (2.0 * sigma * sigma)).toFloat() }
        val ks = kern.sum(); for (i in kern.indices) kern[i] /= ks
        val tmp = FloatArray(n * n); val out = FloatArray(n * n)
        for (y in 0 until n) for (x in 0 until n) { var s = 0f; for (j in -rad..rad) s += src[y * n + (x + j).coerceIn(0, n - 1)] * kern[j + rad]; tmp[y * n + x] = s }
        for (y in 0 until n) for (x in 0 until n) { var s = 0f; for (j in -rad..rad) s += tmp[(y + j).coerceIn(0, n - 1) * n + x] * kern[j + rad]; out[y * n + x] = s }
        return out
    }

    /**
     * Item 10: the seam light is ONE full-screen gradient behind all columns; its value depends only on the position along the
     * 45 degree wave direction (p = 0 bottom-left .. 1 top-right), never on a hexagon. A soft leading edge (EDGE of the diagonal)
     * moves with the wave; behind it the glow turns from warm to white. The black columns drawn on top mask it, so only the seams light.
     */
    private fun drawSeamLight(c: Canvas, t: Float, amp: Float, flash: Float) {
        val f = (t - LT0) / LTD * (1 + EDGE)
        val n = 33
        val cols = IntArray(n); val pos = FloatArray(n)
        for (i in 0 until n) {
            val p = i / (n - 1f)
            val lead = sm((f - p) / EDGE)
            // lava: orange with a little red at the front (235,90,20), vivid orange behind it (255,120,30), white-hot only at the plateau peak
            val viv = sm((f - p - EDGE * .5f) / .9f)
            val gone = 1 - sm((t - (R0 + RW * p)) / SINK) // follows the sink wave, a function of position only
            val a = lead * (.9f + .1f * flash) * amp * gone
            val r = lerp(lerp(235f, 255f, viv), 255f, flash)
            val g = lerp(lerp(90f, 120f, viv), 228f, flash)
            val b = lerp(lerp(20f, 30f, viv), 172f, flash)
            cols[i] = rgb(r, g, b, a)
            pos[i] = p
        }
        val half = (W + H) / 2f // p runs along x - y from -H (bottom-left corner) to W
        seam.shader = LinearGradient(0f, H, half, H - half, cols, pos, Shader.TileMode.CLAMP)
        c.drawRect(-1000f, -1000f, W + 1000f, H + 1000f, seam)
    }

    override fun onDetachedFromWindow() {
        finished = true; SceneView.dawn = 1f; SceneView.moonIn = 1f
        buildPool.shutdownNow()
        for (i in 0 until bms.length()) bms.getAndSet(i, null)?.recycle()
        super.onDetachedFromWindow()
    }
}
