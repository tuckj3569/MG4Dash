/*
 * MG4Dash — the 7" cluster's gauge changing by itself: the charge, the tyres at start and on an alert, the battery in P.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.mg4dash.cluster

import app.mg4dash.R
import app.mg4dash.car.ReadyState

/** When the cluster leaves the driver's gauge by itself, each switched on or off on its own. [key] is saved: never renamed. */
enum class ClusterRule(val key: String, val nameRes: Int, val descRes: Int) {
    CHARGING("cluster_auto_charging", R.string.cluster_auto_charging, R.string.cluster_auto_charging_desc),
    TYRE_ALERT("cluster_auto_tyre_alert", R.string.cluster_auto_tyre_alert, R.string.cluster_auto_tyre_alert_desc),
    START("cluster_auto_start", R.string.cluster_auto_start, R.string.cluster_auto_start_desc),
    PARKED("cluster_auto_parked", R.string.cluster_auto_parked, R.string.cluster_auto_parked_desc),
}

/**
 * Which gauge takes the driver's place, and until when: the charge first, then the tyres for a few seconds, then the battery in P.
 * An alert is shown once per start for each wheel and each kind, so that a pressure moving around its limit does not come back all the
 * time; one that comes while the page is not seen waits for it. Fed at each pass, from one thread.
 */
class AutoGauge {
    /** What the car says at one pass; null: not readable. */
    data class Car(val screenOn: Boolean, val ready: Boolean?, val gearRaw: Int?, val charging: Boolean, val tyres: List<ClusterTyre>)

    private data class Alert(val wheel: Int, val status: ClusterTyreAlert)

    private var ready: Boolean? = null
    private var awake = false
    /** The start whose tyres are still to be shown; null once done. */
    private var startedAt: Long? = null
    private var tyresUntil: Long? = null
    /** The alerts there are, since when, and those already shown since the start. */
    private val since = HashMap<Alert, Long>()
    private val told = HashSet<Alert>()
    private var parked = false
    private var gearAt = 0L
    /** The driver went back to their own gauge: until the lever leaves P. */
    private var parkedDismissed = false
    private var replaced = false

    /** The gauge to show at [now] (a clock that never jumps), [own] being the driver's; [seen]: the page is on the cluster. */
    fun pick(own: ClusterGaugeKind, rules: Set<ClusterRule>, car: Car, seen: Boolean, now: Long): ClusterGaugeKind {
        follow(car, now)
        if (tyresUntil?.let { now >= it } == true) tyresUntil = null
        val charging = car.charging && ClusterRule.CHARGING in rules
        if (seen && !charging) {
            val fresh = if (ClusterRule.TYRE_ALERT in rules) since.filter { (a, at) -> now - at >= ALERT_SETTLE_MS && a !in told }.keys else emptySet()
            if (fresh.isNotEmpty()) { told += fresh; startedAt = null; tyresUntil = now + ALERT_MS }
            else if (startedAt != null && ClusterRule.START in rules && car.tyres.any { it.pressureKpa != null }) { startedAt = null; tyresUntil = now + START_MS }
        }
        val kind = when {
            charging -> ClusterGaugeKind.CHARGING
            tyresUntil != null -> ClusterGaugeKind.TYRES
            parked && !parkedDismissed && ClusterRule.PARKED in rules -> ClusterGaugeKind.BATTERY
            else -> own
        }
        replaced = kind != own
        return kind
    }

    private fun follow(car: Car, now: Long) {
        car.ready?.let { ready = it }
        val up = car.screenOn && ready != false
        if (up && !awake) { startedAt = now; told.clear() }
        awake = up
        if (startedAt?.let { now - it >= START_WAIT_MS } == true) startedAt = null

        val alerts = car.tyres.withIndex().filter { it.value.status in ALERTS }.map { Alert(it.index, it.value.status) }.toSet()
        since.keys.retainAll(alerts)
        for (a in alerts) since.putIfAbsent(a, now)

        // A lever not read for a moment stays where it was
        if (car.gearRaw != null) { parked = car.gearRaw == ReadyState.GEAR_PARK; gearAt = now } else if (now - gearAt > ClusterPolicy.TAB_STALE_MS) parked = false
        if (!parked) parkedDismissed = false
    }

    /** The driver's own gauge again, asked with the wheel's stick; false when it was already the one shown. */
    fun dismiss(): Boolean {
        tyresUntil = null; parkedDismissed = parked
        return replaced.also { replaced = false }
    }

    companion object {
        const val START_MS = 6_000L
        const val ALERT_MS = 10_000L
        /** An alert counts once it has lasted this long: a single wrong reading shows nothing. */
        const val ALERT_SETTLE_MS = 2_000L
        /** How long after the start its tyres can still come: the cluster and the sensors take a while. */
        const val START_WAIT_MS = 60_000L
        /** Not [ClusterTyreAlert.WATCH]: a cold morning is enough for it. */
        private val ALERTS = setOf(ClusterTyreAlert.LOW, ClusterTyreAlert.SENSOR, ClusterTyreAlert.HOT)
    }
}
