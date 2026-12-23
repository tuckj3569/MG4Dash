package app.mg4dash.ui

import android.graphics.Color
import androidx.core.graphics.ColorUtils
import app.mg4dash.R
import app.mg4dash.cluster.ClusterGaugeKind
import app.mg4dash.ui.DriftGaugeThemes.Bezel
import app.mg4dash.ui.DriftGaugeThemes.DialFace
import app.mg4dash.ui.DriftGaugeThemes.Marks
import app.mg4dash.ui.DriftGaugeThemes.ModeLayout
import app.mg4dash.ui.DriftGaugeThemes.NeedleStyle
import app.mg4dash.ui.DriftGaugeThemes.Numerals
import app.mg4dash.ui.DriftGaugeThemes.ResolvedTheme

/** One thing of a gauge's look. [key] is what is saved: never renamed. */
enum class GaugePart(val key: String, val colour: Boolean = true) {
    /** A theme ([ColourTheme]), of all the gauges or of one. */
    THEME("set", colour = false),

    // What a theme gives: the needle, the red zone and the regeneration, the lit power and its glow, a colour for each drive mode, then what goes with them
    NEEDLE_COLOUR("ndl"), REDLINE("red"), REGEN("regen"),
    ECO("m2"), NORMAL("m3"), SPORT("m4"), SNOW("m6"), CUSTOM("m7"),
    NUMBERS("num"), BACKGROUND("back"),
    /** The classic dials' own, light if wanted. */
    FACE("face"), RIM("rim"),

