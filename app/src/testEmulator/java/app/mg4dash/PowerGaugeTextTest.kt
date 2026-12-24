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
import app.mg4dash.ui.Gauge
import app.mg4dash.ui.GaugeLook
import app.mg4dash.ui.GaugePlace
import app.mg4dash.ui.ColourTheme
import app.mg4dash.ui.GaugeSet
import app.mg4dash.ui.SimpleDrivingPage
import app.mg4dash.ui.Strip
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
 * another or out of the gauge, and readable colours; every dial in every language and theme.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [28], qualifiers = "en-w1920dp-h720dp-land-mdpi")
class PowerGaugeTextTest {
    private class Written(val text: String, val sp: Float, val box: RectF, val color: Int)

    private class Recorder(bitmap: Bitmap, private val density: Float) : Canvas(bitmap) {
        val written = mutableListOf<Written>()
        override fun drawText(text: String, x: Float, y: Float, paint: Paint) {
            if (text.isEmpty()) return
            val b = Rect(); paint.getTextBounds(text, 0, text.length, b)
            val w = paint.measureText(text)
            val left = when (paint.textAlign) { Paint.Align.CENTER -> x - w / 2; Paint.Align.RIGHT -> x - w; else -> x }
            // Where it lands and how big, the gauge's own scaling included
            val box = RectF(left, y + b.top, left + w, y + b.bottom); @Suppress("DEPRECATION") matrix.mapRect(box)
            @Suppress("DEPRECATION") written += Written(text, matrix.mapRadius(paint.textSize) / density, box, paint.color)
            super.drawText(text, x, y, paint)
        }
    }

    private fun check() {
        val bad = linkedSetOf<String>()
        for (light in listOf(false, true)) {
            val prefs = Prefs(RuntimeEnvironment.getApplication())
            prefs.raw.edit().clear().putBoolean("tutorial_shortcuts_seen", true).commit()
            choose(prefs, Gauge.ARC, listOf(Gauge.ARC, Gauge.CONSUMPTION))
            prefs.homeStyle = 1; prefs.themeMode = if (light) 2 else 1; prefs.themeStyle = if (light) 1 else 2
            val c = Robolectric.buildActivity(VehicleActivity::class.java).setup().visible()
            try {
                val root = c.get().window.decorView
                repeat(3) { ClimatePageBench.layout(root) }
                val page = gauges(root)!!
                // Their tab's name, whole in every language
                val tab = ClimatePageBench.all(root).filterIsInstance<android.widget.TextView>().single { it.isShown && it.text.toString() == root.context.getString(R.string.sg_gauges) }
                if (tab.layout.getEllipsisCount(0) > 0 || tab.textSize < 19.9f) bad += "tab ${tab.text}: cut, or ${tab.textSize}"
                val density = page.resources.displayMetrics.scaledDensity
                dials(page, density, bad)
                charging(page, density, bad)
                page.spot.now = Gauge.CONSUMPTION; page.refreshOptions(); simple(gauges(root)!!, density, bad)
            } finally { c.pause().stop().destroy() }
        }
        cluster(bad)
        assertTrue("${bad.size}:\n" + bad.take(60).joinToString("\n"), bad.isEmpty())
    }

    /** The same gauges in the 7" cluster's square: smaller, still nothing cut, over something else or under 14 px. */
    private fun cluster(bad: MutableSet<String>) {
        val tile = app.mg4dash.cluster.ClusterGaugeView(RuntimeEnvironment.getApplication()).at(260, 260)
        for (g in Gauge.entries) for (strip in STRIPS) for (kw in listOf(null, -48.4f, 0f, 13f, 148.6f)) {
            tile.bind(g.onCluster, sample(kw).copy(packVolts = 374f, packAmps = (kw ?: 0f) * 2.67f, speedKmh = 80f, driveMode = 3, driftTheme = GaugeLook().with(g, strip.first).withPeak(g, strip.second).theme(g, 3)), animateMs = 0L)
            if (g.dial) tile.dial.setSnapshotForTest(DriftGaugeTelemetry(kw = kw, amps = (kw ?: 0f) * 2.67f, consPer100 = if ((kw ?: 0f) < 0) -12.4f else 16.4f, tripAvgPer100 = 15.6f, speedKmh = 80f), peakDrawKw = 148f)
            val at = "cluster $g $strip $kw"; val texts = solid(draw(tile, 1f, at, bad))
            assertTrue("$at: ${texts.map { it.text }}", texts.size >= 3)
            rules(texts, tile, at, bad, sp = 13.9f)
        }
        // Not one to choose, still one to show
        tile.bind(app.mg4dash.cluster.ClusterGaugeKind.TYRES, sample(13f).copy(driftTheme = GaugeLook().theme(Gauge.ARC, 3)), animateMs = 0L)
        solid(draw(tile, 1f, "cluster tyres", bad)).let { assertTrue("${it.map { t -> t.text }}", it.size >= 8); rules(it, tile, "cluster tyres", bad, sp = 13.9f) }
    }

