package me.trion.whispertype.ime

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable

/**
 * The line drawn under the finger while swiping. Added to the keyboard root's
 * overlay, so it paints over the keys without taking any touches.
 */
class SwipeTrail(color: Int, widthPx: Float) : Drawable() {
    private val path = Path()
    private val baseAlpha = android.graphics.Color.alpha(color)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.STROKE
        strokeWidth = widthPx
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private var fade: ValueAnimator? = null
    private var lastX = 0f
    private var lastY = 0f

    /** Starts a new trail at ([x], [y]), in the overlay host's coordinates. */
    fun start(x: Float, y: Float) {
        fade?.cancel()
        fade = null
        paint.alpha = baseAlpha
        path.reset()
        path.moveTo(x, y)
        lastX = x
        lastY = y
        invalidateSelf()
    }

    fun lineTo(x: Float, y: Float) {
        // Quadratic segments through the midpoints keep the line smooth.
        path.quadTo(lastX, lastY, (lastX + x) / 2f, (lastY + y) / 2f)
        lastX = x
        lastY = y
        invalidateSelf()
    }

    fun fadeOut() {
        fade?.cancel()
        fade = ValueAnimator.ofInt(baseAlpha, 0).apply {
            duration = 180
            addUpdateListener {
                paint.alpha = it.animatedValue as Int
                invalidateSelf()
            }
            doOnEnd { path.reset(); invalidateSelf() }
            start()
        }
    }

    private inline fun ValueAnimator.doOnEnd(crossinline action: () -> Unit) {
        addListener(object : android.animation.AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: android.animation.Animator) = action()
        })
    }

    override fun draw(canvas: Canvas) {
        if (!path.isEmpty) canvas.drawPath(path, paint)
    }

    override fun setAlpha(alpha: Int) = Unit

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
