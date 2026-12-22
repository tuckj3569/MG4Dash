package app.mg4dash.ui

import android.graphics.Color
import androidx.core.graphics.ColorUtils
import app.mg4dash.R
import app.mg4dash.system.Prefs
import app.mg4dash.ui.DriftGaugeThemes.Bezel
import app.mg4dash.ui.DriftGaugeThemes.FaceFinish
import app.mg4dash.ui.DriftGaugeThemes.FxKind
import app.mg4dash.ui.DriftGaugeThemes.FxLevel
import app.mg4dash.ui.DriftGaugeThemes.Marks
import app.mg4dash.ui.DriftGaugeThemes.ModeLayout
import app.mg4dash.ui.DriftGaugeThemes.NeedleStyle
import app.mg4dash.ui.DriftGaugeThemes.Numerals
import app.mg4dash.ui.DriftGaugeThemes.OverrideColor
import app.mg4dash.ui.DriftGaugeThemes.ResolvedTheme
import kotlin.math.roundToInt

/** One thing of the gauges' look the driver can change, in any drive mode. [key] is what is saved: never renamed. */
enum class GaugePart(val key: String, val kind: Kind, val labelRes: Int) {
    /** The drive mode whose own look this one starts from. */
    BASE("base", Kind.CHOICE, R.string.sg_start_from),
    LAYOUT("layout", Kind.CHOICE, R.string.sg_layout),
    NEEDLE("needle", Kind.CHOICE, R.string.sg_needle),
    FINISH("finish", Kind.CHOICE, R.string.sg_finish),
    NUMERALS("numf", Kind.CHOICE, R.string.sg_numerals),
    MARKS("marks", Kind.CHOICE, R.string.sg_marks),
    BEZEL("bezel", Kind.CHOICE, R.string.sg_bezel),
    FX_KIND("fx", Kind.CHOICE, R.string.sg_fx),
    FX_LEVEL("fxl", Kind.CHOICE, R.string.sg_fx_strength),

    ACCENT("accent", Kind.COLOUR, R.string.sg_accent),
    CRUISE("cruise", Kind.COLOUR, R.string.sg_k_cruise),
    BOOST("boost", Kind.COLOUR, R.string.sg_k_boost),
    REDLINE("red", Kind.COLOUR, R.string.sg_k_redline),
    REGEN("regen", Kind.COLOUR, R.string.sg_regen_color),
    VOLTAGE("hv", Kind.COLOUR, R.string.sg_k_hv),
    NUMBERS("num", Kind.COLOUR, R.string.sg_k_numbers),
    LABELS("lbl", Kind.COLOUR, R.string.sg_k_labels),
    NEEDLE_COLOUR("ndl", Kind.COLOUR, R.string.sg_k_needle),
    NEEDLE_GLOW("ndlg", Kind.COLOUR, R.string.sg_k_needle_glow),
    BACKGROUND("back", Kind.COLOUR, R.string.st_theme_bg),
    /** The classic dials' own, light if wanted. */
    FACE("face", Kind.COLOUR, R.string.sg_k_face),
    RIM("rim", Kind.COLOUR, R.string.sg_k_rim),
    TICKS("tick", Kind.COLOUR, R.string.sg_k_ticks),
    TRACK("track", Kind.COLOUR, R.string.sg_k_track),

    /** Levels: 0 to 100. */
    GLOW("glow", Kind.LEVEL, R.string.sg_l_glow),
    SCANLINES("scan", Kind.LEVEL, R.string.sg_l_scan),
    GRID("grid", Kind.LEVEL, R.string.sg_l_grid),
    PULSE("pulse", Kind.LEVEL, R.string.sg_l_pulse);

    enum class Kind { CHOICE, COLOUR, LEVEL }

    companion object {
        val COLOURS = entries.filter { it.kind == Kind.COLOUR }
        val LEVELS = entries.filter { it.kind == Kind.LEVEL }
    }
}

