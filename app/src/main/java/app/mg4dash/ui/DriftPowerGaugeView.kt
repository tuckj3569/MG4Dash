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
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import app.mg4dash.R
import app.mg4dash.ui.DriftGaugeMath.DriftGaugeTelemetry
import app.mg4dash.ui.DriftGaugeMath.GaugeConsSource
import app.mg4dash.ui.DriftGaugeMath.PowerScale
import app.mg4dash.ui.DriftGaugeMath.PowerUnit
import app.mg4dash.ui.DriftGaugeMath.VoltageRange
import app.mg4dash.ui.DriftGaugeMath.VoltageZone
import app.mg4dash.ui.DriftGaugeThemes.FxKind
import app.mg4dash.ui.DriftGaugeThemes.FxLevel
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
 * Custom hardware-accelerated Canvas renderer for the Vehicle page's power gauge
 * and optional live HV pack voltage gauge. Renders 5 radically distinct handcrafted Drive-Mode
 * layouts driven by [ResolvedTheme.layout]:
 *  - [ModeLayout.NORMAL_ARC]: Ultra-clean OLED plain kW hero + single luminous cyan-white band
 *  - [ModeLayout.ECO_BALANCE]: Twin/triple telemetry pods + live Eco Sweet-Spot balance game bar
 *  - [ModeLayout.SPORT_IMPACT]: Massive bold hero numbers + 34-segment LED tach arch + embers
 *  - [ModeLayout.SNOW_DIAL]: Frosted glacier 250° precision analog dial + laser-halo needle + frost
 *  - [ModeLayout.CUSTOM_DRIFT]: Signature Outrun/JDM drift cockpit with top boost arc, angled
 *    twin-rail flank bars, perspective horizon grid, CRT scanlines, speed lines & telemetry deck
 *
 * Always renders a dark motorsport cockpit well (even in Light mode) so procedural finishes,
 * ambient particles, scanlines, grids, and multi-pass neon bloom pop with high contrast.
 */
class DriftPowerGaugeView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {


    var showHvGauge: Boolean = false
        set(v) {
            if (field != v) {
                field = v
                shadersDirty = true
                invalidate()
            }
        }

    var powerUnit: PowerUnit = PowerUnit.KW
        set(v) {
            if (field != v) {
                field = v
                invalidate()
            }
        }

    var shiftLights: Boolean = true
        set(v) {
            if (field != v) {
                field = v
                invalidate()
            }
        }

    /**
     * On the 7" cluster: the gauge alone in a 260 × 260 square, on the instruments' own black. No background, border or
     * effect, no badge, and nothing to touch.
     */
    var clusterMode: Boolean = false
        set(v) {
            if (field != v) {
                field = v
                if (v) {
                    isClickable = false
                    isLongClickable = false
                }
                shadersDirty = true
                invalidate()
            }
        }

    var clusterBgColor: Int = Color.rgb(0x0C, 0x0C, 0x0C)

    var openingSweep: Boolean = true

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

    internal var staticForTest = false
    private val physics = DriftGaugePhysics()
    private var telemetry = DriftGaugeTelemetry()
    private var lastFrameMs = 0L
    private var hasPlayedSweep = false
    private var shadersDirty = true

    // Theme & cross-fade state (default locked Normal theme until caller pushes live mode)
    private var prevTheme: ResolvedTheme = DriftGaugeThemes.modeFor(DriftGaugeThemes.MODE_NORMAL).toResolved()
    private var targetTheme: ResolvedTheme = prevTheme
    private var activeTheme: ResolvedTheme = prevTheme
    private var themeFadeStartMs = 0L
    private var themeAnimating = false
    private var testFxTimeMs = 0L

    // Lifecycle-safe scheduled frame runnables (always cancelled on detach / hidden)
    private var fxFrameScheduled = false
    private var holdWakeScheduled = false
    private val fxFrameRunnable = Runnable {
        fxFrameScheduled = false
        if (canRunAmbientFx()) invalidate()
    }
    private val holdWakeRunnable = Runnable {
        holdWakeScheduled = false
        if (!staticForTest && isAttachedToWindow && windowVisibility == VISIBLE && visibility == VISIBLE) {
            invalidate()
        }
    }

    // UI style flag (cockpit well stays dark even when app is Light mode)

    // Cached typefaces
    private val d = resources.displayMetrics.density
    private val sp = resources.displayMetrics.scaledDensity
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

    // Cached circular pod radial shaders (up to 3 pods in ECO_BALANCE)
    private val podShaders = arrayOfNulls<RadialGradient>(3)
    private val podCx = FloatArray(3)
    private val podCy = FloatArray(3)
    private val podR = FloatArray(3)
    private val podInnerCol = IntArray(3)
    private val podOuterCol = IntArray(3)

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
    private var cachedPeakShort = ""
    private var cachedPeakNum = "0"

