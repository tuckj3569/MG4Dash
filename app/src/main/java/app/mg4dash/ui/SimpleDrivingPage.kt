package app.mg4dash.ui

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import app.mg4dash.BuildConfig
import app.mg4dash.R
import app.mg4dash.car.CarBridge
import app.mg4dash.car.CarProps
import app.mg4dash.car.DriveSettings
import app.mg4dash.car.OnePedalConfig
import app.mg4dash.car.VehicleState
import app.mg4dash.energy.EnergyMonitor
import app.mg4dash.energy.InstantCons
import app.mg4dash.system.Prefs
import app.mg4dash.ui.DriftGaugeMath.DriftGaugeTelemetry
import app.mg4dash.ui.DriftGaugeMath.GaugeConsSource
import app.mg4dash.ui.DriftGaugeMath.GaugeStyle
import app.mg4dash.ui.DriftGaugeMath.PowerScale
import app.mg4dash.ui.DriftGaugeMath.PowerUnit
import app.mg4dash.ui.DriftGaugeMath.VoltageRange
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.sin

/**
 * Simple Home's driver-side Driving tab: live motorsport-EV [DriftPowerGaugeView] (with optional
 * live HV pack voltage gauge) occupying the upper ~74%, paired with full Drive Mode and Regen
 * (KERS) chip rows pinned underneath.
 */
class SimpleDrivingPage(private val a: Activity) : LinearLayout(a) {
    private val prefs = Prefs(a)
    private val d = resources.displayMetrics.density
    private fun dp(v: Int) = (v * d).toInt()
    private fun color(res: Int) = Themes.color(a, res)

    internal val gauge = DriftPowerGaugeView(a)
    var onCustomAdjust: (() -> Unit)? = null
    private val instantCons = InstantCons()
    private var scope: CoroutineScope? = null
    private var xpowerHits = 0
    private var lastTripSeq = -1
    private var demoTick = 0

    internal val modeChips = mutableListOf<TextView>()
    internal val regenChips = mutableListOf<TextView>()
    private val modeRow = LinearLayout(a).apply { orientation = HORIZONTAL; isBaselineAligned = false }
    private val regenRow = LinearLayout(a).apply { orientation = HORIZONTAL; isBaselineAligned = false }
    private var onePedalShown: Boolean? = null

    init {
        orientation = VERTICAL
        // Let parent SwipeBox detect horizontal swipes starting anywhere between chips.
        isClickable = true

        gauge.onCycleStyle = {
            val next = GaugeStyle.next(GaugeStyle.of(prefs.simpleGaugeStyle))
            prefs.simpleGaugeStyle = next.id
            gauge.style = next
        }
        gauge.onCycleCons = {
            val next = GaugeConsSource.next(GaugeConsSource.of(prefs.simpleGaugeCons))
            prefs.simpleGaugeCons = next.id
            pushCurrentTelemetry()
        }
        gauge.onOpenOptions = {
            SimpleGaugeOptions.show(a, onResetPeaks = { gauge.resetSessionPeaks() }) {
                refreshOptions()
            }
        }

        addView(gauge, LayoutParams(-1, 0, 1f))
        buildModeRow()
        buildRegenRow()
        addView(modeRow, LayoutParams(-1, dp(MODE_CHIP_H_DP)).apply { topMargin = dp(10) })
        addView(regenRow, LayoutParams(-1, dp(REGEN_CHIP_H_DP)).apply { topMargin = dp(8) })

        refreshOptions()
        render(CarBridge.state.value)
    }

