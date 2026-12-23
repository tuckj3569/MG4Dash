package app.mg4dash.energy

import android.content.Context
import android.os.SystemClock
import app.mg4dash.system.Prefs

/** The battery's power over the last two minutes, a value a second from [EnergyMonitor]; in memory only, for the gauges. */
object PowerTrace {
    const val SECONDS = 120
    /** A reading stands for the seconds after it until the next one, this long at most (ms). */
    private const val HOLD_MS = 2_500L
    /** What is used now is averaged over this time (ms): a needle that can be followed. */
    private const val NOW_MS = 5_000L

    private val readings = ArrayDeque<Pair<Long, Float>>()
    private val cons = InstantCons(NOW_MS)
    private var now: Float? = null

    @Synchronized fun add(atMs: Long, kw: Float, kmh: Float?) {
        if (readings.isNotEmpty() && atMs < readings.last().first) readings.clear()
        readings.addLast(atMs to kw)
        while (atMs - readings.first().first > (SECONDS + 3) * 1000L) readings.removeFirst()
        now = cons.add(atMs, kw, kmh)
    }

    /** kW, a value a second, the oldest first; null where nothing was read (car asleep, plugged in). */
    @Synchronized fun kw(atMs: Long): List<Float?> {
        val out = arrayOfNulls<Float>(SECONDS)
        var i = readings.size - 1
        for (age in 0 until SECONDS) {
            val t = atMs - age * 1000L
            while (i >= 0 && readings[i].first > t) i--
            if (i >= 0 && t - readings[i].first < HOLD_MS) out[SECONDS - 1 - age] = readings[i].second
        }
        return out.asList()
    }

    /** kWh/100 km now; null while the car stands or crawls. */
    @Synchronized fun per100(atMs: Long): Float? = now.takeIf { readings.isNotEmpty() && atMs - readings.last().first < HOLD_MS }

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
    /** kWh of the trip: driving (what was recovered deducted), climate, accessories, battery heating. */
    val parts: List<Float> = listOf(0f, 0f, 0f, 0f),
    /** kWh of the trip, what was recovered deducted, as on the Trips page. */
    val usedKwh: Float = 0f,
    val recoveredKwh: Float = 0f,
    val km: Float = 0f,
    /** What it cost; null without a price per kWh. */
    val cost: Float? = null,
    /** How far the battery goes at this trip's consumption. */
    val rangeKm: Float? = null,
) {
    companion object {
        const val KMS = 20
        /** The trip's own consumption counts for the range from here; before, the one since the last charge. */
        private const val RANGE_MIN_KM = 2f

        /** Now, [soc] being the battery % shown. */
        fun read(context: Context, soc: Float?): DriveEnergy {
            val prefs = Prefs(context); val at = SystemClock.elapsedRealtime()
            return of(EnergyMonitor.sinceStart.value, EnergyMonitor.sinceCharge.value, ConsumptionCurve.curves.value, soc, prefs.batteryKwh, prefs.kwhPrice)
                .copy(nowPer100 = PowerTrace.per100(at), power = PowerTrace.kw(at - at % 1000L), powerAgeMs = at % 1000L)
        }

        internal fun of(trip: EnergyMonitor.Totals, charge: EnergyMonitor.Totals, curves: ConsumptionCurve.Curves, soc: Float?, batteryKwh: Float, price: Float): DriveEnergy {
            // Since the charge it goes through the trips before; just after one, this trip has more
            val kms = (if (curves.charge.size >= curves.trip.size) curves.charge else curves.trip).takeLast(KMS)
            return DriveEnergy(
                lastKms = kms, thisTrip = minOf(curves.trip.size, kms.size), tripPer100 = trip.per100,
                parts = listOf((trip.driveKwh - trip.regenKwh).coerceAtLeast(0f), trip.climKwh, trip.accKwh, trip.heatKwh.takeIf { it >= EnergyMonitor.HEAT_SHOWN_KWH } ?: 0f),
                usedKwh = trip.netKwh, recoveredKwh = trip.regenKwh, km = trip.distKm,
                cost = TripLog.cost(trip.netKwh, price.takeIf { it > 0f }),
                rangeKm = range(soc, batteryKwh, trip.per100.takeIf { trip.distKm >= RANGE_MIN_KM } ?: charge.per100),
            )
        }

        internal fun range(soc: Float?, batteryKwh: Float, per100: Float?): Float? =
            if (soc == null || per100 == null || batteryKwh <= 0f) null else (soc / 100f * batteryKwh / per100 * 100f).coerceIn(0f, 999f)

        /** Made up, at [nowMs] of the drive whose power is [kw]: the previews and the simulated car only. */
        fun demo(nowMs: Long, soc: Float, batteryKwh: Float, price: Float, kw: (Long) -> Float): DriveEnergy {
            val used = 2.86f
            return DriveEnergy(
                lastKms = listOf(13.1f, 14.8f, 19.6f, 22.4f, 17.2f, 12.6f, 11.8f, 16.9f, 18.2f, 14.1f, 9.4f, 7.2f, 12.9f, 17.5f, 24.8f, 21.3f, 15.6f, 13.4f, 11.2f, 16.1f),
                thisTrip = 18, tripPer100 = 15.4f, nowPer100 = (kw(nowMs) / 82f * 100f).coerceIn(-14f, 38f),
                power = List(PowerTrace.SECONDS) { kw(nowMs - nowMs % 1000L - (PowerTrace.SECONDS - 1 - it) * 1000L) }, powerAgeMs = nowMs % 1000L,
                parts = listOf(2.03f, 0.51f, 0.14f, 0.18f), usedKwh = used, recoveredKwh = 1.2f, km = 18.6f,
                cost = TripLog.cost(used, price.takeIf { it > 0f }), rangeKm = range(soc, batteryKwh, 15.4f))
        }
    }
}
