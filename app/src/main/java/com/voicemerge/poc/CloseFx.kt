// Copyright 2026 MTs0ra, GPL-3.0-or-later
package com.voicemerge.poc

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import kotlin.math.cos
import kotlin.math.sin

/** The one close-X shape: a pointy-top hexagon with a cross, same size everywhere. */
object CloseX {
    const val R_DP = 12f   // visual radius
    const val HIT_DP = 48f // touch box (square)

    fun hexPath(p: Path, cx: Float, cy: Float, r: Float) {
        p.rewind()
        for (i in 0 until 6) {
            val a = Math.toRadians(-90.0 + 60.0 * i)
            val px = cx + r * cos(a).toFloat(); val py = cy + r * sin(a).toFloat()
            if (i == 0) p.moveTo(px, py) else p.lineTo(px, py)
        }
        p.close()
    }

    fun drawCross(c: Canvas, cx: Float, cy: Float, r: Float, paint: Paint) {
        val q = r * .36f
        c.drawLine(cx - q, cy - q, cx + q, cy + q, paint)
        c.drawLine(cx - q, cy + q, cx + q, cy - q, paint)
    }
}

/**
 * Plays on top of an already-closed window and never takes a touch (not clickable, so taps fall through).
 * Night: the X shrinks to a star, streaks off, bursts into a small X. Day: the X folds into a paper plane that glides away.
 */