    private fun buildModeRow() {
        modeRow.removeAllViews()
        modeChips.clear()
        val labels = listOf(
            a.getString(R.string.dm_snow),
            a.getString(R.string.dm_eco),
            a.getString(R.string.simple_mode_normal),
            a.getString(R.string.dm_sport),
            a.getString(R.string.simple_mode_custom),
        )
        labels.forEachIndexed { i, label ->
            val chip = makeChip(label, MODE_CHIP_MAX_SP, MODE_CHIP_MIN_SP, MODE_CHIP_WRAP_SP) {
                val target = DriveSettings.DRIVE_MODES[i]
                if (target == 7 && CarBridge.state.value.driveMode == 7 && onCustomAdjust != null) {
                    onCustomAdjust?.invoke()
                } else {
                    CarBridge.setDriveMode(target)
                    render(CarBridge.state.value)
                }
            }
            modeChips += chip
            modeRow.addView(chip, LayoutParams(0, -1, 1f).apply { if (i > 0) leftMargin = dp(CHIP_GAP_DP) })
        }
        FitText.together(modeChips)
    }

    private fun buildRegenRow() {
        regenRow.removeAllViews()
        regenChips.clear()
        onePedalShown = OnePedalConfig.offered()
        val labels = buildList {
            add(a.getString(R.string.rg_low))
            add(a.getString(R.string.rg_medium))
            add(a.getString(R.string.rg_high))
            add(a.getString(R.string.rg_adaptive))
            if (onePedalShown == true) add(a.getString(R.string.rg_one_pedal))
        }
        labels.forEachIndexed { i, label ->
            val chip = makeChip(label, REGEN_CHIP_MAX_SP, REGEN_CHIP_MIN_SP, REGEN_CHIP_WRAP_SP) {
                if (i == 4) CarBridge.setOnePedal() else CarBridge.setRegenLevel(i)
                render(CarBridge.state.value)
            }
            regenChips += chip
            regenRow.addView(chip, LayoutParams(0, -1, 1f).apply { if (i > 0) leftMargin = dp(CHIP_GAP_DP) })
        }
        FitText.together(regenChips)
    }

    private fun makeChip(
        label: String,
        maxSp: Float,
        minSp: Float,
        wrapBelowSp: Float,
        onClick: () -> Unit,
    ): TextView = TextView(a).apply {
        text = label
        gravity = Gravity.CENTER
        isClickable = true
        isFocusable = true
        includeFontPadding = false
        setPadding(dp(4), dp(2), dp(4), dp(2))
        foreground = RippleDrawable(
            ColorStateList.valueOf((color(R.color.text_value) and 0x00FFFFFF) or (0x40 shl 24)),
            null,
            GradientDrawable().apply { corners(a, dp(14).toFloat()); setColor(0xFF000000.toInt()) },
        )
        setOnClickListener { if (isEnabled) onClick() }
        FitText.apply(this, maxSp, minSp, lines = 2, wrapBelow = wrapBelowSp)
    }

    private fun paintChipRow(chips: List<TextView>, selected: Int?, enabled: Boolean, pendingFields: List<String>) {
        val waiting = pendingFields.any { it in CarBridge.drivePending.value }
        val accent = Themes.select(a)
        chips.forEachIndexed { i, c ->
            val on = enabled && i == selected
            c.isEnabled = enabled
            c.isSelected = on
            c.setTextColor(
                when {
                    !enabled -> color(R.color.text_disabled)
                    on -> Soft.onLit(a, accent)
                    else -> color(R.color.text_value)
                },
            )
            c.typeface = Typeface.create(if (on) "sans-serif-medium" else "sans-serif", Typeface.NORMAL)
            c.background = GradientDrawable().apply {
                corners(a, dp(14).toFloat())
                setColor(
                    when {
                        !on -> color(R.color.button_idle)
                        Soft.on(a) -> color(R.color.lit).let { if (waiting) (it and 0x00FFFFFF) or (0x99 shl 24) else it }
                        else -> (accent and 0x00FFFFFF) or ((if (waiting) 0x18 else 0x30) shl 24)
                    },
                )
                if (on && waiting) {
                    if (!Soft.on(a)) setStroke(dp(2), accent, dp(6).toFloat(), dp(4).toFloat())
                } else if (on) {
                    edge(a, dp(2), accent)
                } else {
                    edge(a, (1.5f * d).toInt().coerceAtLeast(1), color(if (enabled) R.color.text_disabled else R.color.panel_border))
                }
            }
            c.tag = if (on && waiting) DrivingCard.PENDING else null
        }
    }

