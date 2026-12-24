package app.mg4dash.ui

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import androidx.core.graphics.ColorUtils
import app.mg4dash.ui.DriftGaugeThemes.ResolvedTheme
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * The loop of the Waves gauge, around the figures: the two waves of [WaveMotion] on one same circle at its edge, weaving through each
 * other. Nothing else is drawn there: the power is read in the figures, and seen in the height and the pace of its wave.
 *
 * A wave keeps its shape while it turns, so that it is only drawn again when its height changes.
 */
internal class WaveDial {
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)

    /** A closed wave of [crests], drawn at the height [at]. */
    private class Ring(val crests: Int) {
        val path = Path(); var r = 0f; var at = -1f
        val shape = FloatArray(POINTS) { sin(2 * PI * crests * it / POINTS).toFloat() }
    }
    private val power = Ring(CRESTS)
    private val regen = Ring(REGEN_CRESTS)

    private class Glow { var shader: Shader? = null; var colour = 0; var r = 0f }
    private val well = Glow()
    private val glows = List(3) { Glow() }

    fun radius(w: Float, h: Float) = min(w, h) * RADIUS

    /** The dark behind the figures and the light of the mode in it, both gone before the sides: no edge to hide. */
    fun background(c: Canvas, w: Float, h: Float, m: WaveMotion, t: ResolvedTheme, lit: Int) {
        val r = min(w, h) / 2f
        c.save(); c.translate(w / 2f, h / 2f)
        fill.alpha = 255; fill.shader = well.of(t.wellTop, r) { RadialGradient(0f, 0f, r, intArrayOf(t.wellTop, t.wellBottom, ColorUtils.setAlphaComponent(t.wellBottom, 0)), floatArrayOf(0f, 0.62f, 1f), Shader.TileMode.CLAMP) }
        c.drawCircle(0f, 0f, r, fill)
        val most = if (ColorUtils.calculateLuminance(t.wellTop or OPAQUE) > 0.35) 30f else 62f
        val rest = (1f - m.power.lit - m.regen.lit).coerceIn(0f, 1f)
        for ((i, glow) in glows.withIndex()) {
            val colour = when (i) { 0 -> lit; 1 -> t.regen; else -> SLATE }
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

    /** [lit]: the colour of the power's wave, red near the peak ([ResolvedTheme.powerAt]). */
    fun loop(c: Canvas, w: Float, h: Float, m: WaveMotion, t: ResolvedTheme, lit: Int) {
        val r = radius(w, h)
        c.save(); c.translate(w / 2f, h / 2f)
        if (m.regenOnTop) { power(c, r, m, lit); regen(c, r, m, t) } else { regen(c, r, m, t); power(c, r, m, lit) }
        c.restore()
    }

    private fun power(c: Canvas, r: Float, m: WaveMotion, lit: Int) = turned(c, angle(m.power.phase)) { wave(c, power.at(r, m.power.height), r, m.power, lit) }
    private fun regen(c: Canvas, r: Float, m: WaveMotion, t: ResolvedTheme) = turned(c, regenAngle(m.regen.phase)) { wave(c, regen.at(r, m.regen.height), r, m.regen, t.regen) }

    private inline fun turned(c: Canvas, by: Float, paint: () -> Unit) { c.save(); c.rotate(by); paint(); c.restore() }

    private fun wave(c: Canvas, path: Path, r: Float, wave: WaveMotion.Wave, colour: Int) {
        // The light of a calm wave breathes with its crests; a quick one is steady
        val calm = 1f - ((wave.hz - WaveMotion.CRUISE_HZ) / (WaveMotion.MAX_HZ - WaveMotion.CRUISE_HZ)).coerceIn(0f, 1f)
        val glow = wave.lit * (1f - 0.22f * calm * (0.5f - 0.5f * cos(2 * PI * wave.phase).toFloat()))
        if (glow > 0.02f) {
            line.strokeWidth = r * 0.050f; line.color = ColorUtils.setAlphaComponent(colour, (54 * glow).toInt()); c.drawPath(path, line)
        }
        line.strokeWidth = r * (0.014f + 0.008f * wave.lit)
        line.color = ColorUtils.setAlphaComponent(ColorUtils.blendARGB(colour, Color.WHITE, 0.16f * glow), (145 + 110 * wave.lit).toInt())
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

    companion object {
        /** The gauge's radius, of its side: the same on the page and on the cluster. */
        const val RADIUS = 0.476f
        /** Not as many on each: they cross all around, and never lie one on the other. */
        const val CRESTS = 8
        const val REGEN_CRESTS = 6
        /** The middle of both waves, and the most they go from it: of the gauge's radius. */
        const val BASE = 0.880f
        const val WAVE_HEIGHT = 0.095f
        /** What is free for the figures. */
        const val FREE = BASE - WAVE_HEIGHT - 0.03f
        private const val POINTS = 360
        private const val OPAQUE = 0xFF shl 24
        private const val SLATE = 0xFF64748B.toInt()
        private val COS = FloatArray(POINTS) { cos(2 * PI * it / POINTS).toFloat() }
        private val SIN = FloatArray(POINTS) { sin(2 * PI * it / POINTS).toFloat() }

        /** How far the power's wave is turned at [phase], clockwise; the regeneration's the other way. */
        fun angle(phase: Float) = phase * 360f / CRESTS
        fun regenAngle(phase: Float) = -phase * 360f / REGEN_CRESTS
    }
}
