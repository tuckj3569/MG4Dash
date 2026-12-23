package app.mg4dash.ui

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Typeface
import androidx.core.graphics.ColorUtils
import app.mg4dash.ui.DriftGaugeMath.PowerScale
import app.mg4dash.ui.DriftGaugeMath.VoltageRange
import app.mg4dash.ui.DriftGaugeThemes.Bezel
import app.mg4dash.ui.DriftGaugeThemes.DialFace
import app.mg4dash.ui.DriftGaugeThemes.Marks
import app.mg4dash.ui.DriftGaugeThemes.ModeLayout
import app.mg4dash.ui.DriftGaugeThemes.NeedleStyle
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The classic dials: a printed face, numerals, a hand. The same drawing on the page and in the 7" cluster's small square, where
 * [Place.cluster] leaves out what has no room.
 */
internal class ClassicDials {
    /** What is shown, powers in kW. */
    class Reading(
        val kw: Float, val value: String, val unit: String, val second: String?, val scale: PowerScale,
        val cons: Float?, val consText: String, val consUnit: String, val miles: Boolean,
        val volts: Float?, val voltsText: String, val range: VoltageRange,
    )

    /** Where: [min] is the smallest text allowed, [px] one dp. */
    class Place(val w: Float, val h: Float, val min: Float, val px: Float, val cluster: Boolean)

    private class Scale(val lo: Float, val hi: Float, val step: Float, val minor: Float, val start: Float, val sweep: Float) {
        fun at(v: Float) = start + ((v - lo) / (hi - lo)).coerceIn(0f, 1f) * sweep
    }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { fontFeatureSettings = "tnum"; textAlign = Paint.Align.CENTER }
    private val box = RectF()
    private val path = Path()
    private val cut = Path()
    private val fonts = arrayOf(Typeface.create("sans-serif-medium", Typeface.NORMAL), Typeface.create("serif", Typeface.BOLD), Typeface.create("sans-serif-condensed", Typeface.BOLD), Typeface.create("serif", Typeface.BOLD_ITALIC))
    private val names = HashMap<Int, String>()
    /** Gradients made once for a place and its colours. */
    private val shaders = HashMap<List<Any>, Shader>()
    private fun shader(vararg key: Any, make: () -> Shader): Shader { if (shaders.size > 24) shaders.clear(); return shaders.getOrPut(key.asList(), make) }

    private lateinit var r0: Reading
    private lateinit var p: Place
    /** The colours on the face, and beside it. */
    private lateinit var ink: DialFace
    private lateinit var side: DialFace
    private var hand = NeedleStyle.LONG_HAND

    fun draw(c: Canvas, layout: ModeLayout, face: DialFace, beside: DialFace, needle: NeedleStyle, reading: Reading, place: Place) {
        r0 = reading; p = place; ink = face; side = beside; hand = needle;
        when (layout) {
            ModeLayout.CLASSIC_HALF -> half(c)
            ModeLayout.CLASSIC_TWIN -> twin(c)
            ModeLayout.CLASSIC_CHRONO -> chrono(c)
            ModeLayout.CLASSIC_RIBBON -> ribbon(c)
            else -> round(c)
        }
    }

    // ── The five dials ──

    private fun round(c: Canvas) {
        val r = min(p.h * 0.455f, p.w * 0.45f)
        val cx = p.w * 0.5f
        val cy = p.h * 0.52f
        val s = power(135f, 270f)
        face(c, 0, cx, cy, r); powerScale(c, cx, cy, r, s)
        write(c, unitLine(), cx, cy - r * 0.33f, r * 0.13f, ink.sub, max = r * 0.92f)
        window(c, cx, cy + r * 0.44f, r * 0.27f, r * 0.80f, r0.value)
        consumption(c, cx, cy + r * 0.74f, ink, r * 1.05f)
        powerHand(c, cx, cy, r, s)
    }

    private fun half(c: Canvas) {
        val r = min(p.w * 0.46f, p.h * 0.62f)
        val cx = p.w / 2f
        val cy = p.h * 0.075f + r
        val foot = r * 0.15f
        val s = power(180f, 180f)
        // The round face, cut flat under the hand
        path.reset(); path.addCircle(cx, cy, r, Path.Direction.CW)
        cut.reset(); cut.addRect(cx - r, cy - r, cx + r, cy + foot, Path.Direction.CW); path.op(cut, Path.Op.INTERSECT)
        fill.color = Color.BLACK; fill.shader = disc(cx, cy, r); c.drawPath(path, fill); fill.shader = null
        rim(c, cx, cy, r) { c.drawPath(path, line) }
        powerScale(c, cx, cy, r, s)
        write(c, unitLine(), cx, cy - r * 0.36f, r * 0.12f, ink.sub, max = r * 0.92f)
        powerHand(c, cx, cy, r, s)
        under(c, cy + foot, r0.value, 0.52f, 0.36f)
    }

