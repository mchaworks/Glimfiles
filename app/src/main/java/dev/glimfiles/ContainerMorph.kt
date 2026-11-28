package dev.glimfiles

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.graphics.Outline
import android.view.View
import android.view.ViewOutlineProvider

/** A rounded rectangle (view-local pixels) plus corner radius: the state a container morph interpolates between. */
class RoundRectState(var l: Float = 0f, var t: Float = 0f, var r: Float = 0f, var b: Float = 0f, var radius: Float = 0f) {
    /** Sets this to the blend of [from] and [to] at [f]; [f] may leave 0..1 (spring overshoot). */
    fun lerp(from: RoundRectState, to: RoundRectState, f: Float) {
        l = from.l + (to.l - from.l) * f
        t = from.t + (to.t - from.t) * f
        r = from.r + (to.r - from.r) * f
        b = from.b + (to.b - from.b) * f
        radius = (from.radius + (to.radius - from.radius) * f).coerceAtLeast(0f)
    }
    fun copy() = RoundRectState(l, t, r, b, radius)
}

/**
 * Container morph (ported from Glimkey): [view] keeps its real size and content, but its outline (clip + elevation
 * shadow) is a rounded rect that flows from [from] to [to], position, size and corner radius together, so a small
 * element (a button) continuously becomes a larger one (a menu). Swap [from] and [to] to run it in reverse.
 * [cur] is owned by the caller so a closing morph can start from wherever an opening one got to.
 * [onEnd] runs only when the morph finishes, not when it is cancelled.
 */
fun morphContainer(
    view: View, from: RoundRectState, to: RoundRectState, ms: Long, curve: TimeInterpolator,
    cur: RoundRectState = RoundRectState(), onEnd: (() -> Unit)? = null,
): ValueAnimator {
    cur.lerp(from, to, 0f)
    view.clipToOutline = true
    view.outlineProvider = object : ViewOutlineProvider() {
        override fun getOutline(v: View, outline: Outline) {
            outline.setRoundRect(cur.l.toInt(), cur.t.toInt(), cur.r.toInt(), cur.b.toInt(), cur.radius)
        }
    }
    view.invalidateOutline()
    return ValueAnimator.ofFloat(0f, 1f).apply {
        duration = ms
        interpolator = curve
        var cancelled = false
        addUpdateListener {
            cur.lerp(from, to, it.animatedFraction)
            view.invalidateOutline()
        }
        addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationCancel(a: Animator) { cancelled = true }
            override fun onAnimationEnd(a: Animator) {
                if (cancelled) return
                cur.lerp(from, to, 1f)
                view.outlineProvider = ViewOutlineProvider.BACKGROUND
                view.clipToOutline = false
                onEnd?.invoke()
            }
        })
        start()
    }
}
