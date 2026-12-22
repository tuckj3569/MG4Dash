package app.mg4dash.ui

import androidx.core.graphics.ColorUtils
import app.mg4dash.R

/**
 * The five looks the gauges come with, one per drive mode, and what they are made of. Pure: no view here.
 * Each is only a starting point: every part can be changed in every mode, see [GaugeLook] and [GaugeLooks].
 */
object DriftGaugeThemes {

    /** Drive mode IDs matching `DriveSettings.DRIVE_MODES`. */
    const val MODE_ECO = 2
    const val MODE_NORMAL = 3
    const val MODE_SPORT = 4
    const val MODE_SNOW = 6
    const val MODE_CUSTOM = 7

    /** Distinct gauge layout rendered for each MG4 drive mode (selectable in every mode). */
    enum class ModeLayout(val id: Int, val labelRes: Int) {
        CUSTOM_DRIFT(0, R.string.sg_t_custom),
        NORMAL_ARC(1, R.string.sg_t_normal),
        ECO_BALANCE(2, R.string.sg_t_eco),
        SPORT_IMPACT(3, R.string.sg_t_sport),
        SNOW_DIAL(4, R.string.sg_t_snow),

        // The classic dials, drawn by [ClassicDials]
        CLASSIC_ROUND(5, R.string.sg_t_round),
        CLASSIC_HALF(6, R.string.sg_t_half),
        CLASSIC_TWIN(7, R.string.sg_t_twin),
        CLASSIC_CHRONO(8, R.string.sg_t_chrono),
        CLASSIC_RIBBON(9, R.string.sg_t_ribbon);

        /** A dial with a printed face and a hand, whose face, numerals, marks and rim can be chosen. */
        val classic: Boolean get() = id >= 5

        companion object {
            fun of(id: Int): ModeLayout = entries.firstOrNull { it.id == id } ?: CUSTOM_DRIFT

            /** Maps option value (0 = Custom Drift default, 1..5 = layout id + 1) to an override. */
            fun fromOverride(overrideId: Int): ModeLayout? =
                if (overrideId <= 0) null else entries.firstOrNull { it.id == overrideId - 1 }
        }
    }

    /** Selectable needle silhouette rendered on analog dial and pod gauges. */
    enum class NeedleStyle(val id: Int, val labelRes: Int) {
        CLASSIC_TAPER(0, R.string.sg_n_classic),
        KATANA_BLADE(1, R.string.sg_n_katana),
        LASER_HALO(2, R.string.sg_n_laser),
        SPLIT_HOLLOW(3, R.string.sg_n_split),
        TWIN_ARROW(4, R.string.sg_n_arrow),
        LONG_HAND(5, R.string.sg_n_long),
        RING_HAND(6, R.string.sg_n_ring);

        companion object {
            fun of(id: Int): NeedleStyle = entries.firstOrNull { it.id == id } ?: CLASSIC_TAPER

            /** Maps option value (0 = default, 1..5 = style id + 1) to an override. */
            fun fromOverride(overrideId: Int): NeedleStyle? =
                if (overrideId <= 0) null else entries.firstOrNull { it.id == overrideId - 1 }
        }
    }

    /** Procedural cockpit face texture finish layered inside the dark gauge well. */
    enum class FaceFinish(val id: Int, val labelRes: Int) {
        SMOKED_GLASS(0, R.string.sg_f_smoked),
        CARBON_WEAVE(1, R.string.sg_f_carbon),
        BRUSHED_ALLOY(2, R.string.sg_f_brushed),
        CRT_GRID(3, R.string.sg_f_crt),
        FORGED_CARBON(4, R.string.sg_f_forged),
        OLED_PURE(5, R.string.sg_f_oled);

        companion object {
            fun of(id: Int): FaceFinish = entries.firstOrNull { it.id == id } ?: SMOKED_GLASS

            /** Maps option value (0 = default, 1..6 = finish id + 1) to an override. */
            fun fromOverride(overrideId: Int): FaceFinish? =
                if (overrideId <= 0) null else entries.firstOrNull { it.id == overrideId - 1 }
        }
    }

    /** The letters of a classic dial. */
    enum class Numerals(val id: Int, val labelRes: Int) {
        MODERN(0, R.string.sg_num_modern),
        SERIF(1, R.string.sg_num_serif),
        NARROW(2, R.string.sg_num_narrow),
        ITALIC(3, R.string.sg_num_italic);

