package app.mg4dash.ui

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import androidx.core.graphics.ColorUtils
import app.mg4dash.ui.DriftGaugeMath.PowerScale
import app.mg4dash.ui.DriftGaugeThemes.ResolvedTheme
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The rings of the Waves gauge, around the figures: the marks, every 10 kW from the top, clockwise for the power and the other way for
 * the regeneration; the arc to the power of now; then the two waves of [WaveMotion] on one same circle, weaving through each other.
 *
 * A wave keeps its shape while it turns, so that it is only drawn again when its height changes.
 */
internal class WaveDial(private val cluster: Boolean) {
    /** What is left of the halo around the power: all of it by day. */
    var glow = 1f

    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val oval = RectF()

    /** A closed wave of [crests], drawn at the height [at]. */
    private class Ring(val crests: Int) {
        val path = Path(); var r = 0f; var at = -1f
        val shape = FloatArray(POINTS) { sin(2 * PI * crests * it / POINTS).toFloat() }
    }
    private val power = Ring(CRESTS)
    private val regen = Ring(REGEN_CRESTS)

    private var marksOf: PowerScale? = null
    private var marksR = 0f
    private var marks = FloatArray(0)
    private var strong = FloatArray(0)

    private class Glow { var shader: Shader? = null; var colour = 0; var r = 0f }
    private val well = Glow()
    private val glows = List(3) { Glow() }

    fun radius(w: Float, h: Float) = min(w, h) * if (cluster) 0.482f else 0.462f

    /** The dark behind the figures and the light of the mode in it, both gone before the sides: no edge to hide. */
    fun background(c: Canvas, w: Float, h: Float, m: WaveMotion, t: ResolvedTheme) {
        val r = min(w, h) / 2f
        c.save(); c.translate(w / 2f, h / 2f)
        fill.alpha = 255; fill.shader = well.of(t.wellTop, r) { RadialGradient(0f, 0f, r, intArrayOf(t.wellTop, t.wellBottom, ColorUtils.setAlphaComponent(t.wellBottom, 0)), floatArrayOf(0f, 0.62f, 1f), Shader.TileMode.CLAMP) }
        c.drawCircle(0f, 0f, r, fill)
        val most = if (ColorUtils.calculateLuminance(t.wellTop or OPAQUE) > 0.35) 30f else 62f
        val rest = (1f - m.power.lit - m.regen.lit).coerceIn(0f, 1f)
        for ((i, glow) in glows.withIndex()) {
            val colour = when (i) { 0 -> t.cruise; 1 -> t.regen; else -> SLATE }
            val much = when (i) { 0 -> m.power.lit * (0.7f + 0.3f * m.power.height); 1 -> m.regen.lit * (0.7f + 0.3f * m.regen.height); else -> rest * 0.8f }
            if (much < 0.01f) continue
            fill.shader = glow.of(colour, r) { RadialGradient(0f, 0f, r, intArrayOf(colour, ColorUtils.setAlphaComponent(colour, 105), ColorUtils.setAlphaComponent(colour, 0)), floatArrayOf(0f, 0.45f, 0.95f), Shader.TileMode.CLAMP) }
            fill.alpha = (most * much).toInt()
            c.drawCircle(0f, 0f, r, fill)
        }
        fill.shader = null; fill.alpha = 255
        c.restore()
    }

    private inline fun Glow.of(colour: Int, r: Float, make: () -> Shader): Shader {
        if (shader == null || this.colour != colour || this.r != r) { shader = make(); this.colour = colour; this.r = r }
        return shader!!
    }

    /** [kw] is below zero for the regeneration. */
    fun rings(c: Canvas, w: Float, h: Float, kw: Float, m: WaveMotion, t: ResolvedTheme, scale: PowerScale) {
        val r = radius(w, h); val each = degrees(scale)
        c.save(); c.translate(w / 2f, h / 2f)
        marks(r, scale)
        line.strokeWidth = r * 0.009f; line.color = t.tickMinor; c.drawLines(marks, line)
        // Those the arc has gone past
        val past = min((abs(kw) / STEP_KW).toInt() + 1, marks.size / 4)
        if (abs(kw) > SEEN_KW) {
            line.color = ColorUtils.setAlphaComponent(if (kw < 0f) t.regen else t.cruise, 200)
            if (kw >= 0f) c.drawLines(marks, 0, past * 4, line) else { c.drawLines(marks, 0, 4, line); if (past > 1) c.drawLines(marks, marks.size - (past - 1) * 4, (past - 1) * 4, line) }
        }
        line.strokeWidth = r * 0.014f; line.color = t.tickMajor; c.drawLines(strong, line)

        val a = r * ARC; oval.set(-a, -a, a, a)
        line.strokeWidth = r * 0.026f; line.color = ColorUtils.setAlphaComponent(t.trackOff, 150); c.drawCircle(0f, 0f, a, line)
        if (abs(kw) > SEEN_KW) DriftGaugeEffects.drawBloomArc(c, oval, -90f, (kw * each).coerceIn(-360f, 360f), r * 0.030f, if (kw < 0f) t.regen else t.cruise, bloomStrength = 1.5f * glow, strokeCap = Paint.Cap.ROUND)

        if (m.regenOnTop) { power(c, r, m, t); regen(c, r, m, t) } else { regen(c, r, m, t); power(c, r, m, t) }
        c.restore()
    }

