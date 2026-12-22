package app.mg4dash

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import androidx.core.graphics.ColorUtils
import app.mg4dash.cluster.ClusterSnapshot
import app.mg4dash.cluster.ClusterTyre
import app.mg4dash.cluster.ClusterTyreAlert
import app.mg4dash.pages.VehicleActivity
import app.mg4dash.system.Prefs
import app.mg4dash.ui.DriftGaugeMath.DriftGaugeTelemetry
import app.mg4dash.ui.DriftGaugeMath.GaugeConsSource
import app.mg4dash.ui.DriftGaugeMath.PowerUnit
import app.mg4dash.ui.DriftGaugeThemes
import app.mg4dash.ui.DriftGaugeThemes.ModeLayout
import app.mg4dash.ui.GaugeKind
import app.mg4dash.ui.GaugeLooks
import app.mg4dash.ui.GaugePart
import app.mg4dash.ui.SimpleDrivingPage
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The rules of the Vehicle page on the power gauge, texts drawn on the dial included: nothing under 20 sp, no text over
 * another or out of the gauge, and readable colours; in every language, drive mode, unit, theme, with and without the voltage.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [28], qualifiers = "en-w1920dp-h720dp-land-mdpi")
class PowerGaugeTextTest {
    private class Written(val text: String, val sp: Float, val box: RectF, val color: Int)

    private class Recorder(bitmap: Bitmap, private val density: Float) : Canvas(bitmap) {
        val written = mutableListOf<Written>()
        override fun drawText(text: String, x: Float, y: Float, paint: Paint) {
            val b = Rect(); paint.getTextBounds(text, 0, text.length, b)
            val w = paint.measureText(text)
            val left = when (paint.textAlign) { Paint.Align.CENTER -> x - w / 2; Paint.Align.RIGHT -> x - w; else -> x }
            written += Written(text, paint.textSize / density, RectF(left, y + b.top, left + w, y + b.bottom), paint.color)
            super.drawText(text, x, y, paint)
        }
    }

    private fun check() {
        val bad = linkedSetOf<String>()
        for (light in listOf(false, true)) {
            val prefs = Prefs(RuntimeEnvironment.getApplication())
            prefs.raw.edit().clear().putBoolean("tutorial_shortcuts_seen", true).putBoolean("simple_gauge", true).putBoolean("simple_gauge_shift", true).commit()
            prefs.homeStyle = 1; prefs.themeMode = if (light) 2 else 1; prefs.themeStyle = if (light) 1 else 2
            val c = Robolectric.buildActivity(VehicleActivity::class.java).setup().visible()
            try {
                val root = c.get().window.decorView
                repeat(3) { ClimatePageBench.layout(root) }
                val page = openTabs(root).first()
                val density = page.resources.displayMetrics.scaledDensity
                val g = page.gauge
                for (mode in listOf(6, 2, 3, 4, 7)) for (hv in listOf(false, true)) for (unit in PowerUnit.entries)
                    for (kw in listOf(-48f, 0f, 13f, 148f)) for (src in GaugeConsSource.entries) {
                        g.showHvGauge = hv; g.powerUnit = unit
                        pose(page, mode, kw, src)
                        val at = "mode $mode hv $hv $unit $kw $src"
                        for (w in draw(g, density)) {
                            if (w.sp < 19.9f) bad += "$at: '${w.text}' ${w.sp} sp"
                            if (w.box.left < 0 || w.box.top < 0 || w.box.right > g.width || w.box.bottom > g.height) bad += "$at: '${w.text}' out ${w.box}"
                        }
                        val texts = draw(g, density, at, bad).filter { android.graphics.Color.alpha(it.color) > 200 }
                        for (i in texts.indices) for (j in 0 until i) if (texts[i].text != texts[j].text && RectF.intersects(texts[i].box, texts[j].box))
                            bad += "$at: '${texts[i].text}' ${texts[i].box} over '${texts[j].text}' ${texts[j].box}"
                    }
                simple(openTabs(root).last(), density, bad)
                classic(page, density, bad)
            } finally { c.pause().stop().destroy() }
        }
        assertTrue("${bad.size}:\n" + bad.take(60).joinToString("\n"), bad.isEmpty())
    }

    /** The same rules for the simple gauges, in their longest values, whatever the look. */
    private fun simple(page: SimpleDrivingPage, density: Float, bad: MutableSet<String>) {
        val g = page.simple
        assertTrue("shown on the other side", g.isShown && g.width > 300)
        for (look in GaugeLooks.PRESETS) for (kind in GaugeKind.entries - GaugeKind.DIAL) for (kw in listOf(null, -48.4f, 148.6f)) for (unit in PowerUnit.entries) {
            g.kind = kind; g.theme = look.look.resolve(3)
            g.snapshot = sample(kw, unit)
            val at = "simple $kind $kw $unit ${g.resources.getResourceEntryName(look.nameRes)}"
            val texts = draw(g, density, at, bad)
            assertTrue(at, texts.size >= if (kind == GaugeKind.TYRES) 5 else 4)
            for (w in texts) {
                if (w.sp < 19.9f) bad += "$at: '${w.text}' ${w.sp} sp"
                if (w.text.endsWith("…")) bad += "$at: '${w.text}' cut"
                if (w.box.left < 0 || w.box.top < 0 || w.box.right > g.width || w.box.bottom > g.height) bad += "$at: '${w.text}' out ${w.box}"
            }
            for (i in texts.indices) for (j in 0 until i) if (RectF.intersects(texts[i].box, texts[j].box)) bad += "$at: '${texts[i].text}' ${texts[i].box} over '${texts[j].text}' ${texts[j].box}"
        }
    }