/** What the driver changed of a look; a part not in [values] keeps the starting look's. */
data class GaugeLook(val values: Map<GaugePart, Int> = emptyMap()) {
    operator fun get(part: GaugePart): Int? = values[part]
    /** [part] set to [value], or back to the starting look's when null. */
    fun with(part: GaugePart, value: Int?): GaugeLook = GaugeLook(if (value == null) values - part else values + (part to value))

    /** Saved as "layout=2;accent=-65536". */
    fun encode(): String = GaugePart.entries.mapNotNull { p -> values[p]?.let { "${p.key}=$it" } }.joinToString(";")

    /** This look in full. [mode] gives the starting look when [GaugePart.BASE] does not, and always the name shown. */
    fun resolve(mode: Int?): ResolvedTheme {
        val own = DriftGaugeThemes.modeFor(mode)
        val base = DriftGaugeThemes.ALL_MODES.firstOrNull { it.id == values[GaugePart.BASE] } ?: own
        var t = base.toResolved(hasOverrides = values.isNotEmpty()).copy(sourceId = own.id, nameRes = own.nameRes)
        if (values.isEmpty()) return t

        fun colour(p: GaugePart) = values[p]?.let { it or OPAQUE }
        // The background first: everything written on it is then kept readable. Always dark, like the dials are drawn for
        colour(GaugePart.BACKGROUND)?.let { picked ->
            val back = dark(picked)
            t = t.copy(wellTop = back, wellBottom = ColorUtils.blendARGB(back, Color.BLACK, 0.60f), bezelInner = ColorUtils.blendARGB(back, Color.BLACK, 0.20f),
                trackOff = ColorUtils.blendARGB(back, Color.WHITE, 0.13f), chipBg = ColorUtils.blendARGB(back, Color.WHITE, 0.04f))
        }
        // The accent colours all that follows it; a colour chosen on its own wins
        colour(GaugePart.ACCENT)?.let { c ->
            t = t.copy(accent = c, cruise = c, boost = ColorUtils.blendARGB(c, Color.WHITE, 0.25f), needleGlow = c,
                bezelHighlight = ColorUtils.setAlphaComponent(ColorUtils.blendARGB(c, Color.WHITE, 0.30f), 210), wellAmbient = ColorUtils.setAlphaComponent(c, 72),
                chipStroke = ColorUtils.setAlphaComponent(c, 190), chipActiveBg = ColorUtils.blendARGB(c, Color.BLACK, 0.70f), chipActiveGlow = ColorUtils.setAlphaComponent(c, 224))
        }
        colour(GaugePart.RIM)?.let { c ->
            t = t.copy(bezelOuter = ColorUtils.blendARGB(c, Color.BLACK, 0.35f), bezelHighlight = ColorUtils.setAlphaComponent(ColorUtils.blendARGB(c, Color.WHITE, 0.30f), 210))
        }
        t = t.copy(
            cruise = colour(GaugePart.CRUISE) ?: t.cruise, boost = colour(GaugePart.BOOST) ?: t.boost, redline = colour(GaugePart.REDLINE) ?: t.redline,
            regen = colour(GaugePart.REGEN) ?: t.regen, hv = colour(GaugePart.VOLTAGE) ?: t.hv,
            textHero = colour(GaugePart.NUMBERS) ?: t.textHero, textSub = colour(GaugePart.LABELS) ?: t.textSub,
            needleCore = colour(GaugePart.NEEDLE_COLOUR) ?: t.needleCore, needleGlow = colour(GaugePart.NEEDLE_GLOW) ?: t.needleGlow,
            tickMajor = colour(GaugePart.TICKS) ?: t.tickMajor, tickMinor = colour(GaugePart.TICKS)?.let { ColorUtils.setAlphaComponent(it, 0x73) } ?: t.tickMinor,
            trackOff = colour(GaugePart.TRACK) ?: t.trackOff,
            layout = values[GaugePart.LAYOUT]?.let(ModeLayout::of) ?: t.layout,
            needleStyle = values[GaugePart.NEEDLE]?.let(NeedleStyle::of) ?: t.needleStyle,
            faceFinish = values[GaugePart.FINISH]?.let(FaceFinish::of) ?: t.faceFinish,
            fxKind = values[GaugePart.FX_KIND]?.let(FxKind::of) ?: t.fxKind,
            fxLevel = values[GaugePart.FX_LEVEL]?.let(FxLevel::of) ?: t.fxLevel,
            bloomStrength = level(GaugePart.GLOW) ?: t.bloomStrength, scanlineAlpha = level(GaugePart.SCANLINES) ?: t.scanlineAlpha,
            gridAlpha = level(GaugePart.GRID) ?: t.gridAlpha, vignettePulse = level(GaugePart.PULSE) ?: t.vignettePulse,
        )
        // Read on the face, not on the background around it
        t = t.copy(dial = DriftGaugeThemes.DialFace.of(
            face = colour(GaugePart.FACE) ?: ColorUtils.blendARGB(t.wellTop, Color.WHITE, 0.04f), ink = t.textHero, sub = t.textSub, tick = t.tickMajor,
            redline = t.redline, cruise = t.cruise, regen = t.regen, hv = t.hv, needle = t.needleCore, rim = colour(GaugePart.RIM) ?: DriftGaugeThemes.DialFace.METAL,
            numerals = Numerals.of(values[GaugePart.NUMERALS] ?: 0), marks = Marks.of(values[GaugePart.MARKS] ?: 0), bezel = Bezel.of(values[GaugePart.BEZEL] ?: 0),
        ))
        // Whatever was picked, what is written stays readable: these colours are also used for texts
        val back = t.wellTop
        return t.copy(
            textHero = readable(t.textHero, back, 4.5), textSub = readable(t.textSub, back, 4.5), chipText = readable(t.chipText, back, 4.5),
            accent = readable(t.accent, back, 3.1), cruise = readable(t.cruise, back, 3.1), boost = readable(t.boost, back, 3.1),
            redline = readable(t.redline, back, 3.1), regen = readable(t.regen, back, 3.1), hv = readable(t.hv, back, 3.1), tickMajor = readable(t.tickMajor, back, 3.1),
        )
    }