    fun render(s: VehicleState = CarBridge.state.value) {
        if (onePedalShown != null && onePedalShown != OnePedalConfig.offered()) {
            buildRegenRow()
        }
        paintChipRow(
            chips = modeChips,
            selected = s.driveMode?.let { DriveSettings.DRIVE_MODES.indexOf(it) }?.takeIf { it >= 0 },
            enabled = s.driveMode != null,
            pendingFields = listOf("driveMode"),
        )
        val regen = when {
            s.onePedal == 1 || s.regenLevel == DriveSettings.REGEN_ONE_PEDAL -> 4
            s.regenLevel in 0..3 -> s.regenLevel
            else -> null
        }
        paintChipRow(
            chips = regenChips,
            selected = regen,
            enabled = s.regenLevel != null || s.onePedal != null,
            pendingFields = listOf("regenLevel", "onePedal"),
        )
    }

    fun refreshOptions() {
        gauge.style = GaugeStyle.of(prefs.simpleGaugeStyle)
        gauge.showHvGauge = prefs.simpleGaugeHv
        gauge.powerUnit = PowerUnit.of(prefs.simpleGaugeUnit)
        gauge.shiftLights = prefs.simpleGaugeShift
        gauge.openingSweep = prefs.simpleGaugeSweep
        val remembered = prefs.raw.getFloat("power_scale_kw", 0f)
        gauge.powerScale = PowerScale.forModel(prefs.batteryModel, prefs.xpower, remembered)
        gauge.voltageRange = VoltageRange.forModel(prefs.batteryModel)
        pushCurrentTelemetry()
    }

    fun shown(on: Boolean) {
        if (on == (scope != null)) return
        scope?.cancel()
        scope = null
        if (!on) return

        refreshOptions()
        gauge.triggerOpeningSweepIfEnabled()

        scope = MainScope().also { s ->
            s.launch {
                var seen: VehicleState? = null
                CarBridge.state.collect { st ->
                    val quiet = st.copy(speedKmh = null, odometerKm = null)
                    if (quiet != seen) {
                        seen = quiet
                        render(st)
                    }
                }
            }
            s.launch { CarBridge.drivePending.collect { render() } }
            s.launch {
                while (isActive) {
                    pollTelemetryOnce()
                    delay(POLL_MS)
                }
            }
        }
    }

    override fun onDetachedFromWindow() {
        shown(false)
        super.onDetachedFromWindow()
    }

    private var lastKw: Float? = null
    private var lastVolts: Float? = null
    private var lastAmps: Float? = null

    private suspend fun pollTelemetryOnce() {
        if (gauge.staticForTest) return
        val trip = EnergyMonitor.tripSeq
        if (trip != lastTripSeq) {
            if (lastTripSeq >= 0) gauge.resetSessionPeaks()
            lastTripSeq = trip
        }

        val state = CarBridge.state.value
        val plugged = VehicleState.isPlugged(state.chargeStatus)
        val charging = VehicleState.isCharging(state.chargeStatus)

        val (volts, amps) = if (BuildConfig.MOCK && !isRobolectric) {
            mockDemoSample()
        } else {
            withContext(Dispatchers.IO) {
                val v = CarProps.getFloat(CarProps.BMS_PACK_VOL)?.takeIf { it in 100f..900f }
                val i = CarProps.getFloat(CarProps.BMS_PACK_CRNT)?.takeIf { it.isFinite() }
                v to i
            }
        }
        val kw = if (volts != null && amps != null) volts * amps / 1000f else null

        // Remember XPower auto-detection and scale widening just like MainActivity
        val rolling = (state.speedKmh ?: 0f) > 5f && !plugged
        xpowerHits = if (rolling && kw != null && kw >= PowerBar.XPOWER_DETECT_KW && kw < 400f) xpowerHits + 1 else 0
        if (xpowerHits >= 2 && !prefs.xpower) {
            prefs.xpower = true
            gauge.powerScale = PowerScale.forModel(prefs.batteryModel, true, prefs.raw.getFloat("power_scale_kw", 0f))
        }
        if (kw != null && !plugged) {
            val prevMax = gauge.powerScale.maxDrawKw
            val next = gauge.powerScale.widenFor(kw)
            if (next.maxDrawKw > prevMax) prefs.raw.edit().putFloat("power_scale_kw", next.maxDrawKw).apply()
        }

        lastKw = kw
        lastVolts = volts
        lastAmps = amps
        pushCurrentTelemetry(plugged = plugged, charging = charging, speedKmh = InstantCons.speedNow())
    }

