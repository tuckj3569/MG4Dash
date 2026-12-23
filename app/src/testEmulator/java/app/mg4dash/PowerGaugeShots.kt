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

    private fun shot(name: String, light: Boolean, driver: Gauge?, other: Gauge? = Gauge.CONSUMPTION, mode: Int = DriftGaugeThemes.MODE_NORMAL, open: Boolean = true) {
        val prefs = Prefs(RuntimeEnvironment.getApplication())
        prefs.raw.edit().clear().putBoolean("tutorial_shortcuts_seen", true).commit()
        PowerGaugeTextTest.choose(prefs, driver, other.takeIf { driver != null })
        prefs.homeStyle = 1; prefs.themeMode = if (light) 2 else 1; prefs.themeStyle = 2; prefs.barSide = 1
        val previous = ClimatePageBench.flow.value
        val state = ClimatePageBench.warm.copy(batteryPercent = 76, rangeKm = 284, driveMode = mode, regenLevel = 1, onePedal = 0, enduranceMode = 0)
        ClimatePageBench.flow.value = state
        val c = Robolectric.buildActivity(VehicleActivity::class.java).setup().visible()
        val root = c.get().window.decorView
        try {
            repeat(12) { ClimatePageBench.flow.value = state; ClimatePageBench.layout(root); Thread.sleep(60) }
            if (driver != null && open) PowerGaugeTextTest.openTabs(root).forEach { PowerGaugeTextTest.pose(it, driver, if (mode == DriftGaugeThemes.MODE_ECO) 13f else 88f, mode) }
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
    @Test fun tabs() { for (light in listOf(false, true)) shot("0-with-tabs", light, Gauge.ARC, open = false) }
    @Test fun dials() { for ((i, g) in Gauge.DIALS.withIndex()) for (light in listOf(false, true)) shot("1-dial-$i-${g.id}", light, g) }
    @Test fun modes() { for ((i, m) in listOf(6, 2, 3, 4, 7).withIndex()) shot("2-mode-$i", false, if (i % 2 == 0) Gauge.DRIFT else Gauge.ROUND, mode = m) }
    @Test fun simple() { for (light in listOf(false, true)) { shot("3-simple-power-battery", light, Gauge.POWER, Gauge.BATTERY); shot("3-simple-consumption-tyres", light, Gauge.CONSUMPTION, Gauge.TYRES, mode = DriftGaugeThemes.MODE_SPORT); shot("3-simple-energy-1", light, Gauge.HISTORY, Gauge.ENERGY); shot("3-simple-energy-2", light, Gauge.LIVE, Gauge.TRIP) } }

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
                    if (g.dial) dial.apply { setThemeForTest(theme); setSnapshotForTest(app.mg4dash.ui.DriftGaugeMath.DriftGaugeTelemetry(kw = kw, volts = 374f, amps = kw * 2.67f, consPer100 = snap.consPer100, tripAvgPer100 = 15.6f, speedKmh = 75f), peakDrawKw = kw.coerceAtLeast(0f)) }.draw(c)
                    else simple.apply { kind = g.kind; this.theme = theme; maxKw = snap.scale.peakKw; snapshot = snap }.draw(c)
                }
                c.restore()
            } }
            File(dir, "8-cluster-$name-$part.png").outputStream().use { sheet.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    /** The popup over the page: the gauges, a colour, a gauge's own, in every theme. */
    @Test fun popup() {
        for (light in listOf(false, true)) GaugePopupTest.window(light) { w ->
            fun shot(name: String) { w.pass(1_500); w.lay(); save("9-popup-$name-${if (light) "light" else "dark"}", w.page) }
            shot("0-gauges"); w.press(w.s(R.string.sg_accent, 2)); shot("1-colour"); w.press(R.string.st_tab_home); shot("2-home"); w.press(R.string.st_tab_home)
            for (g in listOf(app.mg4dash.ui.Gauge.ROUND, app.mg4dash.ui.Gauge.LIVE, app.mg4dash.ui.Gauge.TRIP)) { w.hold(g.nameRes); w.press(app.mg4dash.ui.GaugePart.REGEN.labelRes); w.press(R.string.sg_c_magenta); shot("3-one-${g.id}"); w.press(R.string.tu_done) }
            for (t in app.mg4dash.ui.ColourTheme.entries.drop(1)) { w.press(t.nameRes); w.lay(); shot("4-${t.name.lowercase()}") }
        }
        GaugePopupTest.window(classic = true) { w -> w.pass(1_500); w.lay(); save("9-popup-5-classic-dark", w.page) }
    }
}