    private fun level(p: GaugePart): Float? = values[p]?.let { v -> range(p).let { it.start + (it.endInclusive - it.start) * v.coerceIn(0, 100) / 100f } }

    companion object {
        private const val OPAQUE = 0xFF shl 24
        /** The brightest a background gets (HSV value): the dials are drawn for a dark face. */
        const val BACK_MAX = 0.30f

        fun decode(saved: String?): GaugeLook {
            val out = mutableMapOf<GaugePart, Int>()
            saved?.split(';')?.forEach { item ->
                val part = GaugePart.entries.firstOrNull { it.key == item.substringBefore('=') }
                val value = item.substringAfter('=', "").toIntOrNull()
                if (part != null && value != null) out[part] = value
            }
            return GaugeLook(out)
        }

        private fun range(p: GaugePart): ClosedFloatingPointRange<Float> = when (p) {
            GaugePart.GLOW -> 0.4f..1.4f
            GaugePart.SCANLINES -> 0f..0.35f
            GaugePart.GRID -> 0f..0.4f
            else -> 0f..0.8f
        }

        /** The level (0 to 100) of [p] in [t]. */
        fun levelOf(p: GaugePart, t: ResolvedTheme): Int {
            val v = when (p) { GaugePart.GLOW -> t.bloomStrength; GaugePart.SCANLINES -> t.scanlineAlpha; GaugePart.GRID -> t.gridAlpha; else -> t.vignettePulse }
            return range(p).let { ((v - it.start) / (it.endInclusive - it.start) * 100f).roundToInt().coerceIn(0, 100) }
        }

        /** The colour of [p] in [t], as shown. */
        fun colourOf(p: GaugePart, t: ResolvedTheme): Int = OPAQUE or when (p) {
            GaugePart.CRUISE -> t.cruise; GaugePart.BOOST -> t.boost; GaugePart.REDLINE -> t.redline; GaugePart.REGEN -> t.regen; GaugePart.VOLTAGE -> t.hv
            GaugePart.NUMBERS -> t.textHero; GaugePart.LABELS -> t.textSub; GaugePart.NEEDLE_COLOUR -> t.needleCore; GaugePart.NEEDLE_GLOW -> t.needleGlow
            GaugePart.BACKGROUND -> t.wellTop; GaugePart.FACE -> t.dial.face; GaugePart.RIM -> t.bezelOuter; GaugePart.TICKS -> t.tickMajor; GaugePart.TRACK -> t.trackOff
            else -> t.accent
        }

        fun dark(colour: Int): Int {
            val hsv = FloatArray(3); Color.colorToHSV(colour, hsv)
            hsv[2] = hsv[2].coerceAtMost(BACK_MAX)
            return Color.HSVToColor(hsv)
        }

        private fun readable(colour: Int, back: Int, contrast: Double): Int {
            var c = colour or OPAQUE
            var step = 0
            while (step++ < 12 && ColorUtils.calculateContrast(c, back or OPAQUE) < contrast) c = ColorUtils.blendARGB(c, Color.WHITE, 0.18f)
            return c
        }
    }
}