    private fun exact(w: Int) = android.view.View.MeasureSpec.makeMeasureSpec(w, android.view.View.MeasureSpec.EXACTLY)
    private fun <T : android.view.View> T.at(w: Int, h: Int) = apply { measure(exact(w), exact(h)); layout(0, 0, w, h) }

    /**
     * A gauge looks on the cluster as it does on a side: the same drawing in the same room, whatever its colours. What differs is
     * the background of the page, and the few words moved or left out: far less than from one gauge to another.
     */
    @Test fun sameOnTheCluster() {
        val ctx = RuntimeEnvironment.getApplication(); val n = 20; val space = app.mg4dash.ui.DriftPowerGaugeView.CLUSTER_SPACE.toInt()
        val dial = app.mg4dash.ui.DriftPowerGaugeView(ctx).at(space, space); val simple = app.mg4dash.ui.SimpleGaugeView(ctx).at(space, space); val tile = app.mg4dash.cluster.ClusterGaugeView(ctx).at(260, 260)
        fun squares(v: android.view.View): List<Int> {
            val bmp = Bitmap.createBitmap(260, 260, Bitmap.Config.ARGB_8888).apply { eraseColor(app.mg4dash.cluster.ClusterGaugeView.CLUSTER_BG) }
            v.draw(Canvas(bmp).apply { scale(260f / v.width, 260f / v.height) }); val side = 260 / n
            return List(n * n) { i ->
                val px = IntArray(side * side); bmp.getPixels(px, 0, side, i % n * side, i / n * side, side, side)
                android.graphics.Color.rgb(px.sumOf { it shr 16 and 255 } / px.size, px.sumOf { it shr 8 and 255 } / px.size, px.sumOf { it and 255 } / px.size)
            }.also { bmp.recycle() }
        }
        val bad = mutableListOf<String>()
        for (c in ColourTheme.entries) {
            val sides = LinkedHashMap<Gauge, List<Int>>(); val tiles = LinkedHashMap<Gauge, List<Int>>()
            for (g in Gauge.entries) {
                val theme = GaugeLook().with(c).theme(g, 3); val snap = sample(64f).copy(packVolts = 374f, packAmps = 171f, speedKmh = 80f, driftTheme = theme)
                tile.bind(g.onCluster, snap, animateMs = 0L)
                val side = if (g.dial) dial.apply { energy = snap.energy; setThemeForTest(theme); setSnapshotForTest(DriftGaugeTelemetry(kw = 64f, amps = 171f, consPer100 = snap.consPer100, tripAvgPer100 = snap.tripAvgPer100, speedKmh = 80f), peakDrawKw = 64f) }
                    else simple.apply { kind = g.kind; this.theme = theme; snapshot = snap }
                sides[g] = squares(side); tiles[g] = squares(tile)
            }
            fun off(a: List<Int>, b: List<Int>) = a.zip(b) { x, y -> listOf(16, 8, 0).sumOf { kotlin.math.abs((x shr it and 255) - (y shr it and 255)) } / 3 }.average()
            for ((g, shown) in tiles) {
                val own = off(sides.getValue(g), shown); val (other, least) = sides.filterKeys { it != g }.mapValues { off(it.value, shown) }.minByOrNull { it.value }!!
                println("same $g $c $own $other $least")
                // Of 255. Two dials can differ by their colours only, and be the same in others
                if (own > 12.0 || own > least + 0.5) bad += "$g $c: $own, and $least from $other"
            }
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    private fun rules(texts: List<Written>, g: android.view.View, at: String, bad: MutableSet<String>, sp: Float = 19.9f) {
        for (w in texts) {
            if (w.sp < sp) bad += "$at: '${w.text}' ${w.sp} sp"
            if (w.text.endsWith("…")) bad += "$at: '${w.text}' cut"
            if (w.box.left < 0 || w.box.top < 0 || w.box.right > g.width || w.box.bottom > g.height) bad += "$at: '${w.text}' out ${w.box}"
        }
        for (i in texts.indices) for (j in 0 until i) if (texts[i].text != texts[j].text && RectF.intersects(texts[i].box, texts[j].box)) bad += "$at: '${texts[i].text}' ${texts[i].box} over '${texts[j].text}' ${texts[j].box}"
    }

    private fun solid(texts: List<Written>) = texts.filter { android.graphics.Color.alpha(it.color) > 200 }

    /** Every dial. Each text against the colour really under it: a face may be light. */
    private fun dials(page: SimpleDrivingPage, density: Float, bad: MutableSet<String>) {
        val g = page.gauge
        for (dial in Gauge.DIALS) for (strip in STRIPS) for (kw in listOf(-48.4f, 0f, 13f, 148.6f)) {
            pose(page, dial, kw, look = GaugeLook().with(dial, strip.first).withPeak(dial, strip.second)); g.energy = sample(kw).energy
            val at = "$dial $strip $kw"
            val texts = solid(draw(g, density, at, bad))
            assertTrue("$at: ${texts.map { it.text }}", texts.size >= 3)
            rules(texts, g, at, bad)
        }
    }

    /** Charging, said in words on every dial. */
    private fun charging(page: SimpleDrivingPage, density: Float, bad: MutableSet<String>) {
        val g = page.gauge; val word = g.context.getString(R.string.charge_btn)
        for (dial in Gauge.DIALS) for (kw in listOf(-7.2f, -138.4f)) {
            g.setThemeForTest(GaugeLook().theme(dial, 3))
            g.setSnapshotForTest(DriftGaugeTelemetry(kw = kw, amps = kw * 2.57f, consPer100 = 16.4f, tripAvgPer100 = 15.6f, plugged = true, charging = true))
            val at = "charging $dial $kw"
            val texts = solid(draw(g, density, at, bad))
            if (texts.none { word in it.text }) bad += "$at: not said in ${texts.map { it.text }}"
            rules(texts, g, at, bad)
        }
    }

    /** The same rules for the simple gauges, in their longest values. */
    private fun simple(page: SimpleDrivingPage, density: Float, bad: MutableSet<String>) {
        val g = page.simple
        assertTrue("shown on the other side", g.isShown && g.width > 300)
        for (gauge in Gauge.entries.filter { !it.dial }) for (strip in STRIPS) for (kw in listOf(null, -48.4f, 148.6f)) {
            g.kind = gauge.kind; g.theme = GaugeLook().with(gauge, strip.first).withPeak(gauge, strip.second).theme(gauge, 3); g.snapshot = sample(kw)
            val texts = draw(g, density, "$gauge $kw", bad)
            assertTrue("$gauge $strip $kw", texts.size >= 3)
            rules(texts, g, "$gauge $strip $kw", bad)
        }
    }

    /** All the colours on all the gauges, on the page and on the cluster: what is written is read. The language changes nothing here. */
    @Test fun everyColour() {
        val bad = linkedSetOf<String>()
        val ctx = RuntimeEnvironment.getApplication()
        val dial = app.mg4dash.ui.DriftPowerGaugeView(ctx).at(588, 584); val simple = app.mg4dash.ui.SimpleGaugeView(ctx).at(588, 584); val tile = app.mg4dash.cluster.ClusterGaugeView(ctx).at(260, 260)
        for (g in Gauge.entries) for (c in ColourTheme.entries) for ((mode, kw) in listOf(4 to 148.6f, 7 to -48.4f)) {
            val theme = GaugeLook().with(c).theme(g, mode); val at = "$g $c mode $mode"
            if (g.dial) {
                dial.setThemeForTest(theme)
                dial.setSnapshotForTest(DriftGaugeTelemetry(kw = kw, amps = kw * 2.67f, consPer100 = 16.4f, tripAvgPer100 = 15.6f, speedKmh = 80f))
                draw(dial, 1f, at, bad)
            } else { simple.kind = g.kind; simple.theme = theme; simple.snapshot = sample(kw); draw(simple, 1f, at, bad) }
            tile.bind(g.onCluster, sample(kw).copy(packVolts = 374f, packAmps = kw * 2.67f, speedKmh = 80f, driveMode = mode, driftTheme = theme), animateMs = 0L)
            val written = draw(tile, 1f, "cluster $at", bad)
            assertTrue("cluster $at", written.isNotEmpty())
            for (w in written) if (w.box.left < 0 || w.box.top < 0 || w.box.right > 260 || w.box.bottom > 260) bad += "cluster $at: '${w.text}' out ${w.box}"
        }
        assertTrue("${bad.size}:\n" + bad.take(60).joinToString("\n"), bad.isEmpty())
    }

    /** What is written on [g], drawn on its page; with [bad], each text is also held against the colour really under it. */
    private fun draw(g: android.view.View, density: Float, at: String = "", bad: MutableSet<String>? = null): List<Written> {
        val bmp = Bitmap.createBitmap(g.width, g.height, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(app.mg4dash.ui.Themes.color(g.context, R.color.bg_bottom) or (0xFF shl 24))
        val texts = Recorder(bmp, density).also { g.draw(it) }.written
        if (bad != null) for (w in texts) if (android.graphics.Color.alpha(w.color) > 200) {
            // The middle one: a mark or the hand may cross the figure
            val by = if (g.width < 300) 1 else 2
            val under = (0..12).flatMap { i -> listOf(w.box.top - by, w.box.bottom + by).map { y -> bmp.getPixel((w.box.left + w.box.width() * i / 12f).toInt().coerceIn(0, g.width - 1), y.toInt().coerceIn(0, g.height - 1)) } }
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
        /** The whole room, then what the small graphs leave: the one with something written stands for them all. */
        private val STRIPS = listOf(Strip.OFF to false, Strip.OFF to true, Strip.BATTERY to false, Strip.BATTERY to true)

        /** [gauge] on the Tyres tab, first of [all]; null: none there. */
        fun choose(prefs: Prefs, gauge: Gauge?, all: List<Gauge> = listOfNotNull(gauge)) = GaugeSet(prefs).run {
            gauges = all; places = setOfNotNull(GaugePlace.TYRES.takeIf { gauge != null }); if (gauge != null) spot(GaugePlace.TYRES).now = gauge
        }

        /** The gauges of the Tyres tab. */
        fun gauges(root: android.view.View): SimpleDrivingPage? {
            repeat(3) { ClimatePageBench.layout(root) }
            return ClimatePageBench.all(root).filterIsInstance<SimpleDrivingPage>().singleOrNull()
        }

        fun sample(kw: Float?) = ClusterSnapshot(powerKw = kw, energy = app.mg4dash.energy.DriveEnergy.demo(9_800L, app.mg4dash.ui.DriftGaugeMath::demoKw).let { e -> if (kw == null) e.copy(nowPer100 = null) else e.copy(nowPer100 = if (kw < 0f) -12.4f else 28.6f) }, battery12V = 13.4f, socPercent = 76f, rangeKm = 284, tripAvgPer100 = 15.6f,
            consPer100 = kw?.let { if (it < 0) -12.4f else 16.4f },
            tyres = List(4) { ClusterTyre(250, "2.5", 22, if (it == 3) ClusterTyreAlert.LOW else ClusterTyreAlert.NORMAL) })

        /** [gauge] of [page] still, at [kw]. */
        fun pose(page: SimpleDrivingPage, gauge: Gauge, kw: Float, mode: Int = 3, look: GaugeLook = GaugeLook()) {
            page.gauge.setThemeForTest(look.theme(gauge, mode))
            page.simple.snapshot = sample(kw)
            page.gauge.setSnapshotForTest(
                DriftGaugeTelemetry(kw = kw, amps = kw * 2.67f, consPer100 = if (kw < 0) -12.4f else 16.4f, tripAvgPer100 = 15.6f, speedKmh = 80f),
                peakDrawKw = 148f,
            )
        }
    }
}
