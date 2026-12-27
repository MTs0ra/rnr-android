// Copyright 2026 MTs0ra, GPL-3.0-or-later
package com.voicemerge.poc

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.util.Log
import android.view.View

/** The padlock used by the "Lock in" buttons and by the lock-in animation. [s] = body width; [open] 1 = shackle lifted, 0 = shut. */
internal object Padlock {
    private val r = RectF()
    fun draw(c: Canvas, p: Paint, cx: Float, cy: Float, s: Float, open: Float, body: Int, hole: Int) {
        val top = cy - s * .08f; val bot = cy + s * .70f; val w = s / 2f
        val lift = s * .24f * open
        p.style = Paint.Style.STROKE; p.strokeWidth = s * .16f; p.strokeCap = Paint.Cap.BUTT; p.color = body
        r.set(cx - s * .30f, cy - s * .66f - lift, cx + s * .30f, cy - s * .06f - lift)
        c.drawArc(r, 180f, 180f, false, p)
        c.drawLine(cx - s * .30f, r.centerY() - s * .03f, cx - s * .30f, top + s * .05f, p) // left leg stays in the body
        c.drawLine(cx + s * .30f, r.centerY() - s * .03f, cx + s * .30f, top + s * .05f - lift, p) // right leg comes out while open
        p.style = Paint.Style.FILL
        r.set(cx - w, top, cx + w, bot); c.drawRoundRect(r, s * .14f, s * .14f, p)
        p.color = hole
        c.drawCircle(cx, cy + s * .24f, s * .10f, p)
        c.drawRect(cx - s * .045f, cy + s * .26f, cx + s * .045f, cy + s * .48f, p)
    }
}

/** A shut padlock as an inline icon (for an ImageSpan in front of a button label). */
internal class PadlockIcon(private val size: Int, private val body: Int, private val hole: Int) : Drawable() {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    init { setBounds(0, 0, size, size) }
    override fun draw(c: Canvas) = Padlock.draw(c, p, bounds.exactCenterX(), bounds.top + size * .54f, size * .72f, 0f, body, hole)
    override fun setAlpha(a: Int) {}
    override fun setColorFilter(cf: ColorFilter?) {}
    @Deprecated("required override") override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/**
 * Lock-in animation, drawn as the foreground of a lozenge row (so it scrolls with the row and never takes a touch):
 * chains run in from the four corners, a padlock drops on the crossing and snaps shut, then both fade into "Voice selected".
 * [pt] = the row's lozenge point length in px, [k] = px per scene unit. [label] = the closing words, shrunk if the host is too narrow (the speed chip).
 */
internal class VoiceLockFx(private val k: Float, private val pt: Float, private val label: String = "Voice selected", private val onEnd: (VoiceLockFx) -> Unit) : Drawable() {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shape = Path()
    private val link = RectF()
    private var ms = 0f
    private var startMs = 0L // set on the first frame that is really drawn, as in CloseFxView
    private var frames = 0
    private var ended = false

    fun start() = invalidateSelf()
    fun cancel() = end()

    private fun end() {
        if (ended) return
        ended = true
        Log.i("VoiceMergePoc", "voice lock fx: ${if (startMs == 0L) 0L else SystemClock.uptimeMillis() - startMs} ms, $frames frames")
        onEnd(this)
    }

    override fun onBoundsChange(b: android.graphics.Rect) {
        val l = b.left.toFloat(); val t = b.top.toFloat(); val r = b.right.toFloat(); val bt = b.bottom.toFloat(); val m = (t + bt) / 2
        shape.reset()
        shape.moveTo(l + pt, t); shape.lineTo(r - pt, t); shape.lineTo(r, m); shape.lineTo(r - pt, bt); shape.lineTo(l + pt, bt); shape.lineTo(l, m)
        shape.close()
    }

    private fun ramp(a: Float, b: Float) = ((ms - a) / (b - a)).coerceIn(0f, 1f)
    private fun a(al: Float, col: Int) = (col and 0x00FFFFFF) or ((al.coerceIn(0f, 1f) * 255).toInt() shl 24)

    // The stage times below are on a 0..TOTAL timeline that is played back in DUR_MS of real time, whatever the phone's animation setting.
    override fun draw(c: Canvas) {
        val now = SystemClock.uptimeMillis()
        if (startMs == 0L) startMs = now
        ms = minOf((now - startMs) * (TOTAL / DUR_MS), TOTAL)
        frames++
        paint(c)
        val host = callback as? View ?: return
        if (ms < TOTAL) host.postInvalidateOnAnimation() else host.post { end() } // removed after the draw pass, never inside it
    }