        companion object { fun of(id: Int): Numerals = entries.firstOrNull { it.id == id } ?: MODERN }
    }

    /** The marks around a classic dial. */
    enum class Marks(val id: Int, val labelRes: Int) {
        LINES(0, R.string.sg_m_lines),
        BATONS(1, R.string.sg_m_batons),
        DOTS(2, R.string.sg_m_dots),
        RAILWAY(3, R.string.sg_m_railway);

        companion object { fun of(id: Int): Marks = entries.firstOrNull { it.id == id } ?: LINES }
    }

    /** The ring around a classic dial, in the rim's colour. */
    enum class Bezel(val id: Int, val labelRes: Int) {
        CHROME(0, R.string.sg_b_chrome),
        FLAT(1, R.string.sg_b_flat),
        NONE(2, R.string.sg_e_none);

        companion object { fun of(id: Int): Bezel = entries.firstOrNull { it.id == id } ?: CHROME }
    }

    /**
     * What a classic dial is painted with. Its face may be light, unlike the background of the drawn ones: the colours here
     * are the look's, made lighter or darker as reading them on [face] needs.
     */
    data class DialFace(
        val face: Int, val ink: Int, val sub: Int, val tick: Int, val redline: Int, val cruise: Int, val regen: Int, val hv: Int,
        val needle: Int, val rim: Int, val numerals: Numerals, val marks: Marks, val bezel: Bezel,
    ) {
        /** The same printed straight on [back]: the cluster, where no face is drawn. Dark on a light face turns into the face's own colour. */
        fun over(back: Int): DialFace {
            fun light(c: Int) = ColorUtils.calculateLuminance(c or (0xFF shl 24))
            val turned = light(face) > 0.18 && light(back) < 0.18
            fun ink(c: Int) = if (turned && light(c) < 0.05) face else c
            return copy(face = back, ink = onFace(ink(ink), back, 9.0), sub = onFace(ink(sub), back, 7.0), tick = onFace(ink(tick), back, 7.0), redline = onFace(redline, back, 4.5),
                cruise = onFace(ink(cruise), back, 4.5), regen = onFace(regen, back, 4.5), hv = onFace(hv, back, 4.5), needle = onFace(ink(needle), back, 4.5))
        }

        companion object {
            const val METAL = 0xFFC9D0D6.toInt()

            fun of(face: Int, ink: Int, sub: Int, tick: Int, redline: Int, cruise: Int, regen: Int, hv: Int, needle: Int, rim: Int = METAL,
                numerals: Numerals = Numerals.MODERN, marks: Marks = Marks.LINES, bezel: Bezel = Bezel.CHROME) =
                DialFace(face, onFace(ink, face, 7.0), onFace(sub, face, 4.6), onFace(tick, face, 4.6), onFace(redline, face, 3.2), onFace(cruise, face, 3.2),
                    onFace(regen, face, 3.2), onFace(hv, face, 3.2), onFace(needle, face, 3.2), rim, numerals, marks, bezel)

            fun lerp(a: DialFace, b: DialFace, k: Float): DialFace {
                fun mix(x: Int, y: Int) = ColorUtils.blendARGB(x, y, k)
                return (if (k >= 0.5f) b else a).copy(face = mix(a.face, b.face), ink = mix(a.ink, b.ink), sub = mix(a.sub, b.sub), tick = mix(a.tick, b.tick), redline = mix(a.redline, b.redline),
                    cruise = mix(a.cruise, b.cruise), regen = mix(a.regen, b.regen), hv = mix(a.hv, b.hv), needle = mix(a.needle, b.needle), rim = mix(a.rim, b.rim))
            }

            /** [colour] taken toward white or black, whichever is read best on [back], until the contrast is there. */
            fun onFace(colour: Int, back: Int, contrast: Double): Int {
                val b = back or (0xFF shl 24)
                val end = if (ColorUtils.calculateContrast(0xFFFFFFFF.toInt(), b) >= ColorUtils.calculateContrast(0xFF000000.toInt(), b)) 0xFFFFFFFF.toInt() else 0xFF000000.toInt()
                var c = colour or (0xFF shl 24)
                if (ColorUtils.calculateContrast(c, b) >= contrast) return c
                // A colour is first made brighter, so a red stays a red
                if (end == 0xFFFFFFFF.toInt()) {
                    val hsv = FloatArray(3); android.graphics.Color.colorToHSV(c, hsv)
                    if (hsv[1] > 0.4f) while (hsv[2] < 1f && ColorUtils.calculateContrast(c, b) < contrast) { hsv[2] = (hsv[2] + 0.08f).coerceAtMost(1f); c = android.graphics.Color.HSVToColor(hsv) }
                }
                repeat(12) { if (ColorUtils.calculateContrast(c, b) >= contrast) return c; c = ColorUtils.blendARGB(c, end, 0.18f) }
                return if (ColorUtils.calculateContrast(c, b) >= contrast) c else end
            }
        }
    }

