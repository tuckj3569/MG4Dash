package app.mg4dash.ui

import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import androidx.core.graphics.ColorUtils
import app.mg4dash.R
import app.mg4dash.energy.DriveEnergy
import app.mg4dash.system.Units
import app.mg4dash.ui.DriftGaugeThemes.ResolvedTheme
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt

/**
 * The gauges of the drive's energy, drawn for [SimpleGaugeView] in its colours: the last km as bars under what is used now;
 * where the trip's energy went, around the range it gives; now against the trip's average, over the last two minutes; the trip
 * in four figures. In a small square, the 7" cluster's, only what is read at a glance.
 */
internal class EnergyGauges(private val v: SimpleGaugeView) {
    private val d = v.d
    private val r = RectF()
    private val path = Path()
    private val dashes = DashPathEffect(floatArrayOf(10 * d, 8 * d), 0f)
    private val t get() = v.theme
    private val e get() = v.snapshot.energy
    /** Where the needle is, going to where it should be; not a number: there at once. */
    private var needle = Float.NaN
    private var needleAt = 0L

    /** Another gauge: its needle starts where it should be. */
    fun reset() { needle = Float.NaN }

    fun draw(c: Canvas, w: Float, h: Float) {
        val small = h < 440 * d
        when (v.kind) {
            GaugeKind.HISTORY -> history(c, w, h, small)
            GaugeKind.ENERGY -> split(c, w, h, small)
            GaugeKind.LIVE -> live(c, w, h, small)
            else -> trip(c, w, h)
        }
    }

    /** What it says, in words. */
    fun said(): String = when (v.kind) {
        GaugeKind.ENERGY -> "${number(e.rangeKm)} ${Units.distUnit(v.context)}"
        GaugeKind.TRIP -> figures().joinToString { "${it.name} ${it.value} ${it.unit}" }
        else -> "${v.cons(e.nowPer100 ?: e.tripPer100)} ${Units.consUnit(v.context)}"
    }

    private fun number(km: Float?) = km?.let { "${Units.dist(v.context, it).roundToInt()}" } ?: "—"

    /** What is used now, or the trip's average while the car stands: which one is said under it. */
    private fun now(c: Canvas, x: Float, base: Float, size: Float, small: Boolean, room: Float) {
        val now = e.nowPer100
        v.write(c, v.cons(now ?: e.tripPer100), x, base, size, if (now != null && now < 0f) t.regen else t.textHero, room, face = v.medium)
        v.write(c, v.text(if (now != null) R.string.sg_cons_instant else R.string.cluster_lbl_trip) + " · " + Units.consUnit(v.context), x, base + (if (small) 28 else 40) * d, if (small) 20f else 22f, t.textSub, room)
    }

    // ── The last km ──

    /** A bar for each km, what is over the trip's average in the red zone's colour; the trips before are fainter. */
    private fun history(c: Canvas, w: Float, h: Float, small: Boolean) {
        val base = (if (small) 56 else 100) * d
        now(c, w / 2, base, if (small) 62f else 110f, small, w * 0.9f)
        val n = if (small) DriveEnergy.KMS / 2 else DriveEnergy.KMS
        val kms = e.lastKms.takeLast(n); val average = e.tripPer100
        val left = 20 * d; val right = w - left; val top = base + (if (small) 42 else 60) * d; val bottom = h - 44 * d
        val full = maxOf(CONS_LEAST, (kms.maxOrNull() ?: 0f) * 1.05f, (average ?: 0f) * 1.4f)
        fun y(per100: Float) = bottom - (bottom - top) * (per100 / full).coerceIn(0f, 1f)
        val slot = (right - left) / n; val wide = slot * 0.7f; val round = minOf(5 * d, wide / 3)
        val faint = ColorUtils.blendARGB(t.cruise, v.page or (0xFF shl 24), 0.55f)
        for (i in 0 until n) {
            val x = left + slot * i + (slot - wide) / 2; val k = i - (n - kms.size)
            fun bar(from: Float, to: Float, colour: Int) { r.set(x, to, x + wide, from); v.fill.color = colour; c.drawRoundRect(r, round, round, v.fill) }
            val km = kms.getOrNull(k)
            if (km == null) { bar(bottom, bottom - 4 * d, t.trackOff); continue }
            val end = minOf(y(km), bottom - 4 * d); val mine = kms.size - k <= e.thisTrip
            val line = average?.let { y(it) }
            if (mine && line != null && line - end > 6 * d) { bar(bottom, line + d, t.cruise); bar(line - d, end, t.redline) }
            else bar(bottom, end, if (mine) t.cruise else faint)
        }
        val km = Units.dist(v.context, n.toFloat()).roundToInt()
        v.write(c, "$km ${Units.distUnit(v.context)}", left, h - 14 * d, 20f, t.textSub, w * 0.4f, Paint.Align.LEFT)
        if (average == null) return
        v.line.strokeWidth = 3 * d; v.line.color = t.textHero; v.line.pathEffect = dashes
        path.rewind(); path.moveTo(left, y(average)); path.lineTo(right, y(average)); c.drawPath(path, v.line); v.line.pathEffect = null
        v.write(c, "${v.text(R.string.cluster_lbl_trip)} ${v.cons(average)}", right, h - 14 * d, 20f, t.textHero, w * 0.5f, Paint.Align.RIGHT)
    }