    // How a gauge is drawn, its own
    NEEDLE("needle", colour = false), NUMERALS("numf", colour = false), MARKS("marks", colour = false), BEZEL("bezel", colour = false);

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

private fun colours(numbers: Long, needle: Long, back: Long, red: Long, regen: Long, face: Long, rim: Long) = mapOf(
    GaugePart.NUMBERS to numbers.toInt(), GaugePart.NEEDLE_COLOUR to needle.toInt(), GaugePart.BACKGROUND to back.toInt(), GaugePart.REDLINE to red.toInt(),
    GaugePart.REGEN to regen.toInt(), GaugePart.FACE to face.toInt(), GaugePart.RIM to rim.toInt())

private fun modes(eco: Long, normal: Long, sport: Long, snow: Long, custom: Long) = mapOf(GaugePart.ECO to eco.toInt(), GaugePart.NORMAL to normal.toInt(),
    GaugePart.SPORT to sport.toInt(), GaugePart.SNOW to snow.toInt(), GaugePart.CUSTOM to custom.toInt())

private fun classic(hand: NeedleStyle, numerals: Numerals, marks: Marks, bezel: Bezel, colours: Map<GaugePart, Int>) =
    colours + mapOf(GaugePart.NEEDLE to hand.id, GaugePart.NUMERALS to numerals.id, GaugePart.MARKS to marks.id, GaugePart.BEZEL to bezel.id)

/**
 * The gauges to choose from: the power dials, each with the look it was drawn for, then the simple ones, then those added since, so that
 * the others stay where they were. [id] is saved: never renamed.
 */
enum class Gauge(val id: String, val nameRes: Int, val layout: ModeLayout, val kind: GaugeKind, val design: Map<GaugePart, Int> = emptyMap()) {
    ARC("arc", R.string.sg_t_arc, ModeLayout.NORMAL_ARC, GaugeKind.DIAL),
    BALANCE("balance", R.string.sg_t_balance, ModeLayout.ECO_BALANCE, GaugeKind.DIAL),
    BARS("bars", R.string.sg_t_bars, ModeLayout.SPORT_IMPACT, GaugeKind.DIAL),
    HAND("hand", R.string.sg_t_hand, ModeLayout.SNOW_DIAL, GaugeKind.DIAL),
    DRIFT("drift", R.string.sg_t_drift, ModeLayout.CUSTOM_DRIFT, GaugeKind.DIAL),
    ROUND("round", R.string.sg_t_round, ModeLayout.CLASSIC_ROUND, GaugeKind.DIAL, classic(NeedleStyle.LONG_HAND, Numerals.SERIF, Marks.LINES, Bezel.CHROME,
        colours(0xFF2A2118, 0xFFC8202B, 0xFF1C1510, 0xFFC8202B, 0xFF1F7A5A, 0xFFF3EAD3, 0xFFC9D0D6))),
    RACING("racing", R.string.sg_t_racing, ModeLayout.CLASSIC_ROUND, GaugeKind.DIAL, classic(NeedleStyle.CLASSIC_TAPER, Numerals.MODERN, Marks.BATONS, Bezel.FLAT,
        colours(0xFF111111, 0xFF111111, 0xFF141414, 0xFFB3101C, 0xFF0E5C46, 0xFFFFC61A, 0xFF3A3F45))),
    TWIN("twin", R.string.sg_t_twin, ModeLayout.CLASSIC_TWIN, GaugeKind.DIAL, classic(NeedleStyle.LONG_HAND, Numerals.NARROW, Marks.BATONS, Bezel.CHROME,
        colours(0xFFF2EFE2, 0xFFF2EFE2, 0xFF2B1A10, 0xFFE5483B, 0xFF7FC79B, 0xFF10130F, 0xFFD8DDE0))),
    CHRONO("chrono", R.string.sg_t_chrono, ModeLayout.CLASSIC_CHRONO, GaugeKind.DIAL, classic(NeedleStyle.RING_HAND, Numerals.MODERN, Marks.RAILWAY, Bezel.FLAT,
        colours(0xFFE9F2D0, 0xFFFF8A1F, 0xFF0B0D0F, 0xFFFF5A36, 0xFF8FE36A, 0xFF14171A, 0xFF59626B))),
    HALF("half", R.string.sg_t_half, ModeLayout.CLASSIC_HALF, GaugeKind.DIAL, classic(NeedleStyle.LONG_HAND, Numerals.ITALIC, Marks.DOTS, Bezel.CHROME,
        colours(0xFF1D2A33, 0xFFD2442B, 0xFF10222B, 0xFFC5281C, 0xFF16756F, 0xFFDDE8EA, 0xFFD8DDE0))),
    RIBBON("ribbon", R.string.sg_t_ribbon, ModeLayout.CLASSIC_RIBBON, GaugeKind.DIAL, classic(NeedleStyle.LONG_HAND, Numerals.NARROW, Marks.LINES, Bezel.CHROME,
        colours(0xFFE8F6F2, 0xFFFF5B2E, 0xFF0A1A20, 0xFFFF6A4D, 0xFF6BE0C0, 0xFF0F2A33, 0xFFD8B36A))),

    POWER("power", R.string.wc_power, ModeLayout.NORMAL_ARC, GaugeKind.POWER),
    CONSUMPTION("consumption", R.string.wc_consumption, ModeLayout.NORMAL_ARC, GaugeKind.CONSUMPTION),
    BATTERY("battery", R.string.vh_battery, ModeLayout.NORMAL_ARC, GaugeKind.BATTERY),
    TYRES("tyres", R.string.flow_opt_tyres, ModeLayout.NORMAL_ARC, GaugeKind.TYRES),
    HISTORY("history", R.string.chg_history, ModeLayout.NORMAL_ARC, GaugeKind.HISTORY),
    ENERGY("energy", R.string.wc_energy, ModeLayout.NORMAL_ARC, GaugeKind.ENERGY),
    LIVE("live", R.string.sg_t_live, ModeLayout.NORMAL_ARC, GaugeKind.LIVE),
    TRIP("trip", R.string.cluster_lbl_trip, ModeLayout.NORMAL_ARC, GaugeKind.TRIP),
    WAVES("waves", R.string.sg_t_waves, ModeLayout.WAVES, GaugeKind.DIAL),
    ORB("orb", R.string.sg_t_orb, ModeLayout.NORMAL_ARC, GaugeKind.ORB);

