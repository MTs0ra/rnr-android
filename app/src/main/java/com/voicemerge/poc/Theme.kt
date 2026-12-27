// Copyright 2026 MTs0ra, GPL-3.0-or-later
package com.voicemerge.poc

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.Configuration
import android.view.animation.LinearInterpolator

/**
 * Build 49: one shared theme state. progress 0 = day .. 1 = night; views observe it and redraw (no recreate(), no
 * setDefaultNightMode). Saved override (Prefs) beats the phone's own dark-mode setting.
 */
object Theme {
    var progress = 0f
        private set
    private var target = 0f
    private var inited = false
    private var anim: ValueAnimator? = null
    private val listeners = ArrayList<() -> Unit>()

    fun system(c: Context) = (c.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    /** Build 51: the user's last toggle choice; light until they pick dark. The phone's dark mode no longer matters. */
    fun resolve(c: Context): Boolean = Prefs.themeOverride(c) == 1

    fun init(c: Context) {
        if (inited) return
        inited = true
        target = if (resolve(c)) 1f else 0f
        progress = target
    }

    /** True once the theme is (or is heading to) night; before the first init it falls back to resolve(). */
    fun isNight(c: Context): Boolean = if (inited) target > .5f else resolve(c)

    val animating get() = anim != null

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }
    private fun fire() { for (l in listeners.toList()) l() }

    /** Item 11: the finger sets progress directly (no timed animation runs); target (the settled theme) is left alone. */
    fun scrub(p: Float) {
        anim?.cancel()
        anim = null
        progress = p.coerceIn(0f, 1f)
        fire()
    }

    /** Slides progress to night or day over ms; onDone runs when it has settled. decel = ease-out (a release glide). */
    fun animateTo(night: Boolean, ms: Long, decel: Boolean = false, flat: Boolean = false, onDone: (() -> Unit)? = null) {
        anim?.cancel()
        anim = null
        target = if (night) 1f else 0f
        if (progress == target || ms <= 0) { progress = target; fire(); onDone?.invoke(); return }
        val from = progress
        val a = ValueAnimator.ofFloat(from, target)
        // duration scaled by the distance still to cover, so a reversal mid-way is not slower than a full slide
        a.duration = if (flat) ms else (ms * kotlin.math.abs(target - from)).toLong().coerceAtLeast(1) // flat: exactly ms from wherever it is
        a.interpolator = if (decel) android.view.animation.DecelerateInterpolator(1.6f) else LinearInterpolator()
        a.addUpdateListener { progress = it.animatedValue as Float; fire() }
        a.addListener(object : android.animation.AnimatorListenerAdapter() {
            private var cancelled = false
            override fun onAnimationCancel(animation: android.animation.Animator) { cancelled = true }
            override fun onAnimationEnd(animation: android.animation.Animator) {
                if (cancelled) return
                anim = null
                progress = target; fire(); onDone?.invoke()
            }
        })
        anim = a
        a.start()
    }

    /** Smooth ease for drawing (progress itself is linear in time). */
    fun eased(): Float { val p = progress; return p * p * (3 - 2 * p) }
}