    /** Strength of the moving effects. */
    enum class FxLevel(val id: Int, val labelRes: Int) {
        OFF(0, R.string.sg_fx_off),
        SUBTLE(1, R.string.sg_fx_subtle),
        ARCADE_MAX(2, R.string.sg_fx_max);

        companion object {
            fun of(id: Int): FxLevel = entries.firstOrNull { it.id == id } ?: ARCADE_MAX
        }
    }

    /** Ambient procedural FX signature rendered inside the gauge well. */
    enum class FxKind(val id: Int, val labelRes: Int) {
        NONE(0, R.string.sg_e_none),
        FROST(1, R.string.sg_e_frost),
        BIO_ORBS(2, R.string.sg_e_orbs),
        EMBERS(3, R.string.sg_e_embers),
        RETRO_GRID(4, R.string.sg_e_grid),
        SPEED_LINES(5, R.string.sg_e_lines);

        companion object { fun of(id: Int): FxKind = entries.firstOrNull { it.id == id } ?: NONE }
    }

    /** The colours offered in one touch, for any part of the look. */
    enum class OverrideColor(val id: Int, val labelRes: Int, val argb: Int) {
        PRESET(0, R.string.sg_preset, 0),
        CYAN(1, R.string.sg_c_cyan, 0xFF00E5FF.toInt()),
        AMBER(2, R.string.sg_c_amber, 0xFFFF9500.toInt()),
        CRIMSON(3, R.string.sg_c_crimson, 0xFFFF2A44.toInt()),
        EMERALD(4, R.string.sg_c_emerald, 0xFF00E676.toInt()),
        YELLOW(5, R.string.sg_c_yellow, 0xFFFFE600.toInt()),
        MAGENTA(6, R.string.sg_c_magenta, 0xFFFF2E97.toInt()),
        VIOLET(7, R.string.sg_c_violet, 0xFF9B5CFF.toInt()),
        ICE(8, R.string.sg_c_ice, 0xFF8EEAFF.toInt()),
        ACID(9, R.string.sg_c_acid, 0xFFB8FF00.toInt()),
        WHITE(10, R.string.sg_c_white, 0xFFF2F7FF.toInt());

        companion object {
            fun of(id: Int): OverrideColor = entries.firstOrNull { it.id == id } ?: PRESET
        }
    }