    val dial: Boolean get() = kind == GaugeKind.DIAL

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
    CRIMSON(7, R.string.sg_c_crimson, colours(0xFFD3DAE4, 0xFFFF2A44, 0xFF101216, 0xFFFF2A44, 0xFF62C9B0, 0xFF17191E, 0xFF4A5058) +
        modes(0xFF62C9B0, 0xFFFF6B6B, 0xFFFF2A44, 0xFFD3DAE4, 0xFFFF8A3D)),
    AMBER(6, R.string.sg_c_amber, colours(0xFFFFD79A, 0xFFFF6A2B, 0xFF1A0F05, 0xFFFF4632, 0xFFB8D66B, 0xFF1F1307, 0xFF9A6B32) +
        modes(0xFFB8D66B, 0xFFFFB02E, 0xFFFF5A2B, 0xFFFFE9C2, 0xFFFF8FA0)),
    EMERALD(3, R.string.sg_c_emerald, colours(0xFFEFFFF7, 0xFFFFC04A, 0xFF062018, 0xFFFF7A2E, 0xFF4FE3C6, 0xFF0B2C21, 0xFFC4A761) +
        modes(0xFF9BE84F, 0xFF2EE6A0, 0xFFFFC04A, 0xFFB5F5EC, 0xFF5CC8FF)),
    VIOLET(4, R.string.sg_c_violet, colours(0xFFFFF0FB, 0xFF5CF0FF, 0xFF1D0A38, 0xFFFF3D74, 0xFF3BEFD6, 0xFF2B124E, 0xFFB79AF0) +
        modes(0xFF3BEFD6, 0xFFB388FF, 0xFFFF3D74, 0xFFC9D6FF, 0xFFFF7BE5));

    /** The power's of the two waves of [Gauge.WAVES], the same in every drive mode: Normal's, unless it is too near the regeneration's. */
    val wave: GaugePart get() = if (this == EMERALD) GaugePart.SPORT else GaugePart.NORMAL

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
    fun with(gauge: Gauge, theme: ColourTheme?): GaugeLook = copy(own = if (theme == null) own - gauge else own + (gauge to mapOf(GaugePart.THEME to theme.id)))

    fun of(gauge: Gauge, part: GaugePart): Int? = own[gauge]?.get(part)
    /** [part] of [gauge] alone set to [value], or the same as the others' again when null. */
    fun with(gauge: Gauge, part: GaugePart, value: Int?): GaugeLook {
        val its = own[gauge].orEmpty().let { if (value == null) it - part else it + (part to value) }
        return copy(own = if (its.isEmpty()) own - gauge else own + (gauge to its))
    }

    val theme: ColourTheme get() = ColourTheme.of(values[GaugePart.THEME])
    /** The theme of [gauge]: its own, or that of all. */
    fun themeOf(gauge: Gauge): ColourTheme = of(gauge, GaugePart.THEME)?.let(ColourTheme::of) ?: theme

    /** Saved as "set=7;round.set=4". */
    fun encode(): String {
        fun Map<GaugePart, Int>.said(of: String) = GaugePart.entries.mapNotNull { p -> this[p]?.let { "$of${p.key}=$it" } }
        return (values.said("") + Gauge.entries.flatMap { g -> own[g].orEmpty().said("${g.id}.") }).joinToString(";")
    }

