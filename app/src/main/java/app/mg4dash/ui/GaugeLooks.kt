package app.mg4dash.ui

import android.graphics.Color
import androidx.core.graphics.ColorUtils
import app.mg4dash.R
import app.mg4dash.cluster.ClusterGaugeKind
import app.mg4dash.ui.DriftGaugeThemes.ModeLayout
import app.mg4dash.ui.DriftGaugeThemes.ResolvedTheme
import kotlin.math.abs

/** One thing of a gauge's look. [key] is what is saved: never renamed. */
enum class GaugePart(val key: String, val colour: Boolean = true) {
    /** A theme ([ColourTheme]), of all the gauges or of one. */
    THEME("set", colour = false),
    /** The small graph under one gauge ([Strip]). */
    STRIP("strip", colour = false),
    /** 1: the drive's highest power is pinned under one gauge. */
    PEAK("peak", colour = false),

    // What a theme gives: the needle, the red zone and the regeneration, the lit power and its glow, a colour for each drive mode, then what goes with them
    NEEDLE_COLOUR("ndl"), REDLINE("red"), REGEN("regen"),
    ECO("m2"), NORMAL("m3"), SPORT("m4"), SNOW("m6"), CUSTOM("m7"),
    NUMBERS("num"), BACKGROUND("back");

    companion object {
        val MODES = listOf(ECO, NORMAL, SPORT, SNOW, CUSTOM)
        val COLOURS = entries.filter { it.colour }

        /** The lit power's in the drive mode [mode]; not known yet: Normal's. */
        fun ofMode(mode: Int?): GaugePart = when (mode) {
            DriftGaugeThemes.MODE_ECO -> ECO; DriftGaugeThemes.MODE_SPORT -> SPORT; DriftGaugeThemes.MODE_SNOW -> SNOW; DriftGaugeThemes.MODE_CUSTOM -> CUSTOM
            else -> NORMAL
        }
    }
}

private fun colours(numbers: Long, needle: Long, back: Long, red: Long, regen: Long) = mapOf(
    GaugePart.NUMBERS to numbers.toInt(), GaugePart.NEEDLE_COLOUR to needle.toInt(), GaugePart.BACKGROUND to back.toInt(), GaugePart.REDLINE to red.toInt(),
    GaugePart.REGEN to regen.toInt())

private fun modes(eco: Long, normal: Long, sport: Long, snow: Long, custom: Long) = mapOf(GaugePart.ECO to eco.toInt(), GaugePart.NORMAL to normal.toInt(),
    GaugePart.SPORT to sport.toInt(), GaugePart.SNOW to snow.toInt(), GaugePart.CUSTOM to custom.toInt())

/** What a gauge is about: they are chosen in these groups. */
enum class GaugeGroup(val nameRes: Int) { POWER(R.string.wc_power), ENERGY(R.string.wc_energy) }

/**
 * The gauges to choose from, by [group]: the order of the settings, and of a swipe. [id] is saved: never renamed, and one that is no
 * longer there is left aside.
 */
enum class Gauge(val id: String, val nameRes: Int, val layout: ModeLayout, val kind: GaugeKind, /** Its small graph until the driver chooses. */ val strip: Strip = Strip.OFF) {
    ARC("arc", R.string.sg_t_arc, ModeLayout.NORMAL_ARC, GaugeKind.DIAL),
    WAVES("waves", R.string.sg_t_waves, ModeLayout.WAVES, GaugeKind.DIAL),
    LIVE("live", R.string.sg_t_live, ModeLayout.NORMAL_ARC, GaugeKind.LIVE, Strip.POWER),
    ORB("orb", R.string.sg_t_orb, ModeLayout.NORMAL_ARC, GaugeKind.ORB, Strip.POWER),
    DRIFT("drift", R.string.sg_t_drift, ModeLayout.CUSTOM_DRIFT, GaugeKind.DIAL),
    CONSUMPTION("consumption", R.string.wc_consumption, ModeLayout.NORMAL_ARC, GaugeKind.CONSUMPTION),
    HISTORY("history", R.string.chg_history, ModeLayout.NORMAL_ARC, GaugeKind.HISTORY),
    BATTERY("battery", R.string.vh_battery, ModeLayout.NORMAL_ARC, GaugeKind.BATTERY);

