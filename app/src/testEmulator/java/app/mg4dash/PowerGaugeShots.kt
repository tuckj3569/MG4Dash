package app.mg4dash

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import app.mg4dash.pages.VehicleActivity
import app.mg4dash.system.Prefs
import app.mg4dash.ui.DriftGaugeThemes
import app.mg4dash.ui.Gauge
import org.junit.Test
import org.junit.experimental.categories.Category
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.concurrent.TimeUnit

/** The Vehicle page without the gauge, with its two tabs just added, then with every gauge open; the cluster's; the popup that chooses them. */
@Category(Screenshot::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [28], qualifiers = "en-w1920dp-h720dp-land-mdpi")
class PowerGaugeShots {
    private val dir = File("build/screenshots/power-gauge").apply { mkdirs() }

    /** A minute and a half in town, a pull, and back. */
    private val stops = listOf(0 to 4f, 8 to 38f, 14 to 24f, 30 to 27f, 36 to 9f, 41 to -28f, 47 to -6f, 52 to 0f, 58 to 0f, 63 to 88f, 68 to 146f, 73 to 62f, 80 to 31f, 96 to 34f, 101 to 12f, 106 to -46f, 111 to -18f, 114 to 8f, 119 to 64f)
    private fun drive(s: Int): Float { val i = stops.indexOfLast { it.first <= s }.coerceAtMost(stops.size - 2); val (a, x) = stops[i]; val (b, y) = stops[i + 1]; val k = (s - a).toFloat() / (b - a); return x + (y - x) * k * k * (3 - 2 * k) + 1.6f * kotlin.math.sin(s * 1.9f) }

    private fun shot(name: String, light: Boolean, gauge: Gauge?, mode: Int = DriftGaugeThemes.MODE_NORMAL, tyres: Boolean = false) {
        val prefs = Prefs(RuntimeEnvironment.getApplication())
        prefs.raw.edit().clear().putBoolean("tutorial_shortcuts_seen", true).commit()
        PowerGaugeTextTest.choose(prefs, gauge); if (tyres) app.mg4dash.ui.GaugeSet(prefs).spot(app.mg4dash.ui.GaugePlace.TYRES).onTyres = true
        prefs.homeStyle = 1; prefs.themeMode = if (light) 2 else 1; prefs.themeStyle = 2; prefs.barSide = 1
        val previous = ClimatePageBench.flow.value
        val state = ClimatePageBench.warm.copy(batteryPercent = 76, rangeKm = 284, driveMode = mode, regenLevel = 1, onePedal = 0, enduranceMode = 0)
        ClimatePageBench.flow.value = state
        val c = Robolectric.buildActivity(VehicleActivity::class.java).setup().visible()
        val root = c.get().window.decorView
        try {
            repeat(12) { ClimatePageBench.flow.value = state; ClimatePageBench.layout(root); Thread.sleep(60) }
            if (gauge != null && !tyres) PowerGaugeTextTest.gauges(root)!!.let { PowerGaugeTextTest.pose(it, gauge, if (mode == DriftGaugeThemes.MODE_ECO) 13f else 88f, mode) }
            shadowOf(Looper.getMainLooper()).idleFor(350, TimeUnit.MILLISECONDS)
            repeat(3) { ClimatePageBench.layout(root) }
            save("$name-${if (light) "light" else "dark"}", root)
        } finally { c.pause().stop().destroy(); ClimatePageBench.flow.value = previous }
    }