    /**
     * [gauge] in this look, in full. The drive mode [mode] gives one colour only: the lit power's and its glow's; none to the waves,
     * which are told apart by their colours.
     * Whatever was picked, what is written stays readable.
     */
    fun theme(gauge: Gauge, mode: Int?): ResolvedTheme {
        val all = gauge.design + themeOf(gauge).parts + values + own[gauge].orEmpty()
        fun colour(p: GaugePart) = all[p]?.let { it or OPAQUE }
        var t = DriftGaugeThemes.design(gauge.layout)
        // The background first, always dark, like the drawn dials are made for: everything on it is then kept readable
        colour(GaugePart.BACKGROUND)?.let { picked ->
            val back = dark(picked)
            t = t.copy(wellTop = back, wellBottom = ColorUtils.blendARGB(back, Color.BLACK, 0.60f), bezelInner = ColorUtils.blendARGB(back, Color.BLACK, 0.20f),
                trackOff = ColorUtils.blendARGB(back, Color.WHITE, 0.13f), chipBg = ColorUtils.blendARGB(back, Color.WHITE, 0.04f))
        }
        val back = t.wellTop
        val face = colour(GaugePart.FACE) ?: ColorUtils.blendARGB(back, Color.WHITE, 0.04f)
        val ink = colour(GaugePart.NUMBERS); val hand = colour(GaugePart.NEEDLE_COLOUR); val rim = colour(GaugePart.RIM)
        ink?.let { val on = turned(it, back); t = t.copy(textHero = on, textSub = ColorUtils.blendARGB(on, back, 0.22f), tickMajor = on, tickMinor = ColorUtils.setAlphaComponent(on, 0x73)) }
        hand?.let { t = t.copy(needleCore = turned(it, back)) }
        rim?.let { t = t.copy(bezelOuter = ColorUtils.blendARGB(it, Color.BLACK, 0.35f), bezelHighlight = ColorUtils.setAlphaComponent(ColorUtils.blendARGB(it, Color.WHITE, 0.30f), 210)) }
        t = t.copy(redline = colour(GaugePart.REDLINE) ?: t.redline, regen = colour(GaugePart.REGEN) ?: t.regen,
            needleStyle = all[GaugePart.NEEDLE]?.let(NeedleStyle::of) ?: t.needleStyle)

        val lit = colour(if (gauge == Gauge.WAVES) themeOf(gauge).wave else GaugePart.ofMode(mode)) ?: Color.WHITE
        t = t.copy(accent = lit, cruise = lit, boost = ColorUtils.blendARGB(lit, Color.WHITE, 0.30f), needleGlow = lit, wellAmbient = ColorUtils.setAlphaComponent(lit, 60))

        // A printed dial is read on its face, not on the background around it
        val printed = ink?.let { turned(it, face) } ?: t.textHero
        t = t.copy(dial = DialFace.of(face = face, ink = printed, sub = ink?.let { ColorUtils.blendARGB(printed, face, 0.15f) } ?: t.textSub, tick = ink?.let { printed } ?: t.tickMajor,
            redline = t.redline, cruise = lit, regen = t.regen, hv = t.hv, needle = hand?.let { turned(it, face) } ?: t.needleCore, rim = rim ?: DialFace.METAL,
            numerals = Numerals.of(all[GaugePart.NUMERALS] ?: 0), marks = Marks.of(all[GaugePart.MARKS] ?: 0), bezel = Bezel.of(all[GaugePart.BEZEL] ?: 0)))
        return t.copy(
            textHero = readable(t.textHero, back, 4.5), textSub = readable(t.textSub, back, 4.5), chipText = readable(t.chipText, back, 4.5),
            accent = readable(t.accent, back, 3.1), cruise = readable(t.cruise, back, 3.1), boost = readable(t.boost, back, 3.1), needleCore = readable(t.needleCore, back, 3.1),
            redline = readable(t.redline, back, 3.1), regen = readable(t.regen, back, 3.1), hv = readable(t.hv, back, 3.1), tickMajor = readable(t.tickMajor, back, 3.1),
        )
    }

    /** The colour of [p] as [gauge] shows it. */
    fun colourOf(p: GaugePart, gauge: Gauge): Int = OPAQUE or (themeOf(gauge).parts + values + own[gauge].orEmpty()).getOrElse(p) {
        val t = theme(gauge, null)
        when (p) {
            GaugePart.NEEDLE_COLOUR -> if (t.layout.classic) t.dial.needle else t.needleCore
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
                val theme = ColourTheme.entries.firstOrNull { it.id == value } ?: return@forEach
                if (name.substringAfter('.') != GaugePart.THEME.key) return@forEach
                if ('.' !in name) look = look.with(theme) else Gauge.of(name.substringBefore('.'))?.let { look = look.with(it, theme) }
            }
            return look
        }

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