/** A ready-made look, given to a drive mode as a whole. */
class GaugePreset(val nameRes: Int, val look: GaugeLook)

/** The looks saved: one per drive mode (or one for all), and the driver's own three. Read by the page's gauges and the 7" cluster's. */
class GaugeLooks(private val prefs: Prefs) {
    private val raw get() = prefs.raw

    /** The drive mode whose look is used in every mode; 0: each has its own. */
    var oneForAll: Int
        get() = prefs.gaugeLookOne
        set(v) { prefs.gaugeLookOne = v }

    fun look(mode: Int): GaugeLook {
        val key = KEY + mode
        return if (raw.contains(key)) GaugeLook.decode(raw.getString(key, null)) else before(mode)
    }

    /** Saved even when empty: the options from before the looks are then no longer read. */
    fun save(mode: Int, look: GaugeLook) = raw.edit().putString(KEY + mode, look.encode()).apply()

    /** The options of the versions before: colours and shapes in Custom only, one strength of effects for all. */
    private fun before(mode: Int): GaugeLook {
        var l = GaugeLook()
        if (mode == DriftGaugeThemes.MODE_CUSTOM) {
            fun colour(id: Int) = OverrideColor.of(id).takeIf { it != OverrideColor.PRESET }?.argb
            l = l.with(GaugePart.LAYOUT, ModeLayout.fromOverride(prefs.simpleGaugeLayout)?.id)
                .with(GaugePart.ACCENT, colour(prefs.simpleGaugeAccent)).with(GaugePart.REGEN, colour(prefs.simpleGaugeRegenColor))
                .with(GaugePart.NEEDLE, NeedleStyle.fromOverride(prefs.simpleGaugeNeedle)?.id).with(GaugePart.FINISH, FaceFinish.fromOverride(prefs.simpleGaugeFinish)?.id)
        }
        val moving = DriftGaugeThemes.modeFor(mode).fxLevel != FxLevel.OFF
        return if (moving && prefs.simpleGaugeFx > 0) l.with(GaugePart.FX_LEVEL, prefs.simpleGaugeFx) else l
    }

    /** What to draw in [driveMode] (null: not known yet). Effects move only when chosen. */
    fun theme(driveMode: Int?): ResolvedTheme {
        val real = DriftGaugeThemes.modeFor(driveMode)
        val from = oneForAll.takeIf { it > 0 } ?: real.id
        val look = look(from)
        val t = look.resolve(from).copy(sourceId = real.id, nameRes = real.nameRes)
        return if (look[GaugePart.FX_LEVEL] == null) t.copy(fxLevel = FxLevel.OFF) else t
    }

