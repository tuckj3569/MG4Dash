package app.mg4dash.energy

import android.os.SystemClock

/** The battery's power over the last two minutes, a value a second from [EnergyMonitor]; in memory only, for the gauges. */
object PowerTrace {
    const val SECONDS = 120
    /** A reading stands for the seconds after it until the next one, this long at most (ms). */
    private const val HOLD_MS = 2_500L
    /** What is used now is averaged over this time (ms): a needle that can be followed. */
    private const val NOW_MS = 5_000L

    private class Reading(val atMs: Long, val kw: Float, val volts: Float?)
    private val readings = ArrayDeque<Reading>()
    private val cons = InstantCons(NOW_MS)
    private var now: Float? = null

    @Synchronized fun add(atMs: Long, kw: Float, kmh: Float?, volts: Float? = null) {
        if (readings.isNotEmpty() && atMs < readings.last().atMs) readings.clear()
        readings.addLast(Reading(atMs, kw, volts))
        while (atMs - readings.first().atMs > (SECONDS + 3) * 1000L) readings.removeFirst()
        now = cons.add(atMs, kw, kmh)
    }

    /** kW, a value a second, the oldest first; null where nothing was read (car asleep, plugged in). */
    @Synchronized fun kw(atMs: Long): List<Float?> = seconds(atMs) { it.kw }
    /** The high-voltage battery's voltage, in the same seconds. */
    @Synchronized fun volts(atMs: Long): List<Float?> = seconds(atMs) { it.volts }

    private inline fun seconds(atMs: Long, of: (Reading) -> Float?): List<Float?> {
        val out = arrayOfNulls<Float>(SECONDS)
        var i = readings.size - 1
        for (age in 0 until SECONDS) {
            val t = atMs - age * 1000L
            while (i >= 0 && readings[i].atMs > t) i--
            if (i >= 0 && t - readings[i].atMs < HOLD_MS) out[SECONDS - 1 - age] = of(readings[i])
        }
        return out.asList()
    }

    /** kWh/100 km now; null while the car stands or crawls. */
    @Synchronized fun per100(atMs: Long): Float? = now.takeIf { readings.isNotEmpty() && atMs - readings.last().atMs < HOLD_MS }

    @Synchronized internal fun clearForTest() { readings.clear(); cons.clear(); now = null }
}

/** The drive's energy as the gauges tell it. */
data class DriveEnergy(
    /** kWh/100 km of each of the last [KMS] km, the oldest first; the last [thisTrip] of them are this trip's. */
    val lastKms: List<Float> = emptyList(),
    val thisTrip: Int = 0,
    val tripPer100: Float? = null,
    val nowPer100: Float? = null,
    /** kW over the last two minutes ([PowerTrace.kw]). */
    val power: List<Float?> = emptyList(),
    /** How long ago the last of [power] was (ms): they are taken on whole seconds, so that a curve of them slides without a jump. */
    val powerAgeMs: Long = 0L,
    /** The high-voltage battery's voltage in the same seconds. */
    val volts: List<Float?> = emptyList(),
) {
    companion object {
        const val KMS = 20

        fun read(): DriveEnergy {
            val at = SystemClock.elapsedRealtime()
            return of(EnergyMonitor.sinceStart.value, ConsumptionCurve.curves.value)
                .copy(nowPer100 = PowerTrace.per100(at), power = PowerTrace.kw(at - at % 1000L), powerAgeMs = at % 1000L, volts = PowerTrace.volts(at - at % 1000L))
        }

        internal fun of(trip: EnergyMonitor.Totals, curves: ConsumptionCurve.Curves): DriveEnergy {
            // Since the charge it goes through the trips before; just after one, this trip has more
            val kms = (if (curves.charge.size >= curves.trip.size) curves.charge else curves.trip).takeLast(KMS)
            return DriveEnergy(
                lastKms = kms, thisTrip = minOf(curves.trip.size, kms.size), tripPer100 = trip.per100,
            )
        }

        /** Made up, at [nowMs] of the drive whose power is [kw]: the previews and the simulated car only. */
        fun demo(nowMs: Long, kw: (Long) -> Float): DriveEnergy {
            val power = List(PowerTrace.SECONDS) { kw(nowMs - nowMs % 1000L - (PowerTrace.SECONDS - 1 - it) * 1000L) }
            return DriveEnergy(
                lastKms = listOf(13.1f, 14.8f, 19.6f, 22.4f, 17.2f, 12.6f, 11.8f, 16.9f, 18.2f, 14.1f, 9.4f, 7.2f, 12.9f, 17.5f, 24.8f, 21.3f, 15.6f, 13.4f, 11.2f, 16.1f),
                thisTrip = 18, tripPer100 = 15.4f, nowPer100 = (kw(nowMs) / 82f * 100f).coerceIn(-14f, 38f),
                power = power, powerAgeMs = nowMs % 1000L, volts = power.map { 372f - it * 0.16f })
        }
    }
}
