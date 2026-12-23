package app.mg4dash.ui

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import androidx.core.graphics.ColorUtils
import app.mg4dash.R
import app.mg4dash.energy.PowerTrace
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The Live gauge, drawn for [SimpleGaugeView] in its colours: a glass ball filled as high as the power goes, and under it the two
 * minutes that led there. Both are one drawing: the same colours at the same powers, and the end of the curve goes with the level.
 *
 * The liquid turns green for the regeneration. It is moved by [WaveMotion]: calm under a constant load, rough when the power changes.
 */
internal class LiveOrb(private val v: SimpleGaugeView) {
    private val d = v.d
    private val t get() = v.theme
    private val r = RectF()
    private val curve = Path()
    private val area = Path()
    private val glass = Path()
    private val soft = Paint(Paint.ANTI_ALIAS_FLAG)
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
            if (abs(at - to) > near) v.postInvalidateOnAnimation() else at = to
            return at
        }
    }
    private val level = Glide(190f, 0.05f)
    private val high = Glide(260f, 0.1f)
    private val low = Glide(260f, 0.1f)

    /** The values shown last, and since when: the curve goes on to the left, and the liquid moves, until the next ones. */
    private var shown: Any? = null
    private var shownAt = 0L
    private var since = 0L

    private val motion = WaveMotion()
    private var movedAt = 0L
    /** Where the surface and the bubbles are, 0 to 1. */
    private var surface = 0f
    private var rise = 0f

    fun reset() { level.reset(); movedAt = 0L; high.reset(); low.reset(); shown = null }

    fun draw(c: Canvas, w: Float, h: Float, small: Boolean) {
        val radius = min(w * 0.47f, h * 0.35f); val cx = w / 2; val cy = radius + (if (small) 5 else 8) * d
        val kw = v.snapshot.powerKw?.let { level.to(it) }
        val colour = if (kw == null) t.textSub else colourAt(kw)

        val ms = SystemClock.uptimeMillis()
        if (shown !== v.snapshot.energy) { shown = v.snapshot.energy; shownAt = ms }
        since = ms - shownAt
        move(kw ?: 0f, ms)

        c.save(); c.translate(cx, cy)
        orb(c, radius, kw, colour)
        figures(c, radius)
        c.restore()

        val side = (if (small) 12 else 16) * d
        val top = cy + radius + (if (small) 6 else 10) * d
        // In the corners the ball leaves free
        val peak = v.snapshot.energy.power.maxOf { it }
        val row = cy + radius - (if (small) 0 else 2) * d
        v.write(c, v.context.getString(R.string.cc_min, PowerTrace.SECONDS / 60), side, row, 20f, t.textSub, w * 0.25f, Paint.Align.LEFT)
        if (peak > SEEN_KW) v.write(c, "▲ ${DriftGaugeMath.formatKw(peak, v.locale)}", w - side, row, 20f, t.textHero, w * 0.25f, Paint.Align.RIGHT)
        history(c, side, top, w - side, h - (if (small) 6 else 10) * d, kw, colour)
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
        surface = (surface + motion.top.hz * 0.55f * dt) % 1f; rise = (rise + (0.10f + 0.09f * motion.top.hz) * dt) % 1f
        if (since < STALE_MS) { if (motion.quick) v.postInvalidateOnAnimation() else v.postInvalidateDelayed(FRAME_MS) }
    }

    // ── The ball ──

    private var glassOf: List<Any>? = null
    private lateinit var empty: Shader
    private var liquidOf: List<Any>? = null
    private lateinit var front: Shader
    private lateinit var back: Shader

    private fun orb(c: Canvas, radius: Float, kw: Float?, colour: Int) {
        val s = v.snapshot.scale; val ball = radius * 0.93f; val inside = ball * 0.955f; val behind = t.wellTop or OPAQUE; val light = ColorUtils.calculateLuminance(behind) > 0.35
        listOf(t, radius).let { of -> if (glassOf != of) {
            glassOf = of; glass.rewind(); glass.addCircle(0f, 0f, inside, Path.Direction.CW)
            empty = RadialGradient(0f, -radius * 0.25f, radius * 1.25f, intArrayOf(ColorUtils.blendARGB(behind, Color.WHITE, if (light) 0.5f else 0.07f), behind, ColorUtils.blendARGB(behind, Color.BLACK, if (light) 0.06f else 0.55f)), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
        } }
        listOf(t, radius, colour).let { of -> if (liquidOf != of) {
            liquidOf = of
            // Deep enough for what is written on it, whatever its colour
            val top = ColorUtils.blendARGB(colour, behind, if (light) 0.60f else 0.26f); val low = ColorUtils.blendARGB(top, t.wellBottom or OPAQUE, if (light) 0.35f else 0.72f)
            front = LinearGradient(0f, -ball, 0f, ball, ColorUtils.setAlphaComponent(top, 245), ColorUtils.setAlphaComponent(low, 245), Shader.TileMode.CLAMP)
            back = LinearGradient(0f, -ball, 0f, ball, ColorUtils.setAlphaComponent(top, 120), ColorUtils.setAlphaComponent(low, 120), Shader.TileMode.CLAMP)
        } }
        val load = if (kw == null) 0f else (abs(kw) / if (kw < 0f) s.maxRegenKw else s.maxDrawKw).coerceIn(0f, 1f)
        val rough = ((motion.top.hz - WaveMotion.CRUISE_HZ) / (WaveMotion.MAX_HZ - WaveMotion.CRUISE_HZ)).coerceIn(0f, 1f)
        // Quickly off the bottom, then slower: a gentle drive is seen too
        val at = ball * (0.80f - 1.62f * sqrt(load)); val high = ball * (0.022f + 0.020f * load + 0.055f * rough)

        glow(c, 0f, 0f, radius * 1.14f, colour, (45 + 90 * load).toInt())
        v.fill.shader = empty; c.drawCircle(0f, 0f, ball, v.fill)
        c.save(); c.clipPath(glass)
        if (kw != null) {
            // Two surfaces going through each other
            v.fill.shader = back; c.drawPath(surface(ball, at - ball * 0.03f, high * 1.15f, 3.4f, 0.35f - surface), v.fill)
            v.fill.shader = front; val body = surface(ball, at, high, 4.4f, surface); c.drawPath(body, v.fill); v.fill.shader = null
            v.line.strokeWidth = radius * 0.012f; v.line.color = ColorUtils.setAlphaComponent(ColorUtils.blendARGB(colour, Color.WHITE, 0.45f), 210); c.drawPath(body, v.line)
            c.clipPath(body); bubbles(c, ball, at)
        }
        c.restore(); v.fill.shader = null

        // The glass: its edge, and the light on it
        val line = v.line
        line.strokeWidth = radius * 0.055f; line.color = ColorUtils.setAlphaComponent(colour, 60); c.drawCircle(0f, 0f, ball, line)
        line.strokeWidth = radius * 0.018f; line.color = ColorUtils.blendARGB(colour, if (light) colour else Color.WHITE, 0.25f); c.drawCircle(0f, 0f, ball, line)
        val x = ball * 0.87f; r.set(-x, -x, x, x)
        line.strokeWidth = radius * 0.03f; line.color = ColorUtils.setAlphaComponent(Color.WHITE, if (light) 170 else 75); c.drawArc(r, 208f, 40f, false, line); c.drawArc(r, 256f, 4f, false, line)
    }

    /** What is under a surface at [at], its waves [high], [bends] of them (in radians over half the ball), moved by [phase] turns. */
    private fun surface(ball: Float, at: Float, high: Float, bends: Float, phase: Float): Path = curve.apply {
        rewind(); moveTo(-ball * 1.1f, ball * 1.1f)
        for (i in 0..POINTS) { val x = -1.1f + 2.2f * i / POINTS; lineTo(ball * x, at + high * sin(bends * x + 2 * PI.toFloat() * phase)) }
        lineTo(ball * 1.1f, ball * 1.1f); close()
    }

    /** Small ones, faint, from the bottom up to the surface. */
    private fun bubbles(c: Canvas, ball: Float, at: Float) {
        if (at > ball * 0.6f) return
        for (i in 0 until BUBBLES) {
            val up = (rise + i * 0.381966f) % 1f; val x = ball * (0.72f * sin(i * 2.4f) + 0.03f * sin(2 * PI.toFloat() * (up * 2 + i * 0.3f)))
            v.fill.color = ColorUtils.setAlphaComponent(Color.WHITE, (75 * sin(PI.toFloat() * up)).toInt())
            c.drawCircle(x, ball * 0.92f + (at - ball * 0.92f) * up, ball * (0.012f + 0.006f * (i % 3)), v.fill)
        }
    }

    /** What it is doing, the power, its unit. */
    private fun figures(c: Canvas, radius: Float) {
        val small = radius < 150 * d; val kw = v.snapshot.powerKw; val size = radius * (if (small) 0.56f else 0.60f)
        val word = v.text(if (v.snapshot.charging) R.string.charge_btn else if (kw == null || abs(kw) <= 0.5f) R.string.ch_ready else if (kw < 0f) R.string.sg_regen_short else R.string.ch_power)
        v.write(c, word, 0f, -size * 0.52f - (if (small) 4 else 8) * d, 20f, t.textHero, radius * 1.2f, face = v.medium)
        v.write(c, v.power(kw).first.removePrefix("−"), 0f, size * 0.34f, size / v.sp, t.textHero, radius * 1.45f, face = v.medium)
        v.write(c, v.text(R.string.sg_unit_kw), 0f, size * 0.34f + (if (small) 32 else 42) * d, if (small) 20f else 22f, t.textHero, radius)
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
        val layer = c.saveLayer(left, top - 8 * d, right, bottom + 8 * d, null)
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
                c.save(); if (up) c.clipRect(left, top - 8 * d, right, zero) else c.clipRect(left, zero, right, bottom + 8 * d)
                v.fill.shader = if (up) shade else under; v.fill.color = OPAQUE; c.drawPath(area, v.fill); v.fill.shader = null
                line.shader = if (up) above else null
                line.color = if (up) OPAQUE else t.regen; line.alpha = 60; line.strokeWidth = 8 * d; c.drawPath(curve, line)
                line.alpha = 255; line.strokeWidth = 3 * d; c.drawPath(curve, line); line.shader = null
                c.restore()
            }
        }
        if (faded != right) { faded = right; fade.shader = LinearGradient(left, 0f, left + (right - left) * 0.22f, 0f, 0x18000000, OPAQUE, Shader.TileMode.CLAMP) }
        c.drawRect(left, top - 8 * d, right, bottom + 8 * d, fade)
        c.restoreToCount(layer)

        if (now != null) {
            glow(c, end, y(now), 13 * d, colour, 190)
            v.fill.color = t.needleCore; c.drawCircle(end, y(now), 4.5f * d, v.fill)
        }
    }

    private var shadesOf: List<Any>? = null
    private lateinit var above: Shader
    private lateinit var shade: Shader
    private lateinit var under: Shader
    /** The curve's colours: the ball's at the same powers. */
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
    private fun glow(c: Canvas, x: Float, y: Float, radius: Float, colour: Int, alpha: Int) {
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
        private const val OPAQUE = 0xFF shl 24
        /** The liquid and the curve move at this pace while calm, and stops without news for this long. */
        private const val FRAME_MS = 33L
        private const val STALE_MS = 1_500L
        private const val POINTS = 48
        private const val BUBBLES = 11
    }
}
