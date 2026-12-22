package app.mg4dash

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import app.mg4dash.pages.VehicleActivity
import app.mg4dash.system.Prefs
import app.mg4dash.ui.DriftGaugeThemes
import app.mg4dash.ui.SimpleDrivingPage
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

/** The Vehicle page without the gauge, with its two tabs just added, then with both open in each drive mode, dark and light. */
@Category(Screenshot::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [28], qualifiers = "en-w1920dp-h720dp-land-mdpi")
class PowerGaugeShots {
    private val dir = File("build/screenshots/power-gauge").apply { mkdirs() }

    private fun shot(name: String, light: Boolean, gauge: Boolean, mode: Int, hv: Boolean, open: Boolean = true, kinds: Pair<Int, Int>? = null, look: app.mg4dash.ui.GaugeLook? = null) {
        val prefs = Prefs(RuntimeEnvironment.getApplication())
        prefs.raw.edit().clear().putBoolean("tutorial_shortcuts_seen", true).putBoolean("simple_gauge", gauge).putBoolean("simple_gauge_hv", hv).commit()
        kinds?.let { prefs.simpleGaugeDriver = it.first; prefs.simpleGaugeOther = it.second }
        prefs.homeStyle = 1; prefs.themeMode = if (light) 2 else 1; prefs.themeStyle = 2; prefs.barSide = 1
        val previous = ClimatePageBench.flow.value
        val state = ClimatePageBench.warm.copy(batteryPercent = 76, rangeKm = 284, driveMode = mode, regenLevel = 1, onePedal = 0, enduranceMode = 0)
        ClimatePageBench.flow.value = state
        val c = Robolectric.buildActivity(VehicleActivity::class.java).setup().visible()
        val root = c.get().window.decorView
        try {
            repeat(12) { ClimatePageBench.flow.value = state; ClimatePageBench.layout(root); Thread.sleep(60) }
            if (gauge && open) PowerGaugeTextTest.openTabs(root).forEach { PowerGaugeTextTest.pose(it, mode, if (mode == DriftGaugeThemes.MODE_ECO) 13f else 88f) }
            look?.let { l -> PowerGaugeTextTest.openTabs(root).first().gauge.setThemeForTest(l.resolve(mode).copy(fxLevel = DriftGaugeThemes.FxLevel.OFF)) }
            shadowOf(Looper.getMainLooper()).idleFor(350, TimeUnit.MILLISECONDS)
            repeat(3) { ClimatePageBench.layout(root) }
            val bitmap = Bitmap.createBitmap(1920, 720, Bitmap.Config.ARGB_8888)
            root.draw(Canvas(bitmap))
            File(dir, "$name-${if (light) "light" else "dark"}.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        } finally { c.pause().stop().destroy(); ClimatePageBench.flow.value = previous }
    }

    private fun both(name: String, gauge: Boolean, mode: Int, hv: Boolean, open: Boolean = true) { for (light in listOf(false, true)) shot(name, light, gauge, mode, hv, open) }

    @Test fun usual() = both("0-usual", false, DriftGaugeThemes.MODE_NORMAL, false)
    @Test fun tabs() = both("0-with-tabs", true, DriftGaugeThemes.MODE_NORMAL, false, open = false)
    @Test fun normal() = both("1-normal", true, DriftGaugeThemes.MODE_NORMAL, false)
    @Test fun normalHv() = both("1-normal-hv", true, DriftGaugeThemes.MODE_NORMAL, true)
    @Test fun eco() = both("2-eco", true, DriftGaugeThemes.MODE_ECO, false)
    @Test fun ecoHv() = both("2-eco-hv", true, DriftGaugeThemes.MODE_ECO, true)
    @Test fun sport() = both("3-sport", true, DriftGaugeThemes.MODE_SPORT, false)
    @Test fun sportHv() = both("3-sport-hv", true, DriftGaugeThemes.MODE_SPORT, true)
    @Test fun snow() = both("4-snow", true, DriftGaugeThemes.MODE_SNOW, false)
    @Test fun snowHv() = both("4-snow-hv", true, DriftGaugeThemes.MODE_SNOW, true)
    @Test fun custom() = both("5-custom", true, DriftGaugeThemes.MODE_CUSTOM, false)
    @Test fun simple() { for (light in listOf(false, true)) shot("6-simple-power-battery", light, true, DriftGaugeThemes.MODE_NORMAL, false, kinds = 1 to 3) }
    @Test fun simpleTyres() { for (light in listOf(false, true)) shot("6-simple-consumption-tyres", light, true, DriftGaugeThemes.MODE_SPORT, false, kinds = 2 to 4) }
    @Test fun customHv() = both("5-custom-hv", true, DriftGaugeThemes.MODE_CUSTOM, true)

    @Test fun classics() {
        for ((i, p) in app.mg4dash.ui.GaugeLooks.CLASSICS.withIndex()) for (hv in listOf(false, true)) shot("7-classic-$i${if (hv) "-hv" else ""}", hv, true, DriftGaugeThemes.MODE_NORMAL, hv, look = p.look)
    }

    /** What the 7" cluster shows, pixel for pixel: every dial in its own look, then the simple gauges. */
    @Test fun cluster() {
        val ctx = RuntimeEnvironment.getApplication()
        val looks = app.mg4dash.ui.GaugeLooks.PRESETS.take(5) + app.mg4dash.ui.GaugeLooks.CLASSICS
        val v = app.mg4dash.cluster.ClusterGaugeView(ctx)
        val exact = android.view.View.MeasureSpec.makeMeasureSpec(260, android.view.View.MeasureSpec.EXACTLY)
        v.measure(exact, exact); v.layout(0, 0, 260, 260)
        for ((name, kw) in listOf("power" to 88.4f, "regen" to -32.4f)) {
            val sheet = Bitmap.createBitmap(270 * 6, 270 * 5, Bitmap.Config.ARGB_8888); val c = Canvas(sheet); c.drawColor(0xFF666666.toInt())
            var n = 0
            fun put(kind: app.mg4dash.cluster.ClusterGaugeKind, snap: app.mg4dash.cluster.ClusterSnapshot) {
                v.bind(kind, snap, animateMs = 0L)
                c.save(); c.translate(270f * (n % 6) + 5, 270f * (n / 6) + 5); c.clipRect(0, 0, 260, 260); v.draw(c); c.restore(); n++
            }
            val base = PowerGaugeTextTest.sample(kw).copy(packVolts = 374f, packAmps = kw * 2.67f, speedKmh = 75f, driveMode = 3)
            for (l in looks) put(app.mg4dash.cluster.ClusterGaugeKind.DRIFT_POWER, base.copy(driftTheme = l.look.resolve(3)))
            for (l in looks) put(app.mg4dash.cluster.ClusterGaugeKind.DRIFT_POWER, base.copy(driftTheme = l.look.resolve(3), showHvPack = true, powerUnit = app.mg4dash.ui.DriftGaugeMath.PowerUnit.BOTH))
            for (k in app.mg4dash.cluster.ClusterGaugeKind.values().filter { it != app.mg4dash.cluster.ClusterGaugeKind.DRIFT_POWER && it.name != "NONE" }) put(k, base.copy(driftTheme = looks[2].look.resolve(3), chargeRemainMin = 95))
            File(dir, "8-cluster-$name.png").outputStream().use { sheet.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}
