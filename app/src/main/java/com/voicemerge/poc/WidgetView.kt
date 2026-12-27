// Copyright 2026 MTs0ra, GPL-3.0-or-later
package com.voicemerge.poc

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.hypot

// The widget face: a round card with the shared ReadingRenderer (~3 lines, band, current word) and the close / play-stop buttons.
// Build 41: all reading / highlight logic lives in ReadingRenderer (shared with the Notebook).
// Colours follow the system dark-mode setting (sepia in light, dark brown in night).
class WidgetView(
    ctx: Context,
    private val onStop: () -> Unit,
    private val onPlay: (String) -> Unit,
    private val onClose: () -> Unit,
    private val onDragBy: (Int, Int) -> Unit,
    private val onDragEnd: () -> Unit,
) : View(ctx) {
    private val d = resources.displayMetrics.density
    private fun dp(v: Float) = v * d

    private val reader = ReadingRenderer(d, 17f)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dp(2f); strokeCap = Paint.Cap.ROUND }
    private val rect = RectF()

    private val padL = dp(16f)
    private val padT = dp(14f)
    private val textW = dp(WIDTH_DP - 16f - 64f).toInt()

    private var session: ReadSession? = null

    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var hit = 0 // 1 = close, 2 = play/stop, 0 = body (drag)
    private var moved = false

    fun setSession(s: ReadSession) {
        session = s
        reader.set(s, s.text)
        postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        val s = session ?: return
        val night = Theme.isNight(context)
        val bg = if (night) 0xFF1F1A15.toInt() else 0xFFF2E4C8.toInt()
        val ink = if (night) 0xFFE6DAC4.toInt() else 0xFF4A3520.toInt()
        val btn = if (night) 0xFF3A3128.toInt() else 0xFFE3CFA6.toInt()

        rect.set(0f, 0f, width.toFloat(), height.toFloat())
        fill.color = bg
        canvas.drawRoundRect(rect, dp(20f), dp(20f), fill)

        val more = reader.draw(canvas, padL, padT, textW, height - 2 * padT, night, 3)

        // Buttons: close (X) on top, play / stop below.
        val cx = width - dp(32f)
        val r = dp(18f)
        fill.color = btn
        canvas.drawCircle(cx, dp(82f), r, fill)
        stroke.color = ink
        val hp = Path()
        CloseX.hexPath(hp, cx, dp(30f), dp(CloseX.R_DP))
        canvas.drawPath(hp, fill)
        canvas.drawPath(hp, stroke)
        CloseX.drawCross(canvas, cx, dp(30f), dp(CloseX.R_DP), stroke)
        fill.color = ink
        if (s.done) { // play (replay this text)
            val p = Path()
            p.moveTo(cx - dp(5f), dp(82f) - dp(7f))
            p.lineTo(cx + dp(7f), dp(82f))
            p.lineTo(cx - dp(5f), dp(82f) + dp(7f))
            p.close()
            canvas.drawPath(p, fill)
        } else { // stop
            rect.set(cx - dp(6f), dp(82f) - dp(6f), cx + dp(6f), dp(82f) + dp(6f))
            canvas.drawRect(rect, fill)
        }

        if (more || !s.done) postInvalidateOnAnimation()
    }

    private fun buttonAt(x: Float, y: Float): Int {
        val cx = width - dp(32f)
        val r = dp(24f)
        if (hypot(x - cx, y - dp(30f)) <= r) return 1
        if (hypot(x - cx, y - dp(82f)) <= r) return 2
        return 0
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.rawX; downY = e.rawY; lastX = e.rawX; lastY = e.rawY
                hit = buttonAt(e.x, e.y)
                moved = false
            }
            MotionEvent.ACTION_MOVE -> {
                if (!moved && hypot(e.rawX - downX, e.rawY - downY) > slop) moved = true
                if (moved) {
                    val dx = (e.rawX - lastX).toInt()
                    val dy = (e.rawY - lastY).toInt()
                    lastX += dx; lastY += dy
                    if (dx != 0 || dy != 0) onDragBy(dx, dy)
                }
            }
            MotionEvent.ACTION_UP -> {
                if (moved) onDragEnd()
                else if (hit == 1) onClose()
                else if (hit == 2) session?.let { if (it.done) onPlay(it.text) else onStop() }
            }
        }
        return true
    }

    companion object {
        const val WIDTH_DP = 320f
        const val HEIGHT_DP = 112f
    }
}