    /** Authored theme + layout definition for one MG4 drive mode. */
    data class DriftGaugeTheme(
        val id: Int,
        val key: String,
        val nameRes: Int,
        val layout: ModeLayout,
        val wellTop: Int,
        val wellBottom: Int,
        val wellAmbient: Int,
        val bezelOuter: Int,
        val bezelInner: Int,
        val bezelHighlight: Int,
        val accent: Int,
        val cruise: Int,
        val boost: Int,
        val redline: Int,
        val regen: Int,
        val hv: Int,
        val trackOff: Int,
        val tickMinor: Int,
        val tickMajor: Int,
        val textHero: Int,
        val textSub: Int,
        val needleCore: Int,
        val needleGlow: Int,
        val chipBg: Int,
        val chipStroke: Int,
        val chipText: Int,
        val chipActiveBg: Int,
        val chipActiveGlow: Int,
        val bloomStrength: Float,
        val scanlineAlpha: Float,
        val gridAlpha: Float,
        val vignettePulse: Float,
        val needleStyle: NeedleStyle,
        val faceFinish: FaceFinish,
        val fxKind: FxKind,
        val fxLevel: FxLevel,
    ) {
        fun toResolved(hasOverrides: Boolean = false): ResolvedTheme = ResolvedTheme(
            sourceId = id,
            nameRes = nameRes,
            layout = layout,
            hasOverrides = hasOverrides,
            wellTop = wellTop,
            wellBottom = wellBottom,
            wellAmbient = wellAmbient,
            bezelOuter = bezelOuter,
            bezelInner = bezelInner,
            bezelHighlight = bezelHighlight,
            accent = accent,
            cruise = cruise,
            boost = boost,
            redline = redline,
            regen = regen,
            hv = hv,
            trackOff = trackOff,
            tickMinor = tickMinor,
            tickMajor = tickMajor,
            textHero = textHero,
            textSub = textSub,
            needleCore = needleCore,
            needleGlow = needleGlow,
            chipBg = chipBg,
            chipStroke = chipStroke,
            chipText = chipText,
            chipActiveBg = chipActiveBg,
            chipActiveGlow = chipActiveGlow,
            bloomStrength = bloomStrength.coerceIn(0.4f, 1.4f),
            scanlineAlpha = scanlineAlpha.coerceIn(0f, 0.35f),
            gridAlpha = gridAlpha.coerceIn(0f, 0.4f),
            vignettePulse = vignettePulse.coerceIn(0f, 0.8f),
            needleStyle = needleStyle,
            faceFinish = faceFinish,
            fxKind = fxKind,
            fxLevel = fxLevel,
            dial = DialFace.of(ColorUtils.blendARGB(wellTop, 0xFFFFFFFF.toInt(), 0.04f), textHero, textSub, tickMajor, redline, cruise, regen, hv, needleCore),
        )
    }

    /**
     * [t] drawn straight on a page of the colour [page]: the looks are made for a dark one. On a light page the background keeps
     * a trace of its hue, and what is written on it is darkened until it is read.
     */
    fun onPage(t: ResolvedTheme, page: Int): ResolvedTheme {
        val paper = page or (0xFF shl 24)
        if (ColorUtils.calculateLuminance(paper) < 0.35) return t
        fun ink(c: Int, contrast: Double = 4.5) = DialFace.onFace(c, paper, contrast + 0.7)
        fun shade(k: Float) = ColorUtils.blendARGB(paper, 0xFF000000.toInt(), k)
        val hsv = FloatArray(3); android.graphics.Color.colorToHSV(t.wellTop, hsv)
        val tint = ColorUtils.blendARGB(paper, android.graphics.Color.HSVToColor(floatArrayOf(hsv[0], hsv[1] * 0.16f, 1f)), 0.75f)
        // Near white between two colours says nothing on paper: the cruise's colour, deeper
        android.graphics.Color.colorToHSV(t.boost, hsv)
        val boost = if (hsv[1] < 0.2f) ColorUtils.blendARGB(t.cruise, 0xFF000000.toInt(), 0.5f) else t.boost
        return t.copy(
            wellTop = tint, wellBottom = tint, wellAmbient = ColorUtils.setAlphaComponent(t.wellAmbient, 24), bezelOuter = shade(0.22f), bezelInner = shade(0.08f), bezelHighlight = 0,
            accent = ink(t.accent), cruise = ink(t.cruise), boost = ink(boost), redline = ink(t.redline), regen = ink(t.regen), hv = ink(t.hv),
            trackOff = shade(0.13f), tickMinor = shade(0.38f), tickMajor = ink(t.tickMajor), textHero = ink(t.textHero, 9.0), textSub = ink(t.textSub, 5.5),
            needleCore = ink(t.needleCore), needleGlow = ink(t.needleGlow), chipBg = shade(0.05f), chipText = ink(t.chipText),
            scanlineAlpha = 0f, faceFinish = FaceFinish.OLED_PURE,
        )
    }

