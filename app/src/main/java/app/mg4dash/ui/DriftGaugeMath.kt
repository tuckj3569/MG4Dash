package app.mg4dash.ui

import app.mg4dash.system.Prefs
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor

/**
 * Pure calibration, physics, zone, and formatting math for the Vehicle page's
 * power gauge and optional live HV pack voltage gauge. No Android View dependencies.
 */
object DriftGaugeMath {

    enum class PowerZone { REGEN, IDLE, CRUISE, BOOST, REDLINE }

    enum class VoltageZone { LOW_WARN, SAG, NOMINAL, HIGH }

    /** Power scale calibrated for the MG4 battery/motor variant, auto-widening if exceeded. */
    data class PowerScale(
        val maxRegenKw: Float,
        val continuousKw: Float,
        val peakKw: Float,
        val maxDrawKw: Float,
    ) {
        fun widenFor(kw: Float): PowerScale {
            if (!kw.isFinite()) return this
            var draw = maxDrawKw
            var regen = maxRegenKw
            if (kw > draw) draw = ceil(kw / 50.0).toFloat() * 50f
            if (-kw > regen) regen = ceil(-kw / 25.0).toFloat() * 25f
            return if (draw == maxDrawKw && regen == maxRegenKw) this else copy(maxRegenKw = regen, maxDrawKw = draw)
        }

        fun zoneFor(kw: Float): PowerZone = when {
            kw < -0.5f -> PowerZone.REGEN
            abs(kw) <= 0.5f -> PowerZone.IDLE
            kw >= peakKw * 0.80f -> PowerZone.REDLINE
            kw > continuousKw -> PowerZone.BOOST
            else -> PowerZone.CRUISE
        }

        /** Maps [-maxRegenKw .. 0 .. +maxDrawKw] into [-1f .. 0f .. +1f]. */
        fun signedFraction(kw: Float): Float = when {
            kw >= 0f -> (kw / maxDrawKw.coerceAtLeast(1f)).coerceIn(0f, 1f)
            else -> -((-kw) / maxRegenKw.coerceAtLeast(1f)).coerceIn(0f, 1f)
        }

        companion object {
            const val DEFAULT_REGEN_KW = 50f

            /** This car's, up to the highest power seen in it: the same on the Vehicle page and on the 7" cluster. */
            fun of(prefs: Prefs) = forModel(prefs.batteryModel, prefs.xpower, prefs.raw.getFloat("power_scale_kw", 0f))

            fun forModel(batteryModel: Int, xpower: Boolean, rememberedMaxKw: Float = 0f): PowerScale {
                val cont = PowerBar.continuousFor(batteryModel, xpower)
                val peak = PowerBar.peakFor(batteryModel, xpower)
                val baseMax = when {
                    xpower -> 350f
                    batteryModel == 77 -> 200f
                    batteryModel == 64 -> 170f
                    else -> 140f
                }
                return PowerScale(
                    maxRegenKw = DEFAULT_REGEN_KW,
                    continuousKw = cont,
                    peakKw = peak,
                    maxDrawKw = maxOf(baseMax, rememberedMaxKw),
                )
            }
        }
    }

    /** The battery's voltage scale, by its chemistry (51 LFP, 64 and 77 NMC). */
    data class VoltageRange(val minV: Float, val maxV: Float) {
        fun widenFor(volts: Float): VoltageRange {
            if (!volts.isFinite() || volts !in 100f..900f) return this
            var lo = minV
            var hi = maxV
            if (volts < lo) lo = floor(volts / 10.0).toFloat() * 10f
            if (volts > hi) hi = ceil(volts / 10.0).toFloat() * 10f
            return if (lo == minV && hi == maxV) this else copy(minV = lo, maxV = hi)
        }

        companion object {
            fun forModel(batteryModel: Int): VoltageRange = when (batteryModel) {
                51 -> VoltageRange(minV = 300f, maxV = 380f)
                77 -> VoltageRange(minV = 330f, maxV = 470f)
                else -> VoltageRange(minV = 310f, maxV = 450f)
            }
        }
    }

    /** Latest live electrical telemetry snapshot fed into the gauge view. */
    data class DriftGaugeTelemetry(
        val kw: Float? = null,
        val volts: Float? = null,
        val amps: Float? = null,
        val consPer100: Float? = null,
        val tripAvgPer100: Float? = null,
        val plugged: Boolean = false,
        val charging: Boolean = false,
        val speedKmh: Float? = null,
    )

    /** The power to show: while charging what goes into the battery (the car counts it below zero), nothing when only plugged in. */
    fun shownKw(kw: Float?, plugged: Boolean, charging: Boolean): Float = when {
        kw == null || !kw.isFinite() -> 0f
        charging -> (-kw).coerceAtLeast(0f)
        plugged -> 0f
        else -> kw
    }

    const val TAU_ATTACK = 0.085f
    const val TAU_RELEASE = 0.15f
    const val MIN_SETTLE_KW = 0.08f
    const val MIN_SETTLE_V = 0.08f
    const val MIN_SETTLE_CONS = 0.08f
    private const val KM_PER_MI = 1.609344f


    /** Maps consumption (kWh/100 km) into a 0..1 dial fraction (-15..40 kWh/100 km). */
    fun consToFraction(per100: Float, miles: Boolean): Float {
        return if (!miles) {
            ((per100 + 15f) / 55f).coerceIn(0f, 1f)
        } else {
            val miPerKwh = if (per100 <= 0.5f) 8f else (100f / KM_PER_MI) / per100
            (miPerKwh / 8f).coerceIn(0f, 1f)
        }
    }