    /** The same for the classic dials: each text against the colour really under it, a face may be light. */
    private fun classic(page: SimpleDrivingPage, density: Float, bad: MutableSet<String>) {
        val g = page.gauge
        for (look in GaugeLooks.CLASSICS) for (layout in ModeLayout.entries.filter { it.classic }) for (hv in listOf(false, true)) for (unit in PowerUnit.entries) for (kw in listOf(-48.4f, 0f, 148.6f)) {
            g.showHvGauge = hv; g.powerUnit = unit
            pose(page, 3, kw); g.setThemeForTest(look.look.with(GaugePart.LAYOUT, layout.id).resolve(3).copy(fxLevel = DriftGaugeThemes.FxLevel.OFF))
            val at = "$layout ${g.resources.getResourceEntryName(look.nameRes)} hv $hv $unit $kw"
            val texts = draw(g, density, at, bad)
            assertTrue(at, texts.size >= 7)
            for (w in texts) {
                if (w.sp < 19.9f) bad += "$at: '${w.text}' ${w.sp} sp"
                if (w.box.left < 0 || w.box.top < 0 || w.box.right > g.width || w.box.bottom > g.height) bad += "$at: '${w.text}' out ${w.box}"
            }
            for (i in texts.indices) for (j in 0 until i) if (RectF.intersects(texts[i].box, texts[j].box)) bad += "$at: '${texts[i].text}' ${texts[i].box} over '${texts[j].text}' ${texts[j].box}"
        }
    }

    /** What is written on [g], drawn on its page; with [bad], each text is also held against the colour really under it. */
    private fun draw(g: android.view.View, density: Float, at: String = "", bad: MutableSet<String>? = null): List<Written> {
        val bmp = Bitmap.createBitmap(g.width, g.height, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(app.mg4dash.ui.Themes.color(g.context, R.color.bg_bottom) or (0xFF shl 24))
        val texts = Recorder(bmp, density).also { g.draw(it) }.written
        if (bad != null) for (w in texts) if (android.graphics.Color.alpha(w.color) > 200) {
            // The middle one: a mark or the hand may cross the figure
            val under = (0..12).flatMap { i -> listOf(w.box.top - 2, w.box.bottom + 2).map { y -> bmp.getPixel((w.box.left + w.box.width() * i / 12f).toInt().coerceIn(0, g.width - 1), y.toInt().coerceIn(0, g.height - 1)) } }
                .map { it or (0xFF shl 24) }.sortedBy { ColorUtils.calculateLuminance(it) }.let { it[it.size / 2] }
            if (ColorUtils.calculateContrast(w.color or (0xFF shl 24), under) < 2.9) bad += "$at: '${w.text}' ${Integer.toHexString(w.color)} contrast on ${Integer.toHexString(under)}"
        }
        bmp.recycle()
        return texts
    }

    @Test fun en() = check()
    @Config(qualifiers = "fr-w1920dp-h720dp-land-mdpi") @Test fun fr() = check()
    @Config(qualifiers = "de-w1920dp-h720dp-land-mdpi") @Test fun de() = check()
    @Config(qualifiers = "es-w1920dp-h720dp-land-mdpi") @Test fun es() = check()
    @Config(qualifiers = "it-w1920dp-h720dp-land-mdpi") @Test fun it() = check()
    @Config(qualifiers = "nl-w1920dp-h720dp-land-mdpi") @Test fun nl() = check()
    @Config(qualifiers = "tr-w1920dp-h720dp-land-mdpi") @Test fun tr() = check()
    @Config(qualifiers = "cs-w1920dp-h720dp-land-mdpi") @Test fun cs() = check()
    @Config(qualifiers = "el-w1920dp-h720dp-land-mdpi") @Test fun el() = check()

    companion object {
        /** The Gauge tab opened on each side: the driver's gauge first. */
        fun openTabs(root: android.view.View): List<SimpleDrivingPage> {
            val name = root.context.getString(R.string.sg_tab)
            ClimatePageBench.all(root).filter { it.isClickable && it.contentDescription == name }.forEach { it.performClick() }
            repeat(3) { ClimatePageBench.layout(root) }
            return ClimatePageBench.all(root).filterIsInstance<SimpleDrivingPage>()
        }

        fun sample(kw: Float?, unit: PowerUnit = PowerUnit.KW) = ClusterSnapshot(powerKw = kw, battery12V = 13.4f, socPercent = 76f, rangeKm = 284, tripAvgPer100 = 15.6f,
            consPer100 = kw?.let { if (it < 0) -12.4f else 16.4f }, powerUnit = unit,
            tyres = List(4) { ClusterTyre(250, "2.5", 22, if (it == 3) ClusterTyreAlert.LOW else ClusterTyreAlert.NORMAL) })

        /** The dial still, at [kw]. */
        fun pose(page: SimpleDrivingPage, mode: Int, kw: Float, src: GaugeConsSource = GaugeConsSource.INSTANT) {
            page.gauge.setThemeForTest(DriftGaugeThemes.resolve(mode).copy(fxLevel = DriftGaugeThemes.FxLevel.OFF))
            page.simple.snapshot = sample(kw)
            page.gauge.setSnapshotForTest(
                DriftGaugeTelemetry(kw = kw, volts = 374.2f, amps = kw * 2.67f, consPer100 = if (kw < 0) -12.4f else 16.4f, tripAvgPer100 = 15.6f, consSource = src, speedKmh = 80f),
                holdDrawKw = 148f, peakDrawKw = 148f, minVolts = 338f, restVolts = 398f,
            )
        }
    }
}