    /** Fully resolved theme snapshot ready for cross-fade lerp and rendering. */
    data class ResolvedTheme(
        val sourceId: Int,
        val nameRes: Int,
        val layout: ModeLayout,
        val hasOverrides: Boolean,
        val wellTop: Int,
        val wellBottom: Int,
        val wellAmbient: Int,
        val bezelOuter: Int,
        val bezelInner: Int,
        val bezelHighlight: Int,
        val accent: Int,
        val cruise: Int,
        val boost: Int,
        val redline: Int,
        val regen: Int,
        val hv: Int,
        val trackOff: Int,
        val tickMinor: Int,
        val tickMajor: Int,
        val textHero: Int,
        val textSub: Int,
        val needleCore: Int,
        val needleGlow: Int,
        val chipBg: Int,
        val chipStroke: Int,
        val chipText: Int,
        val chipActiveBg: Int,
        val chipActiveGlow: Int,
        val bloomStrength: Float,
        val scanlineAlpha: Float,
        val gridAlpha: Float,
        val vignettePulse: Float,
        val needleStyle: NeedleStyle,
        val faceFinish: FaceFinish,
        val fxKind: FxKind,
        val fxLevel: FxLevel,
        val dial: DialFace,
    )

    // -------------------------------------------------------------------------
    // 5 Handcrafted Drive-Mode Personalities
    // -------------------------------------------------------------------------

    private val SNOW_THEME = DriftGaugeTheme(
        id = MODE_SNOW,
        key = "snow",
        nameRes = R.string.sg_t_snow,
        layout = ModeLayout.SNOW_DIAL,
        wellTop = 0xFF0A1D32.toInt(),
        wellBottom = 0xFF040C16.toInt(),
        wellAmbient = 0x424CD8FF,
        bezelOuter = 0xFF1B3552.toInt(),
        bezelInner = 0xFF0B1A2B.toInt(),
        bezelHighlight = 0xD0D8F6FF.toInt(),
        accent = 0xFF7CE4FF.toInt(),
        cruise = 0xFF5AD6FF.toInt(),
        boost = 0xFFEAFBFF.toInt(),
        redline = 0xFFFF528B.toInt(),
        regen = 0xFF42FFE0.toInt(),
        hv = 0xFFB0EEFF.toInt(),
        trackOff = 0xFF172E44.toInt(),
        tickMinor = 0x739FD6EE,
        tickMajor = 0xFFF2FCFF.toInt(),
        textHero = 0xFFF7FDFF.toInt(),
        textSub = 0xFFB2DCEF.toInt(),
        needleCore = 0xFFFFFFFF.toInt(),
        needleGlow = 0xFF6AE4FF.toInt(),
        chipBg = 0xFF0E2033.toInt(),
        chipStroke = 0x8C7CE4FF.toInt(),
        chipText = 0xFFE6F7FF.toInt(),
        chipActiveBg = 0xFF144B68.toInt(),
        chipActiveGlow = 0xCC7CE4FF.toInt(),
        bloomStrength = 1.04f,
        scanlineAlpha = 0.0f,
        gridAlpha = 0.0f,
        vignettePulse = 0.26f,
        needleStyle = NeedleStyle.LASER_HALO,
        faceFinish = FaceFinish.SMOKED_GLASS,
        fxKind = FxKind.FROST,
        fxLevel = FxLevel.SUBTLE,
    )

    private val ECO_THEME = DriftGaugeTheme(
        id = MODE_ECO,
        key = "eco",
        nameRes = R.string.sg_t_eco,
        layout = ModeLayout.ECO_BALANCE,
        wellTop = 0xFF061B14.toInt(),
        wellBottom = 0xFF030B08.toInt(),
        wellAmbient = 0x3F00EB8C,
        bezelOuter = 0xFF123A2C.toInt(),
        bezelInner = 0xFF071913.toInt(),
        bezelHighlight = 0xC474FFCA.toInt(),
        accent = 0xFF00F08A.toInt(),
        cruise = 0xFF1FE896.toInt(),
        boost = 0xFFFFB300.toInt(),
        redline = 0xFFFF6D00.toInt(),
        regen = 0xFF00F5DF.toInt(),
        hv = 0xFF6BFFCC.toInt(),
        trackOff = 0xFF112B22.toInt(),
        tickMinor = 0x6E6AC9A3,
        tickMajor = 0xFFDBFFF1.toInt(),
        textHero = 0xFFF2FFF9.toInt(),
        textSub = 0xFF9DDCC1.toInt(),
        needleCore = 0xFFF2FFF9.toInt(),
        needleGlow = 0xFF00F08A.toInt(),
        chipBg = 0xFF0A2119.toInt(),
        chipStroke = 0x8C00F08A.toInt(),
        chipText = 0xFFE0FFEF.toInt(),
        chipActiveBg = 0xFF0C4D35.toInt(),
        chipActiveGlow = 0xCC00F08A.toInt(),
        bloomStrength = 0.96f,
        scanlineAlpha = 0.0f,
        gridAlpha = 0.07f,
        vignettePulse = 0.22f,
        needleStyle = NeedleStyle.SPLIT_HOLLOW,
        faceFinish = FaceFinish.SMOKED_GLASS,
        fxKind = FxKind.BIO_ORBS,
        fxLevel = FxLevel.SUBTLE,
    )

