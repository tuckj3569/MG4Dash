package app.mg4dash.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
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
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import app.mg4dash.R
import app.mg4dash.ui.DriftGaugeMath.DriftGaugeTelemetry
import app.mg4dash.ui.DriftGaugeMath.GaugeConsSource
import app.mg4dash.ui.DriftGaugeMath.GaugeStyle
import app.mg4dash.ui.DriftGaugeMath.PowerScale
import app.mg4dash.ui.DriftGaugeMath.PowerUnit
import app.mg4dash.ui.DriftGaugeMath.VoltageRange
import app.mg4dash.ui.DriftGaugeMath.VoltageZone
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Custom hardware-accelerated Canvas renderer for the Simple Home drift-meets-modern-EV power gauge
 * and optional live HV pack voltage gauge. Supports 4 selectable faces:
 *  - [GaugeStyle.DEFI_DIAL]: Sweeping 250° motorsport tach with needle, peak-hold ghost & shift LEDs
 *  - [GaugeStyle.LED_TACH]: S2000 / MoTeC 34-segment curved beveled LED arch
 *  - [GaugeStyle.MULTI_POD]: Defi-Link twin/triple recessed circular pod cluster
 *  - [GaugeStyle.EV_ARC]: Frameless modern Taycan/Rimac luminous gradient arc
 */
