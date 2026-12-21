package app.mg4dash.ui

import android.app.Activity
import android.content.Context
import app.mg4dash.R
import app.mg4dash.system.Prefs
import app.mg4dash.ui.DriftGaugeMath.GaugeConsSource
import app.mg4dash.ui.DriftGaugeMath.GaugeStyle
import app.mg4dash.ui.DriftGaugeMath.PowerUnit

/**
 * Shared options window for the Simple Home Drift Power Gauge & optional live HV pack voltage gauge.
 * Opened from the gauge (long-press or gear button), SimpleVehicle's Driving panel, or Settings › Home › Left pane.
 */
object SimpleGaugeOptions {

    /** Concise status line for settings rows, e.g. "Motorsport dial · HV on". */
    fun summary(context: Context): String {
        val prefs = Prefs(context)
        val style = GaugeStyle.of(prefs.simpleGaugeStyle)
        val hv = context.getString(if (prefs.simpleGaugeHv) R.string.sg_hv_on else R.string.sg_hv_off)
        return "${context.getString(style.labelRes)} · $hv"
    }

    fun show(
        a: Activity,
        onResetPeaks: () -> Unit = {},
        onChanged: () -> Unit = {},
    ) {
        val prefs = Prefs(a)
        val styles = GaugeStyle.entries
        val units = PowerUnit.entries
        val consSources = GaugeConsSource.entries
        val popup = OptionsPopup(a, a.getString(R.string.sg_title), R.drawable.ic_bolt)
            .choice(
                a.getString(R.string.sg_style),
                null,
                styles.map { a.getString(it.labelRes) },
                { styles.indexOf(GaugeStyle.of(prefs.simpleGaugeStyle)).coerceAtLeast(0) },
            ) { prefs.simpleGaugeStyle = styles[it].id; onChanged() }
            .toggle(
                a.getString(R.string.sg_hv),
                a.getString(R.string.sg_hv_desc),
                { prefs.simpleGaugeHv },
            ) { prefs.simpleGaugeHv = it; onChanged() }
            .choice(
                a.getString(R.string.sg_unit),
                null,
                units.map { a.getString(it.labelRes) },
                { units.indexOf(PowerUnit.of(prefs.simpleGaugeUnit)).coerceAtLeast(0) },
            ) { prefs.simpleGaugeUnit = units[it].id; onChanged() }
            .choice(
                a.getString(R.string.sg_cons),
                null,
                consSources.map { a.getString(it.labelRes) },
                { consSources.indexOf(GaugeConsSource.of(prefs.simpleGaugeCons)).coerceAtLeast(0) },
            ) { prefs.simpleGaugeCons = consSources[it].id; onChanged() }
            .toggle(
                a.getString(R.string.sg_shift),
                a.getString(R.string.sg_shift_desc),
                { prefs.simpleGaugeShift },
            ) { prefs.simpleGaugeShift = it; onChanged() }
            .toggle(
                a.getString(R.string.sg_sweep),
                a.getString(R.string.sg_sweep_desc),
                { prefs.simpleGaugeSweep },
            ) { prefs.simpleGaugeSweep = it; onChanged() }
            .action(
                a.getString(R.string.sg_reset_peaks),
                a.getString(R.string.sg_reset_peaks_desc),
                a.getString(R.string.sg_reset_peaks_btn),
                dismiss = false,
            ) { onResetPeaks() }
        popup.show { onChanged() }
    }
}