    /** The same on the 7" cluster: the gauge alone, never an effect. */
    fun clusterTheme(driveMode: Int?): ResolvedTheme = theme(driveMode).copy(fxLevel = FxLevel.OFF)

    /** [mode]'s look as it is, starting point included: the same once given to another mode. */
    fun whole(mode: Int): GaugeLook = look(mode).let { l -> if (l[GaugePart.BASE] == null) l.with(GaugePart.BASE, mode) else l }

    fun copyToAll(mode: Int) { val l = whole(mode); DriftGaugeThemes.ALL_MODES.forEach { if (it.id != mode) save(it.id, l) } }

    fun saved(slot: Int): GaugeLook? = raw.getString(SLOT + slot, null)?.let(GaugeLook::decode)
    fun keep(slot: Int, look: GaugeLook) = raw.edit().putString(SLOT + slot, look.encode()).apply()

    companion object {
        /** Followed by the drive mode; both start with the profiles' "gauge_look_". */
        private const val KEY = "gauge_look_"
        private const val SLOT = "gauge_look_own_"
        const val SLOTS = 3

        private fun preset(base: Int, vararg parts: Pair<GaugePart, Int>) = GaugeLook(mapOf(GaugePart.BASE to base, *parts))

        /** The five drive modes' own looks, then a few more. */
        val PRESETS: List<GaugePreset> = DriftGaugeThemes.ALL_MODES.map { GaugePreset(it.nameRes, preset(it.id)) } + listOf(
            GaugePreset(R.string.sg_p_mono, preset(DriftGaugeThemes.MODE_NORMAL, GaugePart.ACCENT to 0xFFF2F7FF.toInt(), GaugePart.REGEN to 0xFF9AA7B8.toInt(),
                GaugePart.BACKGROUND to 0xFF000000.toInt(), GaugePart.FINISH to FaceFinish.OLED_PURE.id, GaugePart.GLOW to 0)),
            GaugePreset(R.string.sg_p_retro, preset(DriftGaugeThemes.MODE_SNOW, GaugePart.ACCENT to 0xFFFF9500.toInt(), GaugePart.REGEN to 0xFFB8D66B.toInt(),
                GaugePart.BACKGROUND to 0xFF1A0F05.toInt(), GaugePart.NUMBERS to 0xFFFFE2B8.toInt(), GaugePart.LABELS to 0xFFE0A860.toInt(), GaugePart.TICKS to 0xFFFFC879.toInt(),
                GaugePart.NEEDLE to NeedleStyle.CLASSIC_TAPER.id, GaugePart.NEEDLE_COLOUR to 0xFFFF6A2B.toInt(), GaugePart.RIM to 0xFF6B4A22.toInt(), GaugePart.FX_KIND to FxKind.NONE.id)),
            GaugePreset(R.string.sg_p_stealth, preset(DriftGaugeThemes.MODE_SPORT, GaugePart.LAYOUT to ModeLayout.SNOW_DIAL.id, GaugePart.ACCENT to 0xFFFF2A44.toInt(),
                GaugePart.CRUISE to 0xFFC9D1DC.toInt(), GaugePart.BACKGROUND to 0xFF101216.toInt(), GaugePart.FINISH to FaceFinish.FORGED_CARBON.id, GaugePart.NEEDLE to NeedleStyle.KATANA_BLADE.id)),
            GaugePreset(R.string.sg_p_terminal, preset(DriftGaugeThemes.MODE_CUSTOM, GaugePart.LAYOUT to ModeLayout.NORMAL_ARC.id, GaugePart.ACCENT to 0xFF39FF6A.toInt(),
                GaugePart.REGEN to 0xFFB8FF00.toInt(), GaugePart.BACKGROUND to 0xFF03140A.toInt(), GaugePart.NUMBERS to 0xFFC8FFD6.toInt(), GaugePart.LABELS to 0xFF7FD99A.toInt(),
                GaugePart.TICKS to 0xFF9CFFB6.toInt(), GaugePart.RIM to 0xFF1C5A33.toInt(), GaugePart.SCANLINES to 80, GaugePart.GRID to 30)),
        )

        private fun classic(layout: ModeLayout, face: Long, ink: Long, back: Long, rim: Long, needle: Long, red: Long, regen: Long, hand: NeedleStyle, numerals: Numerals, marks: Marks, bezel: Bezel = Bezel.CHROME) =
            preset(DriftGaugeThemes.MODE_NORMAL, GaugePart.LAYOUT to layout.id, GaugePart.FACE to face.toInt(), GaugePart.NUMBERS to ink.toInt(), GaugePart.LABELS to ink.toInt(), GaugePart.TICKS to ink.toInt(),
                GaugePart.BACKGROUND to back.toInt(), GaugePart.RIM to rim.toInt(), GaugePart.NEEDLE_COLOUR to needle.toInt(), GaugePart.REDLINE to red.toInt(), GaugePart.REGEN to regen.toInt(),
                GaugePart.CRUISE to ink.toInt(), GaugePart.NEEDLE to hand.id, GaugePart.NUMERALS to numerals.id, GaugePart.MARKS to marks.id, GaugePart.BEZEL to bezel.id, GaugePart.FX_KIND to FxKind.NONE.id)

        /** The classic dials, each in clothes of its own; any of them can then be put on another. */
        val CLASSICS: List<GaugePreset> = listOf(
            GaugePreset(R.string.sg_p_ivory, classic(ModeLayout.CLASSIC_ROUND, 0xFFF3EAD3, 0xFF2A2118, 0xFF1C1510, 0xFFC9D0D6, 0xFFC8202B, 0xFFC8202B, 0xFF1F7A5A, NeedleStyle.LONG_HAND, Numerals.SERIF, Marks.LINES)),
            GaugePreset(R.string.sg_p_roadster, classic(ModeLayout.CLASSIC_TWIN, 0xFF10130F, 0xFFF2EFE2, 0xFF2B1A10, 0xFFD8DDE0, 0xFFF2EFE2, 0xFFE5483B, 0xFF7FC79B, NeedleStyle.LONG_HAND, Numerals.NARROW, Marks.BATONS)),
            GaugePreset(R.string.sg_p_racing, classic(ModeLayout.CLASSIC_ROUND, 0xFFFFC61A, 0xFF111111, 0xFF141414, 0xFF3A3F45, 0xFF111111, 0xFFB3101C, 0xFF0E5C46, NeedleStyle.CLASSIC_TAPER, Numerals.MODERN, Marks.BATONS, Bezel.FLAT)),
            GaugePreset(R.string.sg_p_aviator, classic(ModeLayout.CLASSIC_CHRONO, 0xFF14171A, 0xFFE9F2D0, 0xFF0B0D0F, 0xFF59626B, 0xFFFF8A1F, 0xFFFF5A36, 0xFF8FE36A, NeedleStyle.RING_HAND, Numerals.MODERN, Marks.RAILWAY, Bezel.FLAT)),
            GaugePreset(R.string.sg_p_saloon, classic(ModeLayout.CLASSIC_HALF, 0xFFDDE8EA, 0xFF1D2A33, 0xFF10222B, 0xFFD8DDE0, 0xFFD2442B, 0xFFC5281C, 0xFF16756F, NeedleStyle.LONG_HAND, Numerals.ITALIC, Marks.DOTS)),
            GaugePreset(R.string.sg_p_cruiser, classic(ModeLayout.CLASSIC_RIBBON, 0xFF0F2A33, 0xFFE8F6F2, 0xFF0A1A20, 0xFFD8B36A, 0xFFFF5B2E, 0xFFFF6A4D, 0xFF6BE0C0, NeedleStyle.LONG_HAND, Numerals.NARROW, Marks.LINES)),
        )
    }
}
