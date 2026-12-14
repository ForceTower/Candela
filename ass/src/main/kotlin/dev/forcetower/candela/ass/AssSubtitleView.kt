package dev.forcetower.candela.ass

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.view.View

/**
 * Draws [AssOutput]'s frames. Sized and placed like the picture as "fit" shows it (libass's frame);
 * the renderer draws at this view's resolution, so text stays sharp.
 */
class AssSubtitleView(context: Context) : View(context) {
    private var output: AssOutput? = null
    private val paint = Paint()
    private val source = Rect()
    private val destination = Rect()
    private val invalidator = { postInvalidateOnAnimation() }

    fun attach(newOutput: AssOutput?) {
        if (output === newOutput) return
        output?.onFrame = null
        output = newOutput
        newOutput?.onFrame = invalidator
        if (width > 0 && height > 0) newOutput?.setFrameSize(width, height)
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        output?.setFrameSize(w, h)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        if (output?.onFrame === invalidator) output?.onFrame = null
    }

    override fun onDraw(canvas: Canvas) {
        val frame = output?.currentFrame ?: return
        source.set(0, 0, frame.width, frame.height)
        destination.set(frame.left, frame.top, frame.left + frame.width, frame.top + frame.height)
        canvas.drawBitmap(frame.bitmap, source, destination, paint)
    }
}