class CloseFxView(ctx: Context, private val sx: Float, private val sy: Float, private val night: Boolean, private val travel: Boolean = true,
    rare: Boolean = true) : View(ctx) { // rare = false (the tutorial): the star never ends in the rare glare
    private val d = ctx.resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val path = Path()
    private val durMs = if (travel) 900L else 550L
    private val glare = rare && Math.random() < .05
    private var t = 0f
    private var startMs = 0L // set on the first frame that is really drawn, so a busy main thread cannot skip the whole animation

    init { isClickable = false; isFocusable = false }

    private fun dp(v: Float) = v * d
    private fun a(alpha: Float, col: Int) = (col and 0x00FFFFFF) or ((alpha.coerceIn(0f, 1f) * 255).toInt() shl 24)

    override fun onDraw(c: Canvas) {
        val now = android.os.SystemClock.uptimeMillis()
        if (startMs == 0L) startMs = now
        t = ((now - startMs) / durMs.toFloat()).coerceIn(0f, 1f)
        if (!travel) drawGlint(c) else if (night) drawNight(c) else drawDay(c)
        if (t < 1f) postInvalidateOnAnimation() else post { (parent as? ViewGroup)?.removeView(this) }
    }

    /** History / Settings close: no travel. Night = a four-point star twinkles and fades; day = a sunlight lens glint flashes and fades. */
    private fun drawGlint(c: Canvas) {
        val f = if (t < .25f) t / .25f else 1f - (t - .25f) / .75f // quick rise, slower fade
        val r = dp(CloseX.R_DP)
        paint.style = Paint.Style.FILL
        if (night) {
            val blink = if (t in .30f..0.42f) .4f else 1f // a small blink on the way out
            val l = r * (1.3f + .5f * f) * blink
            val w = r * .16f
            path.rewind()
            path.moveTo(sx, sy - l); path.lineTo(sx + w, sy - w); path.lineTo(sx + l, sy); path.lineTo(sx + w, sy + w)
            path.lineTo(sx, sy + l); path.lineTo(sx - w, sy + w); path.lineTo(sx - l, sy); path.lineTo(sx - w, sy - w); path.close()
            paint.color = a(f, 0xFFFFF2C8.toInt()); c.drawPath(path, paint)
            paint.color = a(f * .35f, 0xFFFFF2C8.toInt()); c.drawCircle(sx, sy, r * .9f * f, paint)
        } else {
            hexGlare(c, sx, sy, .8f, .6f, 1f - f, f, intArrayOf(0xFFFFFFFF.toInt(), 0xFFFFE08A.toInt(), 0xFFFFC27A.toInt()), .4f)
        }
    }

    /** Three see-through hexagons, layered and slightly off (uneven on purpose), drifting apart along (ux,uy) as u goes 0..1; al = overall opacity. */
    private fun hexGlare(c: Canvas, x: Float, y: Float, ux: Float, uy: Float, u: Float, al: Float, cols: IntArray, fillA: Float) {
        // (distance along the line, sideways offset, radius, tilt)
        val g = arrayOf(floatArrayOf(-8f, 3f, 15f, 8f), floatArrayOf(7f, -5f, 9f, -14f), floatArrayOf(19f, 2f, 5.5f, 21f))
        val s = 1f + .5f * u
        for (i in 0 until 3) {
            val gx = x + (ux * g[i][0] - uy * g[i][1]) * d * s
            val gy = y + (uy * g[i][0] + ux * g[i][1]) * d * s
            c.save(); c.rotate(g[i][3], gx, gy)
            CloseX.hexPath(path, gx, gy, dp(g[i][2]))
            paint.style = Paint.Style.FILL; paint.color = a(fillA * al, cols[i]); c.drawPath(path, paint)
            paint.style = Paint.Style.STROKE; paint.strokeWidth = dp(1.2f); paint.color = a(.7f * al, cols[i]); c.drawPath(path, paint)
            c.restore()
        }
    }

    private fun drawNight(c: Canvas) {
        val r = dp(CloseX.R_DP)
        // Same diagonal as before, but the star flies on past the screen edge. The small X burst happens where it leaves the screen.
        val sw = width.toFloat(); val sh = height.toFloat()
        val fEdge = minOf((sx - dp(28f)) / (.55f * sw), (sh - dp(28f) - sy) / (.30f * sh)).coerceAtLeast(.2f)
        val ex = sx - .55f * sw * fEdge * 1.6f; val ey = sy + .30f * sh * fEdge * 1.6f // fully off screen
        val bx = sx - .55f * sw * fEdge; val by = sy + .30f * sh * fEdge // exit point, inset from the edge
        if (t < .12f) { // hexagon X shrinks to a star dot
            val k = 1f - t / .12f
            CloseX.hexPath(path, sx, sy, r * k)
            paint.style = Paint.Style.FILL; paint.color = 0xFF1C1914.toInt(); c.drawPath(path, paint)
            paint.style = Paint.Style.STROKE; paint.strokeWidth = dp(1.4f); paint.color = 0xFF8A8272.toInt(); c.drawPath(path, paint)
            paint.style = Paint.Style.FILL; paint.color = 0xFFFFF2C8.toInt(); c.drawCircle(sx, sy, dp(3f) * (1f - k * .3f), paint)
        } else if (t < .72f) { // streak with a fading tail
            val u = (t - .12f) / .60f
            val e = u * u
            val px = sx + (ex - sx) * e; val py = sy + (ey - sy) * e
            val dx = ex - sx; val dy = ey - sy
            val len = Math.hypot(dx.toDouble(), dy.toDouble()).toFloat()
            val ux = dx / len; val uy = dy / len
            paint.style = Paint.Style.FILL
            for (i in 0 until 9) {
                val back = i * dp(7f) * (.4f + e * 2.2f)
                paint.color = a(.9f * (1f - i / 9f), 0xFFFFF2C8.toInt())
                c.drawCircle(px - ux * back, py - uy * back, dp(3f) * (1f - i / 10f), paint)
            }
            paint.color = 0xFFFFFFFF.toInt(); c.drawCircle(px, py, dp(3.2f), paint)
        }
        if (glare && t >= .59f) { // rare easter egg (about 1 in 20 star exits, Notebook only): the star crosses the exit point: a lens glare of three see-through hexagons, layered and slightly off, fades
            val u = (t - .59f) / .41f
            val al = minOf(1f, u * 5f) * (1f - u)
            val len = Math.hypot((ex - sx).toDouble(), (ey - sy).toDouble()).toFloat()
            hexGlare(c, bx, by, (ex - sx) / len, (ey - sy) / len, u, al, intArrayOf(0xFFFFF2C8.toInt(), 0xFFFFD9A0.toInt(), 0xFFCFE6FF.toInt()), .26f)
        }
    }

    private fun drawDay(c: Canvas) {
        val r = dp(CloseX.R_DP)
        val fold = (t / .15f).coerceIn(0f, 1f) // hexagon X -> plane
        val u = ((t - .10f) / .90f).coerceIn(0f, 1f)
        val tx = sx - (sx + dp(60f)) * u * u * .6f - (sx + dp(60f)) * u * .4f // glides off the left edge
        val ty = sy + sin(u * 6.28f * .75f) * dp(26f) * u + height * .05f * u
        val slope = (cos(u * 6.28f * .75f) * dp(26f) * 6.28f * .75f * u / (sx + dp(60f)) + height * .05f / (sx + dp(60f))).toFloat()
        val heading = (Math.PI - Math.atan(slope.toDouble())).toFloat() // points left
        val px = if (t < .10f) sx else tx
        val py = if (t < .10f) sy else ty
        if (fold < 1f) {
            CloseX.hexPath(path, sx, sy, r)
            paint.style = Paint.Style.FILL; paint.color = a(1f - fold, 0xFFF2E4C8.toInt()); c.drawPath(path, paint)
            paint.style = Paint.Style.STROKE; paint.strokeWidth = dp(1.4f); paint.color = a(1f - fold, 0xFF4A3520.toInt()); c.drawPath(path, paint)
        }
        c.save()
        c.translate(px, py); c.rotate(Math.toDegrees(heading.toDouble()).toFloat())
        val s = r * (.6f + .4f * fold)
        val al = fold
        paint.style = Paint.Style.FILL
        path.rewind(); path.moveTo(s * 1.7f, 0f); path.lineTo(-s * 1.2f, -s * .9f); path.lineTo(-s * .5f, 0f); path.close()
        paint.color = a(al, 0xFFFFF8E8.toInt()); c.drawPath(path, paint)
        path.rewind(); path.moveTo(s * 1.7f, 0f); path.lineTo(-s * .5f, 0f); path.lineTo(-s * 1.2f, s * .9f); path.close()
        paint.color = a(al, 0xFFD8C8A4.toInt()); c.drawPath(path, paint)
        paint.style = Paint.Style.STROKE; paint.strokeWidth = dp(1.2f); paint.color = a(al, 0xFF4A3520.toInt())
        c.drawLine(s * 1.7f, 0f, -s * .5f, 0f, paint)
        c.restore()
    }
}