    private fun pushCurrentTelemetry(
        plugged: Boolean = VehicleState.isPlugged(CarBridge.state.value.chargeStatus),
        charging: Boolean = VehicleState.isCharging(CarBridge.state.value.chargeStatus),
        speedKmh: Float? = CarBridge.state.value.speedKmh,
    ) {
        if (gauge.staticForTest) return
        val src = GaugeConsSource.of(prefs.simpleGaugeCons)
        val instantVal = if (BuildConfig.MOCK && !isRobolectric) {
            lastKw?.let { (it / 82f * 100f).coerceIn(-14f, 38f) }
        } else if (plugged) {
            instantCons.clear(); null
        } else {
            instantCons.add(SystemClock.elapsedRealtime(), lastKw, speedKmh)
        }

        val tripAvg = EnergyMonitor.sinceStart.value.per100
        val cons = when (src) {
            GaugeConsSource.INSTANT -> instantVal ?: tripAvg
            GaugeConsSource.TRIP -> tripAvg
            GaugeConsSource.LAST_KM -> EnergyMonitor.lastKm.value
            GaugeConsSource.CHARGE -> EnergyMonitor.sinceCharge.value.per100
        }

        gauge.updateTelemetry(
            DriftGaugeTelemetry(
                kw = lastKw,
                volts = lastVolts,
                amps = lastAmps,
                consPer100 = cons,
                tripAvgPer100 = tripAvg,
                consSource = src,
                plugged = plugged,
                charging = charging,
                speedKmh = speedKmh,
            ),
        )
    }

    /** Smooth 14-second synthetic drive wave for emulator showcase (cruise -> boost -> regen). */
    private fun mockDemoSample(): Pair<Float, Float> {
        val phase = (demoTick++ * 0.045f) % (2f * Math.PI.toFloat())
        val wave = sin(phase)
        val kw = when {
            wave > 0.2f -> 18f + ((wave - 0.2f) / 0.8f).let { it * it } * 124f
            wave < -0.35f -> -(((-wave) - 0.35f) / 0.65f) * 42f
            else -> 12f + wave * 18f
        }
        val baseV = when (prefs.batteryModel) {
            51 -> 346f
            77 -> 414f
            else -> 398f
        }
        val volts = (baseV - kw * 0.16f).coerceIn(305f, 455f)
        val amps = kw * 1000f / volts
        return volts to amps
    }

    internal val pollingActive: Boolean get() = scope != null

    companion object {
        private const val POLL_MS = 250L
        private const val MODE_CHIP_H_DP = 62
        private const val REGEN_CHIP_H_DP = 58
        private const val CHIP_GAP_DP = 6
        private const val MODE_CHIP_MAX_SP = 30f
        private const val MODE_CHIP_WRAP_SP = 24f
        private const val MODE_CHIP_MIN_SP = 20f
        private const val REGEN_CHIP_MAX_SP = 22f
        private const val REGEN_CHIP_WRAP_SP = 15f
        private const val REGEN_CHIP_MIN_SP = 12f
        private val isRobolectric: Boolean
            get() = Build.FINGERPRINT.equals("robolectric", ignoreCase = true)
    }
}