class DriftPowerGaugeView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    var onCycleStyle: (() -> Unit)? = null
    var onCycleCons: (() -> Unit)? = null
    var onOpenOptions: (() -> Unit)? = null

    var style: GaugeStyle = GaugeStyle.DEFI_DIAL
        set(v) {
            if (field != v) {
                field = v
                shadersDirty = true
                invalidate()
            }
        }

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

    var openingSweep: Boolean = true

    var powerScale: PowerScale = PowerScale.forModel(64, false)
        set(v) {
            if (field != v) {
                field = v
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
    private var consToastUntilMs = 0L
    private var shadersDirty = true

    // Cached theme colors
    private val light = Themes.isLight(context)
    private val soft = Soft.on(context)
    private val cText = Themes.color(context, R.color.text_value)
    private val cSub = Themes.color(context, R.color.text_sub)
    private val cTitle = Themes.color(context, R.color.text_title)
    private val cBorder = Themes.color(context, R.color.panel_border)
    private val cIdle = Themes.color(context, R.color.button_idle)
    private val cOff = Themes.color(context, R.color.gauge_off)
    private val cRegen = Themes.energy(context)
    private val cCold = Themes.color(context, R.color.accent_cold)
    private val cSelect = Themes.select(context)
    private val cHeat = Themes.color(context, R.color.accent_heat)
    private val cDanger = Themes.color(context, R.color.accent_danger)
    private val cHvBase = Themes.color(context, R.color.accent_battery)
    private val cBgTop = Themes.color(context, R.color.bg_top)
    private val cDialWell = if (light) {
        ColorUtils.blendARGB(cIdle, Color.WHITE, 0.35f)
    } else {
        ColorUtils.blendARGB(cBgTop, Color.BLACK, 0.28f)
    }
    private val cCardWell = if (light) {
        ColorUtils.blendARGB(cIdle, Color.WHITE, 0.45f)
    } else {
        ColorUtils.setAlphaComponent(cIdle, 200)
    }
    private val cHubOuter = if (light) ColorUtils.blendARGB(cBorder, cText, 0.25f) else 0xFF2C3446.toInt()
    private val cNeedleCore = if (light) 0xFF1A202C.toInt() else 0xFFFFFFFF.toInt()

    // Cached typefaces
    private val d = resources.displayMetrics.density
    private val sp = resources.displayMetrics.scaledDensity
    private val heroFont: Typeface = Themes.valueFont(context)
    private val medFont: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val boldFont: Typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)

    // Pre-allocated paints, paths, rects, shaders
    private val fillP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokeP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val glowP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val textP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        fontFeatureSettings = "tnum"
        textAlign = Paint.Align.CENTER
    }
    private val rect = RectF()
    private val rect2 = RectF()
    private val path = Path()
    private val gradMatrix = Matrix()
    private var dialBgShader: RadialGradient? = null
    private var evSweepShader: SweepGradient? = null
    private var cachedEvCx = 0f
    private var cachedEvCy = 0f
    private var cachedEvR = 0f
    private val gearIcon = ContextCompat.getDrawable(context, R.drawable.ic_settings)?.mutate()

    // Hit zones (updated each draw pass)
    private val styleChipRect = RectF()
    private val gearRect = RectF()
    private val consHitRect = RectF()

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

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean = true

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            val x = e.x
            val y = e.y
            when {
                styleChipRect.contains(x, y) -> {
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    onCycleStyle?.invoke()
                    return true
                }
                gearRect.contains(x, y) -> {
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    onOpenOptions?.invoke()
                    return true
                }
                consHitRect.contains(x, y) -> {
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    consToastUntilMs = SystemClock.uptimeMillis() + CONS_TOAST_MS
                    onCycleCons?.invoke()
                    invalidate()
                    return true
                }
            }
            return false
        }

        override fun onLongPress(e: MotionEvent) {
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            onOpenOptions?.invoke()
        }
    })

    init {
        isClickable = true
        isLongClickable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        // Never disallow parent SwipeBox interception so horizontal page swipes remain smooth.
        return gestures.onTouchEvent(event) || super.onTouchEvent(event)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        shadersDirty = true
    }

    fun triggerOpeningSweepIfEnabled() {
        if (openingSweep && !hasPlayedSweep && !staticForTest) {
            hasPlayedSweep = true
            physics.startSweep(SystemClock.uptimeMillis())
            lastFrameMs = 0L
            invalidate()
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

    fun resetSessionPeaks() {
        physics.resetSessionPeaks()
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
        shadersDirty = true
        updateAccessibility()
        invalidate()
    }

    internal val hitStyleRect: RectF get() = RectF(styleChipRect)
    internal val hitGearRect: RectF get() = RectF(gearRect)
    internal val hitConsRect: RectF get() = RectF(consHitRect)
    internal val currentShownKw: Float get() = physics.shownKw
    internal val currentSessionPeakKw: Float get() = physics.sessionPeakKw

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

    private fun consUnitShort(miles: Boolean) = if (miles) "mi/kWh" else "kWh/100"

    private fun drawColorFor(kw: Float): Int = when {
        kw < -0.5f -> cRegen
        kw >= powerScale.peakKw * 0.80f -> cDanger
        kw > powerScale.continuousKw -> cHeat
        abs(kw) <= 0.5f -> cSub
        else -> cCold
    }

    private fun hvColorFor(volts: Float?): Int {
        if (volts == null) return cSub
        return when (voltageRange.zoneFor(volts, physics.sagVolts)) {
            VoltageZone.LOW_WARN -> cDanger
            VoltageZone.SAG -> cHeat
            VoltageZone.HIGH -> cCold
            VoltageZone.NOMINAL -> if (light) ColorUtils.blendARGB(cHvBase, cCold, 0.35f) else cHvBase
        }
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
        }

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

        consHitRect.setEmpty()

        when (style) {
            GaugeStyle.DEFI_DIAL -> drawDefiDial(canvas, w, h, displayKw, displayVolts, displayCons, holdDraw, holdRegen, now, redlinePulse)
            GaugeStyle.LED_TACH -> drawLedTach(canvas, w, h, displayKw, displayVolts, displayCons, holdDraw, holdRegen, now, redlinePulse)
            GaugeStyle.MULTI_POD -> drawMultiPod(canvas, w, h, displayKw, displayVolts, displayCons, holdDraw, holdRegen, now, redlinePulse)
            GaugeStyle.EV_ARC -> drawEvArc(canvas, w, h, displayKw, displayVolts, displayCons, holdDraw, holdRegen, now, redlinePulse)
        }

        drawCornerControls(canvas, w, now)

        if (now < consToastUntilMs) {
            drawConsSourceToast(canvas, w, now)
            keepAnimating = true
        }

        shadersDirty = false
        if (!staticForTest) {
            if (keepAnimating) {
                postInvalidateOnAnimation()
            } else {
                lastFrameMs = 0L
                val wake = physics.nextHoldWakeMs(now)
                if (wake != null) postInvalidateDelayed(wake.coerceAtLeast(16L))
            }
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Corner Controls (Style pill top-left, Options gear top-right)
    // ─────────────────────────────────────────────────────────────────────────

    private fun drawCornerControls(c: Canvas, w: Float, now: Long) {
        val pillH = 30f * d
        val topY = 2f * d
        val pad = 2f * d

        // Style selector chip (top-left)
        val label = context.getString(style.shortLabelRes)
        textP.typeface = boldFont
        textP.textSize = 11.5f * sp
        textP.letterSpacing = if (soft) 0f else 0.08f
        val tw = textP.measureText(label)
        val pillW = (tw + 26f * d).coerceAtLeast(58f * d)
        rect.set(pad, topY, pad + pillW, topY + pillH)
        fillP.shader = null
        fillP.color = ColorUtils.setAlphaComponent(cIdle, if (light) 235 else 210)
        val rad = if (soft) pillH / 2f else 10f * d
        c.drawRoundRect(rect, rad, rad, fillP)
        if (!soft) {
            strokeP.color = ColorUtils.setAlphaComponent(cBorder, 210)
            strokeP.strokeWidth = 1.2f * d
            c.drawRoundRect(rect, rad, rad, strokeP)
        }
        // 4 tiny style indicator dots inside left edge? Just a clean accent dot!
        fillP.color = cSelect
        c.drawCircle(rect.left + 10f * d, rect.centerY(), 2.8f * d, fillP)
        textP.color = cSub
        textP.textAlign = Paint.Align.CENTER
        val textY = rect.centerY() - (textP.descent() + textP.ascent()) / 2f
        c.drawText(label, rect.centerX() + 4f * d, textY, textP)
        textP.letterSpacing = 0f
        // Generous touch rect
        styleChipRect.set(rect.left - 6f * d, rect.top - 6f * d, rect.right + 10f * d, rect.bottom + 10f * d)

        // Gear options icon (top-right)
        val gSize = pillH
        val gx = w - pad - gSize
        rect.set(gx, topY, gx + gSize, topY + gSize)
        fillP.color = ColorUtils.setAlphaComponent(cIdle, if (light) 235 else 210)
        c.drawRoundRect(rect, if (soft) gSize / 2f else 10f * d, if (soft) gSize / 2f else 10f * d, fillP)
        if (!soft) {
            strokeP.color = ColorUtils.setAlphaComponent(cBorder, 210)
            strokeP.strokeWidth = 1.2f * d
            c.drawRoundRect(rect, 10f * d, 10f * d, strokeP)
        }
        gearIcon?.let { ic ->
            val inset = (6f * d).roundToInt()
            ic.setBounds(
                rect.left.roundToInt() + inset,
                rect.top.roundToInt() + inset,
                rect.right.roundToInt() - inset,
                rect.bottom.roundToInt() - inset,
            )
            ic.setTint(cSub)
            ic.draw(c)
        }
        gearRect.set(rect.left - 10f * d, rect.top - 6f * d, rect.right + 6f * d, rect.bottom + 10f * d)
    }

    private fun drawConsSourceToast(c: Canvas, w: Float, now: Long) {
        val left = (consToastUntilMs - now).toFloat()
        val alpha = (left / 350f).coerceIn(0f, 1f)
        val txt = context.getString(telemetry.consSource.labelRes)
        textP.typeface = medFont
        textP.textSize = 13f * sp
        textP.textAlign = Paint.Align.CENTER
        val tw = textP.measureText(txt)
        val ph = 28f * d
        val pw = tw + 24f * d
        rect.set(w / 2f - pw / 2f, 4f * d, w / 2f + pw / 2f, 4f * d + ph)
        fillP.shader = null
        fillP.color = ColorUtils.setAlphaComponent(cIdle, (240 * alpha).toInt())
        c.drawRoundRect(rect, ph / 2f, ph / 2f, fillP)
        strokeP.color = ColorUtils.setAlphaComponent(cSelect, (220 * alpha).toInt())
        strokeP.strokeWidth = 1.4f * d
        c.drawRoundRect(rect, ph / 2f, ph / 2f, strokeP)
        textP.color = ColorUtils.setAlphaComponent(cText, (255 * alpha).toInt())
        c.drawText(txt, rect.centerX(), rect.centerY() - (textP.descent() + textP.ascent()) / 2f, textP)
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Face 1: DEFI_DIAL (Modern Defi / Stack Sweeping Motorsport Dial)
    // ─────────────────────────────────────────────────────────────────────────

    private fun powerAngleDefi(kw: Float): Float =
        if (kw >= 0f) {
            DEFI_ZERO_DEG + (kw / powerScale.maxDrawKw.coerceAtLeast(1f)).coerceIn(0f, 1f) * DEFI_DRAW_SWEEP
        } else {
            DEFI_ZERO_DEG - (-kw / powerScale.maxRegenKw.coerceAtLeast(1f)).coerceIn(0f, 1f) * DEFI_REGEN_SWEEP
        }

    private fun drawDefiDial(
        c: Canvas, w: Float, h: Float,
        kw: Float, volts: Float?, cons: Float?,
        holdDraw: Float, holdRegen: Float,
        now: Long, redlinePulse: Boolean,
    ) {
        val cx: Float
        val cy: Float
        val r: Float
        if (showHvGauge) {
            cx = w * 0.325f
            cy = h * 0.56f
            r = min(w * 0.29f, h * 0.405f)
        } else {
            cx = w * 0.50f
            cy = h * 0.545f
            r = min(w * 0.365f, h * 0.445f)
        }

        // Shift-light LED bar across top crown of the main dial
        if (shiftLights) {
            drawArcShiftLights(c, cx, cy, r * 1.07f, 5, kw, now, redlinePulse, startDeg = 242f, endDeg = 298f)
        }

        drawDialWell(c, cx, cy, r, if (redlinePulse) cDanger else cBorder)

        val trackR = r * 0.855f
        val trackW = r * 0.088f
        rect.set(cx - trackR, cy - trackR, cx + trackR, cy + trackR)

        // Inactive base track
        strokeP.strokeCap = Paint.Cap.BUTT
        strokeP.strokeWidth = trackW
        strokeP.color = cOff
        c.drawArc(rect, DEFI_ZERO_DEG - DEFI_REGEN_SWEEP, DEFI_REGEN_SWEEP + DEFI_DRAW_SWEEP, false, strokeP)

        // Subtle redline zone band (>= 80% peakKw)
        val redStart = powerAngleDefi(powerScale.peakKw * 0.80f)
        val redEnd = DEFI_ZERO_DEG + DEFI_DRAW_SWEEP
        strokeP.strokeWidth = trackW * 0.42f
        strokeP.color = ColorUtils.setAlphaComponent(cDanger, if (light) 130 else 155)
        val redR = trackR + trackW * 0.38f
        rect2.set(cx - redR, cy - redR, cx + redR, cy + redR)
        c.drawArc(rect2, redStart, (redEnd - redStart).coerceAtLeast(2f), false, strokeP)

        // Active luminous arc
        val activeColor = drawColorFor(kw)
        if (kw > 0.3f) {
            val sweep = powerAngleDefi(kw) - DEFI_ZERO_DEG
            if (!light) {
                glowP.strokeCap = Paint.Cap.BUTT
                glowP.strokeWidth = trackW * 1.85f
                glowP.color = ColorUtils.setAlphaComponent(activeColor, 55)
                c.drawArc(rect, DEFI_ZERO_DEG, sweep, false, glowP)
            }
            // Split cyan -> amber -> red along actual power zones
            drawPowerSegmentedArc(c, rect, kw, trackW)
        } else if (kw < -0.3f) {
            val sweep = powerAngleDefi(kw) - DEFI_ZERO_DEG
            if (!light) {
                glowP.strokeCap = Paint.Cap.BUTT
                glowP.strokeWidth = trackW * 1.85f
                glowP.color = ColorUtils.setAlphaComponent(cRegen, 55)
                c.drawArc(rect, DEFI_ZERO_DEG, sweep, false, glowP)
            }
            strokeP.strokeWidth = trackW
            strokeP.color = cRegen
            c.drawArc(rect, DEFI_ZERO_DEG, sweep, false, strokeP)
        }

        // Precision tick marks & radial labels
        drawPowerTicks(c, cx, cy, r, ::powerAngleDefi)

        // Peak-hold ghost needle
        if (shiftLights && holdDraw > 1f && holdDraw > kw + 1f) {
            drawNeedle(c, cx, cy, r * 0.87f, powerAngleDefi(holdDraw), 2.4f * d, ColorUtils.setAlphaComponent(cHeat, 170), hub = false)
        }
        if (shiftLights && holdRegen > 1f && -holdRegen < kw - 1f) {
            drawNeedle(c, cx, cy, r * 0.87f, powerAngleDefi(-holdRegen), 2.4f * d, ColorUtils.setAlphaComponent(cRegen, 170), hub = false)
        }

        // Main tapered illuminated needle (stops gracefully above center digital readout!)
        val needleColor = if (abs(kw) < 0.5f) cCold else activeColor
        drawRimNeedle(c, cx, cy, r * 0.68f, r * 0.90f, powerAngleDefi(kw), 3.6f * d, needleColor)

        // Center digital hero readout
        drawPowerCenterText(c, cx, cy - r * 0.04f, r, kw, redlinePulse)

        // Integrated consumption pill nestled cleanly inside the lower 110° open chord
        val pillY = cy + r * 0.60f
        drawConsPill(c, cx, pillY, r * 1.06f, 29f * d, telemetry.consPer100)

        // Session peak chip subtly in bottom-left when HV off
        if (!showHvGauge && physics.sessionPeakKw > 1f) {
            drawSmallBadge(c, 10f * d, h - 28f * d, "$sPeak ${DriftGaugeMath.formatKw(physics.sessionPeakKw)} $sUnitKw", cHeat, alignLeft = true)
        } else if (showHvGauge && physics.sessionPeakKw > 1f) {
            drawSmallBadge(c, cx, h - 20f * d, "$sPeak ${DriftGaugeMath.formatKw(physics.sessionPeakKw)} $sUnitKw", cHeat, alignLeft = false)
        }

        // Right-side HV Pack Voltage circular sub-pod
        if (showHvGauge) {
            val hvCx = w * 0.80f
            val hvCy = h * 0.545f
            val hvR = min(w * 0.185f, h * 0.30f)
            drawHvPod(c, hvCx, hvCy, hvR, volts, telemetry.amps)
        }
    }

    private fun drawPowerSegmentedArc(c: Canvas, box: RectF, kw: Float, widthPx: Float) {
        strokeP.strokeCap = Paint.Cap.BUTT
        strokeP.strokeWidth = widthPx
        val cont = powerScale.continuousKw
        val red = powerScale.peakKw * 0.80f

        val p1 = kw.coerceAtMost(cont)
        if (p1 > 0.1f) {
            strokeP.color = cCold
            c.drawArc(box, DEFI_ZERO_DEG, powerAngleDefi(p1) - DEFI_ZERO_DEG, false, strokeP)
        }
        if (kw > cont) {
            val a1 = powerAngleDefi(cont)
            val p2 = kw.coerceAtMost(red)
            strokeP.color = cHeat
            c.drawArc(box, a1, (powerAngleDefi(p2) - a1).coerceAtLeast(0.5f), false, strokeP)
        }
        if (kw > red) {
            val a2 = powerAngleDefi(red)
            strokeP.color = cDanger
            c.drawArc(box, a2, (powerAngleDefi(kw) - a2).coerceAtLeast(0.5f), false, strokeP)
        }
    }

    private fun drawPowerTicks(c: Canvas, cx: Float, cy: Float, r: Float, angleOf: (Float) -> Float) {
        val outerR = r * 0.91f
        val majorIn = r * 0.77f
        val minorIn = r * 0.82f
        val labelR = r * 0.625f
        val maxD = powerScale.maxDrawKw
        val step = when {
            maxD >= 300f -> 100f
            maxD >= 180f -> 50f
            else -> 50f
        }
        val minorStep = step / 5f

        strokeP.strokeCap = Paint.Cap.ROUND
        // Regen end tick & intermediate
        for (i in 0..2) {
            val v = -powerScale.maxRegenKw * i / 2f
            val deg = angleOf(v)
            val major = i != 1
            val a = Math.toRadians(deg.toDouble())
            strokeP.color = if (i == 0) cText else cRegen
            strokeP.strokeWidth = (if (major) 2.2f else 1.2f) * d
            val inR = if (major) majorIn else minorIn
            c.drawLine(cx + cos(a).toFloat() * inR, cy + sin(a).toFloat() * inR, cx + cos(a).toFloat() * outerR, cy + sin(a).toFloat() * outerR, strokeP)
        }

        // Draw ticks
        var v = 0f
        while (v <= maxD + 0.1f) {
            val isMajor = abs(v / step - (v / step).roundToInt()) < 0.05f
            val deg = angleOf(v)
            val a = Math.toRadians(deg.toDouble())
            strokeP.color = when {
                v >= powerScale.peakKw * 0.80f -> cDanger
                v > powerScale.continuousKw -> cHeat
                v == 0f -> cText
                isMajor -> cSub
                else -> ColorUtils.setAlphaComponent(cSub, 120)
            }
            strokeP.strokeWidth = (if (isMajor) 2.2f else 1.1f) * d
            val inR = if (isMajor) majorIn else minorIn
            c.drawLine(cx + cos(a).toFloat() * inR, cy + sin(a).toFloat() * inR, cx + cos(a).toFloat() * outerR, cy + sin(a).toFloat() * outerR, strokeP)
            v += minorStep
        }

        // Numerals at regen max, 0, and major steps
        textP.typeface = medFont
        textP.textSize = (r * 0.095f).coerceIn(9f * sp, 13f * sp)
        textP.textAlign = Paint.Align.CENTER

        fun tickText(txt: String, deg: Float, color: Int) {
            val a = Math.toRadians(deg.toDouble())
            val tx = cx + cos(a).toFloat() * labelR
            val ty = cy + sin(a).toFloat() * labelR - (textP.descent() + textP.ascent()) / 2f
            textP.color = color
            c.drawText(txt, tx, ty, textP)
        }

        tickText("−${powerScale.maxRegenKw.toInt()}", angleOf(-powerScale.maxRegenKw), cRegen)
        tickText("0", angleOf(0f), cText)
        var lv = step
        while (lv <= maxD + 0.1f) {
            tickText("${lv.toInt()}", angleOf(lv), if (lv >= powerScale.peakKw * 0.80f) cDanger else cSub)
            lv += step
        }
    }

    private fun drawPowerCenterText(c: Canvas, cx: Float, cy: Float, r: Float, kw: Float, redlinePulse: Boolean) {
        val statusTxt = when {
            telemetry.charging -> sCharge
            kw < -0.5f -> sRegen
            abs(kw) <= 0.5f -> sReady
            else -> sPower
        }
        val statusColor = when {
            telemetry.charging -> cRegen
            kw < -0.5f -> cRegen
            redlinePulse -> cDanger
            kw > powerScale.continuousKw -> cHeat
            else -> cSub
        }

        // Status label above number
        textP.typeface = boldFont
        textP.textSize = (r * 0.092f).coerceIn(9f * sp, 13f * sp)
        textP.letterSpacing = if (soft) 0f else 0.12f
        textP.color = statusColor
        textP.textAlign = Paint.Align.CENTER
        c.drawText(statusTxt, cx, cy - r * 0.21f, textP)
        textP.letterSpacing = 0f

        // Hero value
        val heroStr = DriftGaugeMath.formatPower(if (telemetry.kw == null && !staticForTest) null else kw, powerUnit)
        val unitStr = if (powerUnit == PowerUnit.HP) sUnitHp else sUnitKw
        val heroSp = (r * 0.42f).coerceIn(28f * sp, 66f * sp)
        textP.typeface = heroFont
        textP.textSize = heroSp
        textP.color = when {
            kw < -0.5f -> cRegen
            redlinePulse -> cDanger
            else -> cText
        }
        val baseY = cy + heroSp * 0.29f
        c.drawText(heroStr, cx, baseY, textP)

        // Unit directly below (or "kW · 174 hp" when BOTH selected)
        textP.typeface = medFont
        textP.textSize = (r * 0.105f).coerceIn(10f * sp, 16f * sp)
        textP.color = cSub
        val subLine = if (powerUnit == PowerUnit.BOTH && (telemetry.kw != null || staticForTest)) {
            "$unitStr  ·  ${DriftGaugeMath.hp(abs(kw))} $sUnitHp"
        } else {
            unitStr
        }
        c.drawText(subLine, cx, baseY + textP.textSize * 1.25f, textP)
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Face 2: LED_TACH (S2000 / MoTeC 34-Segment Curved LED Arch)
    // ─────────────────────────────────────────────────────────────────────────

    private fun tachPoint(t: Float, left: Float, right: Float, baseY: Float, peakY: Float): Pair<Float, Float> {
        // t in 0..1: smooth JDM hockey-stick / arch rising sharply into upper-right redline crest
        val x = left + (right - left) * t
        val curve = (1f - Math.pow((1f - t).toDouble(), 2.25).toFloat())
        val rise = sin(t * PI * 0.5).toFloat() * 0.35f + curve * 0.65f
        val y = baseY - (baseY - peakY) * rise
        return x to y
    }

    private fun drawLedTach(
        c: Canvas, w: Float, h: Float,
        kw: Float, volts: Float?, cons: Float?,
        holdDraw: Float, holdRegen: Float,
        now: Long, redlinePulse: Boolean,
    ) {
        val marginX = 18f * d
        val barLeft = marginX
        val barRight = w - marginX - 6f * d
        val baseY = h * 0.46f
        val peakY = 54f * d

        // 8-LED top-center/right shift-light bar above the rising redline crest
        if (shiftLights) {
            drawLinearShiftLights(c, w * 0.36f, 16f * d, w * 0.44f, 12f * d, 8, kw, now, redlinePulse)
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

        fillP.shader = null
        for (i in 0 until totalSeg) {
            val t0 = i.toFloat() / totalSeg
            val t1 = (i + 0.72f) / totalSeg
            val (x0, y0) = tachPoint(t0, barLeft, barRight, baseY, peakY)
            val (x1, y1) = tachPoint(t1, barLeft, barRight, baseY, peakY)
            val segH = (24f + 22f * t0) * d
            val isRegen = i < zeroSeg
            val drawIdx = i - zeroSeg
            val drawFrac = drawIdx.toFloat() / TACH_DRAW_SEGS

            val segColor = when {
                isRegen -> cRegen
                drawFrac >= redFrac -> cDanger
                drawFrac >= contFrac -> cHeat
                else -> cCold
            }
            val lit = if (isRegen) (zeroSeg - i) <= litRegen else drawIdx < litDraw
            val isPeakHold = (i == holdDrawIdx && holdDrawIdx >= zeroSeg + litDraw) || (i == holdRegenIdx && holdRegenIdx < zeroSeg - litRegen)

            // Beveled trapezoid segment following the curve
            val skew = 3.5f * d
            path.reset()
            path.moveTo(x0 + skew, y0 - segH)
            path.lineTo(x1 + skew, y1 - segH)
            path.lineTo(x1, y1)
            path.lineTo(x0, y0)
            path.close()

            when {
                isPeakHold -> {
                    fillP.color = if (isRegen) cRegen else ColorUtils.blendARGB(segColor, Color.WHITE, 0.25f)
                    c.drawPath(path, fillP)
                }
                lit -> {
                    if (!light) {
                        fillP.color = ColorUtils.setAlphaComponent(segColor, 65)
                        c.drawPath(path, fillP)
                    }
                    fillP.color = segColor
                    c.drawPath(path, fillP)
                }
                else -> {
                    fillP.color = if (!isRegen && drawFrac >= redFrac) {
                        ColorUtils.setAlphaComponent(cDanger, if (light) 42 else 48)
                    } else {
                        cOff
                    }
                    c.drawPath(path, fillP)
                }
            }
        }

        // Zero marker notch under segment boundary
        val (zx, zy) = tachPoint(zeroSeg.toFloat() / totalSeg, barLeft, barRight, baseY, peakY)
        fillP.color = cText
        c.drawRoundRect(zx - 2f * d, zy + 2f * d, zx + 2f * d, zy + 11f * d, 2f * d, 2f * d, fillP)

        // Scale numerals tucked under curve
        textP.typeface = medFont
        textP.textSize = 11f * sp
        textP.textAlign = Paint.Align.CENTER
        val labels = listOf(
            -powerScale.maxRegenKw to "−${powerScale.maxRegenKw.toInt()}",
            0f to "0",
            powerScale.maxDrawKw * 0.5f to "${(powerScale.maxDrawKw * 0.5f).roundToInt()}",
            powerScale.maxDrawKw to "+${powerScale.maxDrawKw.toInt()}",
        )
        for ((kv, txt) in labels) {
            val tt = if (kv < 0f) {
                (1f - (-kv / powerScale.maxRegenKw)) * (zeroSeg.toFloat() / totalSeg)
            } else {
                zeroSeg.toFloat() / totalSeg + (kv / powerScale.maxDrawKw) * (TACH_DRAW_SEGS.toFloat() / totalSeg)
            }
            val (lx, ly) = tachPoint(tt.coerceIn(0.02f, 0.96f), barLeft, barRight, baseY, peakY)
            textP.color = if (kv < 0f) cRegen else if (kv >= powerScale.maxDrawKw * 0.95f) cDanger else cSub
            c.drawText(txt, if (kv < 0f) lx + 8f * d else lx, ly + 18f * d, textP)
        }

        // Nested Hero Power readout in the clean lower-mid belly under the arch
        val heroY = h * 0.57f
        val heroKw = DriftGaugeMath.formatPower(if (telemetry.kw == null && !staticForTest) null else kw, powerUnit)
        val unitStr = if (powerUnit == PowerUnit.HP) sUnitHp else sUnitKw
        val heroSize = 58f * sp
        textP.typeface = heroFont
        textP.textSize = heroSize
        textP.textAlign = Paint.Align.LEFT
        textP.color = when {
            kw < -0.5f -> cRegen
            redlinePulse -> cDanger
            else -> cText
        }
        val numX = 24f * d
        c.drawText(heroKw, numX, heroY + 26f * d, textP)
        val numW = textP.measureText(heroKw)

        // Unit & status stacked beside hero value
        textP.typeface = boldFont
        textP.textSize = 16f * sp
        textP.color = cSub
        c.drawText(unitStr, numX + numW + 10f * d, heroY + 24f * d, textP)

        textP.typeface = boldFont
        textP.textSize = 11.5f * sp
        textP.letterSpacing = if (soft) 0f else 0.1f
        textP.color = when {
            telemetry.charging -> cRegen
            kw < -0.5f -> cRegen
            redlinePulse -> cDanger
            kw > powerScale.continuousKw -> cHeat
            else -> cSelect
        }
        val stTxt = when {
            telemetry.charging -> sCharge
            kw < -0.5f -> sRegen
            abs(kw) <= 0.5f -> sReady
            else -> sPower
        }
        c.drawText(stTxt, numX + numW + 10f * d, heroY - 6f * d, textP)
        textP.letterSpacing = 0f

        // Right-aligned HP & Session Peak telemetry stack
        textP.textAlign = Paint.Align.RIGHT
        val rx = w - 24f * d
        if (powerUnit == PowerUnit.BOTH || powerUnit == PowerUnit.KW) {
            textP.typeface = medFont
            textP.textSize = 20f * sp
            textP.color = cText
            c.drawText("${DriftGaugeMath.hp(abs(kw))} $sUnitHp", rx, heroY + 2f * d, textP)
        }
        if (physics.sessionPeakKw > 1f) {
            textP.typeface = boldFont
            textP.textSize = 12.5f * sp
            textP.color = cHeat
            c.drawText("$sPeak  ${DriftGaugeMath.formatKw(physics.sessionPeakKw)} $sUnitKw", rx, heroY + 26f * d, textP)
        }

        // Bottom telemetry card strip: Consumption (tappable) + optional Segmented HV Bar
        val stripTop = h * 0.70f
        val stripBot = h - 8f * d
        val gap = 10f * d
        if (showHvGauge) {
            val mid = w * 0.44f
            drawTelemetryCard(c, 10f * d, stripTop, mid - gap / 2f, stripBot, isConsCard = true) { l, t, r, b ->
                drawConsCardContent(c, l, t, r, b, cons)
            }
            drawTelemetryCard(c, mid + gap / 2f, stripTop, w - 10f * d, stripBot, isConsCard = false) { l, t, r, b ->
                drawHvBarCardContent(c, l, t, r, b, volts, telemetry.amps)
            }
        } else {
            drawTelemetryCard(c, 10f * d, stripTop, w - 10f * d, stripBot, isConsCard = true) { l, t, r, b ->
                drawConsCardContent(c, l, t, r, b, cons)
            }
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Face 3: MULTI_POD (Defi-Link Twin / Triple Motorsport Pod Cluster)
    // ─────────────────────────────────────────────────────────────────────────

    private fun drawMultiPod(
        c: Canvas, w: Float, h: Float,
        kw: Float, volts: Float?, cons: Float?,
        holdDraw: Float, holdRegen: Float,
        now: Long, redlinePulse: Boolean,
    ) {
        if (showHvGauge) {
            // Triple-pod motorsport binnacle: big Power left + stacked Consumption & HV right
            val pCx = w * 0.295f
            val pCy = h * 0.545f
            val pR = min(w * 0.265f, h * 0.39f)
            drawMiniPowerPod(c, pCx, pCy, pR, kw, holdDraw, holdRegen, now, redlinePulse)

            val satR = min(w * 0.18f, h * 0.208f)
            val satCx = w * 0.775f
            drawConsPod(c, satCx, h * 0.292f, satR, cons)
            drawHvPod(c, satCx, h * 0.772f, satR, volts, telemetry.amps)
        } else {
            // Twin-pod: Power left + Consumption right
            val pCx = w * 0.285f
            val pCy = h * 0.555f
            val pR = min(w * 0.26f, h * 0.39f)
            drawMiniPowerPod(c, pCx, pCy, pR, kw, holdDraw, holdRegen, now, redlinePulse)

            val cCx = w * 0.735f
            val cCy = h * 0.555f
            val cR = min(w * 0.225f, h * 0.355f)
            drawConsPod(c, cCx, cCy, cR, cons)
        }
    }

    private fun drawMiniPowerPod(
        c: Canvas, cx: Float, cy: Float, r: Float,
        kw: Float, holdDraw: Float, holdRegen: Float,
        now: Long, redlinePulse: Boolean,
    ) {
        if (shiftLights) {
            drawArcShiftLights(c, cx, cy, r * 1.075f, 5, kw, now, redlinePulse, startDeg = 240f, endDeg = 300f)
        }
        drawDialWell(c, cx, cy, r, if (redlinePulse) cDanger else cBorder)
        val trackR = r * 0.84f
        val trackW = r * 0.095f
        rect.set(cx - trackR, cy - trackR, cx + trackR, cy + trackR)

        strokeP.strokeCap = Paint.Cap.BUTT
        strokeP.strokeWidth = trackW
        strokeP.color = cOff
        c.drawArc(rect, DEFI_ZERO_DEG - DEFI_REGEN_SWEEP, DEFI_REGEN_SWEEP + DEFI_DRAW_SWEEP, false, strokeP)

        if (kw > 0.3f) {
            drawPowerSegmentedArc(c, rect, kw, trackW)
        } else if (kw < -0.3f) {
            strokeP.color = cRegen
            c.drawArc(rect, DEFI_ZERO_DEG, powerAngleDefi(kw) - DEFI_ZERO_DEG, false, strokeP)
        }

        drawPowerTicks(c, cx, cy, r, ::powerAngleDefi)
        if (shiftLights && holdDraw > 1f && holdDraw > kw + 1f) {
            drawNeedle(c, cx, cy, r * 0.86f, powerAngleDefi(holdDraw), 2f * d, ColorUtils.setAlphaComponent(cHeat, 170), hub = false)
        }
        if (shiftLights && holdRegen > 1f && -holdRegen < kw - 1f) {
            drawNeedle(c, cx, cy, r * 0.86f, powerAngleDefi(-holdRegen), 2f * d, ColorUtils.setAlphaComponent(cRegen, 170), hub = false)
        }
        drawRimNeedle(c, cx, cy, r * 0.65f, r * 0.88f, powerAngleDefi(kw), 3.2f * d, if (abs(kw) < 0.5f) cCold else drawColorFor(kw))
        drawPowerCenterText(c, cx, cy - r * 0.03f, r, kw, redlinePulse)

        if (physics.sessionPeakKw > 1f) {
            drawSmallBadge(c, cx, cy + r * 0.63f, "$sPeak ${DriftGaugeMath.formatKw(physics.sessionPeakKw)}", cHeat, alignLeft = false)
        }
    }

    private fun drawConsPod(c: Canvas, cx: Float, cy: Float, r: Float, cons: Float?) {
        val startDeg = 140f
        val sweepDeg = 260f
        drawDialWell(c, cx, cy, r, cBorder)

        val trackR = r * 0.82f
        val trackW = r * 0.11f
        rect.set(cx - trackR, cy - trackR, cx + trackR, cy + trackR)
        strokeP.strokeCap = Paint.Cap.BUTT
        strokeP.strokeWidth = trackW
        strokeP.color = cOff
        c.drawArc(rect, startDeg, sweepDeg, false, strokeP)

        val miles = app.mg4dash.system.Units.miles(context)
        if (cons != null && cons.isFinite()) {
            val frac = DriftGaugeMath.consToFraction(cons, miles)
            val ang = startDeg + frac * sweepDeg
            val col = when {
                !miles && cons < 0f -> cRegen
                !miles && cons > 22f -> cHeat
                miles && frac < 0.35f -> cHeat
                else -> cSelect
            }
            strokeP.color = col
            c.drawArc(rect, startDeg, (ang - startDeg).coerceAtLeast(2f), false, strokeP)
            drawRimNeedle(c, cx, cy, r * 0.64f, r * 0.88f, ang, 2.5f * d, col)
        }

        // Trip average marker tick if available
        telemetry.tripAvgPer100?.let { avg ->
            val avgAng = startDeg + DriftGaugeMath.consToFraction(avg, miles) * sweepDeg
            drawNeedle(c, cx, cy, r * 0.88f, avgAng, 2f * d, ColorUtils.setAlphaComponent(cText, 190), hub = false)
        }

        val numStr = DriftGaugeMath.formatConsNumber(cons, miles)
        textP.typeface = heroFont
        textP.textSize = (r * 0.43f).coerceIn(18f * sp, 42f * sp)
        textP.color = if (!miles && (cons ?: 0f) < -0.1f) cRegen else cText
        textP.textAlign = Paint.Align.CENTER
        val baseY = cy + textP.textSize * 0.25f
        c.drawText(numStr, cx, baseY, textP)

        textP.typeface = medFont
        textP.textSize = (r * 0.135f).coerceIn(9f * sp, 14f * sp)
        textP.color = cSub
        c.drawText(consUnitShort(miles), cx, baseY + textP.textSize * 1.35f, textP)

        textP.typeface = boldFont
        textP.textSize = (r * 0.115f).coerceIn(8.5f * sp, 12f * sp)
        textP.color = cSelect
        c.drawText(shortConsSourceLabel(telemetry.consSource), cx, cy + r * 0.67f, textP)

        consHitRect.set(cx - r, cy - r, cx + r, cy + r)
    }

    private fun drawHvPod(c: Canvas, cx: Float, cy: Float, r: Float, volts: Float?, amps: Float?) {
        val startDeg = 140f
        val sweepDeg = 260f
        val col = hvColorFor(volts)
        drawDialWell(c, cx, cy, r, if (volts != null && volts < voltageRange.warnV) cDanger else cBorder)

        val trackR = r * 0.82f
        val trackW = r * 0.11f
        rect.set(cx - trackR, cy - trackR, cx + trackR, cy + trackR)
        strokeP.strokeCap = Paint.Cap.BUTT
        strokeP.strokeWidth = trackW
        strokeP.color = cOff
        c.drawArc(rect, startDeg, sweepDeg, false, strokeP)

        // Low warning crimson zone
        val warnEnd = startDeg + voltageRange.fraction(voltageRange.warnV) * sweepDeg
        strokeP.color = ColorUtils.setAlphaComponent(cDanger, if (light) 130 else 150)
        strokeP.strokeWidth = trackW * 0.45f
        val warnR = trackR + trackW * 0.36f
        rect2.set(cx - warnR, cy - warnR, cx + warnR, cy + warnR)
        c.drawArc(rect2, startDeg, (warnEnd - startDeg).coerceAtLeast(2f), false, strokeP)

        if (volts != null) {
            val ang = startDeg + voltageRange.fraction(volts) * sweepDeg
            strokeP.strokeWidth = trackW
            strokeP.color = col
            c.drawArc(rect, startDeg, (ang - startDeg).coerceAtLeast(2f), false, strokeP)
            drawRimNeedle(c, cx, cy, r * 0.64f, r * 0.88f, ang, 2.5f * d, col)
        }

        // Minimum voltage sag marker needle
        physics.sessionMinVolts?.let { minV ->
            val minAng = startDeg + voltageRange.fraction(minV) * sweepDeg
            drawNeedle(c, cx, cy, r * 0.88f, minAng, 2.2f * d, cDanger, hub = false)
        }

        // Header label inside top of pod
        textP.typeface = boldFont
        textP.textSize = (r * 0.115f).coerceIn(8.5f * sp, 11.5f * sp)
        textP.color = cTitle
        textP.letterSpacing = if (soft) 0f else 0.08f
        c.drawText(sHvPack, cx, cy - r * 0.34f, textP)
        textP.letterSpacing = 0f

        // Live pack voltage hero
        val vStr = volts?.let { DriftGaugeMath.formatVolts(it, 0) } ?: "—"
        textP.typeface = heroFont
        textP.textSize = (r * 0.44f).coerceIn(18f * sp, 44f * sp)
        textP.color = cText
        val baseY = cy + textP.textSize * 0.25f
        c.drawText(vStr, cx, baseY, textP)

        // Subline: live amps
        textP.typeface = medFont
        textP.textSize = (r * 0.135f).coerceIn(9f * sp, 14f * sp)
        textP.color = if ((amps ?: 0f) < -0.5f) cRegen else cSub
        c.drawText("V · ${DriftGaugeMath.formatAmps(amps)}", cx, baseY + textP.textSize * 1.32f, textP)

        // Bottom sag / min V badge inside open chord
        val minTxt = physics.sessionMinVolts?.let {
            val sag = physics.sagVolts.roundToInt()
            if (sag >= 3) "$sMin ${it.roundToInt()}V · −${sag}V" else "$sMin ${it.roundToInt()}V"
        } ?: ""
        if (minTxt.isNotEmpty()) {
            textP.typeface = boldFont
            textP.textSize = (r * 0.105f).coerceIn(8.5f * sp, 11.5f * sp)
            textP.color = if (physics.sagVolts >= VoltageRange.SAG_WARN_V) cHeat else cSub
            c.drawText(minTxt, cx, cy + r * 0.67f, textP)
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Face 4: EV_ARC (Frameless Modern Taycan / Rimac Luminous Arc)
    // ─────────────────────────────────────────────────────────────────────────

    private fun drawEvArc(
        c: Canvas, w: Float, h: Float,
        kw: Float, volts: Float?, cons: Float?,
        holdDraw: Float, holdRegen: Float,
        now: Long, redlinePulse: Boolean,
    ) {
        val cx = w * 0.50f
        val cy = if (showHvGauge) h * 0.455f else h * 0.52f
        val r = if (showHvGauge) min(w * 0.34f, h * 0.375f) else min(w * 0.38f, h * 0.435f)
        val startDeg = 150f
        val zeroDeg = 190f
        val drawSweep = 200f
        val regenSweep = 40f
        val strokeW = r * 0.115f

        if (shiftLights) {
            drawArcShiftLights(c, cx, cy, r * 1.11f, 7, kw, now, redlinePulse, startDeg = 240f, endDeg = 300f)
        }

        // Rebuild luminous sweep gradient only when geometry changes
        if (shadersDirty || cachedEvCx != cx || cachedEvCy != cy || cachedEvR != r) {
            cachedEvCx = cx
            cachedEvCy = cy
            cachedEvR = r
            val sg = SweepGradient(
                cx, cy,
                intArrayOf(cCold, cHeat, cDanger, cDanger, cRegen, cCold),
                floatArrayOf(0f, 0.25f, 0.42f, 0.52f, 0.58f, 1f),
            )
            gradMatrix.setRotate(zeroDeg, cx, cy)
            sg.setLocalMatrix(gradMatrix)
            evSweepShader = sg
        }

        rect.set(cx - r, cy - r, cx + r, cy + r)
        strokeP.shader = null
        strokeP.strokeCap = Paint.Cap.ROUND
        strokeP.strokeWidth = strokeW
        strokeP.color = cOff
        c.drawArc(rect, startDeg, regenSweep + drawSweep, false, strokeP)

        fun angFor(v: Float) = if (v >= 0f) {
            zeroDeg + (v / powerScale.maxDrawKw.coerceAtLeast(1f)).coerceIn(0f, 1f) * drawSweep
        } else {
            zeroDeg - (-v / powerScale.maxRegenKw.coerceAtLeast(1f)).coerceIn(0f, 1f) * regenSweep
        }

        val activeColor = drawColorFor(kw)
        val tipDeg = angFor(kw)
        if (abs(kw) > 0.3f) {
            val sweepDeg = tipDeg - zeroDeg
            if (!light) {
                glowP.strokeCap = Paint.Cap.ROUND
                glowP.strokeWidth = strokeW * 2.0f
                glowP.color = ColorUtils.setAlphaComponent(activeColor, 55)
                c.drawArc(rect, zeroDeg, sweepDeg, false, glowP)
            }
            if (kw > 0f) {
                strokeP.shader = evSweepShader
            } else {
                strokeP.shader = null
                strokeP.color = cRegen
            }
            c.drawArc(rect, zeroDeg, sweepDeg, false, strokeP)
            strokeP.shader = null

            // Glowing tip orb
            val tipRad = Math.toRadians(tipDeg.toDouble())
            val tx = cx + cos(tipRad).toFloat() * r
            val ty = cy + sin(tipRad).toFloat() * r
            fillP.color = ColorUtils.setAlphaComponent(activeColor, 95)
            c.drawCircle(tx, ty, strokeW * 0.92f, fillP)
            fillP.color = if (light) activeColor else Color.WHITE
            c.drawCircle(tx, ty, strokeW * 0.42f, fillP)
        }

        // Zero hairline notch
        val zRad = Math.toRadians(zeroDeg.toDouble())
        strokeP.strokeWidth = 2.4f * d
        strokeP.color = cText
        c.drawLine(
            cx + cos(zRad).toFloat() * (r - strokeW * 0.85f),
            cy + sin(zRad).toFloat() * (r - strokeW * 0.85f),
            cx + cos(zRad).toFloat() * (r + strokeW * 0.85f),
            cy + sin(zRad).toFloat() * (r + strokeW * 0.85f),
            strokeP,
        )

        // Peak-hold hairline tick
        if (shiftLights && holdDraw > 1f) {
            val pRad = Math.toRadians(angFor(holdDraw).toDouble())
            strokeP.strokeWidth = 2.5f * d
            strokeP.color = cHeat
            c.drawLine(
                cx + cos(pRad).toFloat() * (r - strokeW * 0.9f),
                cy + sin(pRad).toFloat() * (r - strokeW * 0.9f),
                cx + cos(pRad).toFloat() * (r + strokeW * 0.9f),
                cy + sin(pRad).toFloat() * (r + strokeW * 0.9f),
                strokeP,
            )
        }

        // Concentric inner hairline efficiency arc
        val innerR = r * 0.81f
        rect2.set(cx - innerR, cy - innerR, cx + innerR, cy + innerR)
        strokeP.strokeWidth = 3f * d
        strokeP.color = ColorUtils.setAlphaComponent(cBorder, 160)
        c.drawArc(rect2, startDeg, regenSweep + drawSweep, false, strokeP)
        if (cons != null && cons.isFinite()) {
            val miles = app.mg4dash.system.Units.miles(context)
            val cf = DriftGaugeMath.consToFraction(cons, miles)
            strokeP.color = cSelect
            c.drawArc(rect2, startDeg, cf * (regenSweep + drawSweep), false, strokeP)
        }

        // Clean giant center readout
        drawPowerCenterText(c, cx, cy - r * 0.02f, r * 1.05f, kw, redlinePulse)

        // Bottom telemetry row
        if (showHvGauge) {
            val cardTop = h * 0.72f
            val cardBot = h - 8f * d
            val gap = 10f * d
            val mid = w * 0.45f
            drawTelemetryCard(c, 10f * d, cardTop, mid - gap / 2f, cardBot, isConsCard = true) { l, t, rr, b ->
                drawConsCardContent(c, l, t, rr, b, cons)
            }
            drawTelemetryCard(c, mid + gap / 2f, cardTop, w - 10f * d, cardBot, isConsCard = false) { l, t, rr, b ->
                drawHvBarCardContent(c, l, t, rr, b, volts, telemetry.amps)
            }
        } else {
            val pillY = cy + r * 0.68f
            drawConsPill(c, cx, pillY, r * 1.25f, 34f * d, cons)
            if (physics.sessionPeakKw > 1f) {
                drawSmallBadge(c, 12f * d, h - 26f * d, "$sPeak ${DriftGaugeMath.formatKw(physics.sessionPeakKw)} $sUnitKw", cHeat, alignLeft = true)
            }
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Shared Primitives (Wells, Needles, Shift Lights, Telemetry Cards)
    // ─────────────────────────────────────────────────────────────────────────

    private fun drawDialWell(c: Canvas, cx: Float, cy: Float, r: Float, rimColor: Int) {
        // Subtle radial face depth
        dialBgShader = RadialGradient(
            cx, cy - r * 0.15f, r * 1.08f,
            intArrayOf(
                if (light) ColorUtils.blendARGB(cDialWell, Color.WHITE, 0.25f) else ColorUtils.blendARGB(cDialWell, cCold, 0.06f),
                cDialWell,
            ),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP,
        )
        fillP.shader = dialBgShader
        c.drawCircle(cx, cy, r, fillP)
        fillP.shader = null

        // Outer metallic / themed bezel ring
        strokeP.strokeWidth = 2.2f * d
        strokeP.color = ColorUtils.setAlphaComponent(rimColor, if (light) 220 else 190)
        c.drawCircle(cx, cy, r, strokeP)

        // Inner hairline accent ring
        strokeP.strokeWidth = 1f * d
        strokeP.color = ColorUtils.setAlphaComponent(cBorder, 90)
        c.drawCircle(cx, cy, r * 0.945f, strokeP)
    }

    private fun drawRimNeedle(
        c: Canvas, cx: Float, cy: Float,
        innerR: Float, outerR: Float, deg: Float, widthPx: Float, color: Int,
    ) {
        val a = Math.toRadians(deg.toDouble())
        val nx = -sin(a).toFloat()
        val ny = cos(a).toFloat()
        val tipX = cx + cos(a).toFloat() * outerR
        val tipY = cy + sin(a).toFloat() * outerR
        val baseX = cx + cos(a).toFloat() * innerR
        val baseY = cy + sin(a).toFloat() * innerR
        val hw = widthPx * 0.9f

        path.reset()
        path.moveTo(baseX + nx * hw, baseY + ny * hw)
        path.lineTo(tipX, tipY)
        path.lineTo(baseX - nx * hw, baseY - ny * hw)
        path.close()

        if (!light) {
            glowP.strokeWidth = widthPx * 2.1f
            glowP.color = ColorUtils.setAlphaComponent(color, 85)
            c.drawLine(baseX, baseY, tipX, tipY, glowP)
        }
        fillP.color = color
        c.drawPath(path, fillP)
        strokeP.strokeWidth = 1.2f * d
        strokeP.color = cNeedleCore
        c.drawLine(baseX, baseY, tipX, tipY, strokeP)
    }

    private fun drawNeedle(
        c: Canvas, cx: Float, cy: Float,
        outerR: Float, deg: Float, widthPx: Float, color: Int, hub: Boolean,
    ) {
        val a = Math.toRadians(deg.toDouble())
        strokeP.strokeCap = Paint.Cap.ROUND
        strokeP.strokeWidth = widthPx
        strokeP.color = color
        val inR = if (hub) outerR * 0.14f else outerR * 0.72f
        c.drawLine(
            cx + cos(a).toFloat() * inR,
            cy + sin(a).toFloat() * inR,
            cx + cos(a).toFloat() * outerR,
            cy + sin(a).toFloat() * outerR,
            strokeP,
        )
        if (hub) {
            fillP.color = cHubOuter
            c.drawCircle(cx, cy, 8f * d, fillP)
            fillP.color = color
            c.drawCircle(cx, cy, 3.6f * d, fillP)
        }
    }

    private fun drawArcShiftLights(
        c: Canvas, cx: Float, cy: Float, r: Float, count: Int,
        kw: Float, now: Long, redlinePulse: Boolean,
        startDeg: Float, endDeg: Float,
    ) {
        val litCount = if (telemetry.plugged) 0 else DriftGaugeMath.shiftLightCount(kw, powerScale.peakKw, count)
        val blinkOn = !redlinePulse || ((now / 120L) % 2L == 0L)
        val ledR = 4.5f * d
        for (i in 0 until count) {
            val f = if (count == 1) 0.5f else i.toFloat() / (count - 1)
            val a = Math.toRadians((startDeg + f * (endDeg - startDeg)).toDouble())
            val lx = cx + cos(a).toFloat() * r
            val ly = cy + sin(a).toFloat() * r
            val col = when {
                i >= count - 1 -> cDanger
                i >= count / 2 -> cHeat
                else -> cCold
            }
            val on = i < litCount && (if (redlinePulse) blinkOn else true)
            if (on && !light) {
                fillP.color = ColorUtils.setAlphaComponent(col, 95)
                c.drawCircle(lx, ly, ledR * 2.1f, fillP)
            }
            fillP.color = if (on) col else ColorUtils.setAlphaComponent(cOff, 180)
            c.drawCircle(lx, ly, ledR, fillP)
        }
    }

    private fun drawLinearShiftLights(
        c: Canvas, x: Float, y: Float, widthPx: Float, heightPx: Float, count: Int,
        kw: Float, now: Long, redlinePulse: Boolean,
    ) {
        val litCount = if (telemetry.plugged) 0 else DriftGaugeMath.shiftLightCount(kw, powerScale.peakKw, count)
        val blinkOn = !redlinePulse || ((now / 120L) % 2L == 0L)
        val gap = 5f * d
        val segW = (widthPx - gap * (count - 1)) / count
        for (i in 0 until count) {
            val col = when {
                i >= count - 2 -> cDanger
                i >= count / 2 -> cHeat
                else -> cCold
            }
            val on = i < litCount && (if (redlinePulse) blinkOn else true)
            val lx = x + i * (segW + gap)
            rect.set(lx, y, lx + segW, y + heightPx)
            if (on && !light) {
                fillP.color = ColorUtils.setAlphaComponent(col, 70)
                rect2.set(lx - 2f * d, y - 2f * d, lx + segW + 2f * d, y + heightPx + 2f * d)
                c.drawRoundRect(rect2, heightPx, heightPx, fillP)
            }
            fillP.color = if (on) col else ColorUtils.setAlphaComponent(cOff, 180)
            c.drawRoundRect(rect, heightPx / 2f, heightPx / 2f, fillP)
        }
    }

    private fun drawConsPill(c: Canvas, cx: Float, cy: Float, maxW: Float, h: Float, cons: Float?) {
        val miles = app.mg4dash.system.Units.miles(context)
        val num = DriftGaugeMath.formatConsNumber(cons, miles)
        val label = "$num ${consUnitShort(miles)}"
        val src = shortConsSourceLabel(telemetry.consSource)
        textP.typeface = medFont
        textP.textSize = 13.5f * sp
        val mainW = textP.measureText(label)
        textP.textSize = 10.5f * sp
        val srcW = textP.measureText(src)
        val pw = (mainW + srcW + 46f * d).coerceAtMost(maxW)
        rect.set(cx - pw / 2f, cy - h / 2f, cx + pw / 2f, cy + h / 2f)

        fillP.color = cCardWell
        c.drawRoundRect(rect, h / 2f, h / 2f, fillP)
        if (!soft) {
            strokeP.strokeWidth = 1.1f * d
            strokeP.color = ColorUtils.setAlphaComponent(cBorder, 200)
            c.drawRoundRect(rect, h / 2f, h / 2f, strokeP)
        }

        val ty = cy - (textP.descent() + textP.ascent()) / 2f
        // Accent dot
        fillP.color = if (!miles && (cons ?: 0f) < -0.1f) cRegen else cSelect
        c.drawCircle(rect.left + 12f * d, cy, 3f * d, fillP)

        textP.textAlign = Paint.Align.LEFT
        textP.textSize = 13.5f * sp
        textP.typeface = medFont
        textP.color = if (!miles && (cons ?: 0f) < -0.1f) cRegen else cText
        c.drawText(label, rect.left + 21f * d, ty + 1f * d, textP)

        textP.textAlign = Paint.Align.RIGHT
        textP.textSize = 10.5f * sp
        textP.color = cSub
        c.drawText(src, rect.right - 11f * d, ty + 1f * d, textP)

        consHitRect.set(rect.left - 8f * d, rect.top - 8f * d, rect.right + 8f * d, rect.bottom + 8f * d)
    }

    private fun drawSmallBadge(c: Canvas, x: Float, y: Float, text: String, color: Int, alignLeft: Boolean) {
        textP.typeface = boldFont
        textP.textSize = 10.5f * sp
        val tw = textP.measureText(text)
        val pw = tw + 16f * d
        val ph = 20f * d
        val left = if (alignLeft) x else x - pw / 2f
        rect.set(left, y - ph / 2f, left + pw, y + ph / 2f)
        fillP.color = ColorUtils.setAlphaComponent(color, if (light) 28 else 36)
        c.drawRoundRect(rect, ph / 2f, ph / 2f, fillP)
        textP.color = color
        textP.textAlign = Paint.Align.CENTER
        c.drawText(text, rect.centerX(), rect.centerY() - (textP.descent() + textP.ascent()) / 2f, textP)
    }

    private fun drawTelemetryCard(
        c: Canvas, l: Float, t: Float, r: Float, b: Float,
        isConsCard: Boolean,
        content: (Float, Float, Float, Float) -> Unit,
    ) {
        val rad = if (soft) 20f * d else 14f * d
        rect.set(l, t, r, b)
        fillP.color = cCardWell
        c.drawRoundRect(rect, rad, rad, fillP)
        if (!soft) {
            strokeP.strokeWidth = 1.2f * d
            strokeP.color = cBorder
            c.drawRoundRect(rect, rad, rad, strokeP)
        }
        if (isConsCard) consHitRect.set(l, t, r, b)
        content(l, t, r, b)
    }

    private fun drawConsCardContent(c: Canvas, l: Float, t: Float, r: Float, b: Float, cons: Float?) {
        val miles = app.mg4dash.system.Units.miles(context)
        val pad = 14f * d
        textP.textAlign = Paint.Align.LEFT
        textP.typeface = boldFont
        textP.textSize = 10.5f * sp
        textP.color = cTitle
        textP.letterSpacing = if (soft) 0f else 0.08f
        c.drawText(shortConsSourceLabel(telemetry.consSource).caps(context), l + pad, t + 20f * d, textP)
        textP.letterSpacing = 0f

        val num = DriftGaugeMath.formatConsNumber(cons, miles)
        textP.typeface = heroFont
        textP.textSize = ((b - t) * 0.44f).coerceIn(22f * sp, 36f * sp)
        textP.color = if (!miles && (cons ?: 0f) < -0.1f) cRegen else cText
        val valY = t + (b - t) * 0.64f
        c.drawText(num, l + pad, valY, textP)
        val nw = textP.measureText(num)

        textP.typeface = medFont
        textP.textSize = 12f * sp
        textP.color = cSub
        c.drawText(consUnitShort(miles), l + pad + nw + 6f * d, valY, textP)

        // Compact horizontal efficiency bar at bottom of card
        val barTop = b - 16f * d
        val barH = 6f * d
        val barW = (r - l) - pad * 2f
        rect2.set(l + pad, barTop, l + pad + barW, barTop + barH)
        fillP.color = cOff
        c.drawRoundRect(rect2, barH / 2f, barH / 2f, fillP)
        if (cons != null && cons.isFinite()) {
            val f = DriftGaugeMath.consToFraction(cons, miles)
            fillP.color = if (!miles && cons < 0f) cRegen else if (!miles && cons > 22f) cHeat else cSelect
            c.drawRoundRect(l + pad, barTop, l + pad + (barW * f).coerceAtLeast(barH), barTop + barH, barH / 2f, barH / 2f, fillP)
        }
    }

    private fun drawHvBarCardContent(c: Canvas, l: Float, t: Float, r: Float, b: Float, volts: Float?, amps: Float?) {
        val pad = 14f * d
        val col = hvColorFor(volts)

        textP.textAlign = Paint.Align.LEFT
        textP.typeface = boldFont
        textP.textSize = 10.5f * sp
        textP.color = cTitle
        textP.letterSpacing = if (soft) 0f else 0.08f
        c.drawText(sHvPack, l + pad, t + 20f * d, textP)
        textP.letterSpacing = 0f

        // Right-aligned live amps & MIN/SAG
        textP.textAlign = Paint.Align.RIGHT
        textP.typeface = medFont
        textP.textSize = 11.5f * sp
        textP.color = if ((amps ?: 0f) < -0.5f) cRegen else cSub
        c.drawText(DriftGaugeMath.formatAmps(amps), r - pad, t + 20f * d, textP)

        // Hero Voltage number
        val vStr = volts?.let { "${DriftGaugeMath.formatVolts(it, 1)} V" } ?: "— V"
        textP.textAlign = Paint.Align.LEFT
        textP.typeface = heroFont
        textP.textSize = ((b - t) * 0.42f).coerceIn(22f * sp, 34f * sp)
        textP.color = cText
        val valY = t + (b - t) * 0.63f
        c.drawText(vStr, l + pad, valY, textP)

        // MIN / SAG chip on right
        physics.sessionMinVolts?.let { minV ->
            val sag = physics.sagVolts.roundToInt()
            val badge = if (sag >= 3) "$sSag −${sag}V · $sMin ${minV.roundToInt()}V" else "$sMin ${minV.roundToInt()}V"
            textP.textAlign = Paint.Align.RIGHT
            textP.typeface = boldFont
            textP.textSize = 10.5f * sp
            textP.color = if (sag >= VoltageRange.SAG_WARN_V.toInt()) cHeat else cSub
            c.drawText(badge, r - pad, valY - 2f * d, textP)
        }

        // 16-segment HV voltage bar with MIN marker
        val segs = 16
        val barTop = b - 18f * d
        val barH = 8f * d
        val gap = 3f * d
        val totalW = (r - l) - pad * 2f
        val segW = (totalW - gap * (segs - 1)) / segs
        val litSegs = volts?.let { (voltageRange.fraction(it) * segs).roundToInt() } ?: 0
        val warnSegs = (voltageRange.fraction(voltageRange.warnV) * segs).roundToInt()
        for (i in 0 until segs) {
            val sx = l + pad + i * (segW + gap)
            val sColor = if (i < warnSegs) cDanger else col
            fillP.color = if (i < litSegs) sColor else cOff
            c.drawRoundRect(sx, barTop, sx + segW, barTop + barH, 2.5f * d, 2.5f * d, fillP)
        }
        physics.sessionMinVolts?.let { minV ->
            val mx = l + pad + voltageRange.fraction(minV) * totalW
            fillP.color = cDanger
            c.drawRect(mx - 1.5f * d, barTop - 3f * d, mx + 1.5f * d, barTop + barH + 3f * d, fillP)
        }
    }

    private fun shortConsSourceLabel(src: GaugeConsSource): String = when (src) {
        GaugeConsSource.INSTANT -> context.getString(R.string.sg_cons_instant).substringBefore(" (")
        GaugeConsSource.TRIP -> context.getString(R.string.sh_trip)
        GaugeConsSource.LAST_KM -> context.getString(R.string.cs_last_km)
        GaugeConsSource.CHARGE -> context.getString(R.string.en_since_charge)
    }

    companion object {
        private const val DEFI_ZERO_DEG = 180f
        private const val DEFI_REGEN_SWEEP = 40f
        private const val DEFI_DRAW_SWEEP = 210f
        private const val TACH_REGEN_SEGS = 7
        private const val TACH_DRAW_SEGS = 27
        private const val CONS_TOAST_MS = 1_800L
    }
}
