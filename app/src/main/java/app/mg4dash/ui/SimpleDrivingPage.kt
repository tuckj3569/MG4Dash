package app.mg4dash.ui

import android.app.Activity
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.widget.FrameLayout
import app.mg4dash.BuildConfig
import app.mg4dash.car.CarBridge
import app.mg4dash.car.CarProps
import app.mg4dash.car.VehicleState
import app.mg4dash.cluster.ClusterHardware
import app.mg4dash.energy.EnergyMonitor
import app.mg4dash.energy.InstantCons
import app.mg4dash.system.Prefs
import app.mg4dash.ui.DriftGaugeMath.DriftGaugeTelemetry
import app.mg4dash.ui.DriftGaugeMath.GaugeConsSource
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
 * The Gauge tab, one on each side of the Vehicle page, when the driver chose it ([Prefs.simpleGauge], off by default): a gauge
 * filling the whole pane. [chosen] reads what this side shows: the big dial ([DriftPowerGaugeView]), or a [SimpleGaugeView] in
 * its place. It is only looked at: which sides have one, what it shows and its look are in Settings › Car › Gauges ([SimpleGaugeOptions]).
 */
class SimpleDrivingPage(private val a: Activity, private val chosen: (Prefs) -> Int = { GaugeKind.DIAL.id }) : FrameLayout(a) {
    private val prefs = Prefs(a)
    private val looks = GaugeLooks(prefs)

    internal val gauge = DriftPowerGaugeView(a)
    internal val simple = SimpleGaugeView(a)
    internal var kind = GaugeKind.DIAL; private set
    private val instantCons = InstantCons()
    private var scope: CoroutineScope? = null
    private var xpowerHits = 0
    private var lastTripSeq = -1
    private var demoTick = 0
    private var lastRenderedDriveMode: Int? = null

    init {
        addView(gauge, LayoutParams(-1, -1))
        addView(simple, LayoutParams(-1, -1))
        refreshOptions()
    }

    internal fun activeTheme(): DriftGaugeThemes.ResolvedTheme = resolveTheme(CarBridge.state.value.driveMode)

    private fun resolveTheme(driveMode: Int?): DriftGaugeThemes.ResolvedTheme = looks.theme(driveMode)

    fun render(s: VehicleState = CarBridge.state.value) {
        val prevMode = lastRenderedDriveMode
        if (s.driveMode != null) lastRenderedDriveMode = s.driveMode
        val modeChanged = prevMode != null && s.driveMode != null && prevMode != s.driveMode

        val theme = resolveTheme(s.driveMode)
        gauge.setTheme(theme, animate = true)
        simple.theme = theme
        if (modeChanged) {
            gauge.triggerModeSweepIfEnabled()
        }
    }

    fun refreshOptions() {
        kind = GaugeKind.of(chosen(prefs))
        gauge.visibility = if (kind == GaugeKind.DIAL) View.VISIBLE else View.GONE
        simple.visibility = if (kind == GaugeKind.DIAL) View.GONE else View.VISIBLE
        if (kind != GaugeKind.DIAL) simple.kind = kind
        gauge.followPeaksReset()
        gauge.showHvGauge = prefs.simpleGaugeHv
        gauge.powerUnit = PowerUnit.of(prefs.simpleGaugeUnit)
        gauge.shiftLights = prefs.simpleGaugeShift
        gauge.openingSweep = prefs.simpleGaugeSweep
        val remembered = prefs.raw.getFloat("power_scale_kw", 0f)
        gauge.powerScale = PowerScale.forModel(prefs.batteryModel, prefs.xpower, remembered)
        gauge.voltageRange = VoltageRange.forModel(prefs.batteryModel)
        simple.maxKw = gauge.powerScale.peakKw
        render(CarBridge.state.value)
        pushCurrentTelemetry()
    }

    fun shown(on: Boolean) {
        if (on == (scope != null)) return
        scope?.cancel()
        scope = null
        if (!on) return

        refreshOptions()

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
            s.launch {
                while (isActive) {
                    if (kind == GaugeKind.DIAL) pollTelemetryOnce() else pollSimpleOnce()
                    delay(if (kind == GaugeKind.DIAL) POLL_MS else SIMPLE_POLL_MS)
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

    /** A simple gauge reads what the 7" cluster's does. */
    private suspend fun pollSimpleOnce() {
        if (gauge.staticForTest) return
        val max = simple.maxKw.toInt()
        simple.snapshot = if (BuildConfig.MOCK && !isRobolectric) {
            val (volts, amps) = mockDemoSample(); val kw = volts * amps / 1000f
            ClusterHardware.demoSnapshot(a, max).copy(powerKw = kw, consPer100 = (kw / 82f * 100f).coerceIn(-14f, 38f))
        } else withContext(Dispatchers.IO) { ClusterHardware.readTelemetry(a, max) }
    }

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
        private const val POLL_MS = 160L
        private const val SIMPLE_POLL_MS = 500L
        private val isRobolectric: Boolean
            get() = Build.FINGERPRINT.equals("robolectric", ignoreCase = true)
    }
}
