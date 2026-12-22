package app.mg4dash.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.View
import app.mg4dash.R
import app.mg4dash.cluster.ClusterSnapshot
import app.mg4dash.cluster.ClusterTyre
import app.mg4dash.cluster.ClusterTyreAlert
import app.mg4dash.system.Units
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** What a Gauge tab shows: the big power dial, or a simple gauge with one value. [id] is saved: never changed. */
enum class GaugeKind(val id: Int, val labelRes: Int, val titleRes: Int) {
    DIAL(0, R.string.sg_kind_dial, R.string.sg_title),
    POWER(1, R.string.sg_kind_power, R.string.wc_power),
    CONSUMPTION(2, R.string.sg_kind_cons, R.string.wc_consumption),
    BATTERY(3, R.string.sg_kind_battery, R.string.vh_battery),
    TYRES(4, R.string.sg_kind_tyres, R.string.cluster_gauge_tyres);

    companion object { fun of(id: Int): GaugeKind = entries.firstOrNull { it.id == id } ?: DIAL }
}

/**
 * The simple gauges of the Vehicle page: one arc, one big value and two facts under it, or the four tyres. In the colours of
 * the gauges' look ([GaugeLook]); nothing written under 20 sp, and only the value moves.
 */
class SimpleGaugeView(context: Context) : View(context) {
    /** The page it is drawn on, and the look as given, before it was made for that page. */
    private val page = Themes.color(context, R.color.bg_bottom)
    private var asked: DriftGaugeThemes.ResolvedTheme? = null
    private val edges = EdgeFade()
    var kind = GaugeKind.POWER; set(v) { if (field != v) { field = v; describe(); invalidate() } }
    var theme = DriftGaugeThemes.onPage(DriftGaugeThemes.resolve(null), page); set(v) { if (asked != v) { asked = v; field = DriftGaugeThemes.onPage(v, page); back = null; invalidate() } }
    var snapshot = ClusterSnapshot(); set(v) { if (field != v) { field = v; describe(); invalidate() } }
    /** The most power of this car, for the arc. */
    var maxKw = 150f; set(v) { field = v.coerceAtLeast(50f); invalidate() }

