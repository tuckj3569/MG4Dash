package app.mg4dash.ui

import androidx.core.graphics.ColorUtils

/**
 * What the power dials are made of, and the look they come with. Pure: no view here.
 * Each is only a starting point: see [GaugeLook].
 */
object DriftGaugeThemes {

    /** Drive mode IDs matching `DriveSettings.DRIVE_MODES`. */
    const val MODE_ECO = 2
    const val MODE_NORMAL = 3
    const val MODE_SPORT = 4
    const val MODE_SNOW = 6
    const val MODE_CUSTOM = 7
    val MODES = listOf(MODE_ECO, MODE_NORMAL, MODE_SPORT, MODE_SNOW, MODE_CUSTOM)

    /** How a power dial is drawn. */
    enum class ModeLayout {
        CUSTOM_DRIFT, NORMAL_ARC, WAVES
    }

    /** Procedural cockpit face texture finish layered inside the dark gauge well. */
    enum class FaceFinish {
        CRT_GRID,
        OLED_PURE
    }

    /** The share of the car's peak where a gauge gets red, and the share of that up to which it does not change. */
    const val RED = 0.8f
    const val CALM = 0.82f

    /** Between two colours by their hue: never through grey. */
    fun vivid(a: Int, b: Int, k: Float): Int {
        val x = FloatArray(3); val y = FloatArray(3); val out = FloatArray(3)
        ColorUtils.colorToHSL(a, x); ColorUtils.colorToHSL(b, y); ColorUtils.blendHSL(x, y, k, out)
        return ColorUtils.HSLToColor(out)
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

    /** The look one of the dials comes with. */
    data class DriftGaugeTheme(
        val layout: ModeLayout,
        val wellTop: Int,
        val wellBottom: Int,
        val wellAmbient: Int,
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
        val faceFinish: FaceFinish,
    ) {
        fun toResolved(): ResolvedTheme = ResolvedTheme(
            layout = layout,
            wellTop = wellTop,
            wellBottom = wellBottom,
            wellAmbient = wellAmbient,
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
            faceFinish = faceFinish,
        )
    }

    /**
     * [t] drawn straight on a page of the colour [page]: the looks are made for a dark one. On a light page the background keeps
     * a trace of its hue, and what is written on it is darkened until it is read.
     */
    fun onPage(t: ResolvedTheme, page: Int): ResolvedTheme {
        val paper = page or (0xFF shl 24)
        if (ColorUtils.calculateLuminance(paper) < 0.35) return t
        fun ink(c: Int, contrast: Double = 4.5) = onFace(c, paper, contrast + 0.7)
        fun shade(k: Float) = ColorUtils.blendARGB(paper, 0xFF000000.toInt(), k)
        val hsv = FloatArray(3); android.graphics.Color.colorToHSV(t.wellTop, hsv)
        val tint = ColorUtils.blendARGB(paper, android.graphics.Color.HSVToColor(floatArrayOf(hsv[0], hsv[1] * 0.16f, 1f)), 0.75f)
        // Near white between two colours says nothing on paper: the cruise's colour, deeper
        android.graphics.Color.colorToHSV(t.boost, hsv)
        val boost = if (hsv[1] < 0.2f) ColorUtils.blendARGB(t.cruise, 0xFF000000.toInt(), 0.5f) else t.boost
        return t.copy(
            wellTop = tint, wellBottom = tint, wellAmbient = ColorUtils.setAlphaComponent(t.wellAmbient, 24),
            accent = ink(t.accent), cruise = ink(t.cruise), boost = ink(boost), redline = ink(t.redline), regen = ink(t.regen), hv = ink(t.hv),
            trackOff = shade(0.13f), tickMinor = shade(0.38f), tickMajor = ink(t.tickMajor), textHero = ink(t.textHero, 9.0), textSub = ink(t.textSub, 5.5),
            needleCore = ink(t.needleCore), needleGlow = ink(t.needleGlow), chipBg = shade(0.05f), chipText = ink(t.chipText),
            scanlineAlpha = 0f, faceFinish = FaceFinish.OLED_PURE,
        )
    }

    /** Fully resolved theme snapshot ready for cross-fade lerp and rendering. */
    data class ResolvedTheme(
        val layout: ModeLayout,
        val wellTop: Int,
        val wellBottom: Int,
        val wellAmbient: Int,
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
        val faceFinish: FaceFinish,
        /** The small graph under the gauge. */
        val strip: Strip = Strip.OFF,
        /** The drive's highest power is pinned there. */
        val peak: Boolean = false,
    ) {
        /** Whether the gauge leaves room for something under it. */
        val under: Boolean get() = strip != Strip.OFF || peak

        /** The colour of the power [kw]: the drive mode's, then quickly the red zone's; the regeneration's below zero. */
        fun powerAt(kw: Float, scale: DriftGaugeMath.PowerScale): Int {
            val red = scale.peakKw * RED; val calm = red * CALM
            return when {
                kw < 0f -> regen
                kw <= calm -> cruise
                kw < red -> vivid(cruise, redline, (kw - calm) / (red - calm))
                else -> redline
            }
        }
    }

    // -------------------------------------------------------------------------
    // The drawn dials
    // -------------------------------------------------------------------------

    private val ARC = DriftGaugeTheme(
        layout = ModeLayout.NORMAL_ARC,
        wellTop = 0xFF0B1220.toInt(),
        wellBottom = 0xFF04070E.toInt(),
        wellAmbient = 0x2E00D9FF,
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
        faceFinish = FaceFinish.OLED_PURE,
    )

    private val DRIFT = DriftGaugeTheme(
        layout = ModeLayout.CUSTOM_DRIFT,
        wellTop = 0xFF1B0733.toInt(),
        wellBottom = 0xFF080214.toInt(),
        wellAmbient = 0x52FF2A9D,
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
        faceFinish = FaceFinish.CRT_GRID,
    )

    private val WAVES = DriftGaugeTheme(
        layout = ModeLayout.WAVES,
        wellTop = 0xFF090D15.toInt(),
        wellBottom = 0xFF03050A.toInt(),
        wellAmbient = 0x3C339DFF,
        accent = 0xFF339DFF.toInt(),
        cruise = 0xFF339DFF.toInt(),
        boost = 0xFF7DC0FF.toInt(),
        redline = 0xFFFF3B5C.toInt(),
        regen = 0xFF00E6A8.toInt(),
        hv = 0xFF75C2FF.toInt(),
        trackOff = 0xFF1B2432.toInt(),
        tickMinor = 0x669FB2CC,
        tickMajor = 0xFFE8EFF9.toInt(),
        textHero = 0xFFFFFFFF.toInt(),
        textSub = 0xFFA3B2C7.toInt(),
        needleCore = 0xFFFFFFFF.toInt(),
        needleGlow = 0xFF339DFF.toInt(),
        chipBg = 0xFF111826.toInt(),
        chipStroke = 0x80339DFF.toInt(),
        chipText = 0xFFE6F0FF.toInt(),
        chipActiveBg = 0xFF123A66.toInt(),
        chipActiveGlow = 0xBF339DFF.toInt(),
        bloomStrength = 1.2f,
        scanlineAlpha = 0.0f,
        gridAlpha = 0.0f,
        vignettePulse = 0.0f,
        faceFinish = FaceFinish.OLED_PURE,
    )

    private val DRAWN = listOf(ARC, DRIFT, WAVES).associate { it.layout to it.toResolved() }

    /** The look [layout] comes with. */
    fun design(layout: ModeLayout): ResolvedTheme = DRAWN.getValue(layout)

    /**
     * Smoothly interpolates visual colors and float strengths between [a] and [b] at fraction [t].
     * Discrete layout enums and identity metadata snap from [a] to [b] at `t >= 0.5f`.
     */
    fun lerp(a: ResolvedTheme, b: ResolvedTheme, t: Float): ResolvedTheme {
        val k = t.coerceIn(0f, 1f)
        if (k <= 0f) return a
        if (k >= 1f) return b
        val snap = if (k >= 0.5f) b else a
        return ResolvedTheme(
            layout = snap.layout,
            wellTop = ColorUtils.blendARGB(a.wellTop, b.wellTop, k),
            wellBottom = ColorUtils.blendARGB(a.wellBottom, b.wellBottom, k),
            wellAmbient = ColorUtils.blendARGB(a.wellAmbient, b.wellAmbient, k),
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
            faceFinish = snap.faceFinish,
            strip = b.strip,
            peak = b.peak,
        )
    }

    /** Returns true if [a] and [b] produce identical rendered visuals. */
    fun sameVisuals(a: ResolvedTheme, b: ResolvedTheme): Boolean =
        a.layout == b.layout &&
            a.faceFinish == b.faceFinish &&
            a.wellTop == b.wellTop &&
            a.wellBottom == b.wellBottom &&
            a.wellAmbient == b.wellAmbient &&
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
