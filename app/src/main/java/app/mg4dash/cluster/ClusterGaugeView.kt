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
import androidx.core.graphics.ColorUtils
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

    /** Dimmed for the night: what was asked, and where the fade to it is. */
    private var dim = NightDim.OFF
    private var veil = 0f
    private var fade: ValueAnimator? = null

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
        dimTo(snap.dim, if (isAttachedToWindow && animateMs > 0L) FADE_MS else 0L)
        dial.visibility = if (kind == ClusterGaugeKind.DRIFT_POWER) View.VISIBLE else View.GONE
        simple.visibility = if (kind.simple != null) View.VISIBLE else View.GONE
        when {
            kind == ClusterGaugeKind.DRIFT_POWER -> bindDial(snap, still = animateMs <= 0L)
            kind.simple != null -> bindSimple(kind.simple, snap, if (same && isAttachedToWindow) animateMs else 0L)
        }
        invalidate()
    }

    /** Fades to [to] in [ms]: the eyes follow, and nothing flashes on the instruments. */
    private fun dimTo(to: NightDim, ms: Long) {
        if (to == dim && (ms > 0L || fade?.isRunning != true)) return
        dim = to
        fade?.cancel(); fade = null
        val veilWas = veil; val glowWas = dial.glow
        fun at(k: Float) { veil = veilWas + (to.veil - veilWas) * k; dial.glow = glowWas + (to.glow - glowWas) * k; invalidate() }
        if (ms <= 0L) return at(1f)
        fade = ValueAnimator.ofFloat(0f, 1f).apply { duration = ms; addUpdateListener { at(it.animatedValue as Float) }; start() }
    }

    /** Over everything, whichever the gauge: the black stays the instruments' own, and all the rest goes towards it. */
    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (veil > 0f) canvas.drawColor(ColorUtils.setAlphaComponent(CLUSTER_BG, (veil * 255f).roundToInt()))
    }

    private fun bindDial(s: ClusterSnapshot, still: Boolean) {
        if (trip != EnergyMonitor.tripSeq) { if (trip >= 0) dial.resetSessionPeaks(); trip = EnergyMonitor.tripSeq }
        val theme = s.driftTheme ?: DriftGaugeThemes.design(DriftGaugeThemes.ModeLayout.NORMAL_ARC)
        val asked = s.scale to DriftGaugeMath.VoltageRange.forModel(s.batteryModel)
        if (still || asked != scales) { scales = asked; dial.powerScale = asked.first; dial.voltageRange = asked.second }
        val telemetry = DriftGaugeMath.DriftGaugeTelemetry(
            kw = s.powerKw,
            volts = s.packVolts,
            amps = s.packAmps,
            consPer100 = s.consPer100 ?: s.tripAvgPer100,
            tripAvgPer100 = s.tripAvgPer100,
            plugged = s.charging || s.chargeDone,
            charging = s.charging,
            speedKmh = s.speedKmh,
        )
        if (still) {
            dial.setThemeForTest(theme)
            dial.setSnapshotForTest(telemetry, peakDrawKw = (s.powerKw ?: 0f).coerceAtLeast(0f))
        } else {
            dial.staticForTest = false
            dial.setTheme(theme)
            dial.updateTelemetry(telemetry)
        }
    }

    private fun bindSimple(kind: GaugeKind, to: ClusterSnapshot, ms: Long) {
        val from = simple.snapshot
        simple.kind = kind
        to.driftTheme?.let { simple.theme = it }
        simple.maxKw = to.scale.peakKw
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
        fade?.end()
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
        val charged = ((s.socPercent ?: 0f) / 100f).coerceIn(0f, 1f)
        if (charged > 0.005f) { line.color = CHARGE; c.drawArc(arc, 145f, 250f * charged, false, line) }
        fun write(text: String, y: Float, size: Float, colour: Int, face: Typeface) { words.typeface = face; words.textSize = size; words.color = colour; c.drawText(text, 130f, y, words) }
        write(when {
            s.socPercent == null -> "—"
            s.socExact -> String.format(locale, "%.1f%%", s.socPercent)
            else -> "${s.socPercent.roundToInt()}%"
        }, 134f, 38f, Color.WHITE, bold)
        write(when {
            s.chargeDone -> context.getString(R.string.cluster_charge_done)
            s.powerKw != null -> "+${ClusterPolicy.formatPower(abs(s.powerKw), locale)} kW"
            else -> "—"
        }, 156f, 15f, CHARGE, medium)
        if (!s.chargeDone) s.chargeRemainMin?.let { write(remaining(it), 176f, 13f, Color.WHITE, regular) }
    }

    private fun remaining(minutes: Int): String =
        if (minutes >= 60) context.getString(R.string.cluster_dur_hm, minutes / 60, minutes % 60) else context.getString(R.string.cluster_dur_m, minutes)

    companion object {
        /** The backlit black of the MG4's 7" instruments. */
        const val CLUSTER_BG: Int = 0xFF0C0C0C.toInt()
        private const val FADE_MS = 1_200L
        private const val TRACK = 0xFF232833.toInt()
        private const val CHARGE = 0xFF2EDF86.toInt()
    }
}