    private val NORMAL_THEME = DriftGaugeTheme(
        id = MODE_NORMAL,
        key = "normal",
        nameRes = R.string.sg_t_normal,
        layout = ModeLayout.NORMAL_ARC,
        wellTop = 0xFF0B1220.toInt(),
        wellBottom = 0xFF04070E.toInt(),
        wellAmbient = 0x2E00D9FF,
        bezelOuter = 0xFF1E293D.toInt(),
        bezelInner = 0xFF0C1321.toInt(),
        bezelHighlight = 0xB89EEBFF.toInt(),
        accent = 0xFF00D9FF.toInt(),
        cruise = 0xFF42E2FF.toInt(),
        boost = 0xFFEBF9FF.toInt(),
        redline = 0xFFFF3B5C.toInt(),
        regen = 0xFF00E6A8.toInt(),
        hv = 0xFF75C2FF.toInt(),
        trackOff = 0xFF182436.toInt(),
        tickMinor = 0x618AB0D4,
        tickMajor = 0xFFF2F8FF.toInt(),
        textHero = 0xFFFFFFFF.toInt(),
        textSub = 0xFFA6C0D8.toInt(),
        needleCore = 0xFFFFFFFF.toInt(),
        needleGlow = 0xFF00D9FF.toInt(),
        chipBg = 0xFF0F1828.toInt(),
        chipStroke = 0x8000D9FF.toInt(),
        chipText = 0xFFE6F4FF.toInt(),
        chipActiveBg = 0xFF0D415E.toInt(),
        chipActiveGlow = 0xBF00D9FF.toInt(),
        bloomStrength = 0.85f,
        scanlineAlpha = 0.0f,
        gridAlpha = 0.0f,
        vignettePulse = 0.0f,
        needleStyle = NeedleStyle.CLASSIC_TAPER,
        faceFinish = FaceFinish.OLED_PURE,
        fxKind = FxKind.NONE,
        fxLevel = FxLevel.OFF,
    )

    private val SPORT_THEME = DriftGaugeTheme(
        id = MODE_SPORT,
        key = "sport",
        nameRes = R.string.sg_t_sport,
        layout = ModeLayout.SPORT_IMPACT,
        wellTop = 0xFF1C080B.toInt(),
        wellBottom = 0xFF080203.toInt(),
        wellAmbient = 0x52FF2640,
        bezelOuter = 0xFF42161E.toInt(),
        bezelInner = 0xFF1A070B.toInt(),
        bezelHighlight = 0xD9FF7A59.toInt(),
        accent = 0xFFFF2640.toInt(),
        cruise = 0xFFFF7A1F.toInt(),
        boost = 0xFFFFC400.toInt(),
        redline = 0xFFFF142E.toInt(),
        regen = 0xFF00E5C4.toInt(),
        hv = 0xFFFF9642.toInt(),
        trackOff = 0xFF2D1216.toInt(),
        tickMinor = 0x7AD98A8E,
        tickMajor = 0xFFFFF1EF.toInt(),
        textHero = 0xFFFFFFFF.toInt(),
        textSub = 0xFFE8A9AF.toInt(),
        needleCore = 0xFFFFF4F0.toInt(),
        needleGlow = 0xFFFF2640.toInt(),
        chipBg = 0xFF210B0F.toInt(),
        chipStroke = 0xA6FF2640.toInt(),
        chipText = 0xFFFFECEC.toInt(),
        chipActiveBg = 0xFF6B0F1E.toInt(),
        chipActiveGlow = 0xE6FF2640.toInt(),
        bloomStrength = 1.28f,
        scanlineAlpha = 0.04f,
        gridAlpha = 0.06f,
        vignettePulse = 0.70f,
        needleStyle = NeedleStyle.KATANA_BLADE,
        faceFinish = FaceFinish.CARBON_WEAVE,
        fxKind = FxKind.EMBERS,
        fxLevel = FxLevel.ARCADE_MAX,
    )

