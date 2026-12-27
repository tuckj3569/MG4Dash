/*
 * MG4Dash — the gauges of the 7" instrument cluster: a square, the gauge as large as it can be in it and nothing else,
 * on the instruments' own black (#0C0C0C), which also hides the car's tile underneath.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.mg4dash.cluster

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import app.mg4dash.R
import app.mg4dash.energy.EnergyMonitor
import app.mg4dash.ui.DriftGaugeMath
import app.mg4dash.ui.DriftGaugeThemes
import app.mg4dash.ui.DriftPowerGaugeView
import app.mg4dash.ui.GaugeKind
import app.mg4dash.ui.SimpleGaugeView
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** The gauges of the Vehicle page, drawn by the same views in the cluster's square; the charge's is the only one of its own. */
class ClusterGaugeView(context: Context) : FrameLayout(context) {
    internal val dial = DriftPowerGaugeView(context, cluster = true)
    internal val simple = SimpleGaugeView(context, cluster = true)

    var gaugeKind: ClusterGaugeKind = ClusterGaugeKind.DRIFT_POWER
        private set

    private var snapshot = ClusterSnapshot()
    private var glide: ValueAnimator? = null
    /** The drive the highest power belongs to. */
    private var trip = -1
    /** The scales as given: the dial then widens its own when a value goes past, and keeps it. */
    private var scales: Any? = null

    private val locale: Locale get() = resources.configuration.locales[0]

    init {
        setWillNotDraw(false)
        addView(dial, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(simple, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    /** Shows [snap] on the gauge [kind], going to its values in [animateMs]; 0: at once and still. */
    fun bind(kind: ClusterGaugeKind, snap: ClusterSnapshot, animateMs: Long = 360L) {
        val same = kind == gaugeKind
        gaugeKind = kind; snapshot = snap
        glide?.cancel()
        dial.visibility = if (kind == ClusterGaugeKind.DRIFT_POWER) View.VISIBLE else View.GONE
        simple.visibility = if (kind.simple != null) View.VISIBLE else View.GONE
        when {
            kind == ClusterGaugeKind.DRIFT_POWER -> bindDial(snap, still = animateMs <= 0L)
            kind.simple != null -> bindSimple(kind.simple, snap, if (same && isAttachedToWindow) animateMs else 0L)
        }
        invalidate()
    }

    private fun bindDial(s: ClusterSnapshot, still: Boolean) {
        if (trip != EnergyMonitor.tripSeq) { if (trip >= 0) dial.resetSessionPeaks(); trip = EnergyMonitor.tripSeq }
        val g = s.gauge
        val theme = s.theme ?: DriftGaugeThemes.design(DriftGaugeThemes.ModeLayout.NORMAL_ARC)
        val asked = g.scale
        if (still || asked != scales) { scales = asked; dial.powerScale = asked }
        val telemetry = DriftGaugeMath.DriftGaugeTelemetry(
            kw = g.powerKw,
            amps = s.packAmps,
            consPer100 = g.consPer100 ?: g.tripAvgPer100,
            plugged = g.charging || s.chargeDone,
            charging = g.charging,
        )
        dial.energy = g.energy
        if (still) {
            dial.stillTheme(theme)
            dial.stillAt(telemetry, peakDrawKw = (g.powerKw ?: 0f).coerceAtLeast(0f))
        } else {
            dial.setTheme(theme)
            dial.updateTelemetry(telemetry)
        }
    }

    private fun bindSimple(kind: GaugeKind, snap: ClusterSnapshot, ms: Long) {
        val from = simple.snapshot; val to = snap.gauge
        simple.kind = kind
        snap.theme?.let { simple.theme = it }
        if (ms <= 0L) { simple.snapshot = to; return }
        fun mix(a: Float?, b: Float?, k: Float) = if (a == null || b == null) b else a + (b - a) * k
        glide = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = ms
            interpolator = DecelerateInterpolator()
            addUpdateListener { val k = it.animatedValue as Float; simple.snapshot = to.copy(powerKw = mix(from.powerKw, to.powerKw, k), consPer100 = mix(from.consPer100, to.consPer100, k)) }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        glide?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        // Solid, so that nothing of the car's own navigation page is seen through
        canvas.drawColor(CLUSTER_BG)
        val side = minOf(width, height)
        if (gaugeKind != ClusterGaugeKind.CHARGING || side <= 0) return
        canvas.save()
        canvas.translate(width / 2f, height / 2f)
        // The arc and what is written in it are 162 × 139 around (130, 114.5): as large as the square allows
        val k = side / ClusterPolicy.SIDE_PX.toFloat() * (ClusterPolicy.SIDE_PX - 8f) / 162f
        canvas.scale(k, k); canvas.translate(-130f, -114.5f)
        drawCharge(canvas, snapshot)
        canvas.restore()
    }

    // ── The charge ──

    private val arc = RectF(56f, 52f, 204f, 200f)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeWidth = 13f }
    private val words = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; fontFeatureSettings = "tnum" }
    private val bold = Typeface.create("sans-serif-medium", Typeface.BOLD)
    private val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val regular = Typeface.create("sans-serif", Typeface.NORMAL)

    private fun drawCharge(c: Canvas, s: ClusterSnapshot) {
        line.color = TRACK; c.drawArc(arc, 145f, 250f, false, line)
        val soc = s.gauge.socPercent; val kw = s.gauge.powerKw
        val charged = ((soc ?: 0f) / 100f).coerceIn(0f, 1f)
        if (charged > 0.005f) { line.color = CHARGE; c.drawArc(arc, 145f, 250f * charged, false, line) }
        fun write(text: String, y: Float, size: Float, colour: Int, face: Typeface) { words.typeface = face; words.textSize = size; words.color = colour; c.drawText(text, 130f, y, words) }
        write(when {
            soc == null -> "—"
            s.socExact -> String.format(locale, "%.1f%%", soc)
            else -> "${soc.roundToInt()}%"
        }, 134f, 38f, Color.WHITE, bold)
        write(when {
            s.chargeDone -> context.getString(R.string.cluster_charge_done)
            kw != null -> "+${ClusterPolicy.formatPower(abs(kw), locale)} kW"
            else -> "—"
        }, 156f, 15f, CHARGE, medium)
        if (!s.chargeDone) s.chargeRemainMin?.let { write(remaining(it), 176f, 13f, Color.WHITE, regular) }
    }

    private fun remaining(minutes: Int): String =
        if (minutes >= 60) context.getString(R.string.cluster_dur_hm, minutes / 60, minutes % 60) else context.getString(R.string.cluster_dur_m, minutes)

    companion object {
        /** The side of the pane drawn for the cluster's 260 px: its smallest texts are 14 px high there. */
        const val PANE = 371f

        /** [draw] on the instruments' black, as in a small pane of [PANE] brought to the square's size: this also hides the car's tile underneath. */
        internal inline fun pane(c: Canvas, width: Int, height: Int, draw: (side: Float) -> Unit) {
            c.drawColor(CLUSTER_BG)
            val side = minOf(width, height); if (side <= 0) return
            c.save(); c.translate((width - side) / 2f, (height - side) / 2f); c.scale(side / PANE, side / PANE)
            draw(PANE)
            c.restore()
        }

        /** The backlit black of the MG4's 7" instruments. */
        const val CLUSTER_BG: Int = 0xFF0C0C0C.toInt()
        private const val TRACK = 0xFF232833.toInt()
        private const val CHARGE = 0xFF2EDF86.toInt()
    }
}