    // Cached localized strings
    private val sPeak = context.getString(R.string.sg_peak_short)
    private val sMin = context.getString(R.string.sg_min_short)
    private val sSag = context.getString(R.string.sg_sag_short)
    private val sRegen = context.getString(R.string.sg_regen_short)
    private val sPower = context.getString(R.string.ch_power)
    private val sReady = context.getString(R.string.ch_ready)
    private val sCharge = context.getString(R.string.charge_btn)
    private val sHvPack = context.getString(R.string.sg_hv_short)
    private val sUnitKw = context.getString(R.string.sg_unit_kw)
    private val sUnitHp = context.getString(R.string.sg_unit_hp)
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

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (canRunAmbientFx()) postInvalidateOnAnimation()
    }

    override fun onDetachedFromWindow() {
        cancelScheduledFrames()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != VISIBLE) {
            cancelScheduledFrames()
        } else if (canRunAmbientFx()) {
            postInvalidateOnAnimation()
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE) {
            cancelScheduledFrames()
        } else if (canRunAmbientFx()) {
            postInvalidateOnAnimation()
        }
    }

    private fun cancelScheduledFrames() {
        if (fxFrameScheduled) {
            removeCallbacks(fxFrameRunnable)
            fxFrameScheduled = false
        }
        if (holdWakeScheduled) {
            removeCallbacks(holdWakeRunnable)
            holdWakeScheduled = false
        }
        lastFrameMs = 0L
    }

    private fun canRunAmbientFx(): Boolean =
        !staticForTest &&
            !clusterMode &&
            isAttachedToWindow &&
            windowVisibility == VISIBLE &&
            visibility == VISIBLE &&
            activeTheme.fxLevel != FxLevel.OFF &&
            activeTheme.fxKind != FxKind.NONE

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
                if (theme.fxLevel == FxLevel.OFF || theme.fxKind == FxKind.NONE) {
                    if (fxFrameScheduled) {
                        removeCallbacks(fxFrameRunnable)
                        fxFrameScheduled = false
                    }
                }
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

    /** Deterministic theme snap hook for Robolectric screenshot rendering with fixed FX clock. */
    internal fun setThemeForTest(theme: ResolvedTheme, fxTimeMs: Long = 0L) {
        staticForTest = true
        cancelScheduledFrames()
        prevTheme = theme
        targetTheme = theme
        activeTheme = theme
        themeAnimating = false
        themeFadeStartMs = 0L
        testFxTimeMs = fxTimeMs
        shadersDirty = true
        invalidate()
    }

    fun triggerOpeningSweepIfEnabled() {
        if (openingSweep && !hasPlayedSweep && !staticForTest) {
            hasPlayedSweep = true
            physics.startSweep(SystemClock.uptimeMillis())
            lastFrameMs = 0L
            invalidate()
        }
    }

    /** Triggers the gauge sweep animation when the driver switches drive modes. */
    fun triggerModeSweepIfEnabled() {
        if (openingSweep && !staticForTest && isAttachedToWindow && visibility == VISIBLE && windowVisibility == VISIBLE) {
            physics.startSweep(SystemClock.uptimeMillis())
            lastFrameMs = 0L
            postInvalidateOnAnimation()
        }
    }

    fun updateTelemetry(next: DriftGaugeTelemetry) {
        telemetry = next
        val now = SystemClock.uptimeMillis()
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
        physics.update(next.kw, next.volts, next.amps, next.consPer100, now, next.plugged)
        updateAccessibility()
        if (!staticForTest) postInvalidateOnAnimation()
    }

    /** The peaks set back to zero from the settings since they were last read here. */
    fun followPeaksReset() { if (peaksSeen != peaksReset) { peaksSeen = peaksReset; resetSessionPeaks() } }
    private var peaksSeen = peaksReset

    fun resetSessionPeaks() {
        physics.resetSessionPeaks()
        cachedPeakInt = -1
        invalidate()
    }

    /** Deterministic snap hook for unit tests & screenshot renders (bypasses damping & sweep). */
    internal fun setSnapshotForTest(
        t: DriftGaugeTelemetry,
        holdDrawKw: Float = 0f,
        holdRegenKw: Float = 0f,
        peakDrawKw: Float = holdDrawKw,
        peakRegenKw: Float = holdRegenKw,
        minVolts: Float? = t.volts,
        restVolts: Float? = t.volts,
    ) {
        staticForTest = true
        cancelScheduledFrames()
        telemetry = t
        t.kw?.let { powerScale = powerScale.widenFor(it) }
        t.volts?.let { voltageRange = voltageRange.widenFor(it) }
        physics.snap(
            kw = t.kw,
            volts = t.volts,
            consPer100 = t.consPer100,
            holdDrawKw = holdDrawKw,
            holdRegenKw = holdRegenKw,
            peakDrawKw = peakDrawKw,
            peakRegenKw = peakRegenKw,
            minVolts = minVolts,
            restVolts = restVolts,
            nowMs = 0L,
        )
        tickCacheDirty = true
        shadersDirty = true
        updateAccessibility()
        invalidate()
    }

    internal val currentShownKw: Float get() = physics.shownKw
    internal val currentSessionPeakKw: Float get() = physics.sessionPeakKw
    internal val currentTheme: ResolvedTheme get() = activeTheme
    internal val isThemeAnimating: Boolean get() = themeAnimating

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
        cachedPeakShort = "$sPeak $fmt"
    }

    private fun updateAccessibility() {
        val parts = mutableListOf<String>()
        val kwTxt = telemetry.kw?.let { "${DriftGaugeMath.formatKw(it)} $sUnitKw" } ?: "—"
        parts += "${context.getString(R.string.sg_title)}: $kwTxt"
        telemetry.consPer100?.let {
            val miles = app.mg4dash.system.Units.miles(context)
            parts += "${DriftGaugeMath.formatConsNumber(it, miles)} ${consUnitShort(miles)}"
        }
        if (showHvGauge) {
            telemetry.volts?.let { parts += "${DriftGaugeMath.formatVolts(it, 1)} V" }
        }
        contentDescription = parts.joinToString(", ")
    }

    /** [txt] at the smallest size allowed, cut with an ellipsis when wider than [maxW]: never made smaller. */
    private fun small(txt: String, maxW: Float = Float.MAX_VALUE): String {
        textP.textSize = MIN_TEXT_SP * sp
        return if (textP.measureText(txt) <= maxW) txt
        else android.text.TextUtils.ellipsize(txt, android.text.TextPaint(textP), maxW, android.text.TextUtils.TruncateAt.END).toString()
    }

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

    private fun hvColorFor(volts: Float?, theme: ResolvedTheme): Int {
        if (volts == null) return theme.textSub
        return when (voltageRange.zoneFor(volts, physics.sagVolts)) {
            VoltageZone.LOW_WARN -> theme.redline
            VoltageZone.SAG -> theme.boost
            VoltageZone.HIGH -> theme.accent
            VoltageZone.NOMINAL -> theme.hv
        }
    }

    private fun powerFractionOf(kw: Float): Float =
        if (kw >= 0f) (kw / powerScale.maxDrawKw.coerceAtLeast(1f)).coerceIn(0f, 1.2f)
        else (-kw / powerScale.maxRegenKw.coerceAtLeast(1f)).coerceIn(0f, 1f) * 0.65f

    private fun redlineAmountOf(kw: Float, redlinePulse: Boolean): Float {
        if (telemetry.plugged || powerScale.peakKw <= 1f) return 0f
        if (redlinePulse) return 1f
        val start = powerScale.peakKw * 0.72f
        val full = powerScale.peakKw * 0.96f
        return ((kw - start) / (full - start).coerceAtLeast(1f)).coerceIn(0f, 1f)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 1f || h <= 1f) return

        val now = SystemClock.uptimeMillis()
        var keepAnimating = false
        if (!staticForTest) {
            val dt = if (lastFrameMs == 0L) 0.016f else ((now - lastFrameMs) / 1000f).coerceIn(0f, 0.1f)
            lastFrameMs = now
            keepAnimating = physics.step(now, dt)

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

        val theme = if (clusterMode) activeTheme else seated(activeTheme)
        val fxTime = if (staticForTest) testFxTimeMs else now
        ensureScaleStringCache()

        val sweep = if (staticForTest) null else physics.sweepFraction(now)
        val displayKw = if (sweep != null) {
            if (sweep < 0.18f) -powerScale.maxRegenKw * (sweep / 0.18f)
            else powerScale.maxDrawKw * ((sweep - 0.18f) / 0.82f)
        } else {
            physics.shownKw
        }
        val displayVolts = if (sweep != null && showHvGauge) {
            voltageRange.minV + (voltageRange.maxV - voltageRange.minV) * sweep
        } else {
            physics.shownVolts
        }
        val displayCons = physics.shownCons ?: telemetry.consPer100
        val holdDraw = if (sweep != null) 0f else physics.holdPeakKw
        val holdRegen = if (sweep != null) 0f else physics.holdPeakRegenKw
        val redlinePulse = !staticForTest && shiftLights &&
            DriftGaugeMath.isRedlineFlash(displayKw, powerScale.peakKw) &&
            !telemetry.plugged
        if (redlinePulse) keepAnimating = true
        val pFrac = powerFractionOf(displayKw)
        val rAmt = redlineAmountOf(displayKw, redlinePulse)

        if (physics.sessionPeakKw > 1f) ensurePeakStringCache(physics.sessionPeakKw)

        if (clusterMode) {
            // The instruments' own black, which also hides the car's tile underneath; then a square of 260 × 260
            canvas.drawColor(clusterBgColor)
            val minDim = min(w, h)
            val scale = minDim / CLUSTER_SIDE
            val save = canvas.save()
            canvas.translate((w - minDim) / 2f, (h - minDim) / 2f)
            canvas.scale(scale, scale)

            val cTheme = theme.copy(fxLevel = FxLevel.OFF)
            DriftGaugeEffects.needleHalo = false
            when (cTheme.layout) {
                ModeLayout.NORMAL_ARC -> filling(canvas, 42f, 34f, 218f, 174f, cTheme) { drawClusterNormalArc(canvas, displayKw, holdDraw, redlinePulse, cTheme) }
                ModeLayout.ECO_BALANCE -> filling(canvas, 70f, 42f, 190f, 144f, cTheme) { drawClusterEcoBalance(canvas, displayKw, holdDraw, holdRegen, cTheme) }
                ModeLayout.SPORT_IMPACT -> filling(canvas, 8f, 30f, 252f, 236f, cTheme) { drawClusterSportImpact(canvas, displayKw, holdDraw, holdRegen, redlinePulse, cTheme) }
                ModeLayout.SNOW_DIAL -> filling(canvas, 52f, 62f, 208f, 192f, cTheme) { drawClusterSnowDial(canvas, displayKw, holdDraw, holdRegen, redlinePulse, cTheme) }
                ModeLayout.CUSTOM_DRIFT -> filling(canvas, 8f, 22f, 252f, 236f, cTheme) { drawClusterCustomDrift(canvas, displayKw, holdDraw, holdRegen, redlinePulse, cTheme) }
                else -> drawClassic(canvas, CLUSTER_SIDE, CLUSTER_SIDE, displayKw, displayVolts, displayCons, holdDraw, holdRegen, redlinePulse, cTheme)
            }
            DriftGaugeEffects.needleHalo = true
            canvas.restoreToCount(save)
        } else {
            // The background, melting into the page: no frame, no name, nothing to touch. Everything is set in the settings
            edges.draw(canvas, w, h) { drawBackground(canvas, w, h, theme, pFrac, rAmt, fxTime) }

            when (theme.layout) {
                ModeLayout.NORMAL_ARC -> drawNormalArc(canvas, w, h, displayKw, displayVolts, displayCons, holdDraw, redlinePulse, theme)
                ModeLayout.ECO_BALANCE -> drawEcoBalance(canvas, w, h, displayKw, displayVolts, displayCons, holdDraw, holdRegen, theme)
                ModeLayout.SPORT_IMPACT -> drawSportImpact(canvas, w, h, displayKw, displayVolts, displayCons, holdDraw, holdRegen, now, redlinePulse, theme)
                ModeLayout.SNOW_DIAL -> drawSnowDial(canvas, w, h, displayKw, displayVolts, displayCons, holdDraw, holdRegen, now, redlinePulse, theme)
                ModeLayout.CUSTOM_DRIFT -> drawCustomDrift(canvas, w, h, displayKw, displayVolts, displayCons, holdDraw, holdRegen, now, redlinePulse, theme)
                else -> drawClassic(canvas, w, h, displayKw, displayVolts, displayCons, holdDraw, holdRegen, redlinePulse, theme)
            }

        }

        shadersDirty = false

        // 4. Lifecycle-safe frame scheduling (60fps for active motion, ~30fps for idle ambient FX)
        if (!staticForTest) {
            if (keepAnimating) {
                if (fxFrameScheduled) {
                    removeCallbacks(fxFrameRunnable)
                    fxFrameScheduled = false
                }
                if (holdWakeScheduled) {
                    removeCallbacks(holdWakeRunnable)
                    holdWakeScheduled = false
                }
                postInvalidateOnAnimation()
            } else if (canRunAmbientFx()) {
                lastFrameMs = 0L
                if (!fxFrameScheduled) {
                    fxFrameScheduled = true
                    postDelayed(fxFrameRunnable, AMBIENT_FX_FRAME_MS)
                }
            } else {
                lastFrameMs = 0L
                val wake = physics.nextHoldWakeMs(now)
                if (wake != null && !holdWakeScheduled && isAttachedToWindow && windowVisibility == VISIBLE && visibility == VISIBLE) {
                    holdWakeScheduled = true
                    postDelayed(holdWakeRunnable, wake.coerceAtLeast(16L))
                }
            }
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Shared Themed Cockpit Panel Base
    // ─────────────────────────────────────────────────────────────────────────

    private val classic = ClassicDials()
    private var classicFrom: ResolvedTheme? = null
    private lateinit var classicFace: DriftGaugeThemes.DialFace
    private lateinit var classicBeside: DriftGaugeThemes.DialFace

    /** The classic dials: on the page over the panel, on the cluster straight on its black. */
    private fun drawClassic(c: Canvas, w: Float, h: Float, kw: Float, volts: Float?, cons: Float?, holdDraw: Float, holdRegen: Float, redlinePulse: Boolean, theme: ResolvedTheme) {
        if (classicFrom != theme) {
            classicFrom = theme
            classicBeside = theme.dial.over(if (clusterMode) clusterBgColor else theme.wellTop)
            classicFace = if (clusterMode) classicBeside else theme.dial
        }
        val known = telemetry.kw != null || staticForTest
        val miles = app.mg4dash.system.Units.miles(context); val hp = powerUnit == PowerUnit.HP
        val number = DriftGaugeMath.formatPower(if (known) kw else null, powerUnit)
        classic.draw(
            c, theme.layout, classicFace, classicBeside, theme.needleStyle,
            ClassicDials.Reading(
                kw = kw, value = if (known && kw < -0.5f) "−$number" else number, unit = if (hp) sUnitHp else sUnitKw,
                second = if (powerUnit == PowerUnit.BOTH && known) "${DriftGaugeMath.hp(abs(kw))} $sUnitHp" else null, mul = if (hp) DriftGaugeMath.HP_PER_KW else 1f,
                scale = powerScale, alert = redlinePulse, holdDraw = if (shiftLights) holdDraw else 0f, holdRegen = if (shiftLights) holdRegen else 0f,
                cons = cons?.takeIf { it.isFinite() }?.let { if (!miles) it else if (it <= 0.5f) 8f else (100f / 1.609344f) / it }, consText = DriftGaugeMath.formatConsNumber(cons, miles), consUnit = consUnitShort(miles), miles = miles,
                volts = volts, voltsText = DriftGaugeMath.formatVolts(volts, 0), ampsText = DriftGaugeMath.formatAmps(telemetry.amps), range = voltageRange, hv = showHvGauge,
            ),
            if (clusterMode) ClassicDials.Place(w, h, CLUSTER_MIN_TEXT, 1f, plain = true) else ClassicDials.Place(w, h, MIN_TEXT_SP * sp, d, plain = false),
        )
    }

    /** What [draw] puts between these edges, made as large as the square allows; the voltage under it when it was asked for. */
    private inline fun filling(c: Canvas, l: Float, t: Float, r: Float, b: Float, theme: ResolvedTheme, draw: () -> Unit) {
        val volts = if (showHvGauge) physics.shownVolts ?: telemetry.volts else null
        val room = CLUSTER_SIDE - 8f; val high = if (volts != null) room - 26f else room
        val k = min(room / (r - l), high / (b - t))
        val save = c.save()
        c.translate(CLUSTER_SIDE / 2f, 4f + high / 2f); c.scale(k, k); c.translate(-(l + r) / 2f, -(t + b) / 2f)
        draw()
        c.restoreToCount(save)
        if (volts != null) {
            textP.typeface = boldFont; textP.textSize = 18f; textP.textAlign = Paint.Align.CENTER; textP.color = hvColorFor(volts, theme)
            c.drawText("${volts.roundToInt()} V · ${DriftGaugeMath.formatAmps(telemetry.amps)}", CLUSTER_SIDE / 2f, 251f, textP)
        }
    }

    /** The page the gauge is drawn on, and the look made for it. */
    private val page = Themes.color(context, R.color.bg_bottom)
    private val edges = EdgeFade()
    private var seatedFrom: ResolvedTheme? = null
    private lateinit var seatedTheme: ResolvedTheme
    private fun seated(t: ResolvedTheme): ResolvedTheme {
        if (seatedFrom != t) { seatedFrom = t; seatedTheme = DriftGaugeThemes.onPage(t, page) }
        return seatedTheme
    }

    private fun drawBackground(c: Canvas, w: Float, h: Float, theme: ResolvedTheme, powerFrac: Float, redlineAmt: Float, fxTimeMs: Long) {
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
            timeMs = fxTimeMs,
            density = d,
            drawFx = true,
        )
    }

    // ─────────────────────────────────────────────────────────────────────────
    // LAYOUT 1: NORMAL_ARC (Ultra-Clean Plain kW Hero + Single Luminous Band)
    // ─────────────────────────────────────────────────────────────────────────

    private fun drawNormalArc(
        c: Canvas, w: Float, h: Float,
        kw: Float, volts: Float?, cons: Float?,
        holdDraw: Float, redlinePulse: Boolean,
        theme: ResolvedTheme,
    ) {
        val cx = w * 0.50f
        val cy = if (showHvGauge) h * 0.43f else h * 0.53f
        val r = if (showHvGauge) min(w * 0.36f, h * 0.37f) else min(w * 0.42f, h * 0.445f)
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
                fxLevel = FxLevel.SUBTLE,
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

        // Subtle peak-hold hairline only when shift lights active & well above current draw
        if (shiftLights && holdDraw > kw + 3f && holdDraw > 1f) {
            val pRad = Math.toRadians(angFor(holdDraw).toDouble())
            strokeP.strokeWidth = 2.0f * d
            strokeP.color = ColorUtils.setAlphaComponent(theme.textHero, 130)
            c.drawLine(
                cx + cos(pRad).toFloat() * (r - strokeW * 0.85f),
                cy + sin(pRad).toFloat() * (r - strokeW * 0.85f),
                cx + cos(pRad).toFloat() * (r + strokeW * 0.85f),
                cy + sin(pRad).toFloat() * (r + strokeW * 0.85f),
                strokeP,
            )
        }

        // Huge ultra-clean plain centered hero kW readout
        drawPowerCenterText(
            c, cx, cy + r * 0.02f, r * 1.24f, kw, redlinePulse, theme,
            withGlow = false,
            heroMaxSp = 84f * sp,
        )

        // Bottom strip: ultra-minimal pill (or clean dual bar when HV is on)
        if (showHvGauge) {
            val cardTop = h * 0.74f
            val cardBot = h - 11f * d
            val gap = 10f * d
            val mid = w * 0.45f
            drawTelemetryCard(c, 14f * d, cardTop, mid - gap / 2f, cardBot, theme = theme) { l, t, rr, b ->
                drawConsCardContent(c, l, t, rr, b, cons, theme)
            }
            drawTelemetryCard(c, mid + gap / 2f, cardTop, w - 14f * d, cardBot, theme = theme) { l, t, rr, b ->
                drawHvBarCardContent(c, l, t, rr, b, volts, telemetry.amps, theme)
            }
        } else {
            drawConsPill(c, cx, cy + r * 0.67f, w - 40f * d, 36f * d, cons, theme)
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    // LAYOUT 2: ECO_BALANCE (Efficiency Pods + Live Sweet-Spot Balance Game)
    // ─────────────────────────────────────────────────────────────────────────

    private fun drawEcoBalance(
        c: Canvas, w: Float, h: Float,
        kw: Float, volts: Float?, cons: Float?,
        holdDraw: Float, holdRegen: Float,
        theme: ResolvedTheme,
    ) {
        val podCy = h * 0.385f
        if (showHvGauge) {
            val podR = min(w * 0.155f, h * 0.25f)
            drawEcoPowerPod(c, slot = 0, cx = w * 0.168f, cy = podCy, r = podR, kw = kw, holdDraw = holdDraw, holdRegen = holdRegen, theme = theme)
            drawEcoConsDeltaPod(c, slot = 1, cx = w * 0.50f, cy = podCy, r = podR, cons = cons, theme = theme)
            drawHvPod(c, slot = 2, cx = w * 0.832f, cy = podCy, r = podR, volts = volts, amps = telemetry.amps, theme = theme)
        } else {
            val podR = min(w * 0.22f, h * 0.30f)
            drawEcoPowerPod(c, slot = 0, cx = w * 0.258f, cy = podCy, r = podR, kw = kw, holdDraw = holdDraw, holdRegen = holdRegen, theme = theme)
            drawEcoConsDeltaPod(c, slot = 1, cx = w * 0.742f, cy = podCy, r = podR, cons = cons, theme = theme)
        }

        // Prominent lower interactive Eco Balance Game deck
        drawEcoBalanceBarDeck(c, 14f * d, h * 0.715f, w - 14f * d, h - 10f * d, kw, theme)
    }

    private fun drawEcoPowerPod(
        c: Canvas, slot: Int, cx: Float, cy: Float, r: Float,
        kw: Float, holdDraw: Float, holdRegen: Float,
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
            fxLevel = FxLevel.SUBTLE,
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
                bloomStrength = theme.bloomStrength * 0.9f,
                fxLevel = theme.fxLevel,
                strokeCap = Paint.Cap.BUTT,
            )
        }

        // Crisp 0 & 20kW sweet-spot ticks
        drawThinTickNeedle(c, cx, cy, r * 0.73f, r * 0.91f, DEFI_ZERO_DEG, 2.0f * d, theme.tickMajor)
        drawThinTickNeedle(c, cx, cy, r * 0.75f, r * 0.91f, sweetEndDeg, 2.0f * d, theme.accent)

        if (shiftLights && holdDraw > kw + 1f && holdDraw > 1f) {
            drawThinTickNeedle(c, cx, cy, r * 0.72f, r * 0.88f, powerAngleDefi(holdDraw), 2f * d, ColorUtils.setAlphaComponent(theme.boost, 180))
        }
        if (shiftLights && holdRegen > 1f && -holdRegen < kw - 1f) {
            drawThinTickNeedle(c, cx, cy, r * 0.72f, r * 0.88f, powerAngleDefi(-holdRegen), 2f * d, ColorUtils.setAlphaComponent(theme.regen, 180))
        }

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

        drawPowerCenterText(c, cx, cy - r * 0.02f, r * 0.95f, kw, redlinePulse = false, theme = theme, room = r * 0.70f)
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
                bloomStrength = theme.bloomStrength * 0.88f,
                fxLevel = theme.fxLevel,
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
        c.drawText(small(shortConsSourceLabel(telemetry.consSource).caps(context), chord(r * 0.74f, r * 0.50f)), cx, cy - r * 0.31f, textP)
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
            fxLevel = FxLevel.SUBTLE,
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
        kw: Float, volts: Float?, cons: Float?,
        holdDraw: Float, holdRegen: Float,
        now: Long, redlinePulse: Boolean,
        theme: ResolvedTheme,
    ) {
        val marginX = 20f * d
        val barLeft = marginX
        val barRight = w - marginX - 4f * d
        val maxSegH = (h * 0.118f).coerceIn(28f * d, 42f * d)
        val peakY = (if (shiftLights) 38f else 18f) * d + maxSegH
        val baseY = h * 0.425f

        // Punchy 8-LED linear shift-light bar centered in the header gap
        if (shiftLights) {
            val barW = (w - 48f * d).coerceAtMost(220f * d)
            drawLinearShiftLights(c, (w - barW) / 2f, 14f * d, barW, 12f * d, 8, kw, now, redlinePulse, theme)
        }

        val totalSeg = TACH_REGEN_SEGS + TACH_DRAW_SEGS
        val zeroSeg = TACH_REGEN_SEGS
        val litDraw = if (kw > 0.3f) {
            ((kw / powerScale.maxDrawKw.coerceAtLeast(1f)).coerceIn(0f, 1f) * TACH_DRAW_SEGS).roundToInt()
        } else 0
        val litRegen = if (kw < -0.3f) {
            ((-kw / powerScale.maxRegenKw.coerceAtLeast(1f)).coerceIn(0f, 1f) * TACH_REGEN_SEGS).roundToInt()
        } else 0
        val holdDrawIdx = if (shiftLights && holdDraw > 1f) {
            (zeroSeg + ((holdDraw / powerScale.maxDrawKw.coerceAtLeast(1f)).coerceIn(0f, 1f) * TACH_DRAW_SEGS).roundToInt() - 1)
                .coerceIn(zeroSeg, totalSeg - 1)
        } else -1
        val holdRegenIdx = if (shiftLights && holdRegen > 1f) {
            (zeroSeg - ((holdRegen / powerScale.maxRegenKw.coerceAtLeast(1f)).coerceIn(0f, 1f) * TACH_REGEN_SEGS).roundToInt())
                .coerceIn(0, zeroSeg - 1)
        } else -1

        val contFrac = (powerScale.continuousKw / powerScale.maxDrawKw.coerceAtLeast(1f)).coerceIn(0f, 1f)
        val redFrac = (powerScale.peakKw * 0.80f / powerScale.maxDrawKw.coerceAtLeast(1f)).coerceIn(0f, 1f)
        val bloomMult = when (theme.fxLevel) {
            FxLevel.OFF -> 0f
            FxLevel.SUBTLE -> theme.bloomStrength * 0.45f
            FxLevel.ARCADE_MAX -> theme.bloomStrength
        }

        fillP.shader = null
        strokeP.strokeJoin = Paint.Join.ROUND
        strokeP.strokeCap = Paint.Cap.ROUND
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
            val isPeakHold = (i == holdDrawIdx && holdDrawIdx >= zeroSeg + litDraw) ||
                (i == holdRegenIdx && holdRegenIdx < zeroSeg - litRegen)

            val skew = 3.5f * d
            path.reset()
            path.moveTo(x0 + skew, y0 - segH)
            path.lineTo(x1 + skew, y1 - segH)
            path.lineTo(x1, y1)
            path.lineTo(x0, y0)
            path.close()

            when {
                isPeakHold -> {
                    val holdCol = if (isRegen) theme.regen else ColorUtils.blendARGB(segColor, Color.WHITE, 0.32f)
                    if (bloomMult > 0.05f) {
                        strokeP.strokeWidth = 6f * d
                        strokeP.color = ColorUtils.setAlphaComponent(holdCol, (78f * bloomMult).toInt().coerceIn(0, 155))
                        c.drawPath(path, strokeP)
                    }
                    fillP.color = holdCol
                    c.drawPath(path, fillP)
                }
                lit -> {
                    if (bloomMult > 0.05f) {
                        strokeP.strokeWidth = 10f * d
                        strokeP.color = ColorUtils.setAlphaComponent(segColor, (28f * bloomMult).toInt().coerceIn(0, 80))
                        c.drawPath(path, strokeP)
                        strokeP.strokeWidth = 4.8f * d
                        strokeP.color = ColorUtils.setAlphaComponent(segColor, (74f * bloomMult).toInt().coerceIn(0, 148))
                        c.drawPath(path, strokeP)
                    }
                    fillP.color = segColor
                    c.drawPath(path, fillP)
                    if (bloomMult > 0.35f) {
                        strokeP.strokeWidth = 1.5f * d
                        strokeP.color = ColorUtils.setAlphaComponent(
                            ColorUtils.blendARGB(segColor, Color.WHITE, 0.6f),
                            (145f * bloomMult).toInt().coerceIn(0, 210),
                        )
                        c.drawLine(x0 + skew, y0 - segH, x1 + skew, y1 - segH, strokeP)
                    }
                }
                else -> {
                    fillP.color = if (!isRegen && drawFrac >= redFrac) {
                        ColorUtils.setAlphaComponent(theme.redline, 56)
                    } else {
                        theme.trackOff
                    }
                    c.drawPath(path, fillP)
                }
            }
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

        // SUPERSIZED ultra-bold high-impact hero kW/HP readout!
        val heroBaseline = h * 0.685f
        val heroKw = DriftGaugeMath.formatPower(if (telemetry.kw == null && !staticForTest) null else kw, powerUnit)
        val unitStr = if (powerUnit == PowerUnit.HP) sUnitHp else sUnitKw
        val heroSize = (h * 0.21f).coerceIn(54f * sp, 88f * sp)
        textP.typeface = heroFont
        textP.textSize = heroSize
        textP.textAlign = Paint.Align.LEFT
        val numX = 24f * d
        val glowCol = if (kw < -0.5f) theme.regen else if (redlinePulse) theme.redline else theme.accent
        if (theme.fxLevel != FxLevel.OFF) {
            textP.color = ColorUtils.setAlphaComponent(glowCol, (58f * theme.bloomStrength).toInt().coerceIn(24, 92))
            c.drawText(heroKw, numX, heroBaseline + 2f * d, textP)
        }
        textP.color = when {
            kw < -0.5f -> theme.regen
            redlinePulse -> theme.redline
            else -> theme.textHero
        }
        c.drawText(heroKw, numX, heroBaseline, textP)
        val numW = textP.measureText(heroKw)

        // Stacked status & unit beside giant number
        textP.typeface = boldFont
        textP.textSize = MIN_TEXT_SP * sp
        textP.color = theme.textSub
        c.drawText(unitStr, numX + numW + 10f * d, heroBaseline - 4f * d, textP)

        textP.typeface = boldFont
        textP.color = glowCol
        val stTxt = when {
            telemetry.charging -> sCharge
            kw < -0.5f -> sRegen
            abs(kw) <= 0.5f -> sReady
            else -> sPower
        }
        c.drawText(small(stTxt, w * 0.24f), numX + numW + 10f * d, heroBaseline - 32f * d, textP)
        textP.letterSpacing = 0f

        // Right-aligned bold HP & PEAK stack
        textP.textAlign = Paint.Align.RIGHT
        val rx = w - 24f * d
        if (powerUnit == PowerUnit.BOTH || powerUnit == PowerUnit.KW) {
            textP.typeface = heroFont
            textP.textSize = (h * 0.092f).coerceIn(20f * sp, 32f * sp)
            textP.color = theme.textHero
            c.drawText("${DriftGaugeMath.hp(abs(kw))} $sUnitHp", rx, heroBaseline - 28f * d, textP)
        }
        if (physics.sessionPeakKw > 1f) {
            textP.typeface = boldFont
            textP.textSize = MIN_TEXT_SP * sp
            textP.color = theme.boost
            c.drawText(cachedPeakFull, rx, heroBaseline - 2f * d, textP)
        }

        // High-contrast bottom telemetry strip
        val stripTop = h * 0.735f
        val stripBot = h - 10f * d
        val gap = 10f * d
        if (showHvGauge) {
            val mid = w * 0.44f
            drawTelemetryCard(c, 12f * d, stripTop, mid - gap / 2f, stripBot, theme = theme) { l, t, rr, b ->
                drawConsCardContent(c, l, t, rr, b, cons, theme)
            }
            drawTelemetryCard(c, mid + gap / 2f, stripTop, w - 12f * d, stripBot, theme = theme) { l, t, rr, b ->
                drawHvBarCardContent(c, l, t, rr, b, volts, telemetry.amps, theme)
            }
        } else {
            drawTelemetryCard(c, 12f * d, stripTop, w - 12f * d, stripBot, theme = theme) { l, t, rr, b ->
                drawConsCardContent(c, l, t, rr, b, cons, theme)
            }
        }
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
        kw: Float, volts: Float?, cons: Float?,
        holdDraw: Float, holdRegen: Float,
        now: Long, redlinePulse: Boolean,
        theme: ResolvedTheme,
    ) {
        val cx: Float
        val cy: Float
        val r: Float
        if (showHvGauge) {
            cx = w * 0.32f
            cy = h * 0.565f
            r = min(w * 0.275f, h * 0.385f)
        } else {
            cx = w * 0.50f
            cy = h * 0.49f
            r = min(w * 0.40f, h * 0.41f)
        }

        if (shiftLights) {
            drawArcShiftLights(c, cx, cy, r * 1.07f, 5, kw, now, redlinePulse, startDeg = 242f, endDeg = 298f, theme = theme)
        }

        drawDialWell(c, slot = 0, cx = cx, cy = cy, r = r, theme = theme, warnRim = redlinePulse)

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
                bloomStrength = theme.bloomStrength,
                fxLevel = theme.fxLevel,
                strokeCap = Paint.Cap.BUTT,
            )
        }

        // Precision graduated tick marks & radial numerals
        drawPowerTicks(c, cx, cy, r, ::powerAngleDefi, theme)

        // Peak-hold ghost needles
        if (shiftLights && holdDraw > 1f && holdDraw > kw + 1f) {
            drawThinTickNeedle(c, cx, cy, r * 0.72f, r * 0.88f, powerAngleDefi(holdDraw), 2.3f * d, ColorUtils.setAlphaComponent(theme.boost, 200))
        }
        if (shiftLights && holdRegen > 1f && -holdRegen < kw - 1f) {
            drawThinTickNeedle(c, cx, cy, r * 0.72f, r * 0.88f, powerAngleDefi(-holdRegen), 2.3f * d, ColorUtils.setAlphaComponent(theme.regen, 200))
        }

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

        drawPowerCenterText(c, cx, cy - r * 0.04f, r, kw, redlinePulse, theme, statusMax = r * 0.70f)
        drawConsPill(c, cx, cy + r * 0.66f, chord(r * 0.94f, r * 0.72f), 32f * d, cons, theme)

        if (!showHvGauge && physics.sessionPeakKw > 1f) {
            drawSmallBadge(c, 14f * d, h - 26f * d, cachedPeakFull, theme.accent, theme, alignLeft = true)
        } else if (showHvGauge && physics.sessionPeakKw > 1f) {
            drawSmallBadge(c, w * 0.80f, h - 26f * d, cachedPeakFull, theme.accent, theme, alignLeft = false)
        }

        if (showHvGauge) {
            val hvCx = w * 0.80f
            val hvCy = h * 0.50f
            val hvR = min(w * 0.175f, h * 0.295f)
            drawHvPod(c, slot = 2, cx = hvCx, cy = hvCy, r = hvR, volts = volts, amps = telemetry.amps, theme = theme)
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    // LAYOUT 5: CUSTOM_DRIFT (Signature Wild JDM / Outrun Drift Cockpit!)
    // ─────────────────────────────────────────────────────────────────────────

    private fun drawCustomDrift(
        c: Canvas, w: Float, h: Float,
        kw: Float, volts: Float?, cons: Float?,
        holdDraw: Float, holdRegen: Float,
        now: Long, redlinePulse: Boolean,
        theme: ResolvedTheme,
    ) {
        // Crown shift-light strip centered cleanly in header gap (zero collision with drift needle)
        if (shiftLights) {
            val barW = (w - 48f * d).coerceAtMost(210f * d)
            drawLinearShiftLights(c, (w - barW) / 2f, 14f * d, barW, 11f * d, 7, kw, now, redlinePulse, theme)
        }

        // 1. Wide sweeping top neon turbo/boost elliptical arc
        val arcRx = (w * 0.39f).coerceAtLeast(140f)
        val arcRy = (h * 0.34f).coerceAtLeast(95f)
        val arcCx = w * 0.50f
        val arcCy = (if (shiftLights) 46f else 26f) * d + arcRy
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
            bloomStrength = theme.bloomStrength * 0.85f,
            fxLevel = theme.fxLevel,
            strokeCap = Paint.Cap.ROUND,
        )

        // Active multi-zone neon boost arc
        if (kw > 0.3f) {
            val cont = powerScale.continuousKw
            val red = powerScale.peakKw * 0.80f
            val p1 = kw.coerceAtMost(cont)
            if (p1 > 0.1f) {
                DriftGaugeEffects.drawBloomArc(
                    c, rect, zeroDeg, driftAng(p1) - zeroDeg, arcW, theme.cruise,
                    theme.bloomStrength * 1.05f, theme.fxLevel, Paint.Cap.BUTT,
                )
            }
            if (kw > cont) {
                val a1 = driftAng(cont)
                val p2 = kw.coerceAtMost(red)
                DriftGaugeEffects.drawBloomArc(
                    c, rect, a1, (driftAng(p2) - a1).coerceAtLeast(0.6f), arcW, theme.boost,
                    theme.bloomStrength * 1.1f, theme.fxLevel, Paint.Cap.BUTT,
                )
            }
            if (kw > red) {
                val a2 = driftAng(red)
                DriftGaugeEffects.drawBloomArc(
                    c, rect, a2, (driftAng(kw) - a2).coerceAtLeast(0.6f), arcW, theme.redline,
                    theme.bloomStrength * 1.25f, theme.fxLevel, Paint.Cap.BUTT,
                )
            }
        } else if (kw < -0.3f) {
            DriftGaugeEffects.drawBloomArc(
                c, rect, zeroDeg, driftAng(kw) - zeroDeg, arcW, theme.regen,
                theme.bloomStrength * 1.05f, theme.fxLevel, Paint.Cap.BUTT,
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

        // Subtle peak-hold glowing diamond tick on boost arc
        if (shiftLights && holdDraw > kw + 1f && holdDraw > 1f) {
            val hRad = Math.toRadians(driftAng(holdDraw).toDouble()).toFloat()
            val hx = arcCx + cos(hRad) * arcRx
            val hy = arcCy + sin(hRad) * arcRy
            fillP.color = theme.boost
            c.drawCircle(hx, hy, 4.2f * d, fillP)
        }

        // 2. Angled Twin-Rail Power / Regen Flank Bars (RX-7 / fighter-jet style!)
        val railTop = h * 0.31f
        val railBot = h * 0.65f
        val railW = (w * 0.036f).coerceIn(18f * d, 28f * d)
        val railSlant = (w * 0.028f).coerceIn(12f * d, 24f * d)
        val segs = 12
        val regenFrac = if (kw < -0.3f) (-kw / powerScale.maxRegenKw.coerceAtLeast(1f)).coerceIn(0f, 1f) else 0f
        val drawFrac = if (kw > 0.3f) (kw / powerScale.maxDrawKw.coerceAtLeast(1f)).coerceIn(0f, 1f) else 0f
        val holdDrawFrac = if (shiftLights && holdDraw > 1f) (holdDraw / powerScale.maxDrawKw.coerceAtLeast(1f)).coerceIn(0f, 1f) else 0f
        val holdRegenFrac = if (shiftLights && holdRegen > 1f) (holdRegen / powerScale.maxRegenKw.coerceAtLeast(1f)).coerceIn(0f, 1f) else 0f

        drawAngledRail(
            c, leftSide = true,
            xBot = 24f * d, xTop = 24f * d + railSlant,
            yTop = railTop, yBot = railBot, barW = railW,
            segs = segs, fillFrac = regenFrac, holdFrac = holdRegenFrac,
            theme = theme, label = sRegenCaps,
        )
        drawAngledRail(
            c, leftSide = false,
            xBot = w - 24f * d - railW, xTop = w - 24f * d - railW - railSlant,
            yTop = railTop, yBot = railBot, barW = railW,
            segs = segs, fillFrac = drawFrac, holdFrac = holdDrawFrac,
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
            redlinePulse -> theme.redline
            kw > powerScale.continuousKw -> theme.boost
            else -> theme.accent
        }

        textP.typeface = boldFont
        textP.textAlign = Paint.Align.CENTER
        textP.color = statusCol
        c.drawText(small(statusTxt, w * 0.5f), arcCx, heroCy - h * 0.125f, textP)
        textP.letterSpacing = 0f

        val heroStr = DriftGaugeMath.formatPower(if (telemetry.kw == null && !staticForTest) null else kw, powerUnit)
        val unitStr = if (powerUnit == PowerUnit.HP) sUnitHp else sUnitKw
        val heroSp = (h * 0.19f).coerceIn(50f * sp, 84f * sp)
        textP.typeface = heroFont
        textP.textSize = heroSp
        val heroBaseY = heroCy + heroSp * 0.28f
        val heroGlow = if (kw < -0.5f) theme.regen else if (redlinePulse) theme.redline else theme.accent
        if (theme.fxLevel != FxLevel.OFF) {
            textP.color = ColorUtils.setAlphaComponent(heroGlow, (72f * theme.bloomStrength).toInt().coerceIn(28, 110))
            c.drawText(heroStr, arcCx, heroBaseY + 1.5f * d, textP)
            textP.color = ColorUtils.setAlphaComponent(
                ColorUtils.blendARGB(heroGlow, Color.WHITE, 0.2f),
                (55f * theme.bloomStrength).toInt().coerceIn(22, 90),
            )
            c.drawText(heroStr, arcCx, heroBaseY, textP)
        }
        textP.color = if (kw < -0.5f) theme.regen else if (redlinePulse) theme.redline else theme.textHero
        c.drawText(heroStr, arcCx, heroBaseY, textP)

        textP.typeface = boldFont
        textP.textSize = MIN_TEXT_SP * sp
        textP.color = theme.textSub
        val subLine = if (powerUnit == PowerUnit.HP) unitStr else "$unitStr  ·  ${DriftGaugeMath.hp(abs(kw))} $sUnitHp"
        c.drawText(subLine, arcCx, heroBaseY + 28f * d, textP)
        textP.letterSpacing = 0f

        // 4. Lower Synthwave Telemetry Deck (PEAK | AMPS | CONS | optional HV)
        val deckTop = h * 0.745f
        val deckBot = h - 10f * d
        val sidePad = 14f * d
        val gap = 8f * d
        val count = if (showHvGauge) 4 else 3
        val tileW = (w - sidePad * 2f - gap * (count - 1)) / count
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
            drawMiniStatTile(c, l, t, rr, b, shortConsSourceLabel(telemetry.consSource).caps(context), cStr, consUnitShort(miles), consCol, theme)
        }
        x0 += tileW + gap

        // Tile 4: HV PACK (optional)
        if (showHvGauge) {
            val hvCol = hvColorFor(volts, theme)
            drawDriftTile(c, x0, deckTop, x0 + tileW, deckBot, hvCol, theme) { l, t, rr, b ->
                val vStr = volts?.let { DriftGaugeMath.formatVolts(it, 0) } ?: "—"
                val subTxt = physics.sessionMinVolts?.let { "V · $sMin ${it.roundToInt()}" } ?: "V"
                drawMiniStatTile(c, l, t, rr, b, sHvPack, vStr, subTxt, hvCol, theme)
            }
        }
    }

    private fun drawAngledRail(
        c: Canvas, leftSide: Boolean,
        xBot: Float, xTop: Float, yTop: Float, yBot: Float, barW: Float,
        segs: Int, fillFrac: Float, holdFrac: Float,
        theme: ResolvedTheme, label: String,
    ) {
        val litCount = (fillFrac * segs).roundToInt()
        val holdIdx = if (holdFrac > 0.02f) ((holdFrac * segs).roundToInt() - 1).coerceIn(0, segs - 1) else -1
        val stepH = (yBot - yTop) / segs
        val gapH = stepH * 0.24f
        val bloomMult = when (theme.fxLevel) {
            FxLevel.OFF -> 0f
            FxLevel.SUBTLE -> theme.bloomStrength * 0.45f
            FxLevel.ARCADE_MAX -> theme.bloomStrength
        }

        fillP.shader = null
        strokeP.strokeJoin = Paint.Join.ROUND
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
            val lit = i < litCount
            val isHold = i == holdIdx && holdIdx >= litCount

            path.reset()
            path.moveTo(sxTop, syTop)
            path.lineTo(sxTop + barW, syTop)
            path.lineTo(sxBot + barW, syBot)
            path.lineTo(sxBot, syBot)
            path.close()

            if (lit || isHold) {
                val col = if (isHold) ColorUtils.blendARGB(segColor, Color.WHITE, 0.35f) else segColor
                if (bloomMult > 0.05f) {
                    strokeP.strokeWidth = 6.5f * d
                    strokeP.color = ColorUtils.setAlphaComponent(col, (48f * bloomMult).toInt().coerceIn(0, 110))
                    c.drawPath(path, strokeP)
                }
                fillP.color = col
                c.drawPath(path, fillP)
            } else {
                fillP.color = ColorUtils.setAlphaComponent(theme.trackOff, 210)
                c.drawPath(path, fillP)
            }
        }

        // Crisp angled rail label tucked underneath
        textP.typeface = boldFont
        textP.textAlign = if (leftSide) Paint.Align.LEFT else Paint.Align.RIGHT
        textP.color = if (leftSide) theme.regen else theme.accent
        c.drawText(small(label, width * 0.24f), if (leftSide) xBot - 6f * d else xBot + barW + 6f * d, yBot + 22f * d, textP)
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
        c.drawText(small(title, r - l - 12f * d), cx, t + 24f * d, textP)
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
                widthPx, theme.cruise, theme.bloomStrength, theme.fxLevel, Paint.Cap.BUTT,
            )
        }
        if (kw > cont) {
            val a1 = powerAngleDefi(cont)
            val p2 = kw.coerceAtMost(red)
            DriftGaugeEffects.drawBloomArc(
                c, box, a1, (powerAngleDefi(p2) - a1).coerceAtLeast(0.6f),
                widthPx, theme.boost, theme.bloomStrength, theme.fxLevel, Paint.Cap.BUTT,
            )
        }
        if (kw > red) {
            val a2 = powerAngleDefi(red)
            DriftGaugeEffects.drawBloomArc(
                c, box, a2, (powerAngleDefi(kw) - a2).coerceAtLeast(0.6f),
                widthPx, theme.redline, theme.bloomStrength * 1.15f, theme.fxLevel, Paint.Cap.BUTT,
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
        kw: Float, redlinePulse: Boolean, theme: ResolvedTheme,
        withGlow: Boolean = theme.fxLevel != FxLevel.OFF,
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
            redlinePulse -> theme.redline
            kw > powerScale.continuousKw -> theme.boost
            else -> theme.accent
        }

        textP.typeface = boldFont
        val heroStr = DriftGaugeMath.formatPower(if (telemetry.kw == null && !staticForTest) null else kw, powerUnit)
        val unitStr = if (powerUnit == PowerUnit.HP) sUnitHp else sUnitKw
        val heroSp = (r * 0.42f).coerceIn(22f * sp, heroMaxSp)
        val statusY = cy - heroSp * 0.45f - 6f * d
        textP.color = statusColor
        textP.textAlign = Paint.Align.CENTER
        // The dial's figures are on each side; a long word in small letters rather than cut
        val statusRoom = min(chord(room, cy - statusY + 14f * d), statusMax)
        c.drawText(fitting(statusRoom, statusTxt, statusTxt.lowercase(Locale.getDefault()).replaceFirstChar { it.titlecase(Locale.getDefault()) }), cx, statusY, textP)

        textP.typeface = heroFont
        textP.textSize = heroSp
        val heroColor = when {
            kw < -0.5f -> theme.regen
            redlinePulse -> theme.redline
            else -> theme.textHero
        }
        val baseY = cy + heroSp * 0.29f
        if (withGlow) {
            val haloCol = when {
                kw < -0.5f -> theme.regen
                redlinePulse -> theme.redline
                else -> theme.accent
            }
            textP.color = ColorUtils.setAlphaComponent(haloCol, (44f * theme.bloomStrength).toInt().coerceIn(18, 72))
            c.drawText(heroStr, cx, baseY, textP)
        }
        textP.color = heroColor
        c.drawText(heroStr, cx, baseY, textP)

        textP.typeface = medFont
        textP.color = theme.textSub
        val subLine = if (powerUnit == PowerUnit.BOTH && (telemetry.kw != null || staticForTest)) {
            "$unitStr  ·  ${DriftGaugeMath.hp(abs(kw))} $sUnitHp"
        } else {
            unitStr
        }
        // Clear of the decimal comma, which goes under the line
        val unitY = baseY + heroSp * 0.12f + 18.5f * d
        c.drawText(fitting(chord(room, unitY - cy), subLine, unitStr), cx, unitY, textP)
    }

    private fun drawHvPod(
        c: Canvas, slot: Int, cx: Float, cy: Float, r: Float,
        volts: Float?, amps: Float?, theme: ResolvedTheme,
    ) {
        val startDeg = 140f
        val sweepDeg = 260f
        val col = hvColorFor(volts, theme)
        val lowWarn = volts != null && volts < voltageRange.warnV
        drawDialWell(c, slot = slot, cx = cx, cy = cy, r = r, theme = theme, warnRim = lowWarn)

        val trackR = r * 0.82f
        val trackW = r * 0.11f
        rect.set(cx - trackR, cy - trackR, cx + trackR, cy + trackR)
        strokeP.strokeCap = Paint.Cap.BUTT
        strokeP.strokeWidth = trackW
        strokeP.color = theme.trackOff
        c.drawArc(rect, startDeg, sweepDeg, false, strokeP)

        val warnEnd = startDeg + voltageRange.fraction(voltageRange.warnV) * sweepDeg
        val warnR = trackR + trackW * 0.36f
        rect2.set(cx - warnR, cy - warnR, cx + warnR, cy + warnR)
        strokeP.color = ColorUtils.setAlphaComponent(theme.redline, 165)
        strokeP.strokeWidth = trackW * 0.45f
        c.drawArc(rect2, startDeg, (warnEnd - startDeg).coerceAtLeast(2f), false, strokeP)

        if (volts != null) {
            val ang = startDeg + voltageRange.fraction(volts) * sweepDeg
            DriftGaugeEffects.drawBloomArc(
                c, rect, startDeg, (ang - startDeg).coerceAtLeast(2f),
                trackW, col, theme.bloomStrength * 0.9f, theme.fxLevel, Paint.Cap.BUTT,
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

        physics.sessionMinVolts?.let { minV ->
            val minAng = startDeg + voltageRange.fraction(minV) * sweepDeg
            drawThinTickNeedle(c, cx, cy, r * 0.72f, r * 0.88f, minAng, 2.2f * d, theme.redline)
        }

        textP.typeface = boldFont
        textP.color = theme.textSub
        textP.textAlign = Paint.Align.CENTER
        c.drawText(small(sHvPack, chord(r * 0.74f, r * 0.50f)), cx, cy - r * 0.31f, textP)
        textP.letterSpacing = 0f

        val vStr = volts?.let { DriftGaugeMath.formatVolts(it, 0) } ?: "—"
        textP.typeface = heroFont
        textP.textSize = (r * 0.38f).coerceIn(MIN_TEXT_SP * sp, 38f * sp)
        textP.color = theme.textHero
        val baseY = cy + textP.textSize * 0.32f
        c.drawText(vStr, cx, baseY, textP)

        textP.typeface = medFont
        textP.color = if ((amps ?: 0f) < -0.5f) theme.regen else theme.textSub
        c.drawText(small("V · ${DriftGaugeMath.formatAmps(amps)}", r * 1.4f), cx, baseY + 22f * d, textP)

        physics.sessionMinVolts?.let { minV ->
            textP.typeface = boldFont
            textP.color = if (physics.sagVolts >= VoltageRange.SAG_WARN_V) theme.boost else theme.textSub
            c.drawText(small("$sMin ${minV.roundToInt()}", chord(r * 0.80f, baseY + 40f * d - cy)), cx, baseY + 44f * d, textP)
        }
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

    private fun drawArcShiftLights(
        c: Canvas, cx: Float, cy: Float, r: Float, count: Int,
        kw: Float, now: Long, redlinePulse: Boolean,
        startDeg: Float, endDeg: Float,
        theme: ResolvedTheme,
    ) {
        val litCount = if (telemetry.plugged) 0 else DriftGaugeMath.shiftLightCount(kw, powerScale.peakKw, count)
        val blinkOn = !redlinePulse || ((now / 120L) % 2L == 0L)
        val ledR = 4.2f * d
        val bloomMult = when (theme.fxLevel) {
            FxLevel.OFF -> 0f
            FxLevel.SUBTLE -> theme.bloomStrength * 0.45f
            FxLevel.ARCADE_MAX -> theme.bloomStrength
        }
        for (i in 0 until count) {
            val f = if (count == 1) 0.5f else i.toFloat() / (count - 1)
            val a = Math.toRadians((startDeg + f * (endDeg - startDeg)).toDouble())
            val lx = cx + cos(a).toFloat() * r
            val ly = cy + sin(a).toFloat() * r
            val col = when {
                i >= count - 1 -> theme.redline
                i >= count / 2 -> theme.boost
                else -> theme.accent
            }
            val on = i < litCount && (if (redlinePulse) blinkOn else true)
            if (on && bloomMult > 0.05f) {
                fillP.color = ColorUtils.setAlphaComponent(col, (50f * bloomMult).toInt().coerceIn(0, 105))
                c.drawCircle(lx, ly, ledR * 2.4f, fillP)
                fillP.color = ColorUtils.setAlphaComponent(col, (98f * bloomMult).toInt().coerceIn(0, 165))
                c.drawCircle(lx, ly, ledR * 1.55f, fillP)
            }
            fillP.color = if (on) col else ColorUtils.setAlphaComponent(theme.trackOff, 215)
            c.drawCircle(lx, ly, ledR, fillP)
            if (on) {
                fillP.color = ColorUtils.setAlphaComponent(Color.WHITE, 190)
                c.drawCircle(lx, ly, ledR * 0.42f, fillP)
            }
        }
    }

    private fun drawLinearShiftLights(
        c: Canvas, x: Float, y: Float, widthPx: Float, heightPx: Float, count: Int,
        kw: Float, now: Long, redlinePulse: Boolean,
        theme: ResolvedTheme,
    ) {
        val litCount = if (telemetry.plugged) 0 else DriftGaugeMath.shiftLightCount(kw, powerScale.peakKw, count)
        val blinkOn = !redlinePulse || ((now / 120L) % 2L == 0L)
        val gap = 4.5f * d
        val segW = (widthPx - gap * (count - 1)) / count
        for (i in 0 until count) {
            val col = when {
                i >= count - 2 -> theme.redline
                i >= count / 2 -> theme.boost
                else -> theme.accent
            }
            val on = i < litCount && (if (redlinePulse) blinkOn else true)
            val lx = x + i * (segW + gap)
            rect.set(lx, y, lx + segW, y + heightPx)
            if (on) {
                DriftGaugeEffects.drawBloomRoundRect(
                    canvas = c,
                    oval = rect,
                    cornerRadius = heightPx / 2f,
                    color = col,
                    bloomStrength = theme.bloomStrength,
                    fxLevel = theme.fxLevel,
                )
            } else {
                fillP.color = ColorUtils.setAlphaComponent(theme.trackOff, 220)
                c.drawRoundRect(rect, heightPx / 2f, heightPx / 2f, fillP)
            }
        }
    }

    private fun drawConsPill(
        c: Canvas, cx: Float, cy: Float, maxW: Float, h: Float,
        cons: Float?, theme: ResolvedTheme,
    ) {
        val miles = app.mg4dash.system.Units.miles(context)
        val num = DriftGaugeMath.formatConsNumber(cons, miles)
        val label = "$num ${consUnitShort(miles)}"
        val src = shortConsSourceLabel(telemetry.consSource)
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
        theme: ResolvedTheme, alignLeft: Boolean,
    ) {
        textP.typeface = boldFont
        textP.textSize = MIN_TEXT_SP * sp
        val tw = textP.measureText(text)
        val pw = tw + 22f * d
        val ph = 28f * d
        val left = if (alignLeft) x else x - pw / 2f
        rect.set(left, y - ph / 2f, left + pw, y + ph / 2f)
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

    private fun drawTelemetryCard(
        c: Canvas, l: Float, t: Float, r: Float, b: Float,
        theme: ResolvedTheme,
        content: (Float, Float, Float, Float) -> Unit,
    ) {
        rect.set(l, t, r, b)
        content(l, t, r, b)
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
        c.drawText(small(shortConsSourceLabel(telemetry.consSource).caps(context), r - l - pad * 2f), l + pad, t + 24f * d, textP)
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
                bloomStrength = theme.bloomStrength * 0.8f,
                fxLevel = theme.fxLevel,
            )
        }
    }

    private fun drawHvBarCardContent(
        c: Canvas, l: Float, t: Float, r: Float, b: Float,
        volts: Float?, amps: Float?, theme: ResolvedTheme,
    ) {
        val pad = 14f * d
        val col = hvColorFor(volts, theme)

        textP.textAlign = Paint.Align.RIGHT
        textP.typeface = medFont
        textP.color = if ((amps ?: 0f) < -0.5f) theme.regen else theme.textSub
        val ampsTxt = small(DriftGaugeMath.formatAmps(amps))
        c.drawText(ampsTxt, r - pad, t + 24f * d, textP)
        val ampsW = textP.measureText(ampsTxt)

        textP.textAlign = Paint.Align.LEFT
        textP.typeface = boldFont
        textP.color = theme.hv
        c.drawText(small(sHvPack, r - l - pad * 2f - ampsW - 10f * d), l + pad, t + 24f * d, textP)

        val vStr = volts?.let { "${DriftGaugeMath.formatVolts(it, 1)} V" } ?: "— V"
        textP.textAlign = Paint.Align.LEFT
        textP.typeface = heroFont
        textP.textSize = ((b - t) * 0.36f).coerceIn(21f * sp, 33f * sp)
        textP.color = theme.textHero
        val valY = t + (b - t) * 0.70f
        c.drawText(vStr, l + pad, valY, textP)
        val valueW = textP.measureText(vStr)

        physics.sessionMinVolts?.let { minV ->
            val sag = physics.sagVolts.roundToInt()
            val low = "$sMin ${minV.roundToInt()}V"
            textP.textAlign = Paint.Align.RIGHT
            textP.typeface = boldFont
            textP.color = if (sag >= VoltageRange.SAG_WARN_V.toInt()) theme.boost else theme.textSub
            val room = r - l - pad * 2f - valueW - 12f * d
            c.drawText(if (sag >= 3) fitting(room, "$sSag −${sag}V · $low", low) else small(low, room), r - pad, valY - 2f * d, textP)
        }

        val segs = 16
        val barTop = b - 15f * d
        val barH = 8f * d
        val gap = 3f * d
        val totalW = (r - l) - pad * 2f
        val segW = (totalW - gap * (segs - 1)) / segs
        val litSegs = volts?.let { (voltageRange.fraction(it) * segs).roundToInt() } ?: 0
        val warnSegs = (voltageRange.fraction(voltageRange.warnV) * segs).roundToInt()
        for (i in 0 until segs) {
            val sx = l + pad + i * (segW + gap)
            val sColor = if (i < warnSegs) theme.redline else col
            if (i < litSegs) {
                rect2.set(sx, barTop, sx + segW, barTop + barH)
                DriftGaugeEffects.drawBloomRoundRect(
                    canvas = c,
                    oval = rect2,
                    cornerRadius = 2.5f * d,
                    color = sColor,
                    bloomStrength = theme.bloomStrength * 0.65f,
                    fxLevel = theme.fxLevel,
                )
            } else {
                fillP.color = theme.trackOff
                c.drawRoundRect(sx, barTop, sx + segW, barTop + barH, 2.5f * d, 2.5f * d, fillP)
            }
        }
        physics.sessionMinVolts?.let { minV ->
            val mx = l + pad + voltageRange.fraction(minV) * totalW
            fillP.color = theme.redline
            c.drawRect(mx - 1.5f * d, barTop - 3f * d, mx + 1.5f * d, barTop + barH + 3f * d, fillP)
        }
    }

    private fun shortConsSourceLabel(src: GaugeConsSource): String = when (src) {
        GaugeConsSource.INSTANT -> context.getString(R.string.sg_cons_instant).substringBefore(" (")
        GaugeConsSource.TRIP -> context.getString(R.string.sh_trip)
        GaugeConsSource.LAST_KM -> context.getString(R.string.cs_last_km)
        GaugeConsSource.CHARGE -> context.getString(R.string.en_since_charge)
    }

    // ─────────────────────────────────────────────────────────────────────────
    // COMPACT 260×260 7" INSTRUMENT CLUSTER RENDERER (True 1:1 High Fidelity)
    // ─────────────────────────────────────────────────────────────────────────

    private fun drawClusterCenterPower(
        c: Canvas, cx: Float, cy: Float,
        heroSize: Float, unitSize: Float,
        kw: Float, redlinePulse: Boolean, theme: ResolvedTheme,
    ) {
        // No word says it here: the sign does
        val heroStr = (if (kw < -0.5f) "−" else "") + DriftGaugeMath.formatPower(if (telemetry.kw == null && !staticForTest) null else kw, powerUnit)
        textP.textAlign = Paint.Align.CENTER
        val unitStr = if (powerUnit == PowerUnit.HP) sUnitHp else sUnitKw
        textP.typeface = heroFont
        textP.textSize = heroSize
        val baseY = cy + heroSize * 0.30f
        val heroCol = when {
            kw < -0.5f -> theme.regen
            redlinePulse -> theme.redline
            else -> theme.textHero
        }
        textP.color = heroCol
        c.drawText(heroStr, cx, baseY, textP)

        textP.typeface = medFont
        textP.textSize = unitSize
        textP.color = theme.textSub
        val subLine = if (powerUnit == PowerUnit.BOTH && (telemetry.kw != null || staticForTest)) {
            "$unitStr · ${DriftGaugeMath.hp(abs(kw))} $sUnitHp"
        } else {
            unitStr
        }
        c.drawText(subLine, cx, baseY + unitSize * 1.30f, textP)
    }

    // ── Cluster Layout 1: NORMAL_ARC (OLED Luminous SweepGradient Arc) ──
    private fun drawClusterNormalArc(
        c: Canvas, kw: Float,
        holdDraw: Float, redlinePulse: Boolean, theme: ResolvedTheme,
    ) {
        val cx = 130f
        val cy = 124f
        val r = 82f
        val startDeg = 148f
        val zeroDeg = 192f
        val regenSweep = 44f
        val drawSweep = 200f
        val strokeW = r * 0.13f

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
            DriftGaugeEffects.drawBloomArc(
                c, rect, zeroDeg, sweepDeg, strokeW, activeColor,
                theme.bloomStrength * 0.95f, FxLevel.OFF, Paint.Cap.ROUND,
            )
            strokeP.strokeCap = Paint.Cap.ROUND
            strokeP.strokeWidth = strokeW * 0.88f
            if (kw > 0f) {
                strokeP.shader = evSweepShader
            } else {
                strokeP.shader = null
                strokeP.color = theme.regen
            }
            c.drawArc(rect, zeroDeg, sweepDeg, false, strokeP)
            strokeP.shader = null

            val tipRad = Math.toRadians(tipDeg.toDouble())
            val tx = cx + cos(tipRad).toFloat() * r
            val ty = cy + sin(tipRad).toFloat() * r
            fillP.color = Color.WHITE
            c.drawCircle(tx, ty, strokeW * 0.38f, fillP)
        }

        // Crisp zero hairline + peak-hold tick
        val zRad = Math.toRadians(zeroDeg.toDouble())
        strokeP.strokeCap = Paint.Cap.ROUND
        strokeP.strokeWidth = 1.8f
        strokeP.color = ColorUtils.setAlphaComponent(theme.textHero, 190)
        c.drawLine(
            cx + cos(zRad).toFloat() * (r - strokeW * 0.8f),
            cy + sin(zRad).toFloat() * (r - strokeW * 0.8f),
            cx + cos(zRad).toFloat() * (r + strokeW * 0.8f),
            cy + sin(zRad).toFloat() * (r + strokeW * 0.8f),
            strokeP,
        )
        if (shiftLights && holdDraw > kw + 3f && holdDraw > 1f) {
            val pRad = Math.toRadians(angFor(holdDraw).toDouble())
            strokeP.strokeWidth = 1.8f
            strokeP.color = ColorUtils.setAlphaComponent(theme.textHero, 135)
            c.drawLine(
                cx + cos(pRad).toFloat() * (r - strokeW * 0.85f),
                cy + sin(pRad).toFloat() * (r - strokeW * 0.85f),
                cx + cos(pRad).toFloat() * (r + strokeW * 0.85f),
                cy + sin(pRad).toFloat() * (r + strokeW * 0.85f),
                strokeP,
            )
        }

        drawClusterCenterPower(
            c, cx, cy,
            heroSize = 50f, unitSize = 11.2f,
            kw = kw, redlinePulse = redlinePulse, theme = theme,
        )
    }

    // ── Cluster Layout 2: ECO_BALANCE (Metallic Dial Pod + Glowing Sweet-Spot Game Deck) ──
    private fun drawClusterEcoBalance(
        c: Canvas, kw: Float,
        holdDraw: Float, holdRegen: Float, theme: ResolvedTheme,
    ) {
        val cx = 130f
        val cy = 102f
        val r = 64f

        val trackR = r * 0.82f
        val trackW = r * 0.12f
        rect.set(cx - trackR, cy - trackR, cx + trackR, cy + trackR)
        strokeP.strokeCap = Paint.Cap.BUTT
        strokeP.strokeWidth = trackW
        strokeP.color = theme.trackOff
        c.drawArc(rect, DEFI_ZERO_DEG - DEFI_REGEN_SWEEP, DEFI_REGEN_SWEEP + DEFI_DRAW_SWEEP, false, strokeP)

        // Glowing green SWEET SPOT band (0..20 kW)
        val sweetEndDeg = powerAngleDefi(ECO_SWEET_MAX_KW.coerceAtMost(powerScale.maxDrawKw))
        val sweetR = trackR + trackW * 0.03f
        rect2.set(cx - sweetR, cy - sweetR, cx + sweetR, cy + sweetR)
        DriftGaugeEffects.drawBloomArc(
            c, rect2, DEFI_ZERO_DEG, (sweetEndDeg - DEFI_ZERO_DEG).coerceAtLeast(6f),
            trackW * 1.18f, ColorUtils.setAlphaComponent(theme.accent, 118),
            theme.bloomStrength * 0.78f, FxLevel.OFF, Paint.Cap.BUTT,
        )

        val activeCol = when {
            kw < -0.5f -> theme.regen
            kw <= ECO_SWEET_MAX_KW -> theme.accent
            else -> theme.boost
        }
        if (abs(kw) > 0.3f) {
            DriftGaugeEffects.drawBloomArc(
                c, rect, DEFI_ZERO_DEG, powerAngleDefi(kw) - DEFI_ZERO_DEG,
                trackW, activeCol, theme.bloomStrength * 0.92f, theme.fxLevel, Paint.Cap.BUTT,
            )
        }

        drawThinTickNeedle(c, cx, cy, r * 0.72f, r * 0.91f, DEFI_ZERO_DEG, 1.8f, theme.tickMajor)
        drawThinTickNeedle(c, cx, cy, r * 0.74f, r * 0.91f, sweetEndDeg, 1.8f, theme.accent)
        if (shiftLights && holdDraw > kw + 1f && holdDraw > 1f) {
            drawThinTickNeedle(c, cx, cy, r * 0.72f, r * 0.88f, powerAngleDefi(holdDraw), 1.6f, ColorUtils.setAlphaComponent(theme.boost, 185))
        }
        if (shiftLights && holdRegen > 1f && -holdRegen < kw - 1f) {
            drawThinTickNeedle(c, cx, cy, r * 0.72f, r * 0.88f, powerAngleDefi(-holdRegen), 1.6f, ColorUtils.setAlphaComponent(theme.regen, 185))
        }

        DriftGaugeEffects.drawRimNeedle(
            c, cx, cy, r * 0.70f, r * 0.92f,
            Math.toRadians(powerAngleDefi(kw).toDouble()).toFloat(),
            theme.needleCore, activeCol, theme.needleStyle, density = 0.85f,
        )

        drawClusterCenterPower(
            c, cx, cy - 3f,
            heroSize = 34f, unitSize = 9.8f,
            kw = kw, redlinePulse = false, theme = theme,
        )
    }

    // ── Cluster Layout 3: SPORT_IMPACT (Carbon + Embers + 24-Seg Skewed LED Tach + Shift Lights) ──
    private fun drawClusterSportImpact(
        c: Canvas, kw: Float,
        holdDraw: Float, holdRegen: Float, redlinePulse: Boolean,
        theme: ResolvedTheme,
    ) {
        val barLeft = 14f
        val barRight = 244f
        val maxSegH = 48f
        val peakY = 32f + maxSegH
        val baseY = 142f
        val regenSegs = 6
        val drawSegs = 18
        val totalSeg = regenSegs + drawSegs
        val zeroSeg = regenSegs

        val litDraw = if (kw > 0.3f) {
            ((kw / powerScale.maxDrawKw.coerceAtLeast(1f)).coerceIn(0f, 1f) * drawSegs).roundToInt()
        } else 0
        val litRegen = if (kw < -0.3f) {
            ((-kw / powerScale.maxRegenKw.coerceAtLeast(1f)).coerceIn(0f, 1f) * regenSegs).roundToInt()
        } else 0
        val holdDrawIdx = if (shiftLights && holdDraw > 1f) {
            (zeroSeg + ((holdDraw / powerScale.maxDrawKw.coerceAtLeast(1f)).coerceIn(0f, 1f) * drawSegs).roundToInt() - 1)
                .coerceIn(zeroSeg, totalSeg - 1)
        } else -1
        val holdRegenIdx = if (shiftLights && holdRegen > 1f) {
            (zeroSeg - ((holdRegen / powerScale.maxRegenKw.coerceAtLeast(1f)).coerceIn(0f, 1f) * regenSegs).roundToInt())
                .coerceIn(0, zeroSeg - 1)
        } else -1

        val contFrac = (powerScale.continuousKw / powerScale.maxDrawKw.coerceAtLeast(1f)).coerceIn(0f, 1f)
        val redFrac = (powerScale.peakKw * 0.80f / powerScale.maxDrawKw.coerceAtLeast(1f)).coerceIn(0f, 1f)

        fillP.shader = null
        strokeP.strokeJoin = Paint.Join.ROUND
        strokeP.strokeCap = Paint.Cap.ROUND
        for (i in 0 until totalSeg) {
            val t0 = i.toFloat() / totalSeg
            val t1 = (i + 0.72f) / totalSeg
            writeTachPoint(t0, barLeft, barRight, baseY, peakY, tmpPt)
            val x0 = tmpPt[0]
            val y0 = tmpPt[1]
            writeTachPoint(t1, barLeft, barRight, baseY, peakY, tmpPt)
            val x1 = tmpPt[0]
            val y1 = tmpPt[1]
            val segH = maxSegH * (0.56f + 0.44f * t0)
            val isRegen = i < zeroSeg
            val drawIdx = i - zeroSeg
            val drawFrac = drawIdx.toFloat() / drawSegs
            val segColor = when {
                isRegen -> theme.regen
                drawFrac >= redFrac -> theme.redline
                drawFrac >= contFrac -> theme.boost
                else -> theme.cruise
            }
            val lit = if (isRegen) (zeroSeg - i) <= litRegen else drawIdx < litDraw
            val isPeakHold = (i == holdDrawIdx && holdDrawIdx >= zeroSeg + litDraw) ||
                (i == holdRegenIdx && holdRegenIdx < zeroSeg - litRegen)

            val skew = 2.6f
            path.reset()
            path.moveTo(x0 + skew, y0 - segH)
            path.lineTo(x1 + skew, y1 - segH)
            path.lineTo(x1, y1)
            path.lineTo(x0, y0)
            path.close()

            when {
                isPeakHold -> {
                    val holdCol = if (isRegen) theme.regen else ColorUtils.blendARGB(segColor, Color.WHITE, 0.32f)
                    fillP.color = holdCol
                    c.drawPath(path, fillP)
                }
                lit -> {
                    fillP.color = segColor
                    c.drawPath(path, fillP)
                }
                else -> {
                    fillP.color = if (!isRegen && drawFrac >= redFrac) {
                        ColorUtils.setAlphaComponent(theme.redline, 56)
                    } else {
                        theme.trackOff
                    }
                    c.drawPath(path, fillP)
                }
            }
        }

        // Zero notch + scale ticks under curve
        writeTachPoint(zeroSeg.toFloat() / totalSeg, barLeft, barRight, baseY, peakY, tmpPt)
        fillP.color = theme.textHero
        c.drawRoundRect(tmpPt[0] - 1.6f, tmpPt[1] + 2f, tmpPt[0] + 1.6f, tmpPt[1] + 8f, 1.5f, 1.5f, fillP)

        textP.typeface = medFont
        textP.textSize = 14f
        textP.textAlign = Paint.Align.CENTER
        val zeroFrac = zeroSeg.toFloat() / totalSeg
        val drawRangeFrac = drawSegs.toFloat() / totalSeg
        for (i in 0 until 4) {
            val kv = cachedTachVals[i]
            val tt = if (kv < 0f) {
                (1f - (-kv / powerScale.maxRegenKw.coerceAtLeast(1f))) * zeroFrac
            } else {
                zeroFrac + (kv / powerScale.maxDrawKw.coerceAtLeast(1f)) * drawRangeFrac
            }
            writeTachPoint(tt.coerceIn(0.05f, 0.92f), barLeft, barRight, baseY, peakY, tmpPt)
            val tx = when {
                kv < 0f -> (tmpPt[0] + 5f).coerceAtLeast(22f)
                kv >= powerScale.maxDrawKw * 0.95f -> (tmpPt[0] - 4f).coerceAtMost(236f)
                else -> tmpPt[0]
            }
            textP.color = if (kv < 0f) theme.regen else if (kv >= powerScale.maxDrawKw * 0.95f) theme.redline else theme.textSub
            c.drawText(cachedTachLabels[i], tx, tmpPt[1] + 19f, textP)
        }

        // Giant high-impact Sport hero readout
        val heroBaseline = 230f
        val heroKw = (if (kw < -0.5f) "−" else "") + DriftGaugeMath.formatPower(if (telemetry.kw == null && !staticForTest) null else kw, powerUnit)
        val unitStr = if (powerUnit == PowerUnit.HP) sUnitHp else sUnitKw
        val numX = 16f
        textP.typeface = heroFont
        textP.textSize = 64f
        textP.textAlign = Paint.Align.LEFT
        textP.color = when {
            kw < -0.5f -> theme.regen
            redlinePulse -> theme.redline
            else -> theme.textHero
        }
        c.drawText(heroKw, numX, heroBaseline, textP)
        val numW = textP.measureText(heroKw)

        // The unit beside the number, and the other one on the right when both were asked for
        textP.typeface = boldFont
        textP.textSize = 20f
        textP.color = theme.textSub
        c.drawText(unitStr, numX + numW + 5f, heroBaseline - 3f, textP)

        if (powerUnit == PowerUnit.BOTH) {
            textP.textAlign = Paint.Align.RIGHT
            c.drawText("${DriftGaugeMath.hp(abs(kw))} $sUnitHp", 246f, heroBaseline - 30f, textP)
        }
    }

    // ── Cluster Layout 4: SNOW_DIAL (Brushed Alloy + Frost + 250° Precision Analog Glacier Dial) ──
    private fun drawClusterSnowDial(
        c: Canvas, kw: Float,
        holdDraw: Float, holdRegen: Float, redlinePulse: Boolean,
        theme: ResolvedTheme,
    ) {
        val cx = 130f
        val cy = 140f
        val r = 84f

        val trackR = r * 0.855f
        val trackW = r * 0.092f
        rect.set(cx - trackR, cy - trackR, cx + trackR, cy + trackR)

        strokeP.strokeCap = Paint.Cap.BUTT
        strokeP.strokeWidth = trackW
        strokeP.color = theme.trackOff
        c.drawArc(rect, DEFI_ZERO_DEG - DEFI_REGEN_SWEEP, DEFI_REGEN_SWEEP + DEFI_DRAW_SWEEP, false, strokeP)

        // Ice-blue low-grip traction envelope (0..45% draw)
        val tractEnd = powerAngleDefi(powerScale.maxDrawKw * 0.45f)
        val envR = trackR + trackW * 0.40f
        rect2.set(cx - envR, cy - envR, cx + envR, cy + envR)
        strokeP.strokeWidth = trackW * 0.36f
        strokeP.color = ColorUtils.setAlphaComponent(theme.accent, 145)
        c.drawArc(rect2, DEFI_ZERO_DEG, (tractEnd - DEFI_ZERO_DEG).coerceAtLeast(4f), false, strokeP)

        // Redline eyebrow
        val redStart = powerAngleDefi(powerScale.peakKw * 0.80f)
        val redEnd = DEFI_ZERO_DEG + DEFI_DRAW_SWEEP
        strokeP.strokeWidth = trackW * 0.40f
        strokeP.color = ColorUtils.setAlphaComponent(theme.redline, 165)
        c.drawArc(rect2, redStart, (redEnd - redStart).coerceAtLeast(2f), false, strokeP)

        if (kw > 0.3f) {
            drawPowerSegmentedArc(c, rect, kw, trackW, theme)
        } else if (kw < -0.3f) {
            DriftGaugeEffects.drawBloomArc(
                c, rect, DEFI_ZERO_DEG, powerAngleDefi(kw) - DEFI_ZERO_DEG,
                trackW, theme.regen, theme.bloomStrength, theme.fxLevel, Paint.Cap.BUTT,
            )
        }

        // Precision radial ticks + numerals sized cleanly for 260×260
        val outerR = r * 0.91f
        val majorIn = r * 0.77f
        val minorIn = r * 0.83f
        val labelR = r * 0.62f
        val maxD = powerScale.maxDrawKw
        val step = if (maxD >= 300f) 100f else 50f
        val minorStep = step / 5f
        strokeP.strokeCap = Paint.Cap.ROUND
        for (i in 0..2) {
            val v = -powerScale.maxRegenKw * i / 2f
            val a = Math.toRadians(powerAngleDefi(v).toDouble())
            val major = i != 1
            strokeP.color = if (i == 0) theme.tickMajor else theme.regen
            strokeP.strokeWidth = if (major) 1.8f else 1.0f
            val inR = if (major) majorIn else minorIn
            c.drawLine(cx + cos(a).toFloat() * inR, cy + sin(a).toFloat() * inR, cx + cos(a).toFloat() * outerR, cy + sin(a).toFloat() * outerR, strokeP)
        }
        var v = 0f
        while (v <= maxD + 0.1f) {
            val isMajor = abs(v / step - (v / step).roundToInt()) < 0.05f
            val a = Math.toRadians(powerAngleDefi(v).toDouble())
            strokeP.color = when {
                v >= powerScale.peakKw * 0.80f -> theme.redline
                v > powerScale.continuousKw -> theme.boost
                v == 0f -> theme.textHero
                isMajor -> theme.tickMajor
                else -> theme.tickMinor
            }
            strokeP.strokeWidth = if (isMajor) 1.8f else 0.9f
            val inR = if (isMajor) majorIn else minorIn
            c.drawLine(cx + cos(a).toFloat() * inR, cy + sin(a).toFloat() * inR, cx + cos(a).toFloat() * outerR, cy + sin(a).toFloat() * outerR, strokeP)
            v += minorStep
        }
        textP.typeface = medFont
        textP.textSize = 10.5f
        textP.textAlign = Paint.Align.CENTER
        fun tickLbl(txt: String, deg: Float, col: Int) {
            val a = Math.toRadians(deg.toDouble())
            val tx = cx + cos(a).toFloat() * labelR
            val ty = cy + sin(a).toFloat() * labelR - (textP.descent() + textP.ascent()) / 2f
            textP.color = col
            c.drawText(txt, tx, ty, textP)
        }
        tickLbl(cachedRegenLabel, powerAngleDefi(-powerScale.maxRegenKw), theme.regen)
        tickLbl("0", powerAngleDefi(0f), theme.textHero)
        var lv = step
        while (lv <= maxD + 0.1f) {
            tickLbl(lv.toInt().toString(), powerAngleDefi(lv), if (lv >= powerScale.peakKw * 0.80f) theme.redline else theme.textSub)
            lv += step
        }

        if (shiftLights && holdDraw > 1f && holdDraw > kw + 1f) {
            drawThinTickNeedle(c, cx, cy, r * 0.72f, r * 0.88f, powerAngleDefi(holdDraw), 1.8f, ColorUtils.setAlphaComponent(theme.boost, 200))
        }
        if (shiftLights && holdRegen > 1f && -holdRegen < kw - 1f) {
            drawThinTickNeedle(c, cx, cy, r * 0.72f, r * 0.88f, powerAngleDefi(-holdRegen), 1.8f, ColorUtils.setAlphaComponent(theme.regen, 200))
        }

        // Smooth laser-halo precision needle
        DriftGaugeEffects.drawRimNeedle(
            c, cx, cy, r * 0.66f, r * 0.90f,
            Math.toRadians(powerAngleDefi(kw).toDouble()).toFloat(),
            theme.needleCore,
            if (abs(kw) < 0.5f) theme.needleGlow else needleGlowFor(kw, theme),
            theme.needleStyle,
            density = 0.9f,
        )

        drawClusterCenterPower(
            c, cx, cy - 3f,
            heroSize = 29f, unitSize = 11f,
            kw = kw, redlinePulse = redlinePulse, theme = theme,
        )
    }

    // ── Cluster Layout 5: CUSTOM_DRIFT (Signature Outrun / JDM Drift Cockpit!) ──
    private fun drawClusterCustomDrift(
        c: Canvas, kw: Float,
        holdDraw: Float, holdRegen: Float, redlinePulse: Boolean,
        theme: ResolvedTheme,
    ) {
        // 1. Wide sweeping top neon elliptical boost arc
        val arcRx = 100f
        val arcRy = 74f
        val arcCx = 130f
        val arcCy = 32f + arcRy
        val startDeg = 205f
        val endDeg = 335f
        val totalSweep = endDeg - startDeg
        val zeroDeg = 228f
        val drawSweep = endDeg - zeroDeg
        val regenSweep = zeroDeg - startDeg
        val arcW = 11f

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

        val redStartDeg = driftAng(powerScale.peakKw * 0.80f)
        val redExpand = arcW * 0.82f
        rect2.set(arcCx - arcRx - redExpand, arcCy - arcRy - redExpand, arcCx + arcRx + redExpand, arcCy + arcRy + redExpand)
        DriftGaugeEffects.drawBloomArc(
            c, rect2, redStartDeg, (endDeg - redStartDeg).coerceAtLeast(4f),
            2.4f, theme.redline, theme.bloomStrength * 0.85f, theme.fxLevel, Paint.Cap.ROUND,
        )

        if (kw > 0.3f) {
            val cont = powerScale.continuousKw
            val red = powerScale.peakKw * 0.80f
            val p1 = kw.coerceAtMost(cont)
            if (p1 > 0.1f) {
                DriftGaugeEffects.drawBloomArc(
                    c, rect, zeroDeg, driftAng(p1) - zeroDeg, arcW, theme.cruise,
                    theme.bloomStrength * 1.05f, theme.fxLevel, Paint.Cap.BUTT,
                )
            }
            if (kw > cont) {
                val a1 = driftAng(cont)
                val p2 = kw.coerceAtMost(red)
                DriftGaugeEffects.drawBloomArc(
                    c, rect, a1, (driftAng(p2) - a1).coerceAtLeast(0.6f), arcW, theme.boost,
                    theme.bloomStrength * 1.1f, theme.fxLevel, Paint.Cap.BUTT,
                )
            }
            if (kw > red) {
                val a2 = driftAng(red)
                DriftGaugeEffects.drawBloomArc(
                    c, rect, a2, (driftAng(kw) - a2).coerceAtLeast(0.6f), arcW, theme.redline,
                    theme.bloomStrength * 1.25f, theme.fxLevel, Paint.Cap.BUTT,
                )
            }
        } else if (kw < -0.3f) {
            DriftGaugeEffects.drawBloomArc(
                c, rect, zeroDeg, driftAng(kw) - zeroDeg, arcW, theme.regen,
                theme.bloomStrength * 1.05f, theme.fxLevel, Paint.Cap.BUTT,
            )
        }

        // Precision inner neon pips
        strokeP.strokeCap = Paint.Cap.ROUND
        strokeP.strokeWidth = 1.3f
        for (i in 0..8) {
            val deg = startDeg + totalSweep * (i / 8f)
            val rad = Math.toRadians(deg.toDouble())
            val cosA = cos(rad).toFloat()
            val sinA = sin(rad).toFloat()
            strokeP.color = when {
                abs(deg - zeroDeg) < 8f -> theme.textHero
                deg >= redStartDeg -> theme.redline
                deg < zeroDeg -> theme.regen
                else -> theme.tickMinor
            }
            c.drawLine(
                arcCx + cosA * (arcRx - arcW * 0.9f),
                arcCy + sinA * (arcRy - arcW * 0.9f),
                arcCx + cosA * (arcRx - arcW * 1.45f),
                arcCy + sinA * (arcRy - arcW * 1.45f),
                strokeP,
            )
        }

        // Custom-styled needle pointer + hot tip orb along boost arc
        val tipDeg = driftAng(kw)
        val tipRad = Math.toRadians(tipDeg.toDouble()).toFloat()
        val activeCol = drawColorFor(kw, theme)
        val px = arcCx + cos(tipRad) * arcRx
        val py = arcCy + sin(tipRad) * arcRy
        val needleLen = 22f
        DriftGaugeEffects.drawRimNeedle(
            c,
            px - cos(tipRad) * (arcW + needleLen),
            py - sin(tipRad) * (arcW + needleLen),
            needleLen * 0.14f,
            needleLen + arcW * 1.35f,
            tipRad,
            theme.needleCore,
            if (abs(kw) < 0.5f) theme.needleGlow else needleGlowFor(kw, theme),
            theme.needleStyle,
            density = 0.8f,
        )
        fillP.color = theme.needleCore
        c.drawCircle(px, py, arcW * 0.36f, fillP)

        if (shiftLights && holdDraw > kw + 1f && holdDraw > 1f) {
            val hRad = Math.toRadians(driftAng(holdDraw).toDouble()).toFloat()
            fillP.color = theme.boost
            c.drawCircle(arcCx + cos(hRad) * arcRx, arcCy + sin(hRad) * arcRy, 3.0f, fillP)
        }

        // 2. Angled Twin-Rail RX-7 Flank Bars (Regen left / Power right)
        val railTop = 104f
        val railBot = 218f
        val railW = 18f
        val railSlant = 9f
        val regenFrac = if (kw < -0.3f) (-kw / powerScale.maxRegenKw.coerceAtLeast(1f)).coerceIn(0f, 1f) else 0f
        val drawFrac = if (kw > 0.3f) (kw / powerScale.maxDrawKw.coerceAtLeast(1f)).coerceIn(0f, 1f) else 0f
        val holdDrawFrac = if (shiftLights && holdDraw > 1f) (holdDraw / powerScale.maxDrawKw.coerceAtLeast(1f)).coerceIn(0f, 1f) else 0f
        val holdRegenFrac = if (shiftLights && holdRegen > 1f) (holdRegen / powerScale.maxRegenKw.coerceAtLeast(1f)).coerceIn(0f, 1f) else 0f

        drawClusterAngledRail(
            c, leftSide = true, xBot = 12f, xTop = 12f + railSlant,
            yTop = railTop, yBot = railBot, barW = railW, segs = 10,
            fillFrac = regenFrac, holdFrac = holdRegenFrac, theme = theme,
        )
        drawClusterAngledRail(
            c, leftSide = false, xBot = CLUSTER_SIDE - 12f - railW, xTop = CLUSTER_SIDE - 12f - railW - railSlant,
            yTop = railTop, yBot = railBot, barW = railW, segs = 10,
            fillFrac = drawFrac, holdFrac = holdDrawFrac, theme = theme,
        )

        // 3. Dead-center oversized neon Drift hero readout
        drawClusterCenterPower(
            c, arcCx, 168f,
            heroSize = 60f, unitSize = 17f,
            kw = kw, redlinePulse = redlinePulse, theme = theme,
        )
    }

    private fun drawClusterAngledRail(
        c: Canvas, leftSide: Boolean,
        xBot: Float, xTop: Float, yTop: Float, yBot: Float, barW: Float,
        segs: Int, fillFrac: Float, holdFrac: Float,
        theme: ResolvedTheme,
    ) {
        val litCount = (fillFrac * segs).roundToInt()
        val holdIdx = if (holdFrac > 0.02f) ((holdFrac * segs).roundToInt() - 1).coerceIn(0, segs - 1) else -1
        val stepH = (yBot - yTop) / segs
        val gapH = stepH * 0.25f
        fillP.shader = null
        strokeP.strokeJoin = Paint.Join.ROUND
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
            val lit = i < litCount
            val isHold = i == holdIdx && holdIdx >= litCount
            path.reset()
            path.moveTo(sxTop, syTop)
            path.lineTo(sxTop + barW, syTop)
            path.lineTo(sxBot + barW, syBot)
            path.lineTo(sxBot, syBot)
            path.close()
            if (lit || isHold) {
                val col = if (isHold) ColorUtils.blendARGB(segColor, Color.WHITE, 0.35f) else segColor
                fillP.color = col
                c.drawPath(path, fillP)
            } else {
                fillP.color = ColorUtils.setAlphaComponent(theme.trackOff, 210)
                c.drawPath(path, fillP)
            }
        }
    }

    companion object {
        /** Counts the times the peaks were set back to zero in the settings. */
        @Volatile var peaksReset = 0

        /** The side of the cluster's tile, the space its dials are drawn in. */
        private const val CLUSTER_SIDE = 260f
        /** Nothing is written smaller on the Vehicle page, the drawn texts included (the cluster's tile, 260 px wide, has its own sizes). */
        const val MIN_TEXT_SP = 20f
        /** In the 260 of the cluster's square. */
        private const val CLUSTER_MIN_TEXT = 14f
        private const val DEFI_ZERO_DEG = 180f
        private const val DEFI_REGEN_SWEEP = 40f
        private const val DEFI_DRAW_SWEEP = 210f
        private const val TACH_REGEN_SEGS = 7
        private const val TACH_DRAW_SEGS = 27
        private const val ECO_SWEET_MAX_KW = 20f
        private const val ECO_ZERO_POS = 0.24f
        private const val ECO_SWEET_POS = 0.56f
        private const val THEME_FADE_MS = 320L
        private const val AMBIENT_FX_FRAME_MS = 33L
    }
}