    private fun paint(c: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val out = 1f - ramp(OUT, TOTAL)
        val iron = 1f - ramp(OPEN, OPEN + 180f) // chains + padlock
        val cx = b.exactCenterX(); val cy = b.exactCenterY()
        c.save(); c.clipPath(shape)
        p.style = Paint.Style.FILL; p.color = a(minOf(ramp(0f, 120f), out), PLATE); c.drawPath(shape, p)
        if (iron > 0f) {
            val u = ramp(0f, SHUT - 200f); val e = 1f - (1f - u) * (1f - u) * (1f - u) // fast in, soft stop
            for (sx in intArrayOf(-1, 1)) for (sy in intArrayOf(-1, 1))
                chain(c, if (sx < 0) b.left + pt * .55f else b.right - pt * .55f, if (sy < 0) b.top.toFloat() else b.bottom.toFloat(), cx, cy, e, iron)
            val drop = ramp(SHUT - 260f, SHUT - 60f)
            if (drop > 0f) {
                val open = 1f - ramp(SHUT - 60f, SHUT)
                val kick = ramp(SHUT, SHUT + 140f); val pop = if (kick > 0f && kick < 1f) 1f + .14f * (1f - kick) else 1f // small jolt when it snaps shut
                val s = b.height() * .54f * pop * (1.35f - .35f * drop)
                Padlock.draw(c, p, cx, cy - (1f - drop) * b.height() * .5f, s, open, a(iron * drop, GOLD), a(iron * drop, PLATE))
            }
        }
        val say = minOf(ramp(OPEN + 80f, OPEN + 260f), out)
        if (say > 0f) {
            p.style = Paint.Style.FILL; p.color = a(say, WHITE); p.textSize = 32f * k; p.textAlign = Paint.Align.CENTER
            p.typeface = android.graphics.Typeface.DEFAULT_BOLD
            val room = b.width() - pt; val wide = p.measureText(label)
            if (wide > room) p.textSize *= room / wide
            c.drawText(label, cx, cy - (p.ascent() + p.descent()) / 2, p)
        }
        c.restore()
    }

    // Links alternate face-on (an open oval) and edge-on (a short bar); the chain is pulled in from the corner until its end reaches the middle.
    private fun chain(c: Canvas, x0: Float, y0: Float, x1: Float, y1: Float, e: Float, al: Float) {
        val dx = x1 - x0; val dy = y1 - y0
        val len = Math.hypot(dx.toDouble(), dy.toDouble()).toFloat()
        val step = 15f * k; val h = 6.5f * k
        c.save(); c.translate(x0, y0); c.rotate(Math.toDegrees(Math.atan2(dy.toDouble(), dx.toDouble())).toFloat())
        var x = len * e; var i = 0
        while (x > -step) {
            for (pass in 0..1) { // dark edge first, then the metal
                p.color = a(al, if (pass == 0) RIM else STEEL); p.style = Paint.Style.STROKE
                p.strokeWidth = (if (pass == 0) 7f else 4f) * k; p.strokeCap = Paint.Cap.ROUND
                if (i % 2 == 0) { link.set(x - step * 1.25f, -h, x, h); c.drawRoundRect(link, h, h, p) }
                else c.drawLine(x - step * 1.1f, 0f, x - step * .15f, 0f, p)
            }
            x -= step; i++
        }
        c.restore()
    }

    override fun setAlpha(a: Int) {}
    override fun setColorFilter(cf: ColorFilter?) {}
    @Deprecated("required override") override fun getOpacity() = PixelFormat.TRANSLUCENT

    companion object {
        const val SHUT = 640f   // the padlock snaps shut
        const val OPEN = 900f   // chains and padlock start to fade, the words come up
        const val OUT = 1700f   // the words start to fade
        const val TOTAL = 1900f
        const val DUR_MS = 1500f // real length of the whole animation
        private const val PLATE = 0xFF14342F.toInt()
        private const val STEEL = 0xFFC3CDD6.toInt()
        private const val RIM = 0xFF3C4A52.toInt()
        private const val GOLD = 0xFFF0C35A.toInt()
        private const val WHITE = 0xFFFFFFFF.toInt()
    }
}
