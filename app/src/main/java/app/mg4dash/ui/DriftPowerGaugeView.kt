package app.mg4dash.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import androidx.core.graphics.ColorUtils
import app.mg4dash.R
import app.mg4dash.cluster.ClusterGaugeView
import app.mg4dash.ui.DriftGaugeMath.DriftGaugeTelemetry
import app.mg4dash.ui.DriftGaugeMath.PowerScale
import app.mg4dash.ui.DriftGaugeMath.VoltageRange
import app.mg4dash.ui.DriftGaugeThemes.ModeLayout
import app.mg4dash.ui.DriftGaugeThemes.ResolvedTheme
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The Vehicle page's power dials, six of them drawn here by [ResolvedTheme.layout] and the classic ones by [ClassicDials]:
 *  - [ModeLayout.NORMAL_ARC]: the power in large figures under a single band
 *  - [ModeLayout.ECO_BALANCE]: power and consumption side by side over a balance to keep in its sweet spot
 *  - [ModeLayout.SPORT_IMPACT]: very large figures under a 34-segment tachometer
 *  - [ModeLayout.SNOW_DIAL]: a precision dial over 250 degrees
 *  - [ModeLayout.CUSTOM_DRIFT]: an arcade cockpit, a boost arc between two slanted bars over a row of figures
 *  - [ModeLayout.WAVES]: the power in large figures inside two waves ([WaveDial]), which turn by themselves
 *
 * Nothing moves in the others but the values.
 */