    private fun save(name: String, v: android.view.View) {
        val bitmap = Bitmap.createBitmap(1920, 720, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bitmap))
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }

    @Test fun usual() { for (light in listOf(false, true)) shot("0-usual", light, null) }
    @Test fun tyres() { for (light in listOf(false, true)) shot("0-on-the-tyres", light, Gauge.ARC, tyres = true) }
    @Test fun dials() { for ((i, g) in Gauge.DIALS.withIndex()) for (light in listOf(false, true)) shot("1-dial-$i-${g.id}", light, g) }
    @Test fun modes() { for ((i, m) in listOf(6, 2, 3, 4, 7).withIndex()) shot("2-mode-$i", false, if (i % 2 == 0) Gauge.DRIFT else Gauge.WAVES, mode = m) }
    @Test fun simple() { for (light in listOf(false, true)) for (g in Gauge.entries - Gauge.DIALS.toSet()) shot("3-simple-${g.id}", light, g) }

    /** Every gauge as on a side, brought to the same size, and under it as the 7" cluster shows it, pixel for pixel; then the cluster's in other colours. */
    @Test fun cluster() {
        val ctx = RuntimeEnvironment.getApplication()
        fun exact(w: Int) = android.view.View.MeasureSpec.makeMeasureSpec(w, android.view.View.MeasureSpec.EXACTLY)
        fun <T : android.view.View> T.at(w: Int) = apply { measure(exact(w), exact(w)); layout(0, 0, w, w) }
        val tile = app.mg4dash.cluster.ClusterGaugeView(ctx).at(260); val dial = app.mg4dash.ui.DriftPowerGaugeView(ctx).at(585); val simple = app.mg4dash.ui.SimpleGaugeView(ctx).at(585)
        for ((name, kw) in listOf("power" to 88.4f, "regen" to -32.4f)) for ((part, gauges) in Gauge.entries.chunked(8).withIndex()) {
            val sheet = Bitmap.createBitmap(270 * gauges.size, 270 * 3, Bitmap.Config.ARGB_8888); val c = Canvas(sheet); c.drawColor(0xFF666666.toInt())
            gauges.forEachIndexed { x, g -> for (y in 0..2) {
                val theme = app.mg4dash.ui.GaugeLook().with(if (y < 2) app.mg4dash.ui.ColourTheme.ORIGINAL else app.mg4dash.ui.ColourTheme.entries[1 + (x + part * 8) % 4]).theme(g, 3)
                val snap = PowerGaugeTextTest.sample(kw).copy(packVolts = 374f, packAmps = kw * 2.67f, speedKmh = 75f, driveMode = 3, driftTheme = theme)
                c.save(); c.translate(270f * x + 5, 270f * y + 5); c.clipRect(0, 0, 260, 260)
                if (y > 0) { tile.bind(g.onCluster, snap, animateMs = 0L); tile.draw(c) } else {
                    c.drawColor(app.mg4dash.cluster.ClusterGaugeView.CLUSTER_BG); c.scale(260f / 585, 260f / 585)
                    if (g.dial) dial.apply { setThemeForTest(theme); setSnapshotForTest(app.mg4dash.ui.DriftGaugeMath.DriftGaugeTelemetry(kw = kw, amps = kw * 2.67f, consPer100 = snap.consPer100, tripAvgPer100 = 15.6f, speedKmh = 75f), peakDrawKw = kw.coerceAtLeast(0f)) }.draw(c)
                    else simple.apply { kind = g.kind; this.theme = theme; snapshot = snap }.draw(c)
                }
                c.restore()
            } }
            File(dir, "8-cluster-$name-$part.png").outputStream().use { sheet.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    /** The Electric ring and the Liquid orb through a real-looking drive, at their real size: on a side, then in the cluster's square, in several themes. */
    @Test fun live() {
        val ctx = RuntimeEnvironment.getApplication(); val prefs = Prefs(ctx)
        fun exact(w: Int) = android.view.View.MeasureSpec.makeMeasureSpec(w, android.view.View.MeasureSpec.EXACTLY)
        for (g in listOf(Gauge.LIVE, Gauge.ORB)) for (look in listOf("side", "cluster")) {
            prefs.raw.edit().clear().putInt("home_style", 1).commit()
            val side = if (look == "cluster") 260 else 588
            val poses = listOf(119 to 0, 68 to 0, 106 to 0, 119 to 1, 68 to 2, 106 to 4)
            val sheet = Bitmap.createBitmap(side * 3, side * 2, Bitmap.Config.ARGB_8888); val c = Canvas(sheet)
            c.drawColor(app.mg4dash.ui.Themes.color(ctx, R.color.bg_bottom) or (0xFF shl 24))
            poses.forEachIndexed { i, (at, theme) ->
                val v = app.mg4dash.ui.SimpleGaugeView(ctx, cluster = look == "cluster").apply { measure(exact(side), exact(side)); layout(0, 0, side, side) }
                val kw = drive(at); val power = List(120) { val s = at - 119 + it; drive(Math.floorMod(s, 120)) }
                v.kind = g.kind; v.theme = app.mg4dash.ui.GaugeLook().with(app.mg4dash.ui.ColourTheme.entries[theme]).theme(g, 3)
                v.snapshot = PowerGaugeTextTest.sample(kw).let { it.copy(energy = it.energy.copy(power = power, powerAgeMs = 0, nowPer100 = kw / 0.82f)) }
                c.save(); c.translate(side * (i % 3f), side * (i / 3).toFloat()); c.clipRect(0, 0, side, side); v.draw(c); c.restore()
            }
            File(dir, "6-${g.id}-$look.png").outputStream().use { sheet.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    /** Every gauge with each small graph, on a side and on the cluster. */
    @Test fun strips() {
        val ctx = RuntimeEnvironment.getApplication(); val prefs = Prefs(ctx); prefs.raw.edit().clear().putInt("home_style", 1).commit()
        fun exact(w: Int) = android.view.View.MeasureSpec.makeMeasureSpec(w, android.view.View.MeasureSpec.EXACTLY)
        fun <T : android.view.View> T.at(w: Int) = apply { measure(exact(w), exact(w)); layout(0, 0, w, w) }
        val tile = app.mg4dash.cluster.ClusterGaugeView(ctx).at(260); val dial = app.mg4dash.ui.DriftPowerGaugeView(ctx).at(588); val simple = app.mg4dash.ui.SimpleGaugeView(ctx).at(588)
        for (peak in listOf(false, true)) for (cluster in listOf(false, true)) for ((part, gauges) in Gauge.entries.chunked(4).withIndex()) {
            val side = if (cluster) 260 else 588; val kinds = app.mg4dash.ui.Strip.entries
            val sheet = Bitmap.createBitmap((side + 8) * gauges.size, (side + 8) * kinds.size, Bitmap.Config.ARGB_8888); val c = Canvas(sheet); c.drawColor(0xFF666666.toInt())
            gauges.forEachIndexed { x, g -> kinds.forEachIndexed { y, k -> if (k in g.strips) {
                val theme = app.mg4dash.ui.GaugeLook().with(g, k).withPeak(g, peak).theme(g, 3); val snap = PowerGaugeTextTest.sample(64f).copy(packVolts = 374f, packAmps = 171f, speedKmh = 75f, driveMode = 3, driftTheme = theme)
                    .let { it.copy(energy = it.energy.copy(power = List(120) { s -> drive(s) }, volts = List(120) { s -> 392f - drive(s) * 0.16f }, powerAgeMs = 0, peak = app.mg4dash.energy.DrivePeak(148f, listOf(9f, 7f, 4f, 0f, 0f, 22f, 71f, 128f, 148f, 141f, 112f, 74f, 58f, 47f, 41f, 36f, 33f)))) }
                c.save(); c.translate((side + 8f) * x + 4, (side + 8f) * y + 4); c.clipRect(0, 0, side, side)
                c.drawColor(if (cluster) app.mg4dash.cluster.ClusterGaugeView.CLUSTER_BG else app.mg4dash.ui.Themes.color(ctx, R.color.bg_bottom) or (0xFF shl 24))
                if (cluster) { tile.bind(g.onCluster, snap, animateMs = 0L); tile.draw(c) }
                else if (g.dial) dial.apply { energy = snap.energy; setThemeForTest(theme); setSnapshotForTest(app.mg4dash.ui.DriftGaugeMath.DriftGaugeTelemetry(kw = 64f, amps = 171f, consPer100 = 16.4f, tripAvgPer100 = 15.6f, speedKmh = 75f), peakDrawKw = 96f) }.draw(c)
                else simple.apply { kind = g.kind; this.theme = theme; snapshot = snap }.draw(c)
                c.restore()
            } } }
            File(dir, "9-strips-${if (peak) "peak-" else ""}${if (cluster) "cluster" else "side"}-$part.png").outputStream().use { sheet.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    /** The waves through a drive: on a side, in the other themes, then on the cluster. */
    @Test fun waves() {
        val ctx = RuntimeEnvironment.getApplication(); val prefs = Prefs(ctx); prefs.raw.edit().clear().putInt("home_style", 1).commit()
        fun exact(w: Int) = android.view.View.MeasureSpec.makeMeasureSpec(w, android.view.View.MeasureSpec.EXACTLY)
        val scale = app.mg4dash.ui.DriftGaugeMath.PowerScale.forModel(64, false)
        // Seconds, and the power reached at the end of them: ready, gentle, steady, full throttle, backing off, braking
        val drive = listOf(0f to 0f, 4f to 32f, 5f to 32f, 0.9f to 148f, 0.7f to 46f, 1.3f to -44f)
        for (look in listOf("original", "crimson", "amber", "emerald", "violet", "cluster")) {
            val side = if (look == "cluster") 260 else 588; val v = app.mg4dash.ui.DriftPowerGaugeView(ctx, cluster = look == "cluster").apply { measure(exact(side), exact(side)); layout(0, 0, side, side) }
            val theme = app.mg4dash.ui.GaugeLook().with(app.mg4dash.ui.ColourTheme.entries.firstOrNull { it.name.lowercase() == look } ?: app.mg4dash.ui.ColourTheme.ORIGINAL).theme(Gauge.WAVES, 3)
            val sheet = Bitmap.createBitmap(side * 3, side * 2, Bitmap.Config.ARGB_8888); val c = Canvas(sheet); c.drawColor(0xFF000000.toInt())
            v.motion.snap(0f, scale); var kw = 0f
            drive.forEachIndexed { i, (seconds, to) ->
                val from = kw; val steps = (seconds * 60).toInt(); val moved = List(steps) { from + (to - from) * (it + 1f) / steps }; kw = to
                // The still picture forgets the way there: it is gone again from the start
                v.setThemeForTest(theme); path += moved; v.setSnapshotForTest(app.mg4dash.ui.DriftGaugeMath.DriftGaugeTelemetry(kw = kw)); v.motion.snap(0f, scale); path.forEach { v.motion.step(it, 1 / 60f, scale) }
                c.save(); c.translate(side * (i % 3f), side * (i / 3).toFloat()); c.clipRect(0, 0, side, side); v.draw(c); c.restore()
            }
            path.clear()
            File(dir, "7-waves-$look.png").outputStream().use { sheet.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    /** The Waves, the Electric ring and the Liquid orb one under the other, at the same powers: the same colours; in Normal and in a theme. */
    @Test fun sameColours() {
        val ctx = RuntimeEnvironment.getApplication(); val side = 420
        fun exact(w: Int) = android.view.View.MeasureSpec.makeMeasureSpec(w, android.view.View.MeasureSpec.EXACTLY)
        fun <T : android.view.View> T.at() = apply { measure(exact(side), exact(side)); layout(0, 0, side, side) }
        val dial = app.mg4dash.ui.DriftPowerGaugeView(ctx).at(); val simple = app.mg4dash.ui.SimpleGaugeView(ctx).at()
        val kws = listOf(-40f, 40f, 90f, 110f, 145f)
        for (t in listOf(app.mg4dash.ui.ColourTheme.ORIGINAL, app.mg4dash.ui.ColourTheme.VIOLET)) {
            val sheet = Bitmap.createBitmap(side * kws.size, side * 3, Bitmap.Config.ARGB_8888); val c = Canvas(sheet); c.drawColor(app.mg4dash.ui.Themes.color(ctx, R.color.bg_bottom) or (0xFF shl 24))
            listOf(Gauge.WAVES, Gauge.LIVE, Gauge.ORB).forEachIndexed { y, g -> kws.forEachIndexed { x, kw ->
                val theme = app.mg4dash.ui.GaugeLook().with(t).theme(g, 3); val snap = PowerGaugeTextTest.sample(kw)
                c.save(); c.translate(side * x.toFloat(), side * y.toFloat()); c.clipRect(0, 0, side, side)
                if (g.dial) dial.apply { setThemeForTest(theme); setSnapshotForTest(app.mg4dash.ui.DriftGaugeMath.DriftGaugeTelemetry(kw = kw)) }.draw(c) else simple.apply { kind = g.kind; this.theme = theme; snapshot = snap }.draw(c)
                c.restore()
            } }
            File(dir, "7-same-colours-${t.name.lowercase()}.png").outputStream().use { sheet.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
    private val path = mutableListOf<Float>()

    /** The window over the settings: the gauges, a colour, a gauge's own, in every theme. */
    @Test fun popup() {
        for (light in listOf(false, true)) GaugePopupTest.window(light) { w ->
            fun shot(name: String) { w.pass(1_500); w.lay(); save("9-popup-$name-${if (light) "light" else "dark"}", w.page) }
            shot("0-gauges"); w.press(R.string.st_tab_home); shot("2-home"); w.press(R.string.st_tab_home)
            for (g in listOf(app.mg4dash.ui.Gauge.WAVES, app.mg4dash.ui.Gauge.LIVE, app.mg4dash.ui.Gauge.HISTORY)) { w.hold(g.nameRes); w.press(R.string.sg_c_emerald); shot("3-one-${g.id}"); w.press(R.string.tu_done) }
            for (t in app.mg4dash.ui.ColourTheme.entries.drop(1)) { w.press(t.nameRes); w.lay(); shot("4-${t.name.lowercase()}") }
        }
        GaugePopupTest.window(classic = true) { w -> w.pass(1_500); w.lay(); save("9-popup-5-classic-dark", w.page) }
        GaugePopupTest.window(held = app.mg4dash.ui.Gauge.WAVES) { w -> w.pass(1_500); w.lay(); save("9-popup-6-held-dark", w.page) }
    }
}