    // ── Where it goes ──

    private fun split(c: Canvas, w: Float, h: Float, small: Boolean) {
        val thick = (if (small) 26 else 36) * d; val top = 14 * d; val under = if (small) top else 86 * d
        val radius = minOf(h - top - under, w - 2 * top) / 2 - thick / 2
        val cx = w / 2; val cy = top + thick / 2 + radius
        val names = listOf(R.string.en_drive, R.string.dock_climate, R.string.en_accessories, R.string.en_battery_heat)
        val shades = shades(t, v.page); val sum = e.parts.sum()
        r.set(cx - radius, cy - radius, cx + radius, cy + radius)
        v.line.strokeWidth = thick; v.line.color = t.trackOff; v.line.strokeCap = Paint.Cap.BUTT
        val parts = if (sum > 0.005f) e.parts.mapIndexedNotNull { i, kwh -> if (kwh > 0f) Triple(v.text(names[i]), kwh / sum, shades[i]) else null } else emptyList()
        if (parts.isEmpty()) c.drawArc(r, 0f, 360f, false, v.line)
        // From the top, a little space between them; the smallest can still be seen
        val gap = if (parts.size > 1) 2.5f else 0f; val room = 360f - parts.size * (gap + LEAST_DEG)
        var from = -90f + gap / 2
        for ((_, share, colour) in parts) { v.line.color = colour; val deg = LEAST_DEG + room * share; c.drawArc(r, from, deg, false, v.line); from += deg + gap }
        v.line.strokeCap = Paint.Cap.ROUND

        val inside = (radius - thick / 2) * 2
        v.write(c, v.text(R.string.sg_real_range), cx, cy - (if (small) 58 else 84) * d, if (small) 20f else 24f, t.textSub, inside * 0.84f)
        v.write(c, number(e.rangeKm), cx, cy + (if (small) 10 else 34) * d, if (small) 78f else 124f, t.textHero, inside * 0.86f, face = v.medium)
        v.write(c, Units.distUnit(v.context), cx, cy + (if (small) 36 else 70) * d, if (small) 20f else 24f, t.textSub, inside * 0.5f)
        if (small) {
            parts.sortedByDescending { it.second }.take(2).forEachIndexed { i, p -> share(c, p, cx, cy + (66 + 28 * i) * d) }
            return
        }
        v.snapshot.rangeKm?.let { v.write(c, "${v.text(R.string.wc_car)} ${number(it.toFloat())} ${Units.distUnit(v.context)}", cx, cy + 108 * d, 22f, t.textSub, inside * 0.7f) }
        parts.chunked(2).forEachIndexed { y, row -> row.forEachIndexed { x, p -> share(c, p, w * (if (row.size == 1) 0.5f else if (x == 0) 0.26f else 0.74f), h - (50 - 34 * y) * d) } }
    }