    fun formatKw(kw: Float, locale: Locale = Locale.getDefault()): String {
        val a = abs(kw)
        return if (a >= 100f) String.format(locale, "%.0f", a) else String.format(locale, "%.1f", a)
    }

    /** A drive made up for the previews and the simulated car, over and over: gentle, full power, then regeneration. In kW, at [ms]. */
    fun demoKw(ms: Long): Float {
        val at = Math.floorMod(ms, DEMO_MS).toFloat() / DEMO_MS
        val i = DEMO.indexOfLast { it.first <= at }.coerceIn(0, DEMO.size - 2)
        val (from, a) = DEMO[i]; val (to, b) = DEMO[i + 1]
        val x = (at - from) / (to - from)
        return a + (b - a) * x * x * (3f - 2f * x)
    }
    private const val DEMO_MS = 14_000L
    private val DEMO = listOf(0f to 12f, 0.30f to 27f, 0.46f to 148f, 0.56f to 146f, 0.68f to 6f, 0.78f to -44f, 0.90f to -38f, 1f to 12f)

    /** The size of a power, without its sign. */
    fun formatPower(kw: Float?, locale: Locale = Locale.getDefault()): String = if (kw == null || !kw.isFinite()) "—" else formatKw(kw, locale)

    fun formatVolts(volts: Float?, decimals: Int = 1, locale: Locale = Locale.getDefault()): String {
        if (volts == null || !volts.isFinite()) return "—"
        return String.format(locale, "%.${decimals}f", volts)
    }

    fun formatConsNumber(per100: Float?, miles: Boolean, locale: Locale = Locale.getDefault()): String {
        if (per100 == null || !per100.isFinite()) return "—"
        return if (!miles) {
            val fmt = if (abs(per100) >= 99.95f) "%.0f" else "%.1f"
            val sign = if (per100 < -0.05f) "−" else ""
            sign + String.format(locale, fmt, abs(per100))
        } else {
            if (per100 < 0.5f) "—" else String.format(locale, "%.1f", (100f / KM_PER_MI) / per100)
        }
    }
}

/**
 * The values of [DriftPowerGaugeView] on their way to the last ones read, and the highest power of the drive.
 */
class DriftGaugePhysics {
    var targetKw = 0f; private set
    var shownKw = 0f; private set
    var targetVolts: Float? = null; private set
    var shownVolts: Float? = null; private set
    var targetCons: Float? = null; private set
    var shownCons: Float? = null; private set

    var sessionPeakKw = 0f; private set

    fun update(kw: Float?, volts: Float?, consPer100: Float?, plugged: Boolean = false, charging: Boolean = false) {
        targetKw = DriftGaugeMath.shownKw(kw, plugged, charging)
        if (!plugged && !charging && targetKw > 0.5f && targetKw > sessionPeakKw) sessionPeakKw = targetKw

        targetVolts = volts?.takeIf { it.isFinite() && it in 100f..900f }
        if (shownVolts == null) shownVolts = targetVolts

        targetCons = consPer100?.takeIf { it.isFinite() }
        if (targetCons == null || shownCons == null) shownCons = targetCons
    }

    /** Advances needle damping. Returns true while more frames are needed. */
    fun step(dtSec: Float): Boolean {
        val dt = dtSec.coerceIn(0f, 0.1f)
        var moving = false

        val kwDelta = targetKw - shownKw
        if (abs(kwDelta) > DriftGaugeMath.MIN_SETTLE_KW) {
            val tau = if (abs(targetKw) > abs(shownKw)) DriftGaugeMath.TAU_ATTACK else DriftGaugeMath.TAU_RELEASE
            shownKw += kwDelta * (1f - exp((-dt / tau).toDouble()).toFloat())
            if (abs(targetKw - shownKw) <= DriftGaugeMath.MIN_SETTLE_KW) shownKw = targetKw else moving = true
        } else {
            shownKw = targetKw
        }

        val tv = targetVolts
        val sv = shownVolts
        if (tv != null && sv != null) {
            val vd = tv - sv
            if (abs(vd) > DriftGaugeMath.MIN_SETTLE_V) {
                val tau = if (tv < sv) DriftGaugeMath.TAU_ATTACK else DriftGaugeMath.TAU_RELEASE
                shownVolts = sv + vd * (1f - exp((-dt / tau).toDouble()).toFloat())
                if (abs(tv - (shownVolts ?: tv)) <= DriftGaugeMath.MIN_SETTLE_V) shownVolts = tv else moving = true
            } else {
                shownVolts = tv
            }
        }

        val tc = targetCons
        val sc = shownCons
        if (tc != null && sc != null) {
            val cd = tc - sc
            if (abs(cd) > DriftGaugeMath.MIN_SETTLE_CONS) {
                shownCons = sc + cd * (1f - exp((-dt / DriftGaugeMath.TAU_RELEASE).toDouble()).toFloat())
                if (abs(tc - (shownCons ?: tc)) <= DriftGaugeMath.MIN_SETTLE_CONS) shownCons = tc else moving = true
            } else {
                shownCons = tc
            }
        }

        return moving
    }

    /** At once at these values (still pictures and tests). */
    fun snap(kw: Float?, volts: Float?, consPer100: Float?, peakDrawKw: Float = 0f) {
        targetKw = kw?.takeIf { it.isFinite() } ?: 0f
        shownKw = targetKw
        targetVolts = volts?.takeIf { it.isFinite() && it in 100f..900f }
        shownVolts = targetVolts
        targetCons = consPer100?.takeIf { it.isFinite() }
        shownCons = targetCons
        sessionPeakKw = maxOf(peakDrawKw, targetKw)
    }

    fun resetSessionPeaks() { sessionPeakKw = targetKw.coerceAtLeast(0f) }
}
