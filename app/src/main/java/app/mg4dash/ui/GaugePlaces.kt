package app.mg4dash.ui

import app.mg4dash.system.Prefs
import app.mg4dash.ui.DriftGaugeThemes.ResolvedTheme

/** Where gauges can be: a side of the Vehicle page, or the 7" cluster. [key] starts what is saved for it: never renamed. */
enum class GaugePlace(val key: String) { DRIVER("gauge_driver_"), OTHER("gauge_other_"), CLUSTER("cluster_") }

/** The gauges chosen and their look, one choice for every place; a place is only on or off, and stays on the gauge it was left on. */
class GaugeSet(internal val prefs: Prefs) {
    private val raw get() = prefs.raw

    /** The gauges to go through, in their own order; never none. */
    var gauges: List<Gauge>
        get() = (raw.getString(SET, null)?.split(',')?.mapNotNull(Gauge::of) ?: GaugePlace.entries.mapNotNull(::before)).distinct().sorted().ifEmpty { listOf(Gauge.ARC) }
        set(v) { if (v.isNotEmpty()) raw.edit().putString(SET, v.distinct().sorted().joinToString(",") { it.id }).apply() }

    /** Where they are; nowhere: the gauges are off, and come back with [turn] where they were. */
    var places: Set<GaugePlace>
        get() = GaugePlace.entries.filter { spot(it).on }.toSet()
        set(v) {
            if (v.isEmpty()) places.let { was -> if (was.isNotEmpty()) raw.edit().putString(WERE, was.joinToString(",") { it.name }).apply() }
            for (p in GaugePlace.entries) if (spot(p).on != p in v) spot(p).on = p in v
        }

    /** All of them on, where they were the last time (everywhere the first time), or off. */
    fun turn(on: Boolean) {
        places = if (!on) emptySet() else places.ifEmpty { raw.getString(WERE, null)?.split(',')?.mapNotNull { n -> GaugePlace.entries.firstOrNull { it.name == n } }?.toSet() ?: GaugePlace.entries.toSet() }
    }

    var look: GaugeLook
        get() = GaugeLook.decode(raw.getString(LOOK, null))
        set(v) = raw.edit().putString(LOOK, v.encode()).apply()

    fun spot(place: GaugePlace) = GaugeSpot(this, place)

    /** Everything about the gauges and the buttons' colour that goes with them, to come back to. */
    data class Saved(val places: Set<GaugePlace>, val gauges: List<Gauge>, val shown: List<Gauge?>, val look: GaugeLook, val home: Int)
    var all: Saved
        get() = Saved(places, gauges, GaugePlace.entries.map { spot(it).left }, look, prefs.themeAccent)
        set(v) {
            places = v.places; gauges = v.gauges; look = v.look
            GaugePlace.entries.forEachIndexed { i, p -> spot(p).now = v.shown[i] }
            if (prefs.themeAccent != v.home) prefs.themeAccent = v.home
        }

    /** What an earlier version had in [p]: it stays there, the big dial as the first one. */
    internal fun before(p: GaugePlace): Gauge? {
        if (p == GaugePlace.CLUSTER) return if (!prefs.clusterNavTakeover) null else Gauge.of(raw.getString("cluster_nav_gauge", null))?.takeIf { !it.dial } ?: Gauge.ARC
        val driver = p == GaugePlace.DRIVER
        if (!raw.getBoolean("simple_gauge", false) || raw.getInt("simple_gauge_sides", 0) == (if (driver) 2 else 1)) return null
        val kind = GaugeKind.of(raw.getInt(if (driver) "simple_gauge_driver" else "simple_gauge_other", if (driver) 0 else 2))
        return Gauge.entries.first { it.kind == kind }
    }

    private companion object {
        const val SET = "gauge_set"
        const val WERE = "gauge_places"
        const val LOOK = "gauge_look"
    }
}

/** The gauges as one place shows them. */
class GaugeSpot(val set: GaugeSet, val place: GaugePlace) {
    constructor(prefs: Prefs, place: GaugePlace) : this(GaugeSet(prefs), place)

    private val prefs get() = set.prefs
    private val cluster get() = place == GaugePlace.CLUSTER

    /** The cluster's is the shortcut menu's too. */
    var on: Boolean
        get() = if (cluster) prefs.clusterNavTakeover else prefs.raw.getBoolean(place.key + "on", set.before(place) != null)
        set(v) { if (cluster) prefs.clusterNavTakeover = v else prefs.raw.edit().putBoolean(place.key + "on", v).apply() }

    val gauges: List<Gauge> get() = if (on) set.gauges else emptyList()

    /** The gauge it was left on, if it is still one of them. */
    internal val left: Gauge? get() = (Gauge.of(prefs.raw.getString(place.key + "now", null)) ?: set.before(place))?.takeIf { it in set.gauges }

    /** The gauge shown: the last one that was. */
    var now: Gauge?
        get() = if (on) left ?: set.gauges.first() else null
        set(v) = prefs.raw.edit().putString(place.key + "now", v?.id).apply()

    /** The next one of the set (+1) or the one before (−1), round and round; null when there is no other. */
    fun step(by: Int): Gauge? {
        val all = gauges; if (all.size < 2) return null
        return all[Math.floorMod(all.indexOf(now) + by, all.size)].also { now = it }
    }

    /** [gauge] as this place shows it in [driveMode] (null: not known yet). */
    fun theme(driveMode: Int?, gauge: Gauge = now ?: Gauge.ARC): ResolvedTheme = set.look.theme(gauge, driveMode)
}