    val dial: Boolean get() = kind == GaugeKind.DIAL
    val group: GaugeGroup get() = when (kind) { GaugeKind.CONSUMPTION, GaugeKind.HISTORY, GaugeKind.BATTERY -> GaugeGroup.ENERGY; else -> GaugeGroup.POWER }

    /** The small graphs it can have: its own large one is not among them. */
    val strips: List<Strip> get() = Strip.entries.filter { this != HISTORY || it != Strip.CONSUMPTION }

    /** The same one, drawn for the 7" cluster. */
    val onCluster: ClusterGaugeKind get() = ClusterGaugeKind.entries.firstOrNull { it.simple == kind } ?: ClusterGaugeKind.DRIFT_POWER

    companion object {
        val DIALS = entries.filter { it.dial }
        fun of(id: String?): Gauge? = entries.firstOrNull { it.id == id }
    }
}

/**
 * The gauges' colour themes: the lit power in each drive mode, the accents and what goes with them. The app's own colour is not one
 * of them. The first leaves each gauge its own. [id] is saved: never changed.
 */
enum class ColourTheme(val id: Int, val nameRes: Int, val parts: Map<GaugePart, Int>) {
    ORIGINAL(0, R.string.sg_preset, modes(0xFF24E08A, 0xFF339DFF, 0xFFFF3B30, 0xFFA3EBFF, 0xFFFF4FA8)),
    CRIMSON(7, R.string.sg_c_crimson, colours(0xFFD3DAE4, 0xFFFF2A44, 0xFF101216, 0xFFFF2A44, 0xFF62C9B0) +
        modes(0xFF62C9B0, 0xFFFF6B6B, 0xFFFF2A44, 0xFFD3DAE4, 0xFFFF8A3D)),
    AMBER(6, R.string.sg_c_amber, colours(0xFFFFD79A, 0xFFFF6A2B, 0xFF1A0F05, 0xFFFF4632, 0xFFB8D66B) +
        modes(0xFFB8D66B, 0xFFFFB02E, 0xFFFF5A2B, 0xFFFFE9C2, 0xFFFF8FA0)),
    EMERALD(3, R.string.sg_c_emerald, colours(0xFFEFFFF7, 0xFFFFC04A, 0xFF062018, 0xFFFF7A2E, 0xFF4FE3C6) +
        modes(0xFF9BE84F, 0xFF2EE6A0, 0xFFFFC04A, 0xFFB5F5EC, 0xFF5CC8FF)),
    VIOLET(4, R.string.sg_c_violet, colours(0xFFFFF0FB, 0xFF5CF0FF, 0xFF1D0A38, 0xFFFF3D74, 0xFF3BEFD6) +
        modes(0xFF3BEFD6, 0xFFB388FF, 0xFFFF3D74, 0xFFC9D6FF, 0xFFFF7BE5));

    companion object { fun of(id: Int?): ColourTheme = entries.firstOrNull { it.id == id } ?: ORIGINAL }
}

/**
 * What the driver chose of the gauges' look: a theme for all of them, and one for a gauge alone ([own]), which
 * wins over it. A part in neither is as the gauge was drawn.
 */
data class GaugeLook(val values: Map<GaugePart, Int> = emptyMap(), val own: Map<Gauge, Map<GaugePart, Int>> = emptyMap()) {
    operator fun get(part: GaugePart): Int? = values[part]
    /** [part] of all the gauges set to [value], or the theme's again when null. */
    fun with(part: GaugePart, value: Int?): GaugeLook = copy(values = if (value == null) values - part else values + (part to value))
    /** Another theme for all; what one gauge has of its own stays with it. */
    fun with(theme: ColourTheme): GaugeLook = with(GaugePart.THEME, theme.id)
    /** Another theme for [gauge] alone; null: the same as the others again. */
    fun with(gauge: Gauge, theme: ColourTheme?): GaugeLook = with(gauge, GaugePart.THEME, theme?.id)