    /** Under a dial that leaves room there: the power, the consumption beside it; on the cluster, on a second line. */
    private fun under(c: Canvas, top: Float, value: String, size: Float, room: Float) {
        val high = p.h - top
        if (p.cluster) {
            write(c, value, p.w / 2f, top + high * 0.37f, high * size, valueColour(side), max = p.w * 0.90f)
            consumption(c, p.w * 0.5f, top + high * 0.80f, side, p.w * 0.50f)
            return
        }
        val y = top + high / 2f
        write(c, value, p.w / 2f, y, high * size, valueColour(side), max = p.w * room)
        consumption(c, p.w * 0.83f, y, side, p.w * 0.29f)
    }

    private fun twin(c: Canvas) {
        // Side by side in a wide pane; in a square one, the power larger and the other in the corner it leaves
        val wide = p.w > p.h * 1.5f; val side = min(p.w, p.h)
        val r = if (wide) min(p.w * 0.237f, p.h * 0.44f) else side * 0.335f
        val r2 = if (wide) r else side * 0.212f
        val cx = p.w * if (wide) 0.255f else 0.360f; val cy = p.h * if (wide) 0.53f else 0.415f
        val s = power(135f, 270f)
        face(c, 0, cx, cy, r); powerScale(c, cx, cy, r, s)
        write(c, unitLine(), cx, cy - r * 0.34f, r * 0.14f, ink.sub, max = r * 0.92f)
        // The figures are larger on the cluster's dial: its window stays clear of the last one
        window(c, cx, cy + r * 0.52f, r * if (p.cluster) 0.25f else 0.29f, r * if (p.cluster) 0.52f else 0.80f, r0.value)
        powerHand(c, cx, cy, r, s)
        val x2 = p.w * if (wide) 0.745f else 0.770f; val y2 = if (wide) cy else p.h * 0.775f
        consDial(c, 1, x2, y2, r2)
    }

    private fun chrono(c: Canvas) {
        val r = min(p.h * 0.465f, p.w * 0.45f)
        val cx = p.w / 2f; val cy = p.h * 0.52f
        val s = power(135f, 270f)
        face(c, 0, cx, cy, r); powerScale(c, cx, cy, r, s)
        write(c, unitLine(), cx, cy - r * 0.42f, r * 0.12f, ink.sub, max = r * 0.92f)
        // Two small dials in the face, each with its figure under it
        val sr = r * 0.185f; val dx = r * 0.33f; val sy = cy + r * 0.02f
        little(c, cx - dx, sy, sr, consScale(140f, 260f), r0.cons, ink.needle)
        little(c, cx + dx, sy, sr, voltScale(140f, 260f), r0.volts, ink.hv)
        val ty = sy + sr + max(p.min, r * 0.10f) * 0.75f
        write(c, r0.consText, cx - dx, ty, r * 0.10f, ink.ink, max = dx * 1.9f)
        write(c, "${r0.voltsText} V", cx + dx, ty, r * 0.10f, ink.hv, max = dx * 1.9f)
        if (!p.cluster) write(c, r0.consUnit, cx - dx, sy - sr - p.min * 0.75f, p.min, ink.sub, max = dx * 1.9f)
        window(c, cx, cy + r * 0.64f, r * 0.24f, r * 0.80f, r0.value)
        powerHand(c, cx, cy, r, s)
    }