    /** A dot in its colour, its name and its share, around [x]. */
    private fun share(c: Canvas, part: Triple<String, Float, Int>, x: Float, y: Float) {
        val said = "${part.first} ${(part.second * 100).roundToInt()} %"
        val wide = v.wide(said, 20f, v.narrow); val dot = 7 * d; val from = x - (wide + 3 * dot) / 2
        v.fill.color = part.third; c.drawCircle(from + dot, y - 7 * d, dot, v.fill)
        v.write(c, said, from + 3 * dot, y, 20f, t.textHero, wide + d, Paint.Align.LEFT, v.narrow)
    }

    // ── Now against the average ──

    /** The needle straight up: as the trip's average; to the left less, down to nothing, to the right more, up to twice as much. */
    private fun live(c: Canvas, w: Float, h: Float, small: Boolean) {
        val thick = (if (small) 18 else 26) * d; val top = (if (small) 10 else 18) * d
        val radius = minOf(w * 0.40f, h * if (small) 0.36f else 0.40f); val cx = w / 2; val cy = top + thick / 2 + radius
        val average = e.tripPer100; val now = e.nowPer100
        r.set(cx - radius, cy - radius, cx + radius, cy + radius)
        v.line.strokeWidth = thick; v.line.color = t.trackOff; c.drawArc(r, 180f, 180f, false, v.line)
        val ratio = if (average != null && now != null) (now / average).coerceIn(0f, 2f) else null
        val at = ratio?.let(::glide)
        if (at != null && abs(at - 1f) > 0.01f) { v.line.color = if (at < 1f) t.cruise else t.redline; c.drawArc(r, if (at < 1f) 180f + 90f * at else 270f, 90f * abs(at - 1f), false, v.line) }
        v.line.strokeWidth = 4 * d; v.line.color = t.tickMajor
        c.drawLine(cx, cy - radius - thick * 0.7f, cx, cy - radius + thick * 0.7f, v.line)
        val size = if (small) 22f else 28f
        v.write(c, v.cons(average), cx, cy - radius + thick * 0.7f + size * 1.05f * d, size, t.textSub, radius)
        val hub = (if (small) 9 else 14) * d
        if (at != null) {
            c.save(); c.rotate(180f + 90f * at, cx, cy)
            path.rewind(); path.moveTo(cx, cy - hub * 0.55f); path.lineTo(cx + radius - thick * 0.7f - size * 1.4f * d, cy); path.lineTo(cx, cy + hub * 0.55f); path.close()
            v.fill.color = t.needleCore; c.drawPath(path, v.fill); c.restore()
        }
        v.fill.color = if (at != null) t.needleCore else t.trackOff; c.drawCircle(cx, cy, hub, v.fill)
        now(c, cx, cy + (if (small) 50 else 82) * d, if (small) 46f else 78f, small, w * 0.8f)

        val side = 16 * d
        var from = cy + (if (small) 88 else 134) * d
        if (!small) {
            v.write(c, v.context.getString(R.string.cc_min, e.power.size.coerceAtLeast(60) / 60), side, from + 16 * d, 20f, t.textSub, w * 0.4f, Paint.Align.LEFT)
            v.write(c, v.power(v.snapshot.powerKw).let { "${it.first} ${it.second}" }, w - side, from + 16 * d, 20f, t.textHero, w * 0.4f, Paint.Align.RIGHT)
            from += 26 * d
        }
        trace(c, side, from, w - side, h - 12 * d)
    }

    /** Towards [to], quickly but never at once. */
    private fun glide(to: Float): Float {
        val ms = SystemClock.uptimeMillis()
        needle = if (needle.isNaN()) to else to + (needle - to) * exp(-(ms - needleAt).coerceAtLeast(0L) / GLIDE_MS)
        needleAt = ms
        if (abs(needle - to) > 0.004f) v.postInvalidateOnAnimation() else needle = to
        return needle
    }

