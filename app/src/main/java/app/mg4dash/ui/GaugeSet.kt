package app.mg4dash.ui

import app.mg4dash.system.Prefs

/** The gauges the driver chose to have after the tyres, on their tab of the Vehicle page; off until then. The keys are saved: never renamed. */
class GaugeSet(private val prefs: Prefs) {
    private val raw = prefs.raw

    /** Turned on, a gauge is what is seen, whatever the tab was left on. */
    var on: Boolean
        get() = raw.getBoolean(ON, false)
        set(v) { raw.edit().putBoolean(ON, v).apply(); if (v) onTyres = false }

    /** The gauges to go through, in their own order; never none. */
    var gauges: List<Gauge>
        get() = raw.getString(SET, null).orEmpty().split(',').mapNotNull(Gauge::of).distinct().sorted().ifEmpty { listOf(Gauge.ARC) }
        set(v) { if (v.isNotEmpty()) raw.edit().putString(SET, v.distinct().sorted().joinToString(",") { it.id }).apply() }

    var look: GaugeLook
        get() = GaugeLook.decode(raw.getString(LOOK, null))
        set(v) = raw.edit().putString(LOOK, v.encode()).apply()

    /** The gauge shown: the last one that was, if it is still one of them. */
    var now: Gauge
        get() = gauges.let { all -> Gauge.of(raw.getString(NOW, null))?.takeIf { it in all } ?: all.first() }
        set(v) { raw.edit().putString(NOW, v.id).apply(); onTyres = false }

    /** The tab was left on the tyres themselves, not on a gauge. */
    var onTyres: Boolean
        get() = raw.getBoolean(ON_TYRES, false)
        set(v) = raw.edit().putBoolean(ON_TYRES, v).apply()

    /** The same gauges on the 7" cluster's Navigation page, on or off by itself; the shortcut menu's too. */
    var cluster: Boolean
        get() = prefs.clusterNavTakeover
        set(v) { prefs.clusterNavTakeover = v }

    /** The gauge the cluster was left on: it has its own, the look is the same. */
    var clusterNow: Gauge
        get() = gauges.let { all -> Gauge.of(raw.getString(CLUSTER_NOW, null))?.takeIf { it in all } ?: all.first() }
        set(v) = raw.edit().putString(CLUSTER_NOW, v.id).apply()

    /** The cluster's next gauge (+1) or the one before (−1), round and round; null when there is no other. */
    fun stepCluster(by: Int): Gauge? {
        val all = gauges; if (!cluster || all.size < 2) return null
        return all[Math.floorMod(all.indexOf(clusterNow) + by, all.size)].also { clusterNow = it }
    }

    /** Everything about them, to come back to. */
    data class Saved(val on: Boolean, val cluster: Boolean, val gauges: List<Gauge>, val now: Gauge, val clusterNow: Gauge, val look: GaugeLook)
    var all: Saved
        get() = Saved(on, cluster, gauges, now, clusterNow, look)
        set(v) { on = v.on; cluster = v.cluster; gauges = v.gauges; now = v.now; clusterNow = v.clusterNow; look = v.look }

    private companion object {
        const val ON = "gauge_other_on"
        const val SET = "gauge_set"
        const val NOW = "gauge_other_now"
        const val CLUSTER_NOW = "cluster_now"
        const val LOOK = "gauge_look"
        const val ON_TYRES = "gauge_on_tyres"
    }
}