    private val CUSTOM_THEME = DriftGaugeTheme(
        id = MODE_CUSTOM,
        key = "custom",
        nameRes = R.string.sg_t_custom,
        layout = ModeLayout.CUSTOM_DRIFT,
        wellTop = 0xFF1B0733.toInt(),
        wellBottom = 0xFF080214.toInt(),
        wellAmbient = 0x52FF2A9D,
        bezelOuter = 0xFF4D1470.toInt(),
        bezelInner = 0xFF1A072E.toInt(),
        bezelHighlight = 0xD900F2FF.toInt(),
        accent = 0xFFFF2A9D.toInt(),
        cruise = 0xFF00F2FF.toInt(),
        boost = 0xFFFF8C1A.toInt(),
        redline = 0xFFFF1F6A.toInt(),
        regen = 0xFF28F5E0.toInt(),
        hv = 0xFFC56CFF.toInt(),
        trackOff = 0xFF2B1047.toInt(),
        tickMinor = 0x78D982E6,
        tickMajor = 0xFFFFF0FA.toInt(),
        textHero = 0xFFFFFFFF.toInt(),
        textSub = 0xFFF2ADEB.toInt(),
        needleCore = 0xFFFFF5FD.toInt(),
        needleGlow = 0xFF00F2FF.toInt(),
        chipBg = 0xFF200938.toInt(),
        chipStroke = 0xBFFF2A9D.toInt(),
        chipText = 0xFFFFE8F9.toInt(),
        chipActiveBg = 0xFF630E4F.toInt(),
        chipActiveGlow = 0xE6FF2A9D.toInt(),
        bloomStrength = 1.38f,
        scanlineAlpha = 0.22f,
        gridAlpha = 0.30f,
        vignettePulse = 0.52f,
        needleStyle = NeedleStyle.TWIN_ARROW,
        faceFinish = FaceFinish.CRT_GRID,
        fxKind = FxKind.RETRO_GRID,
        fxLevel = FxLevel.ARCADE_MAX,
    )

    /** All 5 handcrafted drive-mode themes in `DriveSettings.DRIVE_MODES` order. */
    val ALL_MODES: List<DriftGaugeTheme> = listOf(
        SNOW_THEME,
        ECO_THEME,
        NORMAL_THEME,
        SPORT_THEME,
        CUSTOM_THEME,
    )

    /** Returns the authored theme for [driveMode]; null or unknown falls back to Normal. */
    fun modeFor(driveMode: Int?): DriftGaugeTheme = when (driveMode) {
        MODE_SNOW -> SNOW_THEME
        MODE_ECO -> ECO_THEME
        MODE_NORMAL -> NORMAL_THEME
        MODE_SPORT -> SPORT_THEME
        MODE_CUSTOM -> CUSTOM_THEME
        else -> NORMAL_THEME
    }

    /** [driveMode]'s look with the driver's changes, in every mode; null or unknown: Normal. */
    fun resolve(driveMode: Int?, look: GaugeLook = GaugeLook()): ResolvedTheme = look.resolve(driveMode)