    /** The long scale of an old saloon: the hand slides along it. */
    private fun ribbon(c: Canvas) {
        val left = p.w * 0.045f; val right = p.w - left
        val top = p.h * 0.125f; val bottom = p.h * 0.62f
        val s = power(0f, 1f); val pad = (right - left) * 0.095f
        fun x(v: Float) = left + pad + s.at(v) * (right - left - pad * 2f)
        val high = bottom - top
        box.set(left, top, right, bottom); val round = high * 0.14f
        fill.color = Color.BLACK
        fill.shader = shader("ribbon", left, top, bottom, ink.face) { LinearGradient(0f, top, 0f, bottom, intArrayOf(ColorUtils.blendARGB(ink.face, Color.BLACK, 0.16f), ink.face, ColorUtils.blendARGB(ink.face, Color.BLACK, 0.10f)), floatArrayOf(0f, 0.35f, 1f), Shader.TileMode.CLAMP) }
        c.drawRoundRect(box, round, round, fill); fill.shader = null
        rim(c, (left + right) / 2f, (top + bottom) / 2f, high * 0.7f) { c.drawRoundRect(box, round, round, line) }
        val base = top + high * 0.74f
        // Zones under the marks, then marks and numerals above
        fun zone(a: Float, b: Float, colour: Int) { fill.color = colour; c.drawRect(x(a), base + high * 0.035f, x(b), base + high * 0.085f, fill) }
        zone(s.lo, 0f, ink.regen); zone(red(), s.hi, ink.redline)
        if (r0.kw > 0.5f) zone(0f, min(r0.kw, red()), ink.cruise)
        val figures = min(high * 0.16f, (x(s.step) - x(0f)) * 0.40f)
        var v = s.lo
        while (v <= s.hi + 0.01f) {
            val major = isMajor(v, s); val len = high * if (major) 0.20f else 0.10f
            mark(c, x(v), base, x(v), base - len, major, colour(v, s), high * 0.6f)
            if (major) write(c, name(v), x(v), top + high * 0.36f, figures, if (v < 0) ink.regen else if (v >= red() - 0.01f) ink.redline else ink.ink)
            v += s.minor
        }
        fill.color = ink.needle
        val at = x(r0.kw); val half = high * 0.016f
        c.drawRect(at - half, top + high * 0.52f, at + half, base + high * 0.14f, fill)
        path.reset(); path.moveTo(at - half * 3.4f, base + high * 0.17f); path.lineTo(at + half * 3.4f, base + high * 0.17f); path.lineTo(at, base + high * 0.05f); path.close(); c.drawPath(path, fill)

        under(c, bottom, valueLine() + if (r0.second == null) " ${r0.unit}" else "", 0.44f, 0.38f)
    }

    // ── The other quantities ──

    private fun consScale(start: Float, sweep: Float) = if (r0.miles) Scale(0f, 8f, 2f, 0.5f, start, sweep) else Scale(-10f, 40f, 10f, 2f, start, sweep)
    private fun voltScale(start: Float, sweep: Float) = Scale(floor(r0.range.minV / 10f) * 10f, ceil(r0.range.maxV / 10f) * 10f, 50f, 10f, start, sweep)

    private fun consDial(c: Canvas, slot: Int, cx: Float, cy: Float, r: Float) {
        val s = consScale(135f, 270f)
        face(c, slot, cx, cy, r)
        scale(c, cx, cy, r, s) { if (it < -0.01f) ink.regen else ink.tick }
        write(c, r0.consUnit, cx, cy - r * 0.34f, r * 0.13f, ink.sub, max = r * 0.9f)
        window(c, cx, cy + r * 0.52f, r * 0.27f, r * 0.80f, r0.consText, if ((r0.cons ?: 0f) < -0.05f && !r0.miles) ink.regen else ink.ink)
        needle(c, cx, cy, r, s.at(r0.cons ?: s.lo))
    }

    /** A dial too small for numerals. */
    private fun little(c: Canvas, cx: Float, cy: Float, r: Float, s: Scale, v: Float?, colour: Int) {
        fill.color = ColorUtils.blendARGB(ink.face, Color.BLACK, 0.10f); c.drawCircle(cx, cy, r, fill)
        line.strokeCap = Paint.Cap.BUTT; line.strokeWidth = r * 0.05f; line.color = ink.sub
        box.set(cx - r, cy - r, cx + r, cy + r); c.drawArc(box, s.start, s.sweep, false, line)
        var t = s.lo
        while (t <= s.hi + 0.01f) { if (isMajor(t, s)) ray(c, cx, cy, r * 0.72f, r, s.at(t), r * 0.07f, ink.tick); t += s.minor }
        ray(c, cx, cy, -r * 0.2f, r * 0.80f, s.at(v ?: s.lo), r * 0.10f, colour)
        fill.color = colour; c.drawCircle(cx, cy, r * 0.13f, fill)
    }

    private fun consumption(c: Canvas, x: Float, y: Float, on: DialFace, max: Float) {
        val txt = "${r0.consText} ${r0.consUnit}"
        write(c, txt, x, y, p.min, if ((r0.cons ?: 0f) < -0.05f && !r0.miles) on.regen else on.ink, max = max)
    }

    // ── The power ──

    private fun power(start: Float, sweep: Float): Scale {
        val hi = r0.scale.maxDrawKw; val lo = -r0.scale.maxRegenKw
        val step = if (hi - lo > 420f) 100f else 50f; val minor = step / 5f
        return Scale(floor(lo / minor + 0.01f) * minor, ceil(hi / minor - 0.01f) * minor, step, minor, start, sweep)
    }