    /** The power: drawn above the line, recovered under it. */
    private fun trace(c: Canvas, left: Float, top: Float, right: Float, bottom: Float) {
        val kw = e.power
        val most = maxOf(KW_LEAST, kw.maxOf0 { it }); val least = maxOf(KW_LEAST / 2.5f, kw.maxOf0 { -it })
        val zero = top + (bottom - top) * most / (most + least); val step = (right - left) / (kw.size - 1).coerceAtLeast(1)
        fun y(p: Float) = zero - p / (most + least) * (bottom - top)
        var i = 0
        while (i < kw.size) {
            if (kw[i] == null) { i++; continue }
            val from = i; path.rewind(); path.moveTo(left + step * i, zero)
            while (i < kw.size && kw[i] != null) { path.lineTo(left + step * i, y(kw[i]!!)); i++ }
            path.lineTo(left + step * (i - 1), zero); path.close()
            if (i - from < 2) continue
            for ((up, colour) in listOf(true to t.cruise, false to t.regen)) {
                c.save(); if (up) c.clipRect(left, top - 2 * d, right, zero) else c.clipRect(left, zero, right, bottom + 2 * d)
                v.fill.color = ColorUtils.setAlphaComponent(colour, 120); c.drawPath(path, v.fill)
                v.line.strokeWidth = 3 * d; v.line.color = colour; c.drawPath(path, v.line); c.restore()
            }
        }
        v.line.strokeWidth = 2 * d; v.line.color = t.tickMinor; c.drawLine(left, zero, right, zero, v.line)
    }

    private inline fun List<Float?>.maxOf0(of: (Float) -> Float): Float { var m = 0f; for (p in this) if (p != null) m = maxOf(m, of(p)); return m }

    // ── The trip ──

    private class Figure(val name: String, val value: String, val unit: String, val colour: Int)

    private fun figures(): List<Figure> {
        val c = v.context; fun kwh(k: Float) = String.format(v.locale, "%.1f", k)
        return listOf(
            Figure(v.text(R.string.sg_used), kwh(e.usedKwh), "kWh", t.cruise),
            Figure(v.text(R.string.sg_recovered), kwh(e.recoveredKwh), "kWh", t.regen),
            Figure(v.text(R.string.tr_col_dist), String.format(v.locale, "%.1f", Units.dist(c, e.km)), Units.distUnit(c), t.textHero),
            // No price per kWh, no cost: the average is there instead
            e.cost?.let { Figure(v.text(R.string.tr_col_cost), TripText.money(it), "", t.textHero) } ?: Figure(v.text(R.string.chg_t_avg), v.cons(e.tripPer100), Units.consUnit(c), t.textHero))
    }

    private fun trip(c: Canvas, w: Float, h: Float) = figures().forEachIndexed { i, f -> v.quarter(c, i, w, h, f.name, f.value, f.unit, f.colour, most = 96f) }

    companion object {
        /** The least the bars' height (kWh/100 km) and the trace's (kW) stand for: small values stay small. */
        private const val CONS_LEAST = 30f
        private const val KW_LEAST = 50f
        private const val LEAST_DEG = 3f
        private const val GLIDE_MS = 170f
        private const val APART = 90

        internal fun apart(a: Int, b: Int) = listOf(16, 8, 0).sumOf { abs((a shr it and 255) - (b shr it and 255)) }

        /** Driving in the drive mode's colour, then climate, accessories and heating: the look's own, those that can be told from the others. */
        internal fun shades(t: ResolvedTheme, page: Int): List<Int> {
            val paper = page or (0xFF shl 24)
            val out = mutableListOf(t.cruise)
            fun mixed(c: Int, k: Float) = ColorUtils.blendARGB(c, paper, k)
            for (c in listOf(t.regen, t.textSub, t.redline, t.needleCore, t.textHero, t.boost, mixed(t.cruise, 0.5f), mixed(t.redline, 0.5f), mixed(t.textHero, 0.6f)))
                if (out.size < 4 && out.all { apart(it, c) >= APART }) out += c
            while (out.size < 4) out += mixed(t.textHero, 0.25f * out.size)
            return out
        }
    }
}