    /**
     * Smoothly interpolates visual colors and float strengths between [a] and [b] at fraction [t].
     * Discrete layout/FX enums and identity metadata snap from [a] to [b] at `t >= 0.5f`.
     */
    fun lerp(a: ResolvedTheme, b: ResolvedTheme, t: Float): ResolvedTheme {
        val k = t.coerceIn(0f, 1f)
        if (k <= 0f) return a
        if (k >= 1f) return b
        val snap = if (k >= 0.5f) b else a
        return ResolvedTheme(
            sourceId = snap.sourceId,
            nameRes = snap.nameRes,
            layout = snap.layout,
            hasOverrides = snap.hasOverrides,
            wellTop = ColorUtils.blendARGB(a.wellTop, b.wellTop, k),
            wellBottom = ColorUtils.blendARGB(a.wellBottom, b.wellBottom, k),
            wellAmbient = ColorUtils.blendARGB(a.wellAmbient, b.wellAmbient, k),
            bezelOuter = ColorUtils.blendARGB(a.bezelOuter, b.bezelOuter, k),
            bezelInner = ColorUtils.blendARGB(a.bezelInner, b.bezelInner, k),
            bezelHighlight = ColorUtils.blendARGB(a.bezelHighlight, b.bezelHighlight, k),
            accent = ColorUtils.blendARGB(a.accent, b.accent, k),
            cruise = ColorUtils.blendARGB(a.cruise, b.cruise, k),
            boost = ColorUtils.blendARGB(a.boost, b.boost, k),
            redline = ColorUtils.blendARGB(a.redline, b.redline, k),
            regen = ColorUtils.blendARGB(a.regen, b.regen, k),
            hv = ColorUtils.blendARGB(a.hv, b.hv, k),
            trackOff = ColorUtils.blendARGB(a.trackOff, b.trackOff, k),
            tickMinor = ColorUtils.blendARGB(a.tickMinor, b.tickMinor, k),
            tickMajor = ColorUtils.blendARGB(a.tickMajor, b.tickMajor, k),
            textHero = ColorUtils.blendARGB(a.textHero, b.textHero, k),
            textSub = ColorUtils.blendARGB(a.textSub, b.textSub, k),
            needleCore = ColorUtils.blendARGB(a.needleCore, b.needleCore, k),
            needleGlow = ColorUtils.blendARGB(a.needleGlow, b.needleGlow, k),
            chipBg = ColorUtils.blendARGB(a.chipBg, b.chipBg, k),
            chipStroke = ColorUtils.blendARGB(a.chipStroke, b.chipStroke, k),
            chipText = ColorUtils.blendARGB(a.chipText, b.chipText, k),
            chipActiveBg = ColorUtils.blendARGB(a.chipActiveBg, b.chipActiveBg, k),
            chipActiveGlow = ColorUtils.blendARGB(a.chipActiveGlow, b.chipActiveGlow, k),
            bloomStrength = a.bloomStrength + (b.bloomStrength - a.bloomStrength) * k,
            scanlineAlpha = a.scanlineAlpha + (b.scanlineAlpha - a.scanlineAlpha) * k,
            gridAlpha = a.gridAlpha + (b.gridAlpha - a.gridAlpha) * k,
            vignettePulse = a.vignettePulse + (b.vignettePulse - a.vignettePulse) * k,
            needleStyle = snap.needleStyle,
            faceFinish = snap.faceFinish,
            fxKind = snap.fxKind,
            fxLevel = snap.fxLevel,
            dial = DialFace.lerp(a.dial, b.dial, k),
        )
    }

    /** Returns true if [a] and [b] produce identical rendered visuals (ignoring identity metadata). */
    fun sameVisuals(a: ResolvedTheme, b: ResolvedTheme): Boolean =
        a.layout == b.layout &&
            a.dial == b.dial &&
            a.fxLevel == b.fxLevel &&
            a.needleStyle == b.needleStyle &&
            a.faceFinish == b.faceFinish &&
            a.fxKind == b.fxKind &&
            a.wellTop == b.wellTop &&
            a.wellBottom == b.wellBottom &&
            a.wellAmbient == b.wellAmbient &&
            a.bezelOuter == b.bezelOuter &&
            a.bezelInner == b.bezelInner &&
            a.bezelHighlight == b.bezelHighlight &&
            a.accent == b.accent &&
            a.cruise == b.cruise &&
            a.boost == b.boost &&
            a.redline == b.redline &&
            a.regen == b.regen &&
            a.hv == b.hv &&
            a.trackOff == b.trackOff &&
            a.tickMinor == b.tickMinor &&
            a.tickMajor == b.tickMajor &&
            a.textHero == b.textHero &&
            a.textSub == b.textSub &&
            a.needleCore == b.needleCore &&
            a.needleGlow == b.needleGlow &&
            a.chipBg == b.chipBg &&
            a.chipStroke == b.chipStroke &&
            a.chipText == b.chipText &&
            a.chipActiveBg == b.chipActiveBg &&
            a.chipActiveGlow == b.chipActiveGlow &&
            a.bloomStrength == b.bloomStrength &&
            a.scanlineAlpha == b.scanlineAlpha &&
            a.gridAlpha == b.gridAlpha &&
            a.vignettePulse == b.vignettePulse
}