    private fun red() = r0.scale.peakKw * 0.80f
    private fun colour(v: Float, s: Scale) = if (v < -0.01f) ink.regen else if (v >= red() - s.minor * 0.01f) ink.redline else ink.tick
    private fun valueLine() = if (r0.second == null) r0.value else "${r0.value} ${r0.unit} · ${r0.second}"
    private fun unitLine() = if (r0.second == null) r0.unit else "${r0.unit} · ${r0.second}"
    private fun valueColour(on: DialFace) = if (r0.kw < -0.5f) on.regen else on.ink

    private fun powerScale(c: Canvas, cx: Float, cy: Float, r: Float, s: Scale) {
        // The zones, thin, outside the marks
        val zr = r * 0.93f
        box.set(cx - zr, cy - zr, cx + zr, cy + zr); line.strokeCap = Paint.Cap.BUTT; line.strokeWidth = r * 0.032f
        line.color = ink.regen; c.drawArc(box, s.start, s.at(0f) - s.start, false, line)
        val from = s.at(red()); line.color = ink.redline; c.drawArc(box, from, s.start + s.sweep - from, false, line)
        // Between them the power itself, in the drive mode's colour
        val zero = s.at(0f); val lit = s.at(min(r0.kw, red())) - zero
        if (r0.kw > 0.5f) {
            line.color = ColorUtils.setAlphaComponent(ink.cruise, 70); line.strokeWidth = r * 0.075f; c.drawArc(box, zero, lit, false, line)
            line.color = ink.cruise; line.strokeWidth = r * 0.032f; c.drawArc(box, zero, lit, false, line)
        }
        scale(c, cx, cy, r, s) { colour(it, s) }
    }

    private fun powerHand(c: Canvas, cx: Float, cy: Float, r: Float, s: Scale) = needle(c, cx, cy, r, s.at(r0.kw))

    // ── What dials are made of ──

    private fun disc(cx: Float, cy: Float, r: Float) = shader("disc", cx, cy, r, ink.face) {
        RadialGradient(cx, cy - r * 0.2f, r * 1.2f, intArrayOf(ColorUtils.blendARGB(ink.face, Color.WHITE, 0.05f), ink.face, ColorUtils.blendARGB(ink.face, Color.BLACK, 0.16f)), floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP)
    }

    private fun face(c: Canvas, slot: Int, cx: Float, cy: Float, r: Float) {
        fill.shader = null; fill.color = Color.argb(70, 0, 0, 0); c.drawCircle(cx, cy + r * 0.02f, r * 1.025f, fill)
        fill.color = Color.BLACK; fill.shader = disc(cx, cy, r); c.drawCircle(cx, cy, r, fill); fill.shader = null
        rim(c, cx, cy, r) { w -> c.drawCircle(cx, cy, r - w / 2f, line) }
    }

    private inline fun rim(c: Canvas, cx: Float, cy: Float, r: Float, ring: (Float) -> Unit) {
        val m = ink.rim
        when (ink.bezel) {
            Bezel.NONE -> return
            Bezel.FLAT -> { val w = r * 0.030f; line.strokeWidth = w; line.color = m; ring(w) }
            Bezel.CHROME -> {
                // Metal: light and dark in turn around it
                val w = r * 0.050f; val hi = ColorUtils.blendARGB(m, Color.WHITE, 0.65f); val lo = ColorUtils.blendARGB(m, Color.BLACK, 0.55f)
                line.strokeWidth = w; line.color = m
                line.shader = shader("rim", cx, cy, m) { SweepGradient(cx, cy, intArrayOf(m, lo, m, hi, m, lo, hi, m), null) }
                ring(w); line.shader = null
            }
        }
    }

    private inline fun scale(c: Canvas, cx: Float, cy: Float, r: Float, s: Scale, colour: (Float) -> Int) {
        val out = r * 0.905f
        if (ink.marks == Marks.RAILWAY) for (rr in floatArrayOf(out, out - r * 0.045f)) {
            box.set(cx - rr, cy - rr, cx + rr, cy + rr); line.strokeCap = Paint.Cap.BUTT; line.strokeWidth = r * 0.008f; line.color = ink.tick
            c.drawArc(box, s.start, s.sweep, false, line)
        }
        val size = max(p.min, r * 0.135f)
        var v = s.lo
        while (v <= s.hi + 0.01f) {
            val major = isMajor(v, s); val a = Math.toRadians(s.at(v).toDouble()); val x = cos(a).toFloat(); val y = sin(a).toFloat()
            val len = r * if (major) 0.10f else 0.045f
            mark(c, cx + x * out, cy + y * out, cx + x * (out - len), cy + y * (out - len), major, colour(v), r)
            // No numerals where they would fill the dial
            if (major && size * 5f < r) {
                val at = out - r * 0.13f - size * 0.62f
                write(c, name(v), cx + x * at, cy + y * at, size, if (colour(v) == ink.tick) ink.ink else colour(v))
            }
            v += s.minor
        }
    }