    private fun power(c: Canvas, r: Float, m: WaveMotion, t: ResolvedTheme) = turned(c, angle(m.power.phase)) { wave(c, power.at(r, m.power.height), r, m.power, t.cruise) }
    private fun regen(c: Canvas, r: Float, m: WaveMotion, t: ResolvedTheme) = turned(c, regenAngle(m.regen.phase)) { wave(c, regen.at(r, m.regen.height), r, m.regen, t.regen) }

    private inline fun turned(c: Canvas, by: Float, paint: () -> Unit) { c.save(); c.rotate(by); paint(); c.restore() }

    private fun wave(c: Canvas, path: Path, r: Float, wave: WaveMotion.Wave, colour: Int) {
        // The light of a calm wave breathes with its crests; a quick one is steady
        val calm = 1f - ((wave.hz - WaveMotion.CRUISE_HZ) / (WaveMotion.MAX_HZ - WaveMotion.CRUISE_HZ)).coerceIn(0f, 1f)
        val glow = wave.lit * (1f - 0.22f * calm * (0.5f - 0.5f * cos(2 * PI * wave.phase).toFloat()))
        if (glow > 0.02f) {
            line.strokeWidth = r * 0.040f; line.color = ColorUtils.setAlphaComponent(colour, (54 * glow).toInt()); c.drawPath(path, line)
        }
        line.strokeWidth = r * (0.010f + 0.006f * wave.lit)
        line.color = ColorUtils.setAlphaComponent(ColorUtils.blendARGB(colour, Color.WHITE, 0.16f * glow), (80 + 175 * wave.lit).toInt())
        c.drawPath(path, line)
    }

    private fun Ring.at(r: Float, height: Float): Path {
        if (this.r != r || abs(at - height) * r * WAVE_HEIGHT > 0.2f) {
            this.r = r; at = height
            path.rewind()
            for (i in 0 until POINTS) {
                val out = r * (BASE + WAVE_HEIGHT * height * shape[i])
                if (i == 0) path.moveTo(out * COS[i], out * SIN[i]) else path.lineTo(out * COS[i], out * SIN[i])
            }
            path.close()
        }
        return path
    }

    private fun marks(r: Float, scale: PowerScale) {
        if (marksOf == scale && marksR == r) return
        marksOf = scale; marksR = r
        val all = ((scale.maxDrawKw + scale.maxRegenKw) / STEP_KW).roundToInt(); val each = degrees(scale)
        fun at(kw: Float, from: Float) = Math.toRadians((kw * each - 90f).toDouble()).let { floatArrayOf(r * from * cos(it).toFloat(), r * from * sin(it).toFloat(), r * cos(it).toFloat(), r * sin(it).toFloat()) }
        marks = FloatArray(all * 4).also { m -> for (i in 0 until all) at(i * STEP_KW, 0.965f).copyInto(m, i * 4) }
        // Zero alone stands out
        strong = at(0f, 0.94f)
    }

    companion object {
        /** Not as many on each: they cross all around, and never lie one on the other. */
        const val CRESTS = 8
        const val REGEN_CRESTS = 6
        /** The middle of both waves, the most they go from it, and the arc: of the gauge's radius. */
        const val BASE = 0.715f
        const val WAVE_HEIGHT = 0.075f
        const val ARC = 0.885f
        /** What is free for the figures. */
        const val FREE = BASE - WAVE_HEIGHT - 0.03f
        private const val STEP_KW = 10f
        private const val SEEN_KW = 0.3f
        private const val POINTS = 360
        private const val OPAQUE = 0xFF shl 24
        private const val SLATE = 0xFF64748B.toInt()
        private val COS = FloatArray(POINTS) { cos(2 * PI * it / POINTS).toFloat() }
        private val SIN = FloatArray(POINTS) { sin(2 * PI * it / POINTS).toFloat() }

        /** The whole turn is the car's scale: the highest power and the strongest regeneration meet, whatever they are. */
        fun degrees(scale: PowerScale) = 360f / (scale.maxDrawKw + scale.maxRegenKw).coerceAtLeast(1f)

        /** How far the power's wave is turned at [phase], clockwise; the regeneration's the other way. */
        fun angle(phase: Float) = phase * 360f / CRESTS
        fun regenAngle(phase: Float) = -phase * 360f / REGEN_CRESTS
    }
}