    fun of(gauge: Gauge, part: GaugePart): Int? = own[gauge]?.get(part)
    /** [part] of [gauge] alone set to [value], or the same as the others' again when null. */
    fun with(gauge: Gauge, part: GaugePart, value: Int?): GaugeLook {
        val its = own[gauge].orEmpty().let { if (value == null) it - part else it + (part to value) }
        return copy(own = if (its.isEmpty()) own - gauge else own + (gauge to its))
    }

    val theme: ColourTheme get() = ColourTheme.of(values[GaugePart.THEME])
    /** The theme of [gauge]: its own, or that of all. */
    fun themeOf(gauge: Gauge): ColourTheme = of(gauge, GaugePart.THEME)?.let(ColourTheme::of) ?: theme

    /** The small graph under [gauge]. */
    fun stripOf(gauge: Gauge): Strip = Strip.of(of(gauge, GaugePart.STRIP)) ?: gauge.strip
    fun with(gauge: Gauge, strip: Strip): GaugeLook = with(gauge, GaugePart.STRIP, strip.id.takeIf { strip != gauge.strip })

    /** Whether the drive's highest power is pinned under [gauge]. */
    fun peakOf(gauge: Gauge): Boolean = of(gauge, GaugePart.PEAK) == 1
    fun withPeak(gauge: Gauge, on: Boolean): GaugeLook = with(gauge, GaugePart.PEAK, 1.takeIf { on })

    /** Saved as "set=7;arc.set=4;arc.strip=1". */
    fun encode(): String {
        fun Map<GaugePart, Int>.said(of: String) = GaugePart.entries.mapNotNull { p -> this[p]?.let { "$of${p.key}=$it" } }
        return (values.said("") + Gauge.entries.flatMap { g -> own[g].orEmpty().said("${g.id}.") }).joinToString(";")
    }

    /**
     * [gauge] in this look, in full. The drive mode [mode] gives one colour only: the lit power's and its glow's; for the waves,
     * which are told apart by their colours.
     * Whatever was picked, what is written stays readable.
     */
    fun theme(gauge: Gauge, mode: Int?): ResolvedTheme {
        val all = themeOf(gauge).parts + values + own[gauge].orEmpty()
        fun colour(p: GaugePart) = all[p]?.let { it or OPAQUE }
        var t = DriftGaugeThemes.design(gauge.layout)
        // The background first, always dark, like the drawn dials are made for: everything on it is then kept readable
        colour(GaugePart.BACKGROUND)?.let { picked ->
            val back = dark(picked)
            t = t.copy(wellTop = back, wellBottom = ColorUtils.blendARGB(back, Color.BLACK, 0.60f),
                trackOff = ColorUtils.blendARGB(back, Color.WHITE, 0.13f), chipBg = ColorUtils.blendARGB(back, Color.WHITE, 0.04f))
        }
        val back = t.wellTop
        val ink = colour(GaugePart.NUMBERS); val hand = colour(GaugePart.NEEDLE_COLOUR)
        ink?.let { val on = turned(it, back); t = t.copy(textHero = on, textSub = ColorUtils.blendARGB(on, back, 0.22f), tickMajor = on, tickMinor = ColorUtils.setAlphaComponent(on, 0x73)) }
        hand?.let { t = t.copy(needleCore = turned(it, back)) }
        t = t.copy(redline = colour(GaugePart.REDLINE) ?: t.redline, regen = colour(GaugePart.REGEN) ?: t.regen)

        val its = GaugePart.ofMode(mode)
        // The regeneration's wave is always there beside the power's: a mode with the same colour leaves it another one
        val seen = if (gauge != Gauge.WAVES) its else listOf(its, GaugePart.NORMAL, GaugePart.SPORT).firstOrNull { p -> colour(p)?.let { apart(it, t.regen) > WAVES_APART } == true } ?: its
        val lit = colour(seen) ?: Color.WHITE
        t = t.copy(accent = lit, cruise = lit, boost = ColorUtils.blendARGB(lit, Color.WHITE, 0.30f), needleGlow = lit, wellAmbient = ColorUtils.setAlphaComponent(lit, 60))

        return t.copy(
            strip = stripOf(gauge), peak = peakOf(gauge),
            textHero = readable(t.textHero, back, 4.5), textSub = readable(t.textSub, back, 4.5), chipText = readable(t.chipText, back, 4.5),
            accent = readable(t.accent, back, 3.1), cruise = readable(t.cruise, back, 3.1), boost = readable(t.boost, back, 3.1), needleCore = readable(t.needleCore, back, 3.1),
            redline = readable(t.redline, back, 3.1), regen = readable(t.regen, back, 3.1), hv = readable(t.hv, back, 3.1), tickMajor = readable(t.tickMajor, back, 3.1),
        )
    }