    private fun mark(c: Canvas, x: Float, y: Float, x2: Float, y2: Float, major: Boolean, colour: Int, r: Float) {
        if (ink.marks == Marks.DOTS) { fill.color = colour; val dot = r * if (major) 0.024f else 0.010f; c.drawCircle(x + (x2 - x) * 0.4f, y + (y2 - y) * 0.4f, dot, fill); return }
        line.color = colour; line.strokeCap = Paint.Cap.BUTT
        line.strokeWidth = r * when { ink.marks == Marks.BATONS && major -> 0.040f; ink.marks == Marks.BATONS -> 0.012f; major -> 0.018f; else -> 0.009f }
        c.drawLine(x, y, x2, y2, line)
    }

    private fun needle(c: Canvas, cx: Float, cy: Float, r: Float, deg: Float) {
        DriftGaugeEffects.needleHalo = false
        DriftGaugeEffects.drawNeedle(c, cx, cy, r * 0.82f, r * 0.20f, Math.toRadians(deg.toDouble()).toFloat(), ink.needle, ink.needle, hand, density = r / 150f)
        DriftGaugeEffects.needleHalo = true
        fill.shader = null
        fill.color = ColorUtils.blendARGB(ink.rim, Color.BLACK, 0.62f); c.drawCircle(cx, cy, r * 0.075f, fill)
        fill.color = ColorUtils.blendARGB(ink.rim, Color.BLACK, 0.25f); c.drawCircle(cx, cy, r * 0.035f, fill)
    }

    private fun ray(c: Canvas, cx: Float, cy: Float, from: Float, to: Float, deg: Float, width: Float, colour: Int) {
        val a = Math.toRadians(deg.toDouble()); val x = cos(a).toFloat(); val y = sin(a).toFloat()
        line.strokeCap = Paint.Cap.BUTT; line.strokeWidth = width; line.color = colour
        c.drawLine(cx + x * from, cy + y * from, cx + x * to, cy + y * to, line)
    }

    /** A figure in its window, like a mileage counter. */
    private fun window(c: Canvas, cx: Float, cy: Float, size: Float, max: Float, txt: String, colour: Int = valueColour(ink)) {
        val s = max(p.min, size)
        text.typeface = fonts[ink.numerals.id]; text.textSize = fitted(txt, s, max)
        val half = max(text.measureText(txt) / 2f + s * 0.35f, s * 1.25f)
        box.set(cx - half, cy - s * 0.60f, cx + half, cy + s * 0.60f)
        val round = s * 0.18f
        fill.color = ColorUtils.blendARGB(ink.face, if (ColorUtils.calculateLuminance(ink.face or (0xFF shl 24)) > 0.18) Color.WHITE else Color.BLACK, 0.30f); c.drawRoundRect(box, round, round, fill)
        line.color = ColorUtils.setAlphaComponent(ink.sub, 120); line.strokeWidth = p.px * 1.2f; c.drawRoundRect(box, round, round, line)
        write(c, txt, cx, cy, size, colour, max)
    }

    private fun fitted(txt: String, size: Float, max: Float): Float { text.textSize = size; val w = text.measureText(txt); return if (w <= max) size else max(p.min, size * max / w) }

    /** [txt] centred on [x], [y]; made smaller when wider than [max], never under the smallest allowed. */
    private fun write(c: Canvas, txt: String, x: Float, y: Float, size: Float, colour: Int, max: Float = Float.MAX_VALUE) {
        text.typeface = fonts[ink.numerals.id]; text.color = colour; text.textSize = fitted(txt, max(p.min, size), max)
        c.drawText(txt, x, y - (text.descent() + text.ascent()) / 2f, text)
    }

    private fun isMajor(v: Float, s: Scale) = abs(v / s.step - (v / s.step).roundToInt()) < 0.01f
    private fun name(v: Float) = names.getOrPut(v.roundToInt()) { v.roundToInt().let { if (it < 0) "−${-it}" else "$it" } }
    private fun max(a: Float, b: Float) = if (a > b) a else b
}
