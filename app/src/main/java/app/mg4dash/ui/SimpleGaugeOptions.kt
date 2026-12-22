package app.mg4dash.ui

import android.app.Activity
import app.mg4dash.R
import app.mg4dash.cluster.ClusterOverlayController
import app.mg4dash.settings.ClusterWindow
import app.mg4dash.system.Prefs
import app.mg4dash.ui.DriftGaugeMath.GaugeConsSource
import app.mg4dash.ui.DriftGaugeMath.PowerUnit

/** The sides of the Vehicle page with a Gauge tab. */
enum class GaugeSides(val driver: Boolean, val other: Boolean) {
    NONE(false, false), BOTH(true, true), DRIVER(true, false), OTHER(false, true);

    fun save(prefs: Prefs) { prefs.simpleGauge = this != NONE; if (this != NONE) prefs.simpleGaugeSides = ordinal - 1 }

    companion object {
        fun of(prefs: Prefs): GaugeSides = if (!prefs.simpleGauge) NONE else entries.getOrNull(prefs.simpleGaugeSides + 1) ?: BOTH
    }
}

/**
 * All of the gauges' options, in Settings › Car › Gauges: the gauges themselves are only looked at. Where there is one, left,
 * right or both, what each shows, the 7" cluster, the look ([GaugeLookWindow]), then what the big dial says.
 */
object SimpleGaugeOptions {
    /** Off, left, right, both. The panes are kept by driver's side: with the driver on the right, the left one is the other. */
    private fun choices(a: Activity) = if (Dock.rightSide(a)) listOf(GaugeSides.NONE, GaugeSides.OTHER, GaugeSides.DRIVER, GaugeSides.BOTH)
        else listOf(GaugeSides.NONE, GaugeSides.DRIVER, GaugeSides.OTHER, GaugeSides.BOTH)
    private val NAMES = listOf(R.string.sg_fx_off, R.string.sg_left, R.string.sg_right, R.string.sg_both)

    /** Where the gauges are, for the line in the settings. */
    fun where(a: Activity): String = a.getString(NAMES[choices(a).indexOf(GaugeSides.of(Prefs(a)))])

    fun show(a: Activity, onChanged: () -> Unit = {}) {
        val prefs = Prefs(a)
        val kinds = GaugeKind.entries
        val units = PowerUnit.entries
        val consSources = GaugeConsSource.entries
        val sides = choices(a)
        val right = Dock.rightSide(a)
        lateinit var popup: OptionsPopup
        fun s(res: Int) = a.getString(res)
        fun notifyAll() { ClusterOverlayController.nudge(); onChanged() }
        fun kindOf(driver: Boolean) = GaugeKind.of(if (driver) prefs.simpleGaugeDriver else prefs.simpleGaugeOther)
        fun OptionsPopup.side(title: Int, driver: Boolean) = choice(s(title), null, kinds.map { s(it.labelRes) }, { kindOf(driver).ordinal }) {
            if (driver) prefs.simpleGaugeDriver = kinds[it].id else prefs.simpleGaugeOther = kinds[it].id
            notifyAll()
        }
        popup = OptionsPopup(a, s(R.string.sg_gauges), R.drawable.ic_cluster_gauge)
            .choice(s(R.string.sg_where), s(R.string.sg_where_desc), NAMES.map(::s), { sides.indexOf(GaugeSides.of(prefs)) }) { sides[it].save(prefs); notifyAll() }
            .side(R.string.sg_on_left, driver = !right)
            .side(R.string.sg_on_right, driver = right)
            .toggle(s(R.string.sg_cluster_project), s(R.string.sg_cluster_project_desc), s(R.string.sg_cluster_settings_btn),
                onButton = { ClusterWindow.show(a) { popup.refresh(); notifyAll() } }, get = { prefs.clusterNavTakeover }) { ClusterOverlayController.setNavTakeover(a, it); onChanged() }
            // Tried on the gauge there is: the driver's, unless only the other side has one
            .action(s(R.string.sg_look), s(R.string.sg_look_desc), s(R.string.simple_customize), dismiss = false) { GaugeLookWindow.show(a, kindOf(GaugeSides.of(prefs) != GaugeSides.OTHER)) { onChanged() } }
            .column()
            .toggle(s(R.string.sg_hv), s(R.string.sg_hv_desc), { prefs.simpleGaugeHv }) { prefs.simpleGaugeHv = it; notifyAll() }
            .choice(s(R.string.sg_unit), null, units.map { s(it.labelRes) }, { units.indexOf(PowerUnit.of(prefs.simpleGaugeUnit)).coerceAtLeast(0) }) { prefs.simpleGaugeUnit = units[it].id; notifyAll() }
            .choice(s(R.string.sg_cons), null, consSources.map { s(it.labelRes) }, { consSources.indexOf(GaugeConsSource.of(prefs.simpleGaugeCons)).coerceAtLeast(0) }) { prefs.simpleGaugeCons = consSources[it].id; notifyAll() }
            .toggle(s(R.string.sg_shift), s(R.string.sg_shift_desc), { prefs.simpleGaugeShift }) { prefs.simpleGaugeShift = it; notifyAll() }
            .toggle(s(R.string.sg_sweep), s(R.string.sg_sweep_desc), { prefs.simpleGaugeSweep }) { prefs.simpleGaugeSweep = it; notifyAll() }
            .action(s(R.string.sg_reset_peaks), s(R.string.sg_reset_peaks_desc), s(R.string.sg_reset_peaks_btn), dismiss = false) { DriftPowerGaugeView.peaksReset++ }
        popup.show { notifyAll() }
    }
}