class DriftPowerGaugeView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    /**
     * On the 7" cluster: the same gauge in a small square, straight on the instruments' own black. No background behind it,
     * nothing moving but the values, and what would be too small to read there is left out.
     */
    private val cluster: Boolean = false,
) : View(context, attrs) {

    var powerScale: PowerScale = PowerScale.forModel(64, false)
        set(v) {
            if (field != v) {
                field = v
                tickCacheDirty = true
                shadersDirty = true
                invalidate()
            }
        }

    var voltageRange: VoltageRange = VoltageRange.forModel(64)
        set(v) {
            if (field != v) {
                field = v
                shadersDirty = true
                invalidate()
            }
        }

    /** What is left of the neon halos: all of it (1) by day, less on the cluster at night. */
    internal var glow = 1f
        set(v) { if (field != v) { field = v; waves.glow = v; seatedFrom = null; invalidate() } }

    internal var staticForTest = false
    private val physics = DriftGaugePhysics()
    internal val motion = WaveMotion()
    private var telemetry = DriftGaugeTelemetry()
    private var lastFrameMs = 0L
    private var shadersDirty = true

    // Theme & cross-fade state (the first dial until a look is given)
    private var prevTheme: ResolvedTheme = DriftGaugeThemes.design(ModeLayout.NORMAL_ARC)
    internal var targetTheme: ResolvedTheme = prevTheme; private set
    private var activeTheme: ResolvedTheme = prevTheme
    private var themeFadeStartMs = 0L
    private var themeAnimating = false

    // Cached typefaces
    private val d = if (cluster) 1f else resources.displayMetrics.density
    private val sp = if (cluster) 1f else resources.displayMetrics.scaledDensity
    private val heroFont: Typeface = Themes.valueFont(context)
    private val medFont: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val boldFont: Typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)

    // Pre-allocated paints, paths, rects, scratch arrays & shader caches (zero GC in onDraw)
    private val fillP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokeP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val textP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        fontFeatureSettings = "tnum"
        textAlign = Paint.Align.CENTER
    }
    private val panelRect = RectF()
    private val rect = RectF()
    private val rect2 = RectF()
    private val path = Path()
    private val gradMatrix = Matrix()
    private val tmpPt = FloatArray(2)

    // Cached cockpit panel background gradient
    private var wellBgShader: LinearGradient? = null
    private var cachedWellW = 0f
    private var cachedWellH = 0f
    private var cachedWellTop = 0
    private var cachedWellBottom = 0

    // Cached circular pod radial shaders (two pods in ECO_BALANCE)
    private val podShaders = arrayOfNulls<RadialGradient>(2)
    private val podCx = FloatArray(2)
    private val podCy = FloatArray(2)
    private val podR = FloatArray(2)
    private val podInnerCol = IntArray(2)
    private val podOuterCol = IntArray(2)

    // Cached sweep gradient for NORMAL_ARC
    private var evSweepShader: SweepGradient? = null
    private var cachedEvCx = 0f
    private var cachedEvCy = 0f
    private var cachedEvR = 0f
    private var cachedEvCruise = 0
    private var cachedEvBoost = 0
    private var cachedEvRedline = 0
    private var cachedEvRegen = 0

    // Cached formatted scale & header strings to avoid allocations inside onDraw
    private var tickCacheDirty = true
    private var cachedRegenLabel = ""
    private var cachedDrawMaxLabel = ""
    private val cachedTachLabels = arrayOf("", "0", "", "")
    private val cachedTachVals = FloatArray(4)
    private var cachedPeakInt = -1
    private var cachedPeakFull = ""
    private var cachedPeakNum = "0"

    // Cached localized strings
    private val sPeak = context.getString(R.string.sg_peak_short)
    private val sRegen = context.getString(R.string.sg_regen_short)
    private val sPower = context.getString(R.string.ch_power)
    private val sReady = context.getString(R.string.ch_ready)
    private val sCharge = context.getString(R.string.charge_btn)
    private val sUnitKw = context.getString(R.string.sg_unit_kw)
    private val sInstant = context.getString(R.string.sg_cons_instant)
    private val sEcoSweet = context.getString(R.string.sg_eco_sweet)
    private val sEcoBalance = context.getString(R.string.sg_eco_balance)
    private val sEcoHeavy = context.getString(R.string.sg_eco_heavy)
    private val sEcoSweetCaps = sEcoSweet.uppercase(Locale.getDefault())
    private val sEcoBalanceCaps = sEcoBalance.uppercase(Locale.getDefault())
    private val sEcoHeavyCaps = sEcoHeavy.uppercase(Locale.getDefault())
    private val sRegenCaps = sRegen.uppercase(Locale.getDefault())
    private val sAmpsCaps = context.getString(R.string.sg_amps_short)

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        shadersDirty = true
    }

    override fun onDetachedFromWindow() {
        lastFrameMs = 0L
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != VISIBLE) lastFrameMs = 0L
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE) lastFrameMs = 0L
    }

    /**
     * Applies a resolved drive-mode (or Custom) theme with an optional smooth ~320ms cross-fade
     * across colors, glow strengths, and surface parameters.
     */
    fun setTheme(theme: ResolvedTheme, animate: Boolean = true) {
        if (theme == targetTheme) return
        val canAnimate = animate &&
            !staticForTest &&
            isAttachedToWindow &&
            windowVisibility == VISIBLE &&
            visibility == VISIBLE

        if (!canAnimate) {
            prevTheme = theme
            targetTheme = theme
            activeTheme = theme
            themeAnimating = false
            themeFadeStartMs = 0L
            shadersDirty = true
            if (isAttachedToWindow && visibility == VISIBLE && windowVisibility == VISIBLE) {
                invalidate()
            }
            return
        }

        if (DriftGaugeThemes.sameVisuals(targetTheme, theme)) {
            targetTheme = theme
            if (!themeAnimating) {
                activeTheme = theme
                invalidate()
            }
            return
        }

        prevTheme = activeTheme
        targetTheme = theme
        themeFadeStartMs = SystemClock.uptimeMillis()
        themeAnimating = true
        shadersDirty = true
        postInvalidateOnAnimation()
    }

    /** Deterministic theme snap hook for Robolectric screenshot rendering. */
    internal fun setThemeForTest(theme: ResolvedTheme) {
        staticForTest = true
        lastFrameMs = 0L
        prevTheme = theme
        targetTheme = theme
        activeTheme = theme
        themeAnimating = false
        themeFadeStartMs = 0L
        shadersDirty = true
        invalidate()
    }

    fun updateTelemetry(next: DriftGaugeTelemetry) {
        telemetry = next
        next.kw?.let { kw ->
            if (!next.plugged) {
                val widened = powerScale.widenFor(kw)
                if (widened != powerScale) powerScale = widened
            }
        }
        next.volts?.let { v ->
            val widened = voltageRange.widenFor(v)
            if (widened != voltageRange) voltageRange = widened
        }
        physics.update(next.kw, next.volts, next.consPer100, next.plugged, next.charging)
        updateAccessibility()
        if (!staticForTest) postInvalidateOnAnimation()
    }

    fun resetSessionPeaks() {
        physics.resetSessionPeaks()
        cachedPeakInt = -1
        invalidate()
    }

    /** Deterministic snap hook for unit tests & screenshot renders (bypasses damping). */
    internal fun setSnapshotForTest(
        t: DriftGaugeTelemetry,
        peakDrawKw: Float = 0f,
    ) {
        staticForTest = true
        lastFrameMs = 0L
        telemetry = t
        t.kw?.let { if (!t.plugged) powerScale = powerScale.widenFor(it) }
        t.volts?.let { voltageRange = voltageRange.widenFor(it) }
        physics.snap(
            kw = DriftGaugeMath.shownKw(t.kw, t.plugged, t.charging),
            volts = t.volts,
            consPer100 = t.consPer100,
            peakDrawKw = peakDrawKw,
        )
        motion.snap(signedKw(), powerScale)
        tickCacheDirty = true
        shadersDirty = true
        updateAccessibility()
        invalidate()
    }

    internal val currentShownKw: Float get() = physics.shownKw

    private fun ensureScaleStringCache() {
        if (!tickCacheDirty) return
        tickCacheDirty = false
        cachedRegenLabel = "−${powerScale.maxRegenKw.toInt()}"
        cachedDrawMaxLabel = "+${powerScale.maxDrawKw.toInt()}"
        val halfDraw = (powerScale.maxDrawKw * 0.5f).roundToInt()
        cachedTachVals[0] = -powerScale.maxRegenKw
        cachedTachVals[1] = 0f
        cachedTachVals[2] = powerScale.maxDrawKw * 0.5f
        cachedTachVals[3] = powerScale.maxDrawKw
        cachedTachLabels[0] = cachedRegenLabel
        cachedTachLabels[1] = "0"
        cachedTachLabels[2] = "$halfDraw"
        cachedTachLabels[3] = cachedDrawMaxLabel
    }

    private fun ensurePeakStringCache(peakKw: Float) {
        val key = (peakKw * 10f).roundToInt()
        if (key == cachedPeakInt) return
        cachedPeakInt = key
        val fmt = DriftGaugeMath.formatKw(peakKw)
        cachedPeakNum = fmt
        cachedPeakFull = "$sPeak $fmt $sUnitKw"
    }

    private fun updateAccessibility() {
        val parts = mutableListOf<String>()
        val kwTxt = telemetry.kw?.let { "${DriftGaugeMath.formatKw(DriftGaugeMath.shownKw(it, telemetry.plugged, telemetry.charging))} $sUnitKw" } ?: "—"
        parts += "${context.getString(R.string.sg_title)}: $kwTxt"
        telemetry.consPer100?.let {
            val miles = app.mg4dash.system.Units.miles(context)
            parts += "${DriftGaugeMath.formatConsNumber(it, miles)} ${consUnitShort(miles)}"
        }
        contentDescription = parts.joinToString(", ")
    }

    /**
     * [txt] at the smallest size allowed, never made smaller: cut with an ellipsis when wider than [maxW]. On the cluster half a
     * word is worse than none: it is left out, its place, its unit and its colour say as much.
     */
    private fun small(txt: String, maxW: Float = Float.MAX_VALUE): String {
        textP.textSize = MIN_TEXT_SP * sp
        return if (textP.measureText(txt) <= maxW) txt else if (cluster) ""
        else android.text.TextUtils.ellipsize(txt, android.text.TextPaint(textP), maxW, android.text.TextUtils.TruncateAt.END).toString()
    }

    /** A word in capitals, in small letters: narrower. */
    private fun titled(txt: String) = txt.lowercase(Locale.getDefault()).replaceFirstChar { it.titlecase(Locale.getDefault()) }

    /** The first of [options] that fits [maxW], else the last one. */
    private fun fitting(maxW: Float, vararg options: String): String {
        textP.textSize = MIN_TEXT_SP * sp
        return options.firstOrNull { textP.measureText(it) <= maxW } ?: small(options.last(), maxW)
    }

    /** The width free for a text at [dy] from the centre of a dial of inner radius [r]. */
    private fun chord(r: Float, dy: Float) = 2f * kotlin.math.sqrt((r * r - dy * dy).coerceAtLeast(1f))

    private fun consUnitShort(miles: Boolean) = if (miles) "mi/kWh" else "kWh/100"

    private fun drawColorFor(kw: Float, theme: ResolvedTheme): Int = when {
        kw < -0.5f -> theme.regen
        kw >= powerScale.peakKw * 0.80f -> theme.redline
        kw > powerScale.continuousKw -> theme.boost
        abs(kw) <= 0.5f -> theme.textSub
        else -> theme.cruise
    }

    private fun needleGlowFor(kw: Float, theme: ResolvedTheme): Int = when {
        kw < -0.5f -> theme.regen
        kw >= powerScale.peakKw * 0.80f -> theme.redline
        kw > powerScale.continuousKw -> theme.boost
        else -> theme.needleGlow
    }

    private fun powerFractionOf(kw: Float): Float =
        if (kw >= 0f) (kw / powerScale.maxDrawKw.coerceAtLeast(1f)).coerceIn(0f, 1.2f)
        else (-kw / powerScale.maxRegenKw.coerceAtLeast(1f)).coerceIn(0f, 1f) * 0.65f

    private fun redlineAmountOf(kw: Float): Float {
        if (telemetry.plugged || powerScale.peakKw <= 1f) return 0f
        val start = powerScale.peakKw * 0.72f
        val full = powerScale.peakKw * 0.96f
        return ((kw - start) / (full - start).coerceAtLeast(1f)).coerceIn(0f, 1f)
    }

    override fun onDraw(canvas: Canvas) {
        if (width <= 1 || height <= 1) return
        // The cluster's square is drawn as a small pane, then brought to its size
        val w = if (cluster) CLUSTER_SPACE else width.toFloat()
        val h = if (cluster) CLUSTER_SPACE else height.toFloat()

        val now = SystemClock.uptimeMillis()
        var keepAnimating = false
        if (!staticForTest) {
            val dt = if (lastFrameMs == 0L) 0.016f else ((now - lastFrameMs) / 1000f).coerceIn(0f, 0.1f)
            lastFrameMs = now
            keepAnimating = physics.step(dt)
            if (activeTheme.layout == ModeLayout.WAVES) motion.step(signedKw(), dt, powerScale)

            if (themeAnimating) {
                val rawT = ((now - themeFadeStartMs).toFloat() / THEME_FADE_MS).coerceIn(0f, 1f)
                val eased = 1f - (1f - rawT) * (1f - rawT) * (1f - rawT)
                activeTheme = if (rawT >= 1f) {
                    themeAnimating = false
                    targetTheme
                } else {
                    keepAnimating = true
                    DriftGaugeThemes.lerp(prevTheme, targetTheme, eased)
                }
            }
        }

        val theme = seated(activeTheme)
        ensureScaleStringCache()

        val displayKw = physics.shownKw
        val displayCons = physics.shownCons ?: telemetry.consPer100

        if (physics.sessionPeakKw > 1f) ensurePeakStringCache(physics.sessionPeakKw)

        val save = canvas.save()
        if (cluster) {
            // The instruments' own black also hides the car's tile underneath
            canvas.drawColor(ClusterGaugeView.CLUSTER_BG)
            val side = min(width, height).toFloat()
            canvas.translate((width - side) / 2f, (height - side) / 2f)
            canvas.scale(side / CLUSTER_SPACE, side / CLUSTER_SPACE)
        } else if (theme.layout == ModeLayout.WAVES) {
            waves.background(canvas, w, h, motion, theme)
        } else {
            // The background, melting into the page: no frame, no name, nothing to touch. Everything is set in the settings
            edges.draw(canvas, w, h) { drawBackground(canvas, w, h, theme, powerFractionOf(displayKw), redlineAmountOf(displayKw)) }
        }

        when (theme.layout) {
            ModeLayout.NORMAL_ARC -> drawNormalArc(canvas, w, h, displayKw, displayCons, theme)
            ModeLayout.ECO_BALANCE -> drawEcoBalance(canvas, w, h, displayKw, displayCons, theme)
            ModeLayout.SPORT_IMPACT -> drawSportImpact(canvas, w, h, displayKw, displayCons, theme)
            ModeLayout.SNOW_DIAL -> drawSnowDial(canvas, w, h, displayKw, displayCons, theme)
            ModeLayout.CUSTOM_DRIFT -> drawCustomDrift(canvas, w, h, displayKw, displayCons, theme)
            ModeLayout.WAVES -> drawWaves(canvas, w, h, displayKw, theme)
            else -> drawClassic(canvas, w, h, displayKw, physics.shownVolts, displayCons, theme)
        }
        canvas.restoreToCount(save)

        shadersDirty = false

        // Drawn again only while a value or the look is still on its way; the waves always, at half the pace while they
        // are calm, those of both sides in the same frame
        if (!staticForTest) {
            if (theme.layout == ModeLayout.WAVES) { if (themeAnimating || motion.quick || abs(physics.targetKw - physics.shownKw) > 2f) postInvalidateOnAnimation() else postInvalidateDelayed(CALM_FRAME_MS - now % CALM_FRAME_MS) }
            else if (keepAnimating) postInvalidateOnAnimation() else lastFrameMs = 0L
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    // The waves
    // ─────────────────────────────────────────────────────────────────────────

    private val waves = WaveDial(cluster)

    /** The power shown, below zero for the regeneration and for what a charge brings in. */
    private fun signedKw() = if (telemetry.charging) -physics.shownKw else physics.shownKw

    /** The figures alone in the middle: what it is doing, the power, then its unit. */
    private fun drawWaves(c: Canvas, w: Float, h: Float, kw: Float, theme: ResolvedTheme) {
        val signed = signedKw()
        waves.rings(c, w, h, signed, motion, theme, powerScale)

        val cx = w / 2f; val cy = h / 2f; val r = waves.radius(w, h); val free = r * WaveDial.FREE
        val colour = if (signed < -0.5f) theme.regen else if (signed > 0.5f) theme.cruise else theme.textSub
        val word = if (telemetry.charging) sCharge else if (kw < -0.5f) sRegen else if (kw <= 0.5f) sReady else sPower
        val size = r * 0.47f; val base = cy + size * 0.33f

        textP.textAlign = Paint.Align.CENTER
        textP.typeface = boldFont; textP.color = theme.textHero; textP.textSize = size
        c.drawText(DriftGaugeMath.formatPower(if (telemetry.kw == null && !staticForTest) null else kw), cx, base, textP)

        val wordY = base - size * 0.72f - r * 0.075f
        textP.color = colour
        c.drawText(fitting(chord(free, cy - wordY + 14f * d), word, titled(word)), cx, wordY, textP)

        // Clear of the decimal comma, which goes under the line
        textP.typeface = medFont; textP.textSize = MIN_TEXT_SP * sp; textP.color = theme.textSub
        c.drawText(sUnitKw, cx, base + size * 0.21f + 18f * d, textP)
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Shared Themed Cockpit Panel Base
    // ─────────────────────────────────────────────────────────────────────────

    private val classic = ClassicDials()
    private var classicFrom: ResolvedTheme? = null
    private lateinit var classicBeside: DriftGaugeThemes.DialFace

    /** The classic dials, and what is written beside them on the background. */
    private fun drawClassic(c: Canvas, w: Float, h: Float, kw: Float, volts: Float?, cons: Float?, theme: ResolvedTheme) {
        if (classicFrom != theme) {
            classicFrom = theme
            classicBeside = theme.dial.over(if (cluster) page else theme.wellTop)
        }
        val known = telemetry.kw != null || staticForTest
        val miles = app.mg4dash.system.Units.miles(context)
        val number = DriftGaugeMath.formatPower(if (known) kw else null)
        classic.draw(
            c, theme.layout, theme.dial, classicBeside, theme.needleStyle,
            ClassicDials.Reading(
                kw = kw, value = if (known && kw < -0.5f) "−$number" else number, unit = sUnitKw,
                second = if (telemetry.charging) sCharge else null,
                scale = powerScale,
                cons = cons?.takeIf { it.isFinite() }?.let { if (!miles) it else if (it <= 0.5f) 8f else (100f / 1.609344f) / it }, consText = DriftGaugeMath.formatConsNumber(cons, miles), consUnit = consUnitShort(miles), miles = miles,
                volts = volts, voltsText = DriftGaugeMath.formatVolts(volts, 0), range = voltageRange,
            ),
            ClassicDials.Place(w, h, MIN_TEXT_SP * sp, d, cluster),
        )
    }

    /** The page the gauge is drawn on, and the look made for it. */
    private val page = if (cluster) ClusterGaugeView.CLUSTER_BG else Themes.color(context, R.color.bg_bottom)
    private val edges = EdgeFade()
    private var seatedFrom: ResolvedTheme? = null
    private lateinit var seatedTheme: ResolvedTheme
    private fun seated(t: ResolvedTheme): ResolvedTheme {
        if (seatedFrom != t) { seatedFrom = t; seatedTheme = DriftGaugeThemes.onPage(t, page).let { if (glow == 1f) it else it.copy(bloomStrength = it.bloomStrength * glow) } }
        return seatedTheme
    }

    private fun drawBackground(c: Canvas, w: Float, h: Float, theme: ResolvedTheme, powerFrac: Float, redlineAmt: Float) {
        panelRect.set(0f, 0f, w, h)

        if (shadersDirty || wellBgShader == null ||
            cachedWellW != w || cachedWellH != h ||
            cachedWellTop != theme.wellTop || cachedWellBottom != theme.wellBottom
        ) {
            cachedWellW = w
            cachedWellH = h
            cachedWellTop = theme.wellTop
            cachedWellBottom = theme.wellBottom
            wellBgShader = LinearGradient(
                0f, panelRect.top, 0f, panelRect.bottom,
                theme.wellTop, theme.wellBottom,
                Shader.TileMode.CLAMP,
            )
        }

        fillP.shader = wellBgShader
        fillP.alpha = 255
        c.drawRect(panelRect, fillP)
        fillP.shader = null

        DriftGaugeEffects.drawFaceOverlay(
            canvas = c,
            rect = panelRect,
            cornerRadius = 0f,
            theme = theme,
            powerFrac = powerFrac,
            redlineAmt = redlineAmt,
            density = d,
        )
    }

    // ─────────────────────────────────────────────────────────────────────────
    // LAYOUT 1: NORMAL_ARC (Ultra-Clean Plain kW Hero + Single Luminous Band)
    // ─────────────────────────────────────────────────────────────────────────

    private fun drawNormalArc(
        c: Canvas, w: Float, h: Float,
        kw: Float, cons: Float?,
        theme: ResolvedTheme,
    ) {
        val cx = w * 0.50f
        val cy = h * 0.53f
        val r = min(w * 0.42f, h * 0.445f)
        val startDeg = 152f
        val zeroDeg = 192f
        val drawSweep = 196f
        val regenSweep = 40f
        val strokeW = r * 0.115f

        if (shadersDirty || evSweepShader == null ||
            cachedEvCx != cx || cachedEvCy != cy || cachedEvR != r ||
            cachedEvCruise != theme.cruise || cachedEvBoost != theme.boost ||
            cachedEvRedline != theme.redline || cachedEvRegen != theme.regen
        ) {
            cachedEvCx = cx
            cachedEvCy = cy
            cachedEvR = r
            cachedEvCruise = theme.cruise
            cachedEvBoost = theme.boost
            cachedEvRedline = theme.redline
            cachedEvRegen = theme.regen
            val sg = SweepGradient(
                cx, cy,
                intArrayOf(theme.cruise, theme.boost, theme.redline, theme.redline, theme.regen, theme.cruise),
                floatArrayOf(0f, 0.30f, 0.48f, 0.55f, 0.62f, 1f),
            )
            gradMatrix.setRotate(zeroDeg, cx, cy)
            sg.setLocalMatrix(gradMatrix)
            evSweepShader = sg
        }

        // Sleek dark base band
        rect.set(cx - r, cy - r, cx + r, cy + r)
        strokeP.shader = null
        strokeP.strokeCap = Paint.Cap.ROUND
        strokeP.strokeWidth = strokeW
        strokeP.color = theme.trackOff
        c.drawArc(rect, startDeg, regenSweep + drawSweep, false, strokeP)

        fun angFor(v: Float) = if (v >= 0f) {
            zeroDeg + (v / powerScale.maxDrawKw.coerceAtLeast(1f)).coerceIn(0f, 1f) * drawSweep
        } else {
            zeroDeg - (-v / powerScale.maxRegenKw.coerceAtLeast(1f)).coerceIn(0f, 1f) * regenSweep
        }

        val activeColor = drawColorFor(kw, theme)
        val tipDeg = angFor(kw)
        if (abs(kw) > 0.3f) {
            val sweepDeg = tipDeg - zeroDeg
            // Single refined luminous halo (clean, zero clutter)
            DriftGaugeEffects.drawBloomArc(
                canvas = c,
                oval = rect,
                startAngle = zeroDeg,
                sweepAngle = sweepDeg,
                strokeWidth = strokeW,
                color = activeColor,
                bloomStrength = theme.bloomStrength * 0.92f,
                strokeCap = Paint.Cap.ROUND,
            )
            strokeP.strokeCap = Paint.Cap.ROUND
            strokeP.strokeWidth = strokeW * 0.90f
            if (kw > 0f) {
                strokeP.shader = evSweepShader
            } else {
                strokeP.shader = null
                strokeP.color = theme.regen
            }
            c.drawArc(rect, zeroDeg, sweepDeg, false, strokeP)
            strokeP.shader = null

            // Clean luminous tip orb
            val tipRad = Math.toRadians(tipDeg.toDouble())
            val tx = cx + cos(tipRad).toFloat() * r
            val ty = cy + sin(tipRad).toFloat() * r
            fillP.color = ColorUtils.setAlphaComponent(activeColor, 80)
            c.drawCircle(tx, ty, strokeW * 1.15f, fillP)
            fillP.color = Color.WHITE
            c.drawCircle(tx, ty, strokeW * 0.38f, fillP)
        }

        // Minimal crisp zero tick hairline
        val zRad = Math.toRadians(zeroDeg.toDouble())
        strokeP.strokeCap = Paint.Cap.ROUND
        strokeP.strokeWidth = 2.0f * d
        strokeP.color = ColorUtils.setAlphaComponent(theme.textHero, 185)
        c.drawLine(
            cx + cos(zRad).toFloat() * (r - strokeW * 0.78f),
            cy + sin(zRad).toFloat() * (r - strokeW * 0.78f),
            cx + cos(zRad).toFloat() * (r + strokeW * 0.78f),
            cy + sin(zRad).toFloat() * (r + strokeW * 0.78f),
            strokeP,
        )

        // Huge ultra-clean plain centered hero kW readout
        drawPowerCenterText(
            c, cx, cy + r * 0.02f, r * 1.24f, kw, theme,
            heroMaxSp = 84f * sp,
        )

        drawConsPill(c, cx, cy + r * 0.67f, w - 40f * d, 36f * d, cons, theme)
    }

    // ─────────────────────────────────────────────────────────────────────────
    // LAYOUT 2: ECO_BALANCE (Efficiency Pods + Live Sweet-Spot Balance Game)
    // ─────────────────────────────────────────────────────────────────────────

    private fun drawEcoBalance(
        c: Canvas, w: Float, h: Float,
        kw: Float, cons: Float?,
        theme: ResolvedTheme,
    ) {
        val podCy = h * 0.385f
        val podR = min(w * 0.22f, h * 0.30f)
        drawEcoPowerPod(c, slot = 0, cx = w * 0.258f, cy = podCy, r = podR, kw = kw, theme = theme)
        drawEcoConsDeltaPod(c, slot = 1, cx = w * 0.742f, cy = podCy, r = podR, cons = cons, theme = theme)

        // Prominent lower interactive Eco Balance Game deck
        drawEcoBalanceBarDeck(c, 14f * d, h * 0.715f, w - 14f * d, h - 10f * d, kw, theme)
    }

    private fun drawEcoPowerPod(
        c: Canvas, slot: Int, cx: Float, cy: Float, r: Float,
        kw: Float,
        theme: ResolvedTheme,
    ) {
        drawDialWell(c, slot = slot, cx = cx, cy = cy, r = r, theme = theme, warnRim = kw > ECO_SWEET_MAX_KW * 2f)

        val trackR = r * 0.82f
        val trackW = r * 0.11f
        rect.set(cx - trackR, cy - trackR, cx + trackR, cy + trackR)

        // Base off track
        strokeP.strokeCap = Paint.Cap.BUTT
        strokeP.strokeWidth = trackW
        strokeP.color = theme.trackOff
        c.drawArc(rect, DEFI_ZERO_DEG - DEFI_REGEN_SWEEP, DEFI_REGEN_SWEEP + DEFI_DRAW_SWEEP, false, strokeP)

        // Highlighted green SWEET SPOT band (0..20 kW)
        val sweetEndDeg = powerAngleDefi(ECO_SWEET_MAX_KW.coerceAtMost(powerScale.maxDrawKw))
        val sweetR = trackR + trackW * 0.02f
        rect2.set(cx - sweetR, cy - sweetR, cx + sweetR, cy + sweetR)
        DriftGaugeEffects.drawBloomArc(
            canvas = c,
            oval = rect2,
            startAngle = DEFI_ZERO_DEG,
            sweepAngle = (sweetEndDeg - DEFI_ZERO_DEG).coerceAtLeast(6f),
            strokeWidth = trackW * 1.18f,
            color = ColorUtils.setAlphaComponent(theme.accent, 110),
            bloomStrength = theme.bloomStrength * 0.72f,
            strokeCap = Paint.Cap.BUTT,
        )

        // Active eco arc
        val activeCol = when {
            kw < -0.5f -> theme.regen
            kw <= ECO_SWEET_MAX_KW -> theme.accent
            else -> theme.boost
        }
        if (abs(kw) > 0.3f) {
            val sweep = powerAngleDefi(kw) - DEFI_ZERO_DEG
            DriftGaugeEffects.drawBloomArc(
                canvas = c,
                oval = rect,
                startAngle = DEFI_ZERO_DEG,
                sweepAngle = sweep,
                strokeWidth = trackW,
                color = activeCol,
                strokeCap = Paint.Cap.BUTT,
            )
        }

        // Crisp 0 & 20kW sweet-spot ticks
        drawThinTickNeedle(c, cx, cy, r * 0.73f, r * 0.91f, DEFI_ZERO_DEG, 2.0f * d, theme.tickMajor)
        drawThinTickNeedle(c, cx, cy, r * 0.75f, r * 0.91f, sweetEndDeg, 2.0f * d, theme.accent)

        DriftGaugeEffects.drawRimNeedle(
            canvas = c,
            cx = cx,
            cy = cy,
            innerR = r * 0.72f,
            outerR = r * 0.92f,
            angleRad = Math.toRadians(powerAngleDefi(kw).toDouble()).toFloat(),
            coreColor = theme.needleCore,
            glowColor = activeCol,
            style = theme.needleStyle,
            density = d,
        )

        drawPowerCenterText(c, cx, cy - r * 0.02f, r * 0.95f, kw, theme, room = r * 0.70f)
    }

    private fun drawEcoConsDeltaPod(
        c: Canvas, slot: Int, cx: Float, cy: Float, r: Float,
        cons: Float?, theme: ResolvedTheme,
    ) {
        val startDeg = 140f
        val sweepDeg = 260f
        drawDialWell(c, slot = slot, cx = cx, cy = cy, r = r, theme = theme, warnRim = false)

        val trackR = r * 0.82f
        val trackW = r * 0.11f
        rect.set(cx - trackR, cy - trackR, cx + trackR, cy + trackR)
        strokeP.strokeCap = Paint.Cap.BUTT
        strokeP.strokeWidth = trackW
        strokeP.color = theme.trackOff
        c.drawArc(rect, startDeg, sweepDeg, false, strokeP)

        val miles = app.mg4dash.system.Units.miles(context)
        if (cons != null && cons.isFinite()) {
            val frac = DriftGaugeMath.consToFraction(cons, miles)
            val ang = startDeg + frac * sweepDeg
            val col = when {
                !miles && cons < 0f -> theme.regen
                !miles && cons > 20f -> theme.boost
                miles && frac < 0.35f -> theme.boost
                else -> theme.accent
            }
            DriftGaugeEffects.drawBloomArc(
                canvas = c,
                oval = rect,
                startAngle = startDeg,
                sweepAngle = (ang - startDeg).coerceAtLeast(2f),
                strokeWidth = trackW,
                color = col,
                strokeCap = Paint.Cap.BUTT,
            )
            DriftGaugeEffects.drawRimNeedle(
                canvas = c,
                cx = cx,
                cy = cy,
                innerR = r * 0.72f,
                outerR = r * 0.92f,
                angleRad = Math.toRadians(ang.toDouble()).toFloat(),
                coreColor = theme.needleCore,
                glowColor = col,
                style = theme.needleStyle,
                density = d,
            )
        }

        // Trip average target tick
        telemetry.tripAvgPer100?.let { avg ->
            val avgAng = startDeg + DriftGaugeMath.consToFraction(avg, miles) * sweepDeg
            drawThinTickNeedle(c, cx, cy, r * 0.72f, r * 0.90f, avgAng, 2.2f * d, theme.textHero)
        }

        // Source header inside top of pod
        textP.typeface = boldFont
        textP.color = theme.accent
        textP.textAlign = Paint.Align.CENTER
        c.drawText(fitting(chord(r * 0.74f, r * 0.50f), sInstant.caps(context), sInstant), cx, cy - r * 0.31f, textP)
        textP.letterSpacing = 0f

        val numStr = DriftGaugeMath.formatConsNumber(cons, miles)
        textP.typeface = heroFont
        textP.textSize = (r * 0.37f).coerceIn(MIN_TEXT_SP * sp, 36f * sp)
        textP.color = if (!miles && (cons ?: 0f) < -0.1f) theme.regen else theme.textHero
        val baseY = cy + textP.textSize * 0.32f
        c.drawText(numStr, cx, baseY, textP)

        textP.typeface = medFont
        textP.color = theme.textSub
        c.drawText(small(consUnitShort(miles), r * 1.4f), cx, baseY + 22f * d, textP)

        // Live Trip Average Delta badge inside lower chord!
        val avg = telemetry.tripAvgPer100
        if (cons != null && cons.isFinite() && avg != null && avg.isFinite() && avg > 0.5f) {
            val deltaTxt: String
            val better: Boolean
            if (!miles) {
                val delta = cons - avg
                better = delta <= 0.1f
                val sign = if (delta >= 0f) "+" else "−"
                deltaTxt = "$sign${String.format(Locale.getDefault(), "%.1f", abs(delta))}"
            } else {
                val curMi = if (cons <= 0.5f) 8f else 62.1371f / cons
                val avgMi = 62.1371f / avg
                val delta = curMi - avgMi
                better = delta >= -0.05f
                val sign = if (delta >= 0f) "+" else "−"
                deltaTxt = "$sign${String.format(Locale.getDefault(), "%.1f", abs(delta))}"
            }
            textP.typeface = boldFont
            textP.color = if (better) theme.accent else theme.boost
            c.drawText(small(deltaTxt), cx, baseY + 44f * d, textP)
        }

    }

    private fun drawEcoBalanceBarDeck(
        c: Canvas, l: Float, t: Float, r: Float, b: Float,
        kw: Float, theme: ResolvedTheme,
    ) {
        val pad = 16f * d
        val barL = l + pad
        val barR = r - pad
        val barW = (barR - barL).coerceAtLeast(40f)
        val deckH = b - t

        // Determine Eco balance state
        val stateLabel: String
        val stateColor: Int
        when {
            telemetry.charging -> {
                stateLabel = sCharge
                stateColor = theme.regen
            }
            kw < -0.5f -> {
                stateLabel = sRegenCaps
                stateColor = theme.regen
            }
            kw <= ECO_SWEET_MAX_KW -> {
                stateLabel = sEcoSweetCaps
                stateColor = theme.accent
            }
            else -> {
                stateLabel = sEcoHeavyCaps
                stateColor = theme.boost
            }
        }

        // Top row: BALANCE title left + glowing status pill right
        textP.textAlign = Paint.Align.LEFT
        textP.typeface = boldFont
        textP.textSize = MIN_TEXT_SP * sp
        textP.color = theme.textSub
        c.drawText(sEcoBalanceCaps, barL, t + 25f * d, textP)
        textP.letterSpacing = 0f

        // Right status pill
        textP.typeface = boldFont
        textP.textSize = MIN_TEXT_SP * sp
        val stw = textP.measureText(stateLabel)
        val pw = stw + 20f * d
        val ph = 28f * d
        val py = t + 19f * d
        rect2.set(barR - pw, py - ph / 2f, barR, py + ph / 2f)
        fillP.color = ColorUtils.setAlphaComponent(stateColor, 48)
        c.drawRoundRect(rect2, ph / 2f, ph / 2f, fillP)
        strokeP.strokeWidth = 1.0f * d
        strokeP.color = ColorUtils.setAlphaComponent(stateColor, 185)
        c.drawRoundRect(rect2, ph / 2f, ph / 2f, strokeP)
        textP.color = stateColor
        textP.textAlign = Paint.Align.CENTER
        c.drawText(stateLabel, rect2.centerX(), rect2.centerY() - (textP.descent() + textP.ascent()) / 2f, textP)
        textP.letterSpacing = 0f

        // Horizontal Eco Balance track: [0..0.24 REGEN] [0.24..0.56 SWEET SPOT] [0.56..1.00 HEAVY]
        val barH = (deckH * 0.17f).coerceIn(13f * d, 20f * d)
        val barTop = t + deckH * 0.44f
        val barCy = barTop + barH / 2f
        val zeroX = barL + barW * ECO_ZERO_POS
        val sweetX = barL + barW * ECO_SWEET_POS

        // Base off rail
        rect2.set(barL, barTop, barR, barTop + barH)
        fillP.color = theme.trackOff
        c.drawRoundRect(rect2, barH / 2f, barH / 2f, fillP)

        // Regen zone tint
        rect2.set(barL, barTop, zeroX - 2f * d, barTop + barH)
        fillP.color = ColorUtils.setAlphaComponent(theme.regen, 62)
        c.drawRoundRect(rect2, barH / 2f, 3f * d, fillP)

        // Highlighted green SWEET SPOT zone with glowing outline
        rect2.set(zeroX + 1.5f * d, barTop - 1.5f * d, sweetX - 1.5f * d, barTop + barH + 1.5f * d)
        DriftGaugeEffects.drawBloomRoundRect(
            canvas = c,
            oval = rect2,
            cornerRadius = 5f * d,
            color = ColorUtils.setAlphaComponent(theme.accent, 118),
            bloomStrength = theme.bloomStrength * 0.7f,
        )
        strokeP.strokeWidth = 1.4f * d
        strokeP.color = theme.accent
        c.drawRoundRect(rect2, 5f * d, 5f * d, strokeP)

        // Heavy zone tint (warm amber -> orange)
        rect2.set(sweetX + 2f * d, barTop, barR, barTop + barH)
        fillP.color = ColorUtils.setAlphaComponent(theme.boost, 55)
        c.drawRoundRect(rect2, 3f * d, barH / 2f, fillP)

        // Map kw -> cursor X along balance bar
        val cursorFrac = when {
            kw < 0f -> ECO_ZERO_POS * (1f - (-kw / powerScale.maxRegenKw.coerceAtLeast(1f)).coerceIn(0f, 1f))
            kw <= ECO_SWEET_MAX_KW -> ECO_ZERO_POS + (kw / ECO_SWEET_MAX_KW) * (ECO_SWEET_POS - ECO_ZERO_POS)
            else -> ECO_SWEET_POS + ((kw - ECO_SWEET_MAX_KW) / (powerScale.maxDrawKw - ECO_SWEET_MAX_KW).coerceAtLeast(10f)).coerceIn(0f, 1f) * (1f - ECO_SWEET_POS)
        }
        val cxCursor = (barL + barW * cursorFrac).coerceIn(barL + 6f * d, barR - 6f * d)

        // Glowing live bouncing cursor pill/marker
        val cursorR = barH * 0.78f
        fillP.color = ColorUtils.setAlphaComponent(stateColor, 62)
        c.drawCircle(cxCursor, barCy, cursorR * 1.65f, fillP)
        fillP.color = ColorUtils.setAlphaComponent(stateColor, 130)
        c.drawCircle(cxCursor, barCy, cursorR * 1.15f, fillP)
        rect2.set(cxCursor - 5.5f * d, barTop - 4f * d, cxCursor + 5.5f * d, barTop + barH + 4f * d)
        fillP.color = stateColor
        c.drawRoundRect(rect2, 4f * d, 4f * d, fillP)
        fillP.color = Color.WHITE
        c.drawRoundRect(cxCursor - 2.0f * d, barTop - 1.5f * d, cxCursor + 2.0f * d, barTop + barH + 1.5f * d, 2f * d, 2f * d, fillP)

        // Scale labels below track
        val labelY = barTop + barH + 25f * d
        textP.typeface = medFont
        textP.textSize = MIN_TEXT_SP * sp
        textP.textAlign = Paint.Align.LEFT
        textP.color = theme.regen
        c.drawText(small(sRegenCaps, zeroX - barL - 16f * d), barL, labelY, textP)

        textP.textAlign = Paint.Align.CENTER
        textP.color = theme.textHero
        c.drawText("0", zeroX, labelY, textP)
        textP.color = theme.accent
        c.drawText("${ECO_SWEET_MAX_KW.toInt()} $sUnitKw", sweetX, labelY, textP)

        textP.textAlign = Paint.Align.RIGHT
        textP.color = theme.boost
        c.drawText(small(sEcoHeavyCaps, barR - sweetX - 44f * d), barR, labelY, textP)
    }

    // ─────────────────────────────────────────────────────────────────────────
    // LAYOUT 3: SPORT_IMPACT (Supersized Numbers + 34-Seg LED Tach + Embers)
    // ─────────────────────────────────────────────────────────────────────────

    private fun writeTachPoint(t: Float, left: Float, right: Float, baseY: Float, peakY: Float, out: FloatArray) {
        val x = left + (right - left) * t
        val curve = 1f - Math.pow((1f - t).toDouble(), 2.25).toFloat()
        val rise = sin(t * PI * 0.5).toFloat() * 0.35f + curve * 0.65f
        out[0] = x
        out[1] = baseY - (baseY - peakY) * rise
    }

    private fun drawSportImpact(
        c: Canvas, w: Float, h: Float,
        kw: Float, cons: Float?,
        theme: ResolvedTheme,
    ) {
        val marginX = 20f * d
        val barLeft = marginX
        val barRight = w - marginX - 4f * d
        val maxSegH = (h * 0.118f).coerceIn(28f * d, 42f * d)
        val peakY = 18f * d + maxSegH
        val baseY = h * 0.425f

        val totalSeg = TACH_REGEN_SEGS + TACH_DRAW_SEGS
        val zeroSeg = TACH_REGEN_SEGS
        val litDraw = if (kw > 0.3f) {
            ((kw / powerScale.maxDrawKw.coerceAtLeast(1f)).coerceIn(0f, 1f) * TACH_DRAW_SEGS).roundToInt()
        } else 0
        val litRegen = if (kw < -0.3f) {
            ((-kw / powerScale.maxRegenKw.coerceAtLeast(1f)).coerceIn(0f, 1f) * TACH_REGEN_SEGS).roundToInt()
        } else 0

        val contFrac = (powerScale.continuousKw / powerScale.maxDrawKw.coerceAtLeast(1f)).coerceIn(0f, 1f)
        val redFrac = (powerScale.peakKw * 0.80f / powerScale.maxDrawKw.coerceAtLeast(1f)).coerceIn(0f, 1f)

        fillP.shader = null
        for (i in 0 until totalSeg) {
            val t0 = i.toFloat() / totalSeg
            val t1 = (i + 0.72f) / totalSeg
            writeTachPoint(t0, barLeft, barRight, baseY, peakY, tmpPt)
            val x0 = tmpPt[0]
            val y0 = tmpPt[1]
            writeTachPoint(t1, barLeft, barRight, baseY, peakY, tmpPt)
            val x1 = tmpPt[0]
            val y1 = tmpPt[1]
            val segH = maxSegH * (0.54f + 0.46f * t0)
            val isRegen = i < zeroSeg
            val drawIdx = i - zeroSeg
            val drawFrac = drawIdx.toFloat() / TACH_DRAW_SEGS

            val segColor = when {
                isRegen -> theme.regen
                drawFrac >= redFrac -> theme.redline
                drawFrac >= contFrac -> theme.boost
                else -> theme.cruise
            }
            val lit = if (isRegen) (zeroSeg - i) <= litRegen else drawIdx < litDraw

            val skew = 3.5f * d
            path.reset()
            path.moveTo(x0 + skew, y0 - segH)
            path.lineTo(x1 + skew, y1 - segH)
            path.lineTo(x1, y1)
            path.lineTo(x0, y0)
            path.close()

            fillP.color = if (lit) segColor
                else if (!isRegen && drawFrac >= redFrac) ColorUtils.setAlphaComponent(theme.redline, 56)
                else theme.trackOff
            c.drawPath(path, fillP)
        }

        // Zero marker notch under segment boundary
        writeTachPoint(zeroSeg.toFloat() / totalSeg, barLeft, barRight, baseY, peakY, tmpPt)
        fillP.color = theme.textHero
        c.drawRoundRect(tmpPt[0] - 2f * d, tmpPt[1] + 2f * d, tmpPt[0] + 2f * d, tmpPt[1] + 10f * d, 2f * d, 2f * d, fillP)

        // Scale numerals tucked under curve
        textP.typeface = medFont
        textP.textSize = MIN_TEXT_SP * sp
        textP.textAlign = Paint.Align.CENTER
        val zeroFrac = zeroSeg.toFloat() / totalSeg
        val drawRangeFrac = TACH_DRAW_SEGS.toFloat() / totalSeg
        for (i in 0 until 4) {
            val kv = cachedTachVals[i]
            val tt = if (kv < 0f) {
                (1f - (-kv / powerScale.maxRegenKw.coerceAtLeast(1f))) * zeroFrac
            } else {
                zeroFrac + (kv / powerScale.maxDrawKw.coerceAtLeast(1f)) * drawRangeFrac
            }
            writeTachPoint(tt.coerceIn(0.02f, 0.96f), barLeft, barRight, baseY, peakY, tmpPt)
            textP.color = if (kv < 0f) theme.regen else if (kv >= powerScale.maxDrawKw * 0.95f) theme.redline else theme.textSub
            c.drawText(cachedTachLabels[i], if (kv < 0f) tmpPt[0] + 12f * d else tmpPt[0].coerceAtMost(w - 32f * d), tmpPt[1] + 24f * d, textP)
        }

        // SUPERSIZED ultra-bold high-impact hero kW readout!
        val heroBaseline = h * 0.685f
        val heroKw = DriftGaugeMath.formatPower(if (telemetry.kw == null && !staticForTest) null else kw)
        val heroSize = (h * 0.21f).coerceIn(54f * sp, 88f * sp)
        textP.typeface = heroFont
        textP.textSize = heroSize
        textP.textAlign = Paint.Align.LEFT
        val numX = 24f * d
        textP.color = if (kw < -0.5f) theme.regen else theme.textHero
        c.drawText(heroKw, numX, heroBaseline, textP)
        val numW = textP.measureText(heroKw)

        // Stacked status & unit beside giant number
        textP.typeface = boldFont
        textP.textSize = MIN_TEXT_SP * sp
        textP.color = theme.textSub
        c.drawText(sUnitKw, numX + numW + 10f * d, heroBaseline - 4f * d, textP)

        textP.typeface = boldFont
        textP.color = if (kw < -0.5f) theme.regen else theme.accent
        val stTxt = when {
            telemetry.charging -> sCharge
            kw < -0.5f -> sRegen
            abs(kw) <= 0.5f -> sReady
            else -> sPower
        }
        c.drawText(if (cluster) fitting(w - numX - numW - 20f * d, stTxt, titled(stTxt)) else small(stTxt, w * 0.24f), numX + numW + 10f * d, heroBaseline - 32f * d, textP)
        textP.letterSpacing = 0f

        // The highest power of the drive, on the right; on the cluster over the consumption, the figures being larger there
        val stripTop = h * 0.735f
        val stripBot = h - 10f * d
        textP.textAlign = Paint.Align.RIGHT
        val rx = w - 24f * d
        if (physics.sessionPeakKw > 1f) {
            textP.typeface = boldFont
            textP.textSize = MIN_TEXT_SP * sp
            textP.color = theme.boost
            c.drawText(cachedPeakFull, rx, if (cluster) stripTop + 24f * d else heroBaseline - 2f * d, textP)
        }

        // High-contrast bottom telemetry strip
        drawConsCardContent(c, 12f * d, stripTop, w - 12f * d, stripBot, cons, theme)
    }

    // ─────────────────────────────────────────────────────────────────────────
    // LAYOUT 4: SNOW_DIAL (Frosted Glacier 250° Precision Analog Dial)
    // ─────────────────────────────────────────────────────────────────────────

    private fun powerAngleDefi(kw: Float): Float =
        if (kw >= 0f) {
            DEFI_ZERO_DEG + (kw / powerScale.maxDrawKw.coerceAtLeast(1f)).coerceIn(0f, 1f) * DEFI_DRAW_SWEEP
        } else {
            DEFI_ZERO_DEG - (-kw / powerScale.maxRegenKw.coerceAtLeast(1f)).coerceIn(0f, 1f) * DEFI_REGEN_SWEEP
        }

    private fun drawSnowDial(
        c: Canvas, w: Float, h: Float,
        kw: Float, cons: Float?,
        theme: ResolvedTheme,
    ) {
        val cx = w * 0.50f
        val cy = h * 0.49f
        val r = min(w * 0.40f, h * 0.41f)

        drawDialWell(c, slot = 0, cx = cx, cy = cy, r = r, theme = theme, warnRim = false)

        val trackR = r * 0.855f
        val trackW = r * 0.088f
        rect.set(cx - trackR, cy - trackR, cx + trackR, cy + trackR)

        // Base off track
        strokeP.strokeCap = Paint.Cap.BUTT
        strokeP.strokeWidth = trackW
        strokeP.color = theme.trackOff
        c.drawArc(rect, DEFI_ZERO_DEG - DEFI_REGEN_SWEEP, DEFI_REGEN_SWEEP + DEFI_DRAW_SWEEP, false, strokeP)

        // Calm ice-blue traction envelope (0..50% draw) for low-grip modulation
        val tractEnd = powerAngleDefi(powerScale.maxDrawKw * 0.45f)
        val envR = trackR + trackW * 0.40f
        rect2.set(cx - envR, cy - envR, cx + envR, cy + envR)
        strokeP.strokeWidth = trackW * 0.36f
        strokeP.color = ColorUtils.setAlphaComponent(theme.accent, 140)
        c.drawArc(rect2, DEFI_ZERO_DEG, (tractEnd - DEFI_ZERO_DEG).coerceAtLeast(4f), false, strokeP)

        // Subtle redline band (>= 80% peakKw)
        val redStart = powerAngleDefi(powerScale.peakKw * 0.80f)
        val redEnd = DEFI_ZERO_DEG + DEFI_DRAW_SWEEP
        strokeP.strokeWidth = trackW * 0.40f
        strokeP.color = ColorUtils.setAlphaComponent(theme.redline, 160)
        c.drawArc(rect2, redStart, (redEnd - redStart).coerceAtLeast(2f), false, strokeP)

        // Active neon bloom arcs
        if (kw > 0.3f) {
            drawPowerSegmentedArc(c, rect, kw, trackW, theme)
        } else if (kw < -0.3f) {
            DriftGaugeEffects.drawBloomArc(
                canvas = c,
                oval = rect,
                startAngle = DEFI_ZERO_DEG,
                sweepAngle = powerAngleDefi(kw) - DEFI_ZERO_DEG,
                strokeWidth = trackW,
                color = theme.regen,
                strokeCap = Paint.Cap.BUTT,
            )
        }

        // Precision graduated tick marks & radial numerals
        drawPowerTicks(c, cx, cy, r, ::powerAngleDefi, theme)

        // Smooth laser-halo precision needle
        val nAngleRad = Math.toRadians(powerAngleDefi(kw).toDouble()).toFloat()
        DriftGaugeEffects.drawRimNeedle(
            canvas = c,
            cx = cx,
            cy = cy,
            innerR = r * 0.67f,
            outerR = r * 0.90f,
            angleRad = nAngleRad,
            coreColor = theme.needleCore,
            glowColor = if (abs(kw) < 0.5f) theme.needleGlow else needleGlowFor(kw, theme),
            style = theme.needleStyle,
            density = d,
        )

        drawPowerCenterText(c, cx, cy - r * 0.04f, r, kw, theme, statusMax = r * 0.70f)
        drawConsPill(c, cx, cy + r * 0.66f, chord(r * 0.94f, r * 0.72f), 32f * d, cons, theme)

        if (physics.sessionPeakKw > 1f) drawSmallBadge(c, 14f * d, h - (if (cluster) 18f else 26f) * d, cachedPeakFull, theme.accent, theme)
    }

    // ─────────────────────────────────────────────────────────────────────────
    // LAYOUT 5: CUSTOM_DRIFT (Signature Wild JDM / Outrun Drift Cockpit!)
    // ─────────────────────────────────────────────────────────────────────────

    private fun drawCustomDrift(
        c: Canvas, w: Float, h: Float,
        kw: Float, cons: Float?,
        theme: ResolvedTheme,
    ) {
        // 1. Wide sweeping top neon turbo/boost elliptical arc
        val arcRx = (w * 0.39f).coerceAtLeast(140f)
        val arcRy = (h * 0.34f).coerceAtLeast(95f)
        val arcCx = w * 0.50f
        val arcCy = 26f * d + arcRy
        val startDeg = 205f
        val endDeg = 335f
        val totalSweep = endDeg - startDeg // 130°
        val zeroDeg = 228f // 23° regen left, 107° boost right
        val drawSweep = endDeg - zeroDeg
        val regenSweep = zeroDeg - startDeg
        val arcW = (h * 0.032f).coerceIn(10f * d, 16f * d)

        fun driftAng(v: Float): Float = if (v >= 0f) {
            zeroDeg + (v / powerScale.maxDrawKw.coerceAtLeast(1f)).coerceIn(0f, 1f) * drawSweep
        } else {
            zeroDeg - (-v / powerScale.maxRegenKw.coerceAtLeast(1f)).coerceIn(0f, 1f) * regenSweep
        }

        rect.set(arcCx - arcRx, arcCy - arcRy, arcCx + arcRx, arcCy + arcRy)
        strokeP.strokeCap = Paint.Cap.ROUND
        strokeP.strokeWidth = arcW
        strokeP.color = theme.trackOff
        c.drawArc(rect, startDeg, totalSweep, false, strokeP)

        // Outer neon redline warning eyebrow along right crest
        val redStartDeg = driftAng(powerScale.peakKw * 0.80f)
        val redExpand = arcW * 0.85f
        rect2.set(arcCx - arcRx - redExpand, arcCy - arcRy - redExpand, arcCx + arcRx + redExpand, arcCy + arcRy + redExpand)
        DriftGaugeEffects.drawBloomArc(
            canvas = c,
            oval = rect2,
            startAngle = redStartDeg,
            sweepAngle = (endDeg - redStartDeg).coerceAtLeast(4f),
            strokeWidth = 3.2f * d,
            color = theme.redline,
            strokeCap = Paint.Cap.ROUND,
        )

        // Active multi-zone neon boost arc
        if (kw > 0.3f) {
            val cont = powerScale.continuousKw
            val red = powerScale.peakKw * 0.80f
            val p1 = kw.coerceAtMost(cont)
            if (p1 > 0.1f) {
                DriftGaugeEffects.drawBloomArc(
                    c, rect, zeroDeg, driftAng(p1) - zeroDeg, arcW, theme.cruise, strokeCap = Paint.Cap.BUTT,
                )
            }
            if (kw > cont) {
                val a1 = driftAng(cont)
                val p2 = kw.coerceAtMost(red)
                DriftGaugeEffects.drawBloomArc(
                    c, rect, a1, (driftAng(p2) - a1).coerceAtLeast(0.6f), arcW, theme.boost, strokeCap = Paint.Cap.BUTT,
                )
            }
            if (kw > red) {
                val a2 = driftAng(red)
                DriftGaugeEffects.drawBloomArc(
                    c, rect, a2, (driftAng(kw) - a2).coerceAtLeast(0.6f), arcW, theme.redline, strokeCap = Paint.Cap.BUTT,
                )
            }
        } else if (kw < -0.3f) {
            DriftGaugeEffects.drawBloomArc(
                c, rect, zeroDeg, driftAng(kw) - zeroDeg, arcW, theme.regen, strokeCap = Paint.Cap.BUTT,
            )
        }

        // Precision neon pips along inner arc edge
        strokeP.strokeCap = Paint.Cap.ROUND
        strokeP.strokeWidth = 1.6f * d
        for (i in 0..10) {
            val deg = startDeg + totalSweep * (i / 10f)
            val rad = Math.toRadians(deg.toDouble())
            val cosA = cos(rad).toFloat()
            val sinA = sin(rad).toFloat()
            val isZero = abs(deg - zeroDeg) < 7f
            strokeP.color = when {
                isZero -> theme.textHero
                deg >= redStartDeg -> theme.redline
                deg < zeroDeg -> theme.regen
                else -> theme.tickMinor
            }
            c.drawLine(
                arcCx + cosA * (arcRx - arcW * 0.95f),
                arcCy + sinA * (arcRy - arcW * 0.95f),
                arcCx + cosA * (arcRx - arcW * 1.55f),
                arcCy + sinA * (arcRy - arcW * 1.55f),
                strokeP,
            )
        }

        // Active glowing tip orb + custom-styled needle pointer sweeping the drift arc!
        val tipDeg = driftAng(kw)
        val tipRad = Math.toRadians(tipDeg.toDouble()).toFloat()
        val activeCol = drawColorFor(kw, theme)
        val px = arcCx + cos(tipRad) * arcRx
        val py = arcCy + sin(tipRad) * arcRy
        val nx = cos(tipRad)
        val ny = sin(tipRad)
        // Render user-selected needle silhouette anchored just inside the elliptical arc!
        val needleLen = (h * 0.135f).coerceIn(32f * d, 50f * d)
        val anchorX = px - nx * (arcW * 1.1f + needleLen)
        val anchorY = py - ny * (arcW * 1.1f + needleLen)
        DriftGaugeEffects.drawRimNeedle(
            canvas = c,
            cx = anchorX,
            cy = anchorY,
            innerR = needleLen * 0.12f,
            outerR = needleLen + arcW * 1.45f,
            angleRad = tipRad,
            coreColor = theme.needleCore,
            glowColor = if (abs(kw) < 0.5f) theme.needleGlow else needleGlowFor(kw, theme),
            style = theme.needleStyle,
            density = d,
        )
        // Hot tip orb directly on the arc
        fillP.color = ColorUtils.setAlphaComponent(activeCol, 90)
        c.drawCircle(px, py, arcW * 1.05f, fillP)
        fillP.color = theme.needleCore
        c.drawCircle(px, py, arcW * 0.36f, fillP)

        // 2. Angled Twin-Rail Power / Regen Flank Bars (RX-7 / fighter-jet style!)
        val railTop = h * 0.31f
        val railBot = h * 0.65f
        val railW = (w * 0.036f).coerceIn(18f * d, 28f * d)
        val railSlant = (w * 0.028f).coerceIn(12f * d, 24f * d)
        val segs = 12
        val regenFrac = if (kw < -0.3f) (-kw / powerScale.maxRegenKw.coerceAtLeast(1f)).coerceIn(0f, 1f) else 0f
        val drawFrac = if (kw > 0.3f) (kw / powerScale.maxDrawKw.coerceAtLeast(1f)).coerceIn(0f, 1f) else 0f

        drawAngledRail(
            c, leftSide = true,
            xBot = 24f * d, xTop = 24f * d + railSlant,
            yTop = railTop, yBot = railBot, barW = railW,
            segs = segs, fillFrac = regenFrac,
            theme = theme, label = sRegenCaps,
        )
        drawAngledRail(
            c, leftSide = false,
            xBot = w - 24f * d - railW, xTop = w - 24f * d - railW - railSlant,
            yTop = railTop, yBot = railBot, barW = railW,
            segs = segs, fillFrac = drawFrac,
            theme = theme, label = sPower,
        )

        // 3. Oversized Neon Drift Hero Readout dead-center between the twin rails
        val heroCy = h * 0.52f
        val statusTxt = when {
            telemetry.charging -> sCharge
            kw < -0.5f -> sRegen
            abs(kw) <= 0.5f -> sReady
            else -> sPower
        }
        val statusCol = when {
            telemetry.charging || kw < -0.5f -> theme.regen
            kw > powerScale.continuousKw -> theme.boost
            else -> theme.accent
        }

        textP.typeface = boldFont
        textP.textAlign = Paint.Align.CENTER
        textP.color = statusCol
        c.drawText(small(statusTxt, w * 0.5f), arcCx, heroCy - h * 0.125f, textP)
        textP.letterSpacing = 0f

        val heroStr = DriftGaugeMath.formatPower(if (telemetry.kw == null && !staticForTest) null else kw)
        val heroSp = (h * 0.19f).coerceIn(50f * sp, 84f * sp)
        textP.typeface = heroFont
        textP.textSize = heroSp
        val heroBaseY = heroCy + heroSp * 0.28f
        textP.color = if (kw < -0.5f) theme.regen else theme.textHero
        c.drawText(heroStr, arcCx, heroBaseY, textP)

        textP.typeface = boldFont
        textP.textSize = MIN_TEXT_SP * sp
        textP.color = theme.textSub
        c.drawText(sUnitKw, arcCx, heroBaseY + 28f * d, textP)
        textP.letterSpacing = 0f

        // 4. Lower Synthwave Telemetry Deck (PEAK | AMPS | CONS)
        val deckTop = h * 0.745f
        val deckBot = h - 10f * d
        val sidePad = 14f * d
        val gap = 8f * d
        val tileW = (w - sidePad * 2f - gap * 2f) / 3f
        val miles = app.mg4dash.system.Units.miles(context)

        var x0 = sidePad
        // Tile 1: PEAK
        drawDriftTile(c, x0, deckTop, x0 + tileW, deckBot, theme.boost, theme) { l, t, rr, b ->
            drawMiniStatTile(c, l, t, rr, b, sPeak.uppercase(Locale.getDefault()), if (physics.sessionPeakKw > 1f) cachedPeakNum else "—", sUnitKw, theme.boost, theme)
        }
        x0 += tileW + gap

        // Tile 2: AMPS
        val ampsCol = if ((telemetry.amps ?: 0f) < -0.5f) theme.regen else theme.cruise
        drawDriftTile(c, x0, deckTop, x0 + tileW, deckBot, ampsCol, theme) { l, t, rr, b ->
            val aStr = telemetry.amps?.let {
                val sign = if (it < -0.5f) "−" else ""
                sign + String.format(Locale.getDefault(), "%.0f", abs(it))
            } ?: "—"
            drawMiniStatTile(c, l, t, rr, b, sAmpsCaps, aStr, "A", ampsCol, theme)
        }
        x0 += tileW + gap

        // Tile 3: CONS
        val consCol = if (!miles && (cons ?: 0f) < -0.1f) theme.regen else theme.accent
        drawDriftTile(c, x0, deckTop, x0 + tileW, deckBot, consCol, theme) { l, t, rr, b ->
            val cStr = DriftGaugeMath.formatConsNumber(cons, miles)
            drawMiniStatTile(c, l, t, rr, b, sInstant.caps(context), cStr, consUnitShort(miles), consCol, theme)
        }
    }

    private fun drawAngledRail(
        c: Canvas, leftSide: Boolean,
        xBot: Float, xTop: Float, yTop: Float, yBot: Float, barW: Float,
        segs: Int, fillFrac: Float,
        theme: ResolvedTheme, label: String,
    ) {
        val litCount = (fillFrac * segs).roundToInt()
        val stepH = (yBot - yTop) / segs
        val gapH = stepH * 0.24f

        fillP.shader = null
        for (i in 0 until segs) {
            val f0 = i.toFloat() / segs
            val f1 = (i + 1f) / segs
            val syBot = yBot - i * stepH
            val syTop = syBot - (stepH - gapH)
            val sxBot = xBot + (xTop - xBot) * f0
            val sxTop = xBot + (xTop - xBot) * (f1 - 0.02f)

            val segColor = when {
                leftSide -> theme.regen
                f0 >= 0.78f -> theme.redline
                f0 >= 0.48f -> theme.boost
                else -> theme.cruise
            }

            path.reset()
            path.moveTo(sxTop, syTop)
            path.lineTo(sxTop + barW, syTop)
            path.lineTo(sxBot + barW, syBot)
            path.lineTo(sxBot, syBot)
            path.close()

            fillP.color = if (i < litCount) segColor else ColorUtils.setAlphaComponent(theme.trackOff, 210)
            c.drawPath(path, fillP)
        }

        // Crisp angled rail label tucked underneath
        textP.typeface = boldFont
        textP.textAlign = if (leftSide) Paint.Align.LEFT else Paint.Align.RIGHT
        textP.color = if (leftSide) theme.regen else theme.accent
        c.drawText(small(label, if (cluster) CLUSTER_SPACE * 0.42f else width * 0.24f), if (leftSide) xBot - 6f * d else xBot + barW + 6f * d, yBot + 22f * d, textP)
        textP.letterSpacing = 0f
    }

    private fun drawDriftTile(
        c: Canvas, l: Float, t: Float, r: Float, b: Float,
        accentCol: Int, theme: ResolvedTheme,
        content: (Float, Float, Float, Float) -> Unit,
    ) {
        val rad = 11f * d
        rect.set(l, t, r, b)
        // Neon top accent hairline
        strokeP.strokeWidth = 2.0f * d
        strokeP.color = accentCol
        c.drawLine(l + rad, t + 1f * d, r - rad, t + 1f * d, strokeP)
        content(l, t, r, b)
    }

    private fun drawMiniStatTile(
        c: Canvas, l: Float, t: Float, r: Float, b: Float,
        title: String, value: String, unit: String,
        accentCol: Int, theme: ResolvedTheme,
    ) {
        val cx = (l + r) / 2f
        val th = b - t
        textP.textAlign = Paint.Align.CENTER
        textP.typeface = boldFont
        textP.color = accentCol
        c.drawText(if (cluster) fitting(r - l - 6f * d, title, titled(title)) else small(title, r - l - 12f * d), cx, t + 24f * d, textP)
        textP.letterSpacing = 0f

        textP.typeface = heroFont
        textP.textSize = (th * 0.40f).coerceIn(MIN_TEXT_SP * sp, 29f * sp)
        textP.color = theme.textHero
        c.drawText(value, cx, t + 24f * d + (th - 32f * d) * 0.52f, textP)

        textP.typeface = medFont
        textP.color = theme.textSub
        c.drawText(small(unit, r - l - 12f * d), cx, b - 8f * d, textP)
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Shared Power / Pod / Telemetry Helpers
    // ─────────────────────────────────────────────────────────────────────────

    private fun drawPowerSegmentedArc(c: Canvas, box: RectF, kw: Float, widthPx: Float, theme: ResolvedTheme) {
        val cont = powerScale.continuousKw
        val red = powerScale.peakKw * 0.80f

        val p1 = kw.coerceAtMost(cont)
        if (p1 > 0.1f) {
            DriftGaugeEffects.drawBloomArc(
                c, box, DEFI_ZERO_DEG, powerAngleDefi(p1) - DEFI_ZERO_DEG,
                widthPx, theme.cruise, strokeCap = Paint.Cap.BUTT,
            )
        }
        if (kw > cont) {
            val a1 = powerAngleDefi(cont)
            val p2 = kw.coerceAtMost(red)
            DriftGaugeEffects.drawBloomArc(
                c, box, a1, (powerAngleDefi(p2) - a1).coerceAtLeast(0.6f),
                widthPx, theme.boost, strokeCap = Paint.Cap.BUTT,
            )
        }
        if (kw > red) {
            val a2 = powerAngleDefi(red)
            DriftGaugeEffects.drawBloomArc(
                c, box, a2, (powerAngleDefi(kw) - a2).coerceAtLeast(0.6f),
                widthPx, theme.redline, strokeCap = Paint.Cap.BUTT,
            )
        }
    }

    private fun drawPowerTicks(
        c: Canvas, cx: Float, cy: Float, r: Float,
        angleOf: (Float) -> Float, theme: ResolvedTheme,
    ) {
        val outerR = r * 0.91f
        val majorIn = r * 0.77f
        val minorIn = r * 0.82f
        val labelR = r * 0.625f
        val maxD = powerScale.maxDrawKw
        val step = if (maxD >= 300f) 100f else 50f
        val minorStep = step / 5f

        strokeP.strokeCap = Paint.Cap.ROUND
        for (i in 0..2) {
            val v = -powerScale.maxRegenKw * i / 2f
            val deg = angleOf(v)
            val major = i != 1
            val a = Math.toRadians(deg.toDouble())
            strokeP.color = if (i == 0) theme.tickMajor else theme.regen
            strokeP.strokeWidth = (if (major) 2.2f else 1.2f) * d
            val inR = if (major) majorIn else minorIn
            c.drawLine(
                cx + cos(a).toFloat() * inR, cy + sin(a).toFloat() * inR,
                cx + cos(a).toFloat() * outerR, cy + sin(a).toFloat() * outerR,
                strokeP,
            )
        }

        var v = 0f
        while (v <= maxD + 0.1f) {
            val isMajor = abs(v / step - (v / step).roundToInt()) < 0.05f
            val deg = angleOf(v)
            val a = Math.toRadians(deg.toDouble())
            strokeP.color = when {
                v >= powerScale.peakKw * 0.80f -> theme.redline
                v > powerScale.continuousKw -> theme.boost
                v == 0f -> theme.textHero
                isMajor -> theme.tickMajor
                else -> theme.tickMinor
            }
            strokeP.strokeWidth = (if (isMajor) 2.2f else 1.1f) * d
            val inR = if (isMajor) majorIn else minorIn
            c.drawLine(
                cx + cos(a).toFloat() * inR, cy + sin(a).toFloat() * inR,
                cx + cos(a).toFloat() * outerR, cy + sin(a).toFloat() * outerR,
                strokeP,
            )
            v += minorStep
        }

        textP.typeface = medFont
        textP.textSize = MIN_TEXT_SP * sp
        textP.textAlign = Paint.Align.CENTER

        fun tickText(txt: String, deg: Float, color: Int) {
            val a = Math.toRadians(deg.toDouble())
            val tx = cx + cos(a).toFloat() * labelR
            val ty = cy + sin(a).toFloat() * labelR - (textP.descent() + textP.ascent()) / 2f
            textP.color = color
            c.drawText(txt, tx, ty, textP)
        }

        tickText(cachedRegenLabel, angleOf(-powerScale.maxRegenKw), theme.regen)
        tickText("0", angleOf(0f), theme.textHero)
        var lv = step
        while (lv <= maxD + 0.1f) {
            tickText(lv.toInt().toString(), angleOf(lv), if (lv >= powerScale.peakKw * 0.80f) theme.redline else theme.textSub)
            lv += step
        }
    }

    private fun drawPowerCenterText(
        c: Canvas, cx: Float, cy: Float, r: Float,
        kw: Float, theme: ResolvedTheme,
        heroMaxSp: Float = 64f * sp,
        room: Float = r * 0.62f,
        statusMax: Float = Float.MAX_VALUE,
    ) {
        val statusTxt = when {
            telemetry.charging -> sCharge
            kw < -0.5f -> sRegen
            abs(kw) <= 0.5f -> sReady
            else -> sPower
        }
        val statusColor = when {
            telemetry.charging -> theme.regen
            kw < -0.5f -> theme.regen
            kw > powerScale.continuousKw -> theme.boost
            else -> theme.accent
        }

        textP.typeface = boldFont
        val heroStr = DriftGaugeMath.formatPower(if (telemetry.kw == null && !staticForTest) null else kw)
        val heroSp = (r * 0.42f).coerceIn(22f * sp, heroMaxSp)
        val statusY = cy - heroSp * 0.45f - 6f * d
        textP.color = statusColor
        textP.textAlign = Paint.Align.CENTER
        // The dial's figures are on each side; a long word in small letters rather than cut
        val statusRoom = min(chord(room, cy - statusY + 14f * d), statusMax)
        c.drawText(fitting(statusRoom, statusTxt, titled(statusTxt)), cx, statusY, textP)

        textP.typeface = heroFont
        textP.textSize = heroSp
        val baseY = cy + heroSp * 0.29f
        textP.color = if (kw < -0.5f) theme.regen else theme.textHero
        c.drawText(heroStr, cx, baseY, textP)

        textP.typeface = medFont
        textP.color = theme.textSub
        // Clear of the decimal comma, which goes under the line
        val unitY = baseY + heroSp * 0.12f + 18.5f * d
        c.drawText(small(sUnitKw, chord(room, unitY - cy)), cx, unitY, textP)
    }

    private fun drawDialWell(
        c: Canvas, slot: Int, cx: Float, cy: Float, r: Float,
        theme: ResolvedTheme, warnRim: Boolean,
    ) {
        val innerCol = ColorUtils.setAlphaComponent(
            ColorUtils.blendARGB(theme.wellTop, theme.wellAmbient, 0.24f),
            245,
        )
        val outerCol = ColorUtils.setAlphaComponent(theme.wellBottom, 248)
        if (shadersDirty || podShaders[slot] == null ||
            podCx[slot] != cx || podCy[slot] != cy || podR[slot] != r ||
            podInnerCol[slot] != innerCol || podOuterCol[slot] != outerCol
        ) {
            podCx[slot] = cx
            podCy[slot] = cy
            podR[slot] = r
            podInnerCol[slot] = innerCol
            podOuterCol[slot] = outerCol
            podShaders[slot] = RadialGradient(
                cx, cy - r * 0.14f, r * 1.08f,
                innerCol, outerCol,
                Shader.TileMode.CLAMP,
            )
        }

        fillP.shader = podShaders[slot]
        c.drawCircle(cx, cy, r, fillP)
        fillP.shader = null

        strokeP.strokeCap = Paint.Cap.ROUND
        strokeP.strokeWidth = 2.4f * d
        strokeP.color = if (warnRim) theme.redline else theme.bezelOuter
        c.drawCircle(cx, cy, r, strokeP)

        strokeP.strokeWidth = 1.1f * d
        strokeP.color = ColorUtils.setAlphaComponent(theme.bezelInner, 225)
        c.drawCircle(cx, cy, r * 0.948f, strokeP)

        rect2.set(cx - r, cy - r, cx + r, cy + r)
        strokeP.strokeWidth = 1.25f * d
        strokeP.color = ColorUtils.setAlphaComponent(theme.bezelHighlight, 118)
        c.drawArc(rect2, 212f, 116f, false, strokeP)
    }

    private fun drawThinTickNeedle(
        c: Canvas, cx: Float, cy: Float,
        innerR: Float, outerR: Float, deg: Float, widthPx: Float, color: Int,
    ) {
        val a = Math.toRadians(deg.toDouble())
        strokeP.strokeCap = Paint.Cap.ROUND
        strokeP.strokeWidth = widthPx
        strokeP.color = color
        c.drawLine(
            cx + cos(a).toFloat() * innerR,
            cy + sin(a).toFloat() * innerR,
            cx + cos(a).toFloat() * outerR,
            cy + sin(a).toFloat() * outerR,
            strokeP,
        )
    }

    private fun drawConsPill(
        c: Canvas, cx: Float, cy: Float, maxW: Float, h: Float,
        cons: Float?, theme: ResolvedTheme,
    ) {
        val miles = app.mg4dash.system.Units.miles(context)
        val num = DriftGaugeMath.formatConsNumber(cons, miles)
        val label = "$num ${consUnitShort(miles)}"
        val src = sInstant
        textP.typeface = medFont
        textP.textSize = MIN_TEXT_SP * sp
        val mainW = textP.measureText(label)
        val fullW = mainW + textP.measureText(src) + 48f * d
        // Its source only when there is room for it
        val withSource = fullW <= maxW
        val pw = if (withSource) fullW else mainW + 36f * d
        rect.set(cx - pw / 2f, cy - h / 2f, cx + pw / 2f, cy + h / 2f)

        val ty = cy - (textP.descent() + textP.ascent()) / 2f
        val dotColor = if (!miles && (cons ?: 0f) < -0.1f) theme.regen else theme.accent
        fillP.color = ColorUtils.setAlphaComponent(dotColor, 85)
        c.drawCircle(rect.left + 12f * d, cy, 5.0f * d, fillP)
        fillP.color = dotColor
        c.drawCircle(rect.left + 12f * d, cy, 2.7f * d, fillP)

        textP.textAlign = Paint.Align.LEFT
        textP.typeface = medFont
        textP.color = if (!miles && (cons ?: 0f) < -0.1f) theme.regen else theme.textHero
        c.drawText(label, rect.left + 21f * d, ty + 1f * d, textP)

        textP.textAlign = Paint.Align.RIGHT
        textP.color = theme.textSub
        if (withSource) c.drawText(src, rect.right - 13f * d, ty + 1f * d, textP)

    }

    private fun drawSmallBadge(
        c: Canvas, x: Float, y: Float, text: String, color: Int,
        theme: ResolvedTheme,
    ) {
        textP.typeface = boldFont
        textP.textSize = MIN_TEXT_SP * sp
        val tw = textP.measureText(text)
        val pw = tw + 22f * d
        val ph = 28f * d
        rect.set(x, y - ph / 2f, x + pw, y + ph / 2f)
        fillP.color = ColorUtils.setAlphaComponent(
            ColorUtils.blendARGB(theme.chipBg, color, 0.20f),
            215,
        )
        c.drawRoundRect(rect, ph / 2f, ph / 2f, fillP)
        strokeP.strokeWidth = 0.9f * d
        strokeP.color = ColorUtils.setAlphaComponent(color, 130)
        c.drawRoundRect(rect, ph / 2f, ph / 2f, strokeP)
        textP.color = color
        textP.textAlign = Paint.Align.CENTER
        c.drawText(text, rect.centerX(), rect.centerY() - (textP.descent() + textP.ascent()) / 2f, textP)
    }

    private fun drawConsCardContent(
        c: Canvas, l: Float, t: Float, r: Float, b: Float,
        cons: Float?, theme: ResolvedTheme,
    ) {
        val miles = app.mg4dash.system.Units.miles(context)
        val pad = 14f * d
        textP.textAlign = Paint.Align.LEFT
        textP.typeface = boldFont
        textP.color = theme.accent
        c.drawText(small(sInstant.caps(context), r - l - pad * 2f), l + pad, t + 24f * d, textP)
        textP.letterSpacing = 0f

        val num = DriftGaugeMath.formatConsNumber(cons, miles)
        textP.typeface = heroFont
        textP.textSize = ((b - t) * 0.36f).coerceIn(21f * sp, 34f * sp)
        textP.color = if (!miles && (cons ?: 0f) < -0.1f) theme.regen else theme.textHero
        val valY = t + (b - t) * 0.70f
        c.drawText(num, l + pad, valY, textP)
        val nw = textP.measureText(num)

        textP.typeface = medFont
        textP.textSize = MIN_TEXT_SP * sp
        textP.color = theme.textSub
        c.drawText(consUnitShort(miles), l + pad + nw + 6f * d, valY, textP)

        val barTop = b - 13f * d
        val barH = 6f * d
        val barW = (r - l) - pad * 2f
        rect2.set(l + pad, barTop, l + pad + barW, barTop + barH)
        fillP.color = theme.trackOff
        c.drawRoundRect(rect2, barH / 2f, barH / 2f, fillP)
        if (cons != null && cons.isFinite()) {
            val f = DriftGaugeMath.consToFraction(cons, miles)
            val barCol = if (!miles && cons < 0f) theme.regen else if (!miles && cons > 22f) theme.boost else theme.accent
            rect2.set(l + pad, barTop, l + pad + (barW * f).coerceAtLeast(barH), barTop + barH)
            DriftGaugeEffects.drawBloomRoundRect(
                canvas = c,
                oval = rect2,
                cornerRadius = barH / 2f,
                color = barCol,
            )
        }
    }

    companion object {
        /** Nothing is written smaller on the Vehicle page, the drawn texts included. */
        const val MIN_TEXT_SP = 20f
        /** The side of the pane drawn for the cluster's 260 px: its smallest texts are 14 px high there. */
        const val CLUSTER_SPACE = 371f
        private const val DEFI_ZERO_DEG = 180f
        private const val DEFI_REGEN_SWEEP = 40f
        private const val DEFI_DRAW_SWEEP = 210f
        private const val TACH_REGEN_SEGS = 7
        private const val TACH_DRAW_SEGS = 27
        private const val ECO_SWEET_MAX_KW = 20f
        private const val ECO_ZERO_POS = 0.24f
        private const val ECO_SWEET_POS = 0.56f
        private const val THEME_FADE_MS = 320L
        private const val CALM_FRAME_MS = 33L
    }
}