    /** The colour of [p] as [gauge] shows it. */
    fun colourOf(p: GaugePart, gauge: Gauge): Int = OPAQUE or (themeOf(gauge).parts + values + own[gauge].orEmpty()).getOrElse(p) {
        val t = theme(gauge, null)
        when (p) {
            GaugePart.NEEDLE_COLOUR -> t.needleCore
            GaugePart.REDLINE -> t.redline; else -> t.regen
        }
    }

    companion object {
        private const val OPAQUE = 0xFF shl 24
        /** The brightest a background gets (HSV value). */
        private const val BACK_MAX = 0.30f

        /** Only what can be chosen: anything else, of another version, is left aside. */
        fun decode(saved: String?): GaugeLook {
            var look = GaugeLook()
            saved?.split(';')?.forEach { item ->
                val name = item.substringBefore('='); val value = item.substringAfter('=', "").toIntOrNull() ?: return@forEach
                val gauge = if ('.' in name) Gauge.of(name.substringBefore('.')) ?: return@forEach else null
                when (name.substringAfter('.')) {
                    GaugePart.THEME.key -> ColourTheme.entries.firstOrNull { it.id == value }?.let { look = if (gauge == null) look.with(it) else look.with(gauge, it) }
                    GaugePart.PEAK.key -> if (gauge != null && value == 1) look = look.withPeak(gauge, true)
                    GaugePart.STRIP.key -> if (gauge != null) Strip.of(value)?.takeIf { it in gauge.strips }?.let { look = look.with(gauge, it) }
                }
            }
            return look
        }

        /** How far apart the colours of the two waves are at least, of 765. */
        private const val WAVES_APART = 90
        private fun apart(a: Int, b: Int) = listOf(16, 8, 0).sumOf { abs((a shr it and 255) - (b shr it and 255)) }

        fun dark(colour: Int): Int {
            val hsv = FloatArray(3); Color.colorToHSV(colour, hsv)
            hsv[2] = hsv[2].coerceAtMost(BACK_MAX)
            return Color.HSVToColor(hsv)
        }

        /** Light on a dark back and dark on a light one: a black or white ink turns into the other, a real colour stays. */
        private fun turned(c: Int, back: Int): Int {
            val light = ColorUtils.calculateLuminance(c); val under = ColorUtils.calculateLuminance(back)
            return if (under > 0.35 && light > 0.35) ColorUtils.blendARGB(c, Color.BLACK, 0.86f) else if (under < 0.18 && light < 0.03) ColorUtils.blendARGB(c, Color.WHITE, 0.86f) else c
        }

        private fun readable(colour: Int, back: Int, contrast: Double): Int {
            var c = colour or OPAQUE
            var step = 0
            while (step++ < 12 && ColorUtils.calculateContrast(c, back or OPAQUE) < contrast) c = ColorUtils.blendARGB(c, Color.WHITE, 0.18f)
            return c
        }
    }
}
