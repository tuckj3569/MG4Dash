package app.mg4dash.ui

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader

/** A gauge's background, melting into the page on its four sides: no frame, no edge to see. */
internal class EdgeFade {
    private val across = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
    private val down = Paint(across)
    private var w = 0f
    private var h = 0f

    /** What [paint] draws in [w] × [h], more and more transparent toward the sides. */
    fun draw(c: Canvas, w: Float, h: Float, paint: () -> Unit) {
        if (w != this.w || h != this.h) {
            this.w = w; this.h = h
            across.shader = LinearGradient(0f, 0f, w, 0f, COLOURS, STOPS, Shader.TileMode.CLAMP)
            down.shader = LinearGradient(0f, 0f, 0f, h, COLOURS, STOPS, Shader.TileMode.CLAMP)
        }
        val layer = c.saveLayer(0f, 0f, w, h, null)
        paint()
        c.drawRect(0f, 0f, w, h, across)
        c.drawRect(0f, 0f, w, h, down)
        c.restoreToCount(layer)
    }

    private companion object {
        /** Slow at both ends, so that neither the start nor the end of the fade is seen. */
        val COLOURS = intArrayOf(0, 0x28000000, 0x80000000.toInt(), 0xD8000000.toInt(), 0xFF000000.toInt(), 0xFF000000.toInt(), 0xD8000000.toInt(), 0x80000000.toInt(), 0x28000000, 0)
        val STOPS = floatArrayOf(0f, 0.09f, 0.19f, 0.29f, 0.40f, 0.60f, 0.71f, 0.81f, 0.91f, 1f)
    }
}
