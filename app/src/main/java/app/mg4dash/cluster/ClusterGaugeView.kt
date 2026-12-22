/*
 * MG4Dash — the gauges of the 7" instrument cluster: a square, the gauge as large as it can be in it and nothing else,
 * on the instruments' own black (#0C0C0C), which also hides the car's tile underneath.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.mg4dash.cluster

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import app.mg4dash.R
import app.mg4dash.car.VehicleState
import app.mg4dash.energy.ChargeKind
import app.mg4dash.ui.DriftGaugeMath
import app.mg4dash.ui.DriftGaugeThemes
import app.mg4dash.ui.DriftPowerGaugeView
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

class ClusterGaugeView(context: Context) : FrameLayout(context) {

    /** Embedded high-fidelity [DriftPowerGaugeView] running in compact 260×260 cluster mode. */
    internal val driftView = DriftPowerGaugeView(context).apply {
        clusterMode = true
        clusterBgColor = CLUSTER_BG
        visibility = View.VISIBLE
    }

    private var lastDriftMode: Int? = null

    /** Active gauge kind being drawn. */
    var gaugeKind: ClusterGaugeKind = ClusterGaugeKind.DRIFT_POWER
        private set

    init {
        setWillNotDraw(false)
        addView(driftView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    /** Latest snapshot. */
    private var snapshot: ClusterSnapshot = ClusterSnapshot()

    /** Animated values for butter-smooth needle/arc motion between ticks. */
    private var shownPowerKw: Float? = null
    private var shownArcFrac: Float = 0f
    private var peakHoldFrac: Float = 0f
    private var peakHoldUntilMs: Long = 0L
    private var anim: ValueAnimator? = null

    private val locale: Locale get() = resources.configuration.locales[0]

    // ── Palette (high-contrast dark cluster theme) ──
    private val bgColor = CLUSTER_BG
    private val trackColor = Color.rgb(0x23, 0x28, 0x33)
    private val textPrimary = Color.WHITE
    private val textMuted = Color.rgb(0x9A, 0xA5, 0xB8)
    private val textDim = Color.rgb(0x63, 0x6E, 0x82)
    private var powerColor = Color.rgb(0xFF, 0x8A, 0x2B)      // vibrant amber-orange
    private var powerHighColor = Color.rgb(0xFF, 0x4B, 0x3A)  // sport red-coral
    private var regenColor = Color.rgb(0x29, 0xC7, 0xFF)      // crisp electric cyan
    private val chargeColor = Color.rgb(0x2E, 0xDF, 0x86)     // emerald green
    private val warnColor = Color.rgb(0xFF, 0xC0, 0x4D)
    private val dangerColor = Color.rgb(0xFF, 0x4D, 0x5A)

    // ── Pre-allocated Paints, Paths & Rects (zero allocation in onDraw) ──
    private val arcRect = RectF()
    private val pillRect = RectF()
    private val barRect = RectF()
    private val carRect = RectF()
    private val wheelRect = RectF()
    private val needlePath = Path()

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = trackColor
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.6f
        color = textDim
    }
    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.6f
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val bigText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = textPrimary
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        fontFeatureSettings = "tnum"
    }
    private val labelText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = textMuted
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val smallText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = textMuted
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        fontFeatureSettings = "tnum"
    }
    private val valueText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = textPrimary
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        fontFeatureSettings = "tnum"
    }

    /** Push a new gauge kind + telemetry snapshot and smoothly animate arc/needle changes. */
    fun bind(kind: ClusterGaugeKind, snap: ClusterSnapshot, animateMs: Long = 360L) {
        val kindChanged = kind != gaugeKind
        gaugeKind = kind
        snapshot = snap
        // One look for all the gauges, the simple ones included
        snap.driftTheme?.let { powerColor = it.cruise; powerHighColor = it.redline; regenColor = it.regen }

        if (kind == ClusterGaugeKind.DRIFT_POWER) {
            anim?.cancel()
            if (driftView.visibility != View.VISIBLE) driftView.visibility = View.VISIBLE
            bindDriftView(snap, animateMs)
            invalidate()
            return
        }

        if (driftView.visibility != View.GONE) driftView.visibility = View.GONE

        val targetFrac = targetFraction(kind, snap)
        val targetKw = snap.powerKw
        val nowMs = android.os.SystemClock.uptimeMillis()
        if (targetFrac > peakHoldFrac || nowMs > peakHoldUntilMs) {
            peakHoldFrac = maxOf(0f, targetFrac)
            peakHoldUntilMs = nowMs + 2_200L
        }

        val startFrac = if (kindChanged) targetFrac else shownArcFrac
        val startKw = if (kindChanged) targetKw else shownPowerKw

        anim?.cancel()
        if (animateMs <= 0L || kindChanged || !isAttachedToWindow) {
            shownArcFrac = targetFrac
            shownPowerKw = targetKw
            invalidate()
            return
        }

        anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = animateMs
            interpolator = DecelerateInterpolator()
            addUpdateListener { va ->
                val t = va.animatedValue as Float
                shownArcFrac = startFrac + (targetFrac - startFrac) * t
                shownPowerKw = when {
                    targetKw == null -> null
                    startKw == null -> targetKw
                    else -> startKw + (targetKw - startKw) * t
                }
                invalidate()
            }
            start()
        }
    }

    private fun bindDriftView(s: ClusterSnapshot, animateMs: Long) {
        val theme = s.driftTheme ?: DriftGaugeThemes.modeFor(s.driveMode ?: DriftGaugeThemes.MODE_NORMAL).toResolved()
        val baseScale = DriftGaugeMath.PowerScale.forModel(s.batteryModel, s.xpower, s.maxKw.toFloat())
        driftView.powerScale = baseScale.copy(maxDrawKw = s.maxKw.toFloat().coerceAtLeast(100f))
        driftView.voltageRange = DriftGaugeMath.VoltageRange.forModel(s.batteryModel)
        driftView.showHvGauge = s.showHvPack
        driftView.powerUnit = s.powerUnit
        driftView.shiftLights = s.shiftLights
        driftView.openingSweep = s.openingSweep

        val telemetry = DriftGaugeMath.DriftGaugeTelemetry(
            kw = s.powerKw,
            volts = s.packVolts,
            amps = s.packAmps,
            consPer100 = s.consPer100 ?: s.tripAvgPer100,
            tripAvgPer100 = s.tripAvgPer100,
            consSource = s.consSource,
            plugged = s.charging || s.chargeDone,
            charging = s.charging,
            speedKmh = s.speedKmh,
        )

        val prevMode = lastDriftMode
        if (s.driveMode != null) lastDriftMode = s.driveMode
        val modeChanged = prevMode != null && s.driveMode != null && prevMode != s.driveMode

        if (animateMs <= 0L) {
            driftView.setThemeForTest(theme, fxTimeMs = 1_200L)
            driftView.setSnapshotForTest(
                t = telemetry,
                holdDrawKw = (s.powerKw ?: 0f).coerceAtLeast(0f),
                peakDrawKw = maxOf(s.powerKw ?: 0f, 0f),
            )
        } else {
            driftView.staticForTest = false
            driftView.setTheme(theme, animate = true)
            if (modeChanged) driftView.triggerModeSweepIfEnabled()
            driftView.updateTelemetry(telemetry)
        }
    }

    override fun onDetachedFromWindow() {
        anim?.cancel()
        anim = null
        super.onDetachedFromWindow()
    }

    private fun targetFraction(kind: ClusterGaugeKind, s: ClusterSnapshot): Float = when (kind) {
        ClusterGaugeKind.DRIFT_POWER, ClusterGaugeKind.DRIFT_LITE, ClusterGaugeKind.POWER ->
            s.powerKw?.let { ClusterPolicy.powerArcFraction(it, s.maxKw.toFloat()) } ?: 0f
        ClusterGaugeKind.CONSUMPTION -> {
            val kw = s.powerKw
            when {
                kw == null -> 0f
                kw < 0f -> ClusterPolicy.powerArcFraction(kw, s.maxKw.toFloat()) // negative -1..0
                else -> ClusterPolicy.instantWhPerUnit(kw, s.speedKmh, s.miles)
                    ?.let { ClusterPolicy.consumptionFraction(it) }
                    ?: ClusterPolicy.idlePowerFraction(kw)
            }
        }
        ClusterGaugeKind.BATTERY -> ((s.socPercent ?: 0f) / 100f).coerceIn(0f, 1f)
        ClusterGaugeKind.CHARGING -> {
            val inKw = s.powerKw?.let { abs(it) } ?: 0f
            val cap = if (s.chargeKind == ChargeKind.DC) 140f else 11f
            (inKw / cap).coerceIn(0f, 1f)
        }
        ClusterGaugeKind.TYRES -> 0f
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        // Always paint solid #0C0C0C so nothing from SAIC's stock navigation screen bleeds through.
        canvas.drawColor(bgColor)
        if (gaugeKind == ClusterGaugeKind.DRIFT_POWER) return
        val minDim = minOf(width, height)
        if (minDim <= 0) return

        canvas.save()
        canvas.translate((width - minDim) / 2f, (height - minDim) / 2f)
        val side = minDim / ClusterPolicy.SIDE_PX.toFloat()
        canvas.scale(side, side)
        when (gaugeKind) {
            ClusterGaugeKind.DRIFT_POWER -> Unit
            ClusterGaugeKind.DRIFT_LITE -> drawDriftLiteGauge(canvas)
            ClusterGaugeKind.POWER -> filling(canvas, 39f, 41f, 221f, 201f) { drawPowerGauge(canvas) }
            ClusterGaugeKind.CONSUMPTION -> filling(canvas, 39f, 43f, 221f, 190f) { drawConsumptionGauge(canvas) }
            ClusterGaugeKind.BATTERY -> filling(canvas, 68f, 42f, 192f, 149f) { drawBatteryGauge(canvas) }
            ClusterGaugeKind.TYRES -> drawTyresGauge(canvas)
            ClusterGaugeKind.CHARGING -> filling(canvas, 49f, 45f, 211f, 184f) { drawChargingGauge(canvas) }
        }
        canvas.restore()
    }

    /** What [draw] puts between these edges, made as large as the square allows. */
    private inline fun filling(c: Canvas, l: Float, t: Float, r: Float, b: Float, draw: () -> Unit) {
        val room = ClusterPolicy.SIDE_PX - 8f
        val k = minOf(room / (r - l), room / (b - t))
        c.save()
        c.translate(ClusterPolicy.SIDE_PX / 2f, ClusterPolicy.SIDE_PX / 2f); c.scale(k, k); c.translate(-(l + r) / 2f, -(t + b) / 2f)
        draw()
        c.restore()
    }

    // ── 0b. Lightweight Vector Drift Power Gauge (5 Drive Modes, zero shaders/particles) ──
    private fun drawDriftLiteGauge(c: Canvas) {
        val s = snapshot
        val theme = s.driftTheme ?: DriftGaugeThemes.modeFor(s.driveMode ?: DriftGaugeThemes.MODE_NORMAL).toResolved()
        when (theme.layout) {
            DriftGaugeThemes.ModeLayout.NORMAL_ARC -> filling(c, 39f, 40f, 221f, 184f) { drawDriftLiteNormalArc(c, s, theme) }
            DriftGaugeThemes.ModeLayout.ECO_BALANCE -> filling(c, 55f, 38f, 205f, 156f) { drawDriftLiteEcoBalance(c, s, theme) }
            DriftGaugeThemes.ModeLayout.SPORT_IMPACT -> filling(c, 36f, 40f, 224f, 186f) { drawDriftLiteSportImpact(c, s, theme) }
            DriftGaugeThemes.ModeLayout.CUSTOM_DRIFT -> filling(c, 38f, 40f, 222f, 184f) { drawDriftLiteCustomCockpit(c, s, theme) }
            // The one with a hand stands for the classic dials too
            else -> filling(c, 44f, 44f, 216f, 184f) { drawDriftLiteSnowDial(c, s, theme) }
        }
    }

    private fun driftColorFor(frac: Float, theme: DriftGaugeThemes.ResolvedTheme): Int = when {
        frac < -0.01f -> theme.regen
        frac > 0.78f -> theme.redline
        frac > 0.45f -> theme.boost
        else -> theme.cruise
    }

    private fun drawDriftLiteNormalArc(c: Canvas, s: ClusterSnapshot, theme: DriftGaugeThemes.ResolvedTheme) {
        val cx = 130f
        val cy = 132f
        val r = 84f
        val startAngle = 150f
        val totalSweep = 240f
        val zeroAngle = startAngle + totalSweep * 0.28f

        arcRect.set(cx - r, cy - r, cx + r, cy + r)
        trackPaint.color = withAlpha(theme.trackOff, 220)
        trackPaint.strokeWidth = 12f
        c.drawArc(arcRect, startAngle, totalSweep, false, trackPaint)
        drawRadialTick(c, cx, cy, r - 8f, r + 8f, zeroAngle, Color.WHITE, 2.2f)

        val frac = shownArcFrac.coerceIn(-1f, 1f)
        val col = driftColorFor(frac, theme)
        if (abs(frac) > 0.005f) {
            val sweep = if (frac < 0f) frac * (totalSweep * 0.28f) else frac * (totalSweep * 0.72f)
            fillPaint.strokeWidth = 12f
            fillPaint.color = col
            c.drawArc(arcRect, zeroAngle, sweep, false, fillPaint)
        }

        drawCentralPowerHero(c, s, cx, cy, if (abs(frac) > 0.02f) col else theme.textHero)
    }

    private fun drawDriftLiteEcoBalance(c: Canvas, s: ClusterSnapshot, theme: DriftGaugeThemes.ResolvedTheme) {
        val cx = 130f
        val cy = 114f
        val r = 68f
        val startAngle = 150f
        val totalSweep = 240f
        val zeroAngle = startAngle + totalSweep * 0.30f

        arcRect.set(cx - r, cy - r, cx + r, cy + r)
        trackPaint.color = withAlpha(theme.trackOff, 230)
        trackPaint.strokeWidth = 11f
        c.drawArc(arcRect, startAngle, totalSweep, false, trackPaint)
        drawRadialTick(c, cx, cy, r - 7f, r + 7f, zeroAngle, Color.WHITE, 2f)

        val frac = shownArcFrac.coerceIn(-1f, 1f)
        val col = driftColorFor(frac, theme)
        if (abs(frac) > 0.005f) {
            val sweep = if (frac < 0f) frac * (totalSweep * 0.30f) else frac * (totalSweep * 0.70f)
            fillPaint.strokeWidth = 11f
            fillPaint.color = col
            c.drawArc(arcRect, zeroAngle, sweep, false, fillPaint)
        }

        drawCentralPowerHero(c, s, cx, cy - 2f, if (frac < -0.02f) theme.regen else theme.textHero, heroSize = 38f)
    }

    private fun drawDriftLiteSportImpact(c: Canvas, s: ClusterSnapshot, theme: DriftGaugeThemes.ResolvedTheme) {
        val cx = 130f
        val cy = 134f
        val rIn = 74f
        val rOut = 92f
        val startAngle = 148f
        val totalSweep = 244f
        val segCount = 28
        val zeroIdx = 7
        val frac = shownArcFrac.coerceIn(-1f, 1f)
        val activeIdx = if (frac < 0f) {
            zeroIdx - ((-frac) * zeroIdx).roundToInt()
        } else {
            zeroIdx + (frac * (segCount - 1 - zeroIdx)).roundToInt()
        }
        val peakIdx = (zeroIdx + (peakHoldFrac.coerceIn(0f, 1f) * (segCount - 1 - zeroIdx)).roundToInt())
            .coerceIn(zeroIdx, segCount - 1)

        for (i in 0 until segCount) {
            val angle = startAngle + (totalSweep * i / (segCount - 1).toFloat())
            val lit = if (frac < 0f) i in activeIdx until zeroIdx else if (frac > 0.01f) i in zeroIdx..activeIdx else i == zeroIdx
            val isPeak = i == peakIdx && peakHoldFrac > 0.08f
            val segCol = when {
                i < zeroIdx -> theme.regen
                i >= segCount - 6 -> theme.redline
                i >= zeroIdx + 10 -> theme.boost
                else -> theme.accent
            }
            val rad = angle * PI / 180.0
            val cosA = cos(rad).toFloat()
            val sinA = sin(rad).toFloat()
            if (lit) {
                tickPaint.color = segCol
                tickPaint.strokeWidth = 4.2f
                c.drawLine(cx + rIn * cosA, cy + rIn * sinA, cx + rOut * cosA, cy + rOut * sinA, tickPaint)
            } else if (isPeak) {
                tickPaint.color = Color.WHITE
                tickPaint.strokeWidth = 3.2f
                c.drawLine(cx + (rIn - 2f) * cosA, cy + (rIn - 2f) * sinA, cx + (rOut + 2f) * cosA, cy + (rOut + 2f) * sinA, tickPaint)
            } else {
                tickPaint.color = withAlpha(theme.trackOff, 210)
                tickPaint.strokeWidth = 3.4f
                c.drawLine(cx + rIn * cosA, cy + rIn * sinA, cx + rOut * cosA, cy + rOut * sinA, tickPaint)
            }
        }

        val col = driftColorFor(frac, theme)
        drawCentralPowerHero(c, s, cx, cy, if (frac > 0.72f || frac < -0.02f) col else Color.WHITE, heroSize = 48f)
    }

    private fun drawDriftLiteSnowDial(c: Canvas, s: ClusterSnapshot, theme: DriftGaugeThemes.ResolvedTheme) {
        val cx = 130f
        val cy = 130f
        val r = 84f
        val startAngle = 145f
        val totalSweep = 250f
        val zeroAngle = startAngle + totalSweep * 0.28f

        arcRect.set(cx - r, cy - r, cx + r, cy + r)
        trackPaint.color = withAlpha(theme.accent, 65)
        trackPaint.strokeWidth = 3f
        c.drawArc(arcRect, startAngle, totalSweep, false, trackPaint)

        for (i in 0..20) {
            val a = startAngle + totalSweep * (i / 20f)
            val major = i % 5 == 0
            drawRadialTick(
                c, cx, cy,
                if (major) r - 12f else r - 6f, r,
                a,
                if (major) theme.tickMajor else theme.tickMinor,
                if (major) 2.2f else 1.2f,
            )
        }
        drawRadialTick(c, cx, cy, r - 14f, r + 2f, zeroAngle, Color.WHITE, 2.4f)

        val frac = shownArcFrac.coerceIn(-1f, 1f)
        val needleAngle = if (frac < 0f) {
            zeroAngle + frac * (totalSweep * 0.28f)
        } else {
            zeroAngle + frac * (totalSweep * 0.72f)
        }
        val col = driftColorFor(frac, theme)

        if (abs(frac) > 0.005f) {
            fillPaint.strokeWidth = 7f
            fillPaint.color = withAlpha(col, 190)
            c.drawArc(arcRect, zeroAngle, needleAngle - zeroAngle, false, fillPaint)
        }

        val rad = needleAngle * PI / 180.0
        val tipX = cx + (r - 10f) * cos(rad).toFloat()
        val tipY = cy + (r - 10f) * sin(rad).toFloat()
        val tailX = cx - 14f * cos(rad).toFloat()
        val tailY = cy - 14f * sin(rad).toFloat()
        tickPaint.color = theme.needleCore
        tickPaint.strokeWidth = 2.6f
        c.drawLine(tailX, tailY, tipX, tipY, tickPaint)
        dotPaint.color = theme.accent
        c.drawCircle(cx, cy, 6.5f, dotPaint)
        dotPaint.color = bgColor
        c.drawCircle(cx, cy, 3f, dotPaint)

        val kw = shownPowerKw
        val unitLabel = if (s.useHp) context.getString(R.string.cluster_unit_hp) else "kW"
        val displayVal = kw?.let { ClusterPolicy.displayPower(it, s.useHp) }
        bigText.textSize = 26f
        bigText.color = if (frac < -0.02f) theme.regen else Color.WHITE
        val sign = if (kw != null && kw < -0.05f) "\u2212" else ""
        val numStr = displayVal?.let { sign + ClusterPolicy.formatPower(it, locale) } ?: "—"
        c.drawText("$numStr $unitLabel", cx, cy + 44f, bigText)

    }

    private fun drawDriftLiteCustomCockpit(c: Canvas, s: ClusterSnapshot, theme: DriftGaugeThemes.ResolvedTheme) {
        val cx = 130f
        val cy = 132f
        val r = 84f
        val startAngle = 152f
        val totalSweep = 236f
        val zeroAngle = startAngle + totalSweep * 0.28f

        arcRect.set(cx - r, cy - r, cx + r, cy + r)
        trackPaint.color = withAlpha(theme.trackOff, 225)
        trackPaint.strokeWidth = 14f
        c.drawArc(arcRect, startAngle, totalSweep, false, trackPaint)

        val innerR = r - 12f
        arcRect.set(cx - innerR, cy - innerR, cx + innerR, cy + innerR)
        trackPaint.color = withAlpha(theme.accent, 55)
        trackPaint.strokeWidth = 2f
        c.drawArc(arcRect, startAngle, totalSweep, false, trackPaint)

        arcRect.set(cx - r, cy - r, cx + r, cy + r)
        drawRadialTick(c, cx, cy, r - 10f, r + 9f, zeroAngle, Color.WHITE, 2.4f)

        val frac = shownArcFrac.coerceIn(-1f, 1f)
        val col = driftColorFor(frac, theme)
        if (abs(frac) > 0.005f) {
            val sweep = if (frac < 0f) frac * (totalSweep * 0.28f) else frac * (totalSweep * 0.72f)

            fillPaint.strokeWidth = 14f
            fillPaint.color = col
            c.drawArc(arcRect, zeroAngle, sweep, false, fillPaint)
        }

        if (peakHoldFrac > 0.06f) {
            val peakAngle = zeroAngle + peakHoldFrac.coerceIn(0f, 1f) * (totalSweep * 0.72f)
            drawRadialTick(c, cx, cy, r - 9f, r + 9f, peakAngle, theme.needleCore, 2.8f)
        }

        drawCentralPowerHero(c, s, cx, cy, if (abs(frac) > 0.02f) col else theme.textHero, heroSize = 46f)
    }

    private fun drawCentralPowerHero(
        c: Canvas,
        s: ClusterSnapshot,
        cx: Float,
        cy: Float,
        numColor: Int,
        heroSize: Float = 46f,
    ) {
        val kw = shownPowerKw
        val unitLabel = if (s.useHp) context.getString(R.string.cluster_unit_hp) else "kW"
        val displayVal = kw?.let { ClusterPolicy.displayPower(it, s.useHp) }
        bigText.textSize = heroSize
        bigText.color = if (kw == null) textDim else numColor
        val sign = if (kw != null && kw < -0.05f) "\u2212" else ""
        val numStr = displayVal?.let { sign + ClusterPolicy.formatPower(it, locale) } ?: "—"
        c.drawText(numStr, cx, cy + 12f, bigText)

        labelText.textSize = 14f
        labelText.color = textMuted
        c.drawText(unitLabel, cx, cy + 32f, labelText)
    }

    // ── 1. Classic Power & Regen Arc Gauge ──
    private fun drawPowerGauge(c: Canvas) {
        val s = snapshot

        val cx = 130f
        val cy = 134f
        val r = 84f
        val startAngle = 150f
        val totalSweep = 240f
        val zeroAngle = startAngle + totalSweep * 0.30f

        arcRect.set(cx - r, cy - r, cx + r, cy + r)
        trackPaint.color = trackColor
        trackPaint.strokeWidth = 14f
        c.drawArc(arcRect, startAngle, totalSweep, false, trackPaint)

        drawRadialTick(c, cx, cy, r - 9f, r + 9f, zeroAngle, Color.WHITE, 2.4f)

        for (pct in listOf(0.25f, 0.5f, 0.75f, 1.0f)) {
            drawRadialTick(c, cx, cy, r - 5f, r + 5f, zeroAngle + (totalSweep * 0.70f) * pct, textDim, 1.4f)
        }

        val frac = shownArcFrac.coerceIn(-1f, 1f)
        if (abs(frac) > 0.005f) {
            val isRegen = frac < 0f
            val sweep = if (isRegen) frac * (totalSweep * 0.30f) else frac * (totalSweep * 0.70f)
            val color = when {
                isRegen -> regenColor
                frac > 0.72f -> powerHighColor
                else -> powerColor
            }

            fillPaint.strokeWidth = 14f
            fillPaint.color = color
            c.drawArc(arcRect, zeroAngle, sweep, false, fillPaint)
        }

        smallText.textSize = 11f
        smallText.color = regenColor
        c.drawText("−${ClusterPolicy.REGEN_MAX_KW.toInt()}", 57f, 199f, smallText)
        smallText.color = textMuted
        val maxDisp = ClusterPolicy.displayPower(s.maxKw.toFloat(), s.useHp).roundToInt()
        c.drawText("$maxDisp", 203f, 199f, smallText)

        val kw = shownPowerKw
        val unitLabel = if (s.useHp) context.getString(R.string.cluster_unit_hp) else "kW"
        val displayVal = kw?.let { ClusterPolicy.displayPower(it, s.useHp) }
        bigText.textSize = 46f
        bigText.color = when {
            kw == null -> textDim
            kw < -0.5f -> regenColor
            frac > 0.72f -> powerHighColor
            else -> textPrimary
        }
        val sign = if (kw != null && kw < -0.05f) "\u2212" else ""
        val numStr = displayVal?.let { sign + ClusterPolicy.formatPower(it, locale) } ?: "—"
        c.drawText(numStr, cx, cy + 12f, bigText)

        labelText.textSize = 14f
        labelText.color = textMuted
        c.drawText(unitLabel, cx, cy + 32f, labelText)

    }

    // ── 2. Instant Consumption Ring Gauge ──
    private fun drawConsumptionGauge(c: Canvas) {
        val s = snapshot

        val cx = 130f
        val cy = 134f
        val r = 84f
        val startAngle = 145f
        val totalSweep = 250f

        arcRect.set(cx - r, cy - r, cx + r, cy + r)
        trackPaint.color = trackColor
        trackPaint.strokeWidth = 14f
        c.drawArc(arcRect, startAngle, totalSweep, false, trackPaint)

        val kw = shownPowerKw
        val isRegen = kw != null && kw < -0.1f
        val whUnit = ClusterPolicy.instantWhPerUnit(kw, s.speedKmh, s.miles)
        val frac = abs(shownArcFrac).coerceIn(0f, 1f)
        val arcColor = when {
            isRegen -> regenColor
            whUnit == null -> powerColor
            whUnit > 320f -> powerHighColor
            else -> powerColor
        }

        if (frac > 0.005f) {

            fillPaint.strokeWidth = 14f
            fillPaint.color = arcColor
            c.drawArc(arcRect, startAngle, totalSweep * frac, false, fillPaint)
        }

        val distShort = if (s.miles) "mi" else "km"
        val (mainText, unitText, subColor) = when {
            kw == null -> Triple("—", if (s.consUnit == ClusterConsUnit.WH_PER_DIST) "Wh/$distShort" else "kWh/100$distShort", textDim)
            isRegen -> Triple("\u2212" + ClusterPolicy.formatPower(kw, locale), "kW ${context.getString(R.string.cluster_lbl_regen)}", regenColor)
            whUnit != null -> Triple(
                ClusterPolicy.formatConsumption(whUnit, s.consUnit, locale),
                if (s.consUnit == ClusterConsUnit.WH_PER_DIST) "Wh/$distShort" else "kWh/100$distShort",
                textPrimary,
            )
            else -> Triple(ClusterPolicy.formatPower(kw, locale), "kW", textPrimary)
        }

        bigText.textSize = if (mainText.length >= 4) 40f else 46f
        bigText.color = subColor
        c.drawText(mainText, cx, cy + 10f, bigText)

        labelText.textSize = 13f
        labelText.color = textMuted
        c.drawText(unitText, cx, cy + 30f, labelText)
    }

    // ── 3. Battery: charge and range ──
    private fun drawBatteryGauge(c: Canvas) {
        val s = snapshot
        val soc = s.socPercent
        val socColor = when {
            soc == null -> textDim
            soc < 15f -> dangerColor
            soc < 35f -> warnColor
            else -> chargeColor
        }
        val distShort = if (s.miles) "mi" else "km"

        val cx = 130f
        val cy = 104f
        val r = 56f
        arcRect.set(cx - r, cy - r, cx + r, cy + r)
        trackPaint.color = trackColor
        trackPaint.strokeWidth = 11f
        c.drawArc(arcRect, 140f, 260f, false, trackPaint)

        val frac = ((soc ?: 0f) / 100f).coerceIn(0f, 1f)
        if (frac > 0.005f) {
            fillPaint.strokeWidth = 11f
            fillPaint.color = socColor
            c.drawArc(arcRect, 140f, 260f * frac, false, fillPaint)
        }

        bigText.textSize = 31f
        bigText.color = textPrimary
        val socStr = when {
            soc == null -> "—"
            s.socExact -> String.format(locale, "%.1f%%", soc)
            else -> "${soc.roundToInt()}%"
        }
        c.drawText(socStr, cx, cy + 7f, bigText)

        smallText.textSize = 12f
        smallText.color = textMuted
        val rangeStr = s.rangeKm?.let { "${distValue(it.toFloat(), s.miles).roundToInt()} $distShort" } ?: "—"
        c.drawText(rangeStr, cx, cy + 25f, smallText)
    }

    // ── 4. Tyre Pressures (TPMS) Gauge ──
    private fun drawTyresGauge(c: Canvas) {
        val s = snapshot

        val cx = 130f
        val cy = 118f
        carRect.set(cx - 34f, cy - 78f, cx + 34f, cy + 78f)
        pillPaint.color = Color.rgb(0x1B, 0x21, 0x2C)
        c.drawRoundRect(carRect, 24f, 24f, pillPaint)
        strokePaint.color = Color.rgb(0x46, 0x52, 0x66)
        strokePaint.strokeWidth = 2f
        c.drawRoundRect(carRect, 24f, 24f, strokePaint)

        pillPaint.color = Color.rgb(0x2D, 0x3A, 0x4E)
        carRect.set(cx - 26f, cy - 46f, cx + 26f, cy - 18f)
        c.drawRoundRect(carRect, 8f, 8f, pillPaint)
        carRect.set(cx - 23f, cy + 30f, cx + 23f, cy + 50f)
        c.drawRoundRect(carRect, 8f, 8f, pillPaint)

        val wheelCoords = listOf(
            Triple(cx - 40f, cy - 50f, true),
            Triple(cx + 40f, cy - 50f, false),
            Triple(cx - 40f, cy + 50f, true),
            Triple(cx + 40f, cy + 50f, false),
        )

        for (i in 0..3) {
            val tyre = s.tyres.getOrNull(i)
            val (wx, wy, isLeft) = wheelCoords[i]
            val col = when (tyre?.status) {
                ClusterTyreAlert.LOW, ClusterTyreAlert.SENSOR -> dangerColor
                ClusterTyreAlert.WATCH -> warnColor
                else -> textPrimary
            }
            val wheelCol = if (tyre?.status == ClusterTyreAlert.NORMAL || tyre == null) Color.rgb(0x55, 0x62, 0x76) else col
            pillPaint.color = wheelCol
            wheelRect.set(wx - 6f, wy - 17f, wx + 6f, wy + 17f)
            c.drawRoundRect(wheelRect, 3f, 3f, pillPaint)

            val tx = if (isLeft) 42f else 218f
            valueText.textSize = 29f
            valueText.color = col
            c.drawText(tyre?.pressureText ?: "—", tx, wy + 4f, valueText)

            smallText.textSize = 17f
            smallText.color = textMuted
            c.drawText(tyre?.tempC?.let { "$it°C" } ?: "", tx, wy + 26f, smallText)
        }

        smallText.textSize = 18f
        smallText.color = textMuted
        val unitWord = when (app.mg4dash.system.Prefs(context).pressureUnit.let { if (it == 0) (if (s.miles) 2 else 1) else it }) {
            2 -> "psi"
            3 -> "kPa"
            else -> "bar"
        }
        c.drawText(unitWord, cx, 226f, smallText)
    }

    // ── 5. Charging Monitor Gauge ──
    private fun drawChargingGauge(c: Canvas) {
        val s = snapshot
        val cx = 130f
        val cy = 126f
        val r = 74f
        arcRect.set(cx - r, cy - r, cx + r, cy + r)
        trackPaint.color = trackColor
        trackPaint.strokeWidth = 13f
        c.drawArc(arcRect, 145f, 250f, false, trackPaint)

        val socFrac = ((s.socPercent ?: 0f) / 100f).coerceIn(0f, 1f)
        if (socFrac > 0.005f) {

            fillPaint.strokeWidth = 13f
            fillPaint.color = chargeColor
            c.drawArc(arcRect, 145f, 250f * socFrac, false, fillPaint)
        }

        bigText.textSize = 38f
        bigText.color = textPrimary
        val socStr = when {
            s.socPercent == null -> "—"
            s.socExact -> String.format(locale, "%.1f%%", s.socPercent)
            else -> "${s.socPercent.roundToInt()}%"
        }
        c.drawText(socStr, cx, cy + 8f, bigText)

        val kwIn = s.powerKw?.let { abs(it) }
        labelText.textSize = 15f
        labelText.color = chargeColor
        val kwLabel = when {
            s.chargeDone -> context.getString(R.string.cluster_charge_done)
            kwIn != null -> "+${ClusterPolicy.formatPower(kwIn, locale)} kW"
            else -> "—"
        }
        c.drawText(kwLabel, cx, cy + 30f, labelText)

        s.chargeRemainMin?.takeIf { !s.chargeDone }?.let {
            smallText.textSize = 13f
            smallText.color = textPrimary
            c.drawText(formatRemaining(it), cx, cy + 50f, smallText)
        }
    }

    // ── Shared chrome helpers ──
    private fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))

    private fun drawRadialTick(c: Canvas, cx: Float, cy: Float, rIn: Float, rOut: Float, angleDeg: Float, color: Int, width: Float) {
        val rad = angleDeg * PI / 180.0
        val cosA = cos(rad).toFloat()
        val sinA = sin(rad).toFloat()
        tickPaint.color = color
        tickPaint.strokeWidth = width
        c.drawLine(cx + rIn * cosA, cy + rIn * sinA, cx + rOut * cosA, cy + rOut * sinA, tickPaint)
    }

    private fun formatRemaining(minutes: Int): String {
        val h = minutes / 60
        val m = minutes % 60
        return if (h > 0) context.getString(R.string.cluster_dur_hm, h, m)
        else context.getString(R.string.cluster_dur_m, m)
    }

    private fun distValue(km: Float, miles: Boolean): Float = if (miles) km / ClusterPolicy.KM_PER_MI else km

    companion object {
        /** Exact dark backlit background of the MG4 7" instrument cluster panel. */
        val CLUSTER_BG: Int = Color.rgb(0x0C, 0x0C, 0x0C)
    }
}