    private val d = resources.displayMetrics.density
    private val sp = resources.displayMetrics.scaledDensity
    private val locale: Locale get() = resources.configuration.locales[0]
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val words = Paint(Paint.ANTI_ALIAS_FLAG).apply { fontFeatureSettings = "tnum" }
    private val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val regular = Typeface.create("sans-serif", Typeface.NORMAL)
    private val r = RectF()
    private var back: LinearGradient? = null

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES; describe() }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { back = null }

    /** The value, its unit, where the arc goes from and to (0 to 1), its colour, the two facts under it. */
    private class Shown(val value: String, val unit: String, val from: Float, val to: Float, val colour: Int, val facts: List<Pair<String, String>>)

    private fun text(res: Int) = context.getString(res)
    private fun power(kw: Float?): Pair<String, String> = when {
        kw == null -> "—" to text(R.string.sg_unit_kw)
        snapshot.powerUnit == DriftGaugeMath.PowerUnit.HP -> minus(kw) + DriftGaugeMath.hp(abs(kw)) to text(R.string.sg_unit_hp)
        else -> minus(kw) + DriftGaugeMath.formatKw(abs(kw), locale) to text(R.string.sg_unit_kw)
    }
    /** The regeneration, as a negative power. */
    private fun minus(kw: Float) = if (kw < -0.05f) "−" else ""
    private fun cons(per100: Float?) = DriftGaugeMath.formatConsNumber(per100, snapshot.miles, locale)
    private fun percent() = snapshot.socPercent?.let { "${it.roundToInt()} %" } ?: "—"

    private fun shown(): Shown {
        val s = snapshot; val kw = s.powerKw
        return when (kind) {
            GaugeKind.CONSUMPTION -> {
                val c = s.consPer100
                val to = c?.let { (it / CONS_FULL).coerceIn(0f, 1f) } ?: 0f
                Shown(cons(c), Units.consUnit(context), 0f, to, when { c == null || c < 20f -> theme.cruise; c < 28f -> theme.boost; else -> theme.redline },
                    listOf(text(R.string.cluster_lbl_trip) to cons(s.tripAvgPer100), text(R.string.wc_power) to power(kw).let { "${it.first} ${it.second}" }))
            }
            GaugeKind.BATTERY -> {
                val soc = s.socPercent
                Shown(soc?.roundToInt()?.toString() ?: "—", "%", 0f, ((soc ?: 0f) / 100f).coerceIn(0f, 1f), when { soc == null || soc > 20f -> theme.regen; soc > 10f -> theme.boost; else -> theme.redline },
                    listOf(text(R.string.cluster_lbl_range) to (s.rangeKm?.let { "${Units.dist(context, it.toFloat()).roundToInt()} ${Units.distUnit(context)}" } ?: "—"),
                        "12 V" to (s.battery12V?.let { String.format(locale, "%.1f V", it) } ?: "—")))
            }
            else -> {
                val (v, u) = power(kw)
                val to = when { kw == null -> ZERO; kw < 0f -> ZERO * (1f - (abs(kw) / REGEN_FULL).coerceAtMost(1f)); else -> ZERO + (1f - ZERO) * (kw / maxKw).coerceAtMost(1f) }
                Shown(v, u, ZERO, to, when { kw == null || kw < 0f -> theme.regen; kw > maxKw * 0.8f -> theme.redline; kw > maxKw * 0.45f -> theme.boost; else -> theme.cruise },
                    listOf(text(R.string.wc_consumption) to cons(s.consPer100), text(R.string.vh_battery) to percent()))
            }
        }
    }

    /** Written at [size] sp, smaller when it does not fit in [room] px, never under 20 sp. */
    private fun write(c: Canvas, t: String, x: Float, y: Float, size: Float, colour: Int, room: Float, align: Paint.Align = Paint.Align.CENTER, face: Typeface = regular) {
        words.typeface = face; words.color = colour; words.textAlign = align; words.textSize = size * sp
        while (words.textSize > MIN_SP * sp && words.measureText(t) > room) words.textSize = (words.textSize - sp).coerceAtLeast(MIN_SP * sp)
        var shownText = t
        while (shownText.length > 2 && words.measureText(shownText) > room) shownText = shownText.dropLast(2).trimEnd() + "…"
        c.drawText(shownText, x, y, words)
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat(); if (w < 40 * d || h < 40 * d) return
        edges.draw(c, w, h) {
            fill.shader = back ?: LinearGradient(0f, 0f, 0f, h, theme.wellTop, theme.wellBottom, Shader.TileMode.CLAMP).also { back = it }
            c.drawRect(0f, 0f, w, h, fill); fill.shader = null
        }
        if (kind == GaugeKind.TYRES) tyres(c, w, h) else arc(c, w, h, shown())
    }

    private fun arc(c: Canvas, w: Float, h: Float, s: Shown) {
        val top = 22 * d; val facts = 74 * d
        // The arc opens at the bottom: it is 1.5 radius high
        val thick = 20 * d
        val radius = minOf((h - top - facts - thick) / 1.5f, w * 0.42f).coerceAtLeast(40 * d)
        val cx = w / 2; val cy = top + thick / 2 + radius
        r.set(cx - radius, cy - radius, cx + radius, cy + radius)
        line.strokeWidth = thick; line.color = theme.trackOff
        c.drawArc(r, START, SWEEP, false, line)
        val a = minOf(s.from, s.to); val b = maxOf(s.from, s.to)
        if (b - a > 0.004f) { line.color = s.colour; c.drawArc(r, START + SWEEP * a, SWEEP * (b - a), false, line) }
        if (s.from > 0f) {   // where the power turns into regeneration
            c.save(); c.rotate(START + SWEEP * s.from, cx, cy)
            line.strokeWidth = 4 * d; line.color = theme.tickMajor
            c.drawLine(cx + radius - thick * 0.75f, cy, cx + radius + thick * 0.75f, cy, line); c.restore()
        }
        val size = (radius * 0.72f / sp).coerceIn(34f, 110f)
        val room = (radius - thick) * 1.75f
        write(c, s.value, cx, cy + size * sp * 0.22f, size, theme.textHero, room, face = medium)
        write(c, s.unit, cx, cy + size * sp * 0.22f + 42 * d, 22f, theme.textSub, room)
        s.facts.forEachIndexed { i, (name, value) ->
            val x = w * if (i == 0) 0.25f else 0.75f
            write(c, name, x, h - 48 * d, 20f, theme.textSub, w * 0.44f)
            write(c, value, x, h - 18 * d, 26f, theme.textHero, w * 0.44f, face = medium)
        }
    }

    private fun tyres(c: Canvas, w: Float, h: Float) {
        val names = listOf(R.string.vh_tire_fl, R.string.vh_tire_fr, R.string.vh_tire_rl, R.string.vh_tire_rr)
        val top = 14 * d; val gap = 10 * d; val side = 14 * d
        val cw = (w - 2 * side - gap) / 2; val ch = (h - top - side - gap) / 2
        val unit = Units.pressureText(context, 250).substringAfter(' ')
        names.forEachIndexed { i, name ->
            val t: ClusterTyre? = snapshot.tyres.getOrNull(i)
            val left = side + (i % 2) * (cw + gap); val y = top + (i / 2) * (ch + gap)
            val alert = t != null && t.status != ClusterTyreAlert.NORMAL
            r.set(left, y, left + cw, y + ch)
            if (alert) { line.strokeWidth = 3 * d; line.color = theme.redline; c.drawRoundRect(r, 14 * d, 14 * d, line) }
            val cx = r.centerX(); val room = cw - 20 * d
            val size = ((ch - 74 * d) / sp).coerceIn(26f, 72f)
            // The three lines in the middle of their quarter
            val first = y + ((ch - (74 * d + size * sp * 0.82f)) / 2).coerceAtLeast(0f)
            write(c, text(name), cx, first + 28 * d, 20f, theme.textSub, room)
            val base = first + 36 * d + size * sp * 0.82f
            write(c, t?.pressureText ?: "—", cx, base, size, if (alert) theme.redline else theme.textHero, room, face = medium)
            val under = listOfNotNull(unit, t?.tempC?.let { "$it °C" }).joinToString("  ·  ")
            if (base + 28 * d < y + ch) write(c, under, cx, minOf(base + 32 * d, y + ch - 8 * d), 20f, theme.textSub, room)
        }
    }

    private fun describe() {
        contentDescription = if (kind == GaugeKind.TYRES) "${text(kind.titleRes)}: ${snapshot.tyres.joinToString { it.pressureText ?: "—" }}"
            else shown().let { "${text(kind.titleRes)}: ${it.value} ${it.unit}" }
    }

    private companion object {
        const val MIN_SP = 20f
        const val START = 150f
        const val SWEEP = 240f
        /** The share of the power's arc kept for the regeneration, and what fills it. */
        const val ZERO = 0.27f
        const val REGEN_FULL = 60f
        /** kWh/100 km. */
        const val CONS_FULL = 40f
    }
}
