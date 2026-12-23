package app.mg4dash.ui

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.SystemClock
import androidx.core.graphics.ColorUtils
import app.mg4dash.R
import app.mg4dash.energy.PowerTrace
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min

/**
 * The gauges with the last two minutes under them, drawn for [SimpleGaugeView] in its colours: the power on top, as [LiveRing] or
 * [LiveOrb] shows it, and the curve that led there. Both are one drawing: the same colours at the same powers, and the end of the curve
 * goes with the top.
 *
 * They move at half the screen's pace: enough for what they show, and light to draw.
 */
internal abstract class LiveGauge(protected val v: SimpleGaugeView) {
    /** The power, around the middle, [radius] free on each side; [kw] is on its way to the one read. */
    protected abstract fun top(c: Canvas, radius: Float, kw: Float?, colour: Int, small: Boolean)
    /** [dt] seconds later. */
    protected abstract fun moved(dt: Float)

    protected val d = v.d
    protected val t get() = v.theme
    private val curve = Path()
    private val area = Path()
    protected val soft = Paint(Paint.ANTI_ALIAS_FLAG)
    private var faded = 0f
    private val fade = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }

    /** A value going to where it should be, quickly but never at once; the first time it is there. */
    private inner class Glide(private val tau: Float, private val near: Float) {
        private var at = Float.NaN; private var ms = 0L
        fun reset() { at = Float.NaN }
        fun to(to: Float): Float {
            val now = SystemClock.uptimeMillis()
            at = if (at.isNaN() || !v.isAttachedToWindow) to else to + (at - to) * exp(-(now - ms).coerceAtLeast(0L) / tau)
            ms = now
            if (abs(at - to) <= near) at = to else if (since >= STALE_MS) v.postInvalidateOnAnimation()
            return at
        }
    }
    private val level = Glide(190f, 0.05f)
    private val high = Glide(260f, 0.1f)
    private val low = Glide(260f, 0.1f)

    /** The values shown last, and since when: the curve goes on to the left, and the top moves, until the next ones. */
    private var shown: Any? = null
    private var shownAt = 0L
    private var since = 0L

    private val next = Runnable { v.invalidate() }

    protected val motion = WaveMotion()
    private var movedAt = 0L
    /** How much of what the car can give, or take back, 0 to 1; and how fast that changes. */
    protected fun load(kw: Float?) = v.snapshot.scale.let { s -> if (kw == null) 0f else (abs(kw) / if (kw < 0f) s.maxRegenKw else s.maxDrawKw).coerceIn(0f, 1f) }
    protected fun rough() = ((motion.top.hz - WaveMotion.CRUISE_HZ) / (WaveMotion.MAX_HZ - WaveMotion.CRUISE_HZ)).coerceIn(0f, 1f)

    fun reset() { level.reset(); movedAt = 0L; high.reset(); low.reset(); shown = null }

    fun draw(c: Canvas, w: Float, h: Float, small: Boolean) {
        val radius = min(w * 0.47f, h * 0.35f); val cx = w / 2; val cy = radius + (if (small) 5 else 8) * d
        val ms = SystemClock.uptimeMillis()
        if (shown !== v.snapshot.energy) { shown = v.snapshot.energy; shownAt = ms }
        since = ms - shownAt
        val kw = v.snapshot.powerKw?.let { level.to(it) }
        val colour = if (kw == null) t.textSub else colourAt(kw)
        move(kw ?: 0f, ms)

        c.save(); c.translate(cx, cy)
        top(c, radius, kw, colour, small)
        c.restore()

        val side = (if (small) 12 else 16) * d
        val under = cy + radius + (if (small) 6 else 10) * d
        // In the corners the round top leaves free
        val peak = v.snapshot.energy.power.maxOf { it }
        val row = cy + radius - (if (small) 0 else 2) * d
        v.write(c, v.context.getString(R.string.cc_min, PowerTrace.SECONDS / 60), side, row, 20f, t.textSub, w * 0.25f, Paint.Align.LEFT)
        if (peak > SEEN_KW) v.write(c, "▲ ${DriftGaugeMath.formatKw(peak, v.locale)}", w - side, row, 20f, t.textHero, w * 0.25f, Paint.Align.RIGHT)
        history(c, side, under, w - side, h - (if (small) 6 else 10) * d, kw, colour)
    }

    /** The lit power's colour: the drive mode's, then quickly the red zone's. */
    private fun colourAt(kw: Float): Int {
        val s = v.snapshot.scale; val red = s.peakKw * RED; val calm = red * CALM
        return when {
            kw < 0f -> t.regen
            kw <= calm -> t.cruise
            kw < red -> vivid(t.cruise, t.redline, (kw - calm) / (red - calm))
            else -> t.redline
        }
    }

    /** Between two colours by their hue: never through grey. */
    private fun vivid(a: Int, b: Int, k: Float): Int {
        val x = FloatArray(3); val y = FloatArray(3); val out = FloatArray(3)
        ColorUtils.colorToHSL(a, x); ColorUtils.colorToHSL(b, y); ColorUtils.blendHSL(x, y, k, out)
        return ColorUtils.HSLToColor(out)
    }

    private fun move(kw: Float, ms: Long) {
        if (!v.isAttachedToWindow) return motion.snap(kw, v.snapshot.scale)   // a still picture
        val dt = if (movedAt == 0L) 0.016f else ((ms - movedAt) / 1000f).coerceIn(0f, 0.1f); movedAt = ms
        motion.step(kw, dt, v.snapshot.scale)
        moved(dt)
        // One waiting at a time: a new value also draws, and would start another row of them
        v.removeCallbacks(next); if (since < STALE_MS) v.postDelayed(next, FRAME_MS)
    }

    /** What it is doing, the power and its unit, [size] high, in [room]; the words in [word] and [unit]. */
    protected fun figures(c: Canvas, size: Float, room: Float, small: Boolean, word: Int, unit: Int) {
        val kw = v.snapshot.powerKw
        val said = v.text(if (v.snapshot.charging) R.string.charge_btn else if (kw == null || abs(kw) <= 0.5f) R.string.ch_ready else if (kw < 0f) R.string.sg_regen_short else R.string.ch_power)
        v.write(c, said, 0f, -size * 0.52f - (if (small) 4 else 8) * d, 20f, word, room * 0.8f, face = v.medium)
        v.write(c, v.power(kw).first.removePrefix("−"), 0f, size * 0.34f, size / v.sp, t.textHero, room, face = v.medium)
        v.write(c, v.text(R.string.sg_unit_kw), 0f, size * 0.34f + (if (small) 32 else 42) * d, if (small) 20f else 22f, unit, room * 0.7f)
    }

    // ── The two minutes ──

    /** The power that led to [now], drawn above the line, recovered under it; older on the left, where it fades. */
    private fun history(c: Canvas, left: Float, top: Float, right: Float, bottom: Float, now: Float?, colour: Int) {
        val e = v.snapshot.energy; val kw = e.power
        val most = high.to(maxOf(KW_LEAST, kw.maxOf { it }, now ?: 0f) * 1.06f); val least = low.to(maxOf(KW_LEAST / 2.5f, kw.maxOf { -it }, -(now ?: 0f)) * 1.06f)
        // Room for the light at the end of the curve
        val end = right - 7 * d; val zero = top + (bottom - top) * most / (most + least); val step = (end - left) / (PowerTrace.SECONDS - 1)
        fun y(p: Float) = zero - p / (most + least) * (bottom - top)

        val line = v.line
        line.strokeWidth = 1.5f * d; line.color = ColorUtils.setAlphaComponent(t.tickMinor, 60)
        for (i in 0..3) (end - i * 30 * step).let { x -> c.drawLine(x, top, x, bottom, line) }
        line.strokeWidth = 2 * d; line.color = t.tickMinor; c.drawLine(left, zero, right, zero, line)
        if (kw.isEmpty()) return

        val late = (e.powerAgeMs + since.coerceAtMost(STALE_MS)) / 1000f

        shades(zero, y(most), y(-least), most)
        // Only the end that fades needs a layer of its own
        val clear = left + (right - left) * 0.22f; val over = top - 8 * d; val below = bottom + 8 * d
        c.save(); c.clipRect(clear, over, right, below); curve(c, kw, now, end, step, late, zero, ::y); c.restore()
        val layer = c.saveLayer(left, over, clear, below, null)
        curve(c, kw, now, end, step, late, zero, ::y)
        if (faded != clear) { faded = clear; fade.shader = LinearGradient(left, 0f, clear, 0f, 0x18000000, OPAQUE, Shader.TileMode.CLAMP) }
        c.drawRect(left, over, clear, below, fade)
        c.restoreToCount(layer)

        if (now != null) {
            glow(c, end, y(now), 13 * d, colour, 190)
            v.fill.color = t.needleCore; c.drawCircle(end, y(now), 4.5f * d, v.fill)
        }
    }

    private fun curve(c: Canvas, kw: List<Float?>, now: Float?, end: Float, step: Float, late: Float, zero: Float, y: (Float) -> Float) {
        val line = v.line
        var i = 0
        while (i < kw.size) {
            if (kw[i] == null) { i++; continue }
            fun x(k: Int) = end - (kw.size - 1 - k + late) * step
            val from = i; var px = x(i); var py = y(kw[i]!!)
            curve.rewind(); curve.moveTo(px, py)
            fun on(nx: Float, ny: Float) { curve.quadTo(px, py, (px + nx) / 2, (py + ny) / 2); px = nx; py = ny }
            i++
            while (i < kw.size && kw[i] != null) { on(x(i), y(kw[i]!!)); i++ }
            if (i == kw.size && now != null) on(end, y(now))
            curve.lineTo(px, py)
            if (i - from < 2) continue
            area.set(curve); area.lineTo(px, zero); area.lineTo(x(from), zero); area.close()
            for (up in listOf(true, false)) {
                c.save(); if (up) c.clipRect(-FAR, -FAR, FAR, zero) else c.clipRect(-FAR, zero, FAR, FAR)
                v.fill.shader = if (up) shade else under; v.fill.color = OPAQUE; c.drawPath(area, v.fill); v.fill.shader = null
                line.shader = if (up) above else null
                line.color = if (up) OPAQUE else t.regen; line.alpha = 60; line.strokeWidth = 8 * d; c.drawPath(curve, line)
                line.alpha = 255; line.strokeWidth = 3 * d; c.drawPath(curve, line); line.shader = null
                c.restore()
            }
        }
    }

    private var shadesOf: List<Any>? = null
    private lateinit var above: Shader
    private lateinit var shade: Shader
    private lateinit var under: Shader
    /** The curve's colours: the top's at the same powers. */
    private fun shades(zero: Float, top: Float, bottom: Float, most: Float) {
        val s = v.snapshot.scale; val of = listOf(t, zero, top, bottom, most, s); if (shadesOf == of) return
        shadesOf = of
        val red = s.peakKw * RED; val calm = red * CALM; val all = maxOf(red, most)
        above = LinearGradient(0f, zero, 0f, zero - (zero - top) * all / most, intArrayOf(t.cruise, t.cruise, vivid(t.cruise, t.redline, 0.5f), t.redline, t.redline), floatArrayOf(0f, calm / all, (calm + red) / 2 / all, red / all, 1f), Shader.TileMode.CLAMP)
        shade = LinearGradient(0f, top, 0f, zero, intArrayOf(ColorUtils.setAlphaComponent(if (most > red) t.redline else t.cruise, 150), ColorUtils.setAlphaComponent(t.cruise, 95), ColorUtils.setAlphaComponent(t.cruise, 14)), floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
        under = LinearGradient(0f, zero, 0f, bottom, ColorUtils.setAlphaComponent(t.regen, 20), ColorUtils.setAlphaComponent(t.regen, 170), Shader.TileMode.CLAMP)
    }

    // ── Light ──

    private var glowOf = 0
    private lateinit var full: Shader
    /** A soft light around a point. */
    protected fun glow(c: Canvas, x: Float, y: Float, radius: Float, colour: Int, alpha: Int) {
        if (glowOf != colour) { glowOf = colour; full = RadialGradient(0f, 0f, 1f, colour, ColorUtils.setAlphaComponent(colour, 0), Shader.TileMode.CLAMP) }
        soft.shader = full; soft.alpha = alpha
        c.save(); c.translate(x, y); c.scale(radius, radius); c.drawCircle(0f, 0f, 1f, soft); c.restore()
    }

    private inline fun List<Float?>.maxOf(of: (Float) -> Float): Float { var m = 0f; for (p in this) if (p != null) m = maxOf(m, of(p)); return m }

    companion object {
        /** The share of the car's peak where it gets red. */
        const val RED = 0.8f
        /** The share of that up to which it does not change. */
        private const val CALM = 0.82f
        private const val SEEN_KW = 0.3f
        /** The least the curve's height stands for: small values stay small. */
        private const val KW_LEAST = 50f
        const val OPAQUE = 0xFF shl 24
        /** All of it moves at this pace, every other frame of the screen, and stops without news for this long. */
        private const val FRAME_MS = 26L
        private const val STALE_MS = 1_500L
        private const val FAR = 10_000f
    }
}
