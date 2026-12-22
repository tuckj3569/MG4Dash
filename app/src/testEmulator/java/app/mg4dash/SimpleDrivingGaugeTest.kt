package app.mg4dash

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.TextView
import app.mg4dash.SimpleHomeBench.all
import app.mg4dash.SimpleHomeBench.home
import app.mg4dash.pages.VehicleActivity
import app.mg4dash.ui.DriftGaugeMath.DriftGaugeTelemetry
import app.mg4dash.ui.DriftGaugeMath.GaugeConsSource
import app.mg4dash.ui.DriftGaugeThemes
import app.mg4dash.ui.DriftGaugeThemes.ModeLayout
import app.mg4dash.ui.GaugeKind
import app.mg4dash.ui.GaugeLook
import app.mg4dash.ui.GaugePart
import app.mg4dash.ui.SimpleDrivingPage
import app.mg4dash.ui.SimplePages.Page
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [28], qualifiers = "en-w1920dp-h720dp-land-mdpi")
class SimpleDrivingGaugeTest {
    private val bench = SimpleHomeBench
    private val prefs get() = bench.prefs

    private val controllers = mutableListOf<org.robolectric.android.controller.ActivityController<VehicleActivity>>()

    @Before fun fresh() {
        bench.reset()
        ShadowDialog.reset()
    }

    @org.junit.After fun closeActivities() {
        controllers.forEach { runCatching { it.pause().stop().destroy() } }
        controllers.clear()
    }

    private fun openDriving(
        style: Int = 2,
        light: Boolean = false,
        edit: android.content.SharedPreferences.Editor.() -> Unit = {},
    ): Pair<VehicleActivity, SimpleDrivingPage> {
        prefs.raw.edit().clear()
            .putInt("home_style", 1)
            .putBoolean("simple_gauge", true)
            .putInt("theme_style", style)
            .putInt("theme_mode", if (light) 2 else 1)
            .putBoolean("simple_gauge_sweep", false)
            .putBoolean("tutorial_shortcuts_seen", true)
            .apply { edit() }
            .commit()
        val c = Robolectric.buildActivity(VehicleActivity::class.java).setup().visible()
        controllers += c
        val a = c.get()
        bench.idle(1)
        repeat(2) { ClimatePageBench.layout(a.window.decorView) }
        val page = PowerGaugeTextTest.openTabs(a.window.decorView).first()
        bench.idle(1)
        return a to page
    }

    private fun layoutActivity(a: android.app.Activity) {
        repeat(2) { ClimatePageBench.layout(a.window.decorView) }
    }

    private fun tapAt(view: View, x: Float, y: Float) {
        val t = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0)
        val up = MotionEvent.obtain(t, t + 40, MotionEvent.ACTION_UP, x, y, 0)
        view.dispatchTouchEvent(down)
        view.dispatchTouchEvent(up)
        down.recycle()
        up.recycle()
        bench.idle(1)
    }

    private fun draw(view: View) {
        val bmp = Bitmap.createBitmap(view.width.coerceAtLeast(1), view.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        bmp.recycle()
    }

    @Test fun allFiveModeLayoutsRenderWithHvOffAndOnAcrossThemes() {
        for ((themeStyle, light) in listOf(2 to false, 2 to true, 1 to false, 1 to true)) {
            bench.reset()
            val (a, page) = openDriving(themeStyle, light)
            page.gauge.setSnapshotForTest(
                DriftGaugeTelemetry(kw = 128f, volts = 341.2f, amps = 375f, consPer100 = 21.4f, tripAvgPer100 = 16.2f),
                holdDrawKw = 142f,
                peakDrawKw = 142f,
                minVolts = 322f,
                restVolts = 358f,
            )
            for (layout in ModeLayout.entries) {
                val resolved = DriftGaugeThemes.resolve(DriftGaugeThemes.MODE_CUSTOM, GaugeLook(mapOf(GaugePart.LAYOUT to layout.id)))
                for (hv in listOf(false, true)) {
                    page.gauge.setThemeForTest(resolved, fxTimeMs = 1_650L)
                    page.gauge.showHvGauge = hv
                    layoutActivity(a)
                    draw(page.gauge)
                }
            }
        }
    }

    @Test fun driveModeSwitchesLayoutAndConsumptionZoneCyclesAndPersists() {
        val (a, page) = openDriving()
        page.gauge.setSnapshotForTest(
            DriftGaugeTelemetry(kw = 42f, volts = 392f, amps = 107f, consPer100 = 16.4f, consSource = GaugeConsSource.INSTANT),
        )
        val expected = listOf(6 to ModeLayout.SNOW_DIAL, 2 to ModeLayout.ECO_BALANCE, 3 to ModeLayout.NORMAL_ARC, 4 to ModeLayout.SPORT_IMPACT, 7 to ModeLayout.CUSTOM_DRIFT)
        for ((mode, expectedLayout) in expected) {
            bench.car.value = bench.car.value.copy(driveMode = mode)
            bench.idle()
            assertEquals(expectedLayout, page.activeTheme().layout)
            layoutActivity(a)
            draw(page.gauge)
        }

        // Looked at only: a touch changes nothing and opens nothing
        for (v in listOf(page.gauge, page.simple)) {
            assertFalse(v.isClickable || v.isLongClickable)
            for (x in listOf(0.1f, 0.5f, 0.95f)) for (y in listOf(0.05f, 0.5f, 0.8f)) tapAt(v, v.width * x, v.height * y)
        }
        assertEquals(GaugeConsSource.INSTANT.id, prefs.simpleGaugeCons)
        assertTrue("no window", ShadowDialog.getLatestDialog() == null)
    }

    private fun row(root: View, label: String): View {
        var v: View? = all(root).first { it is TextView && it.text.toString() == label }
        while (v != null && !v.hasOnClickListeners()) v = v.parent as? View
        return v!!
    }

    private fun gauges(root: View) = all(root).filterIsInstance<SimpleDrivingPage>()

    /** Everything is set in Settings › Car › Gauges, then seen on the Vehicle page. */
    @Test fun allTheOptionsAreInTheSettings() {
        prefs.raw.edit().clear().putInt("home_style", 1).putInt("bar_side", 1).putBoolean("tutorial_shortcuts_seen", true).commit()
        val sc = Robolectric.buildActivity(app.mg4dash.settings.SettingsActivity::class.java,
            android.content.Intent().putExtra(app.mg4dash.settings.SettingsActivity.EXTRA_TAB, app.mg4dash.settings.SettingsActivity.TAB_CAR)).setup().visible()
        try {
            val a = sc.get(); bench.idle()
            row(a.window.decorView, a.getString(R.string.sg_gauges)).performClick(); bench.idle()
            val d = ShadowDialog.getLatestDialog(); val dv = d.window!!.decorView
            val labels = all(dv).filterIsInstance<TextView>().map { it.text.toString() }
            for (res in listOf(R.string.sg_where, R.string.sg_on_left, R.string.sg_on_right, R.string.sg_cluster_project, R.string.sg_look, R.string.sg_hv, R.string.sg_unit, R.string.sg_cons, R.string.sg_shift, R.string.sg_sweep, R.string.sg_reset_peaks))
                assertTrue(a.getString(res), a.getString(res) in labels)
            dv.measure(View.MeasureSpec.makeMeasureSpec(if (d.window!!.attributes.width > 0) d.window!!.attributes.width else 1920, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.AT_MOST))
            assertTrue("fits the screen: ${dv.measuredHeight}", dv.measuredHeight <= 720)
            row(dv, a.getString(R.string.sg_hv)).performClick(); bench.idle()
            assertTrue(prefs.simpleGaugeHv)
            val reset = app.mg4dash.ui.DriftPowerGaugeView.peaksReset
            all(dv).first { it is TextView && it.text.toString() == a.getString(R.string.sg_reset_peaks_btn) }.performClick()
            assertEquals(reset + 1, app.mg4dash.ui.DriftPowerGaugeView.peaksReset)
            d.dismiss()
        } finally { sc.pause().stop().destroy() }
    }

    @Test fun leftRightOrBothAsChosen() {
        val sides = app.mg4dash.ui.GaugeSides.values()
        for (bar in listOf(1, 2)) for (side in sides) {
            prefs.raw.edit().clear().putInt("home_style", 1).putBoolean("tutorial_shortcuts_seen", true).commit()
            prefs.barSide = bar
            side.save(prefs)
            assertEquals(side, app.mg4dash.ui.GaugeSides.of(prefs))
            val c = Robolectric.buildActivity(VehicleActivity::class.java).setup().visible()
            try {
                val a = c.get(); bench.idle(1); layoutActivity(a)
                val root = a.window.decorView
                val lefts = SimpleHomeBench.shown(root).filter { it.isClickable && it.contentDescription == a.getString(R.string.sg_tab) }.map { SimpleHomeBench.at(it).left < 960 }.toSet()
                val said = app.mg4dash.ui.SimpleGaugeOptions.where(a)
                val expected = when (said) {
                    a.getString(R.string.sg_left) -> setOf(true); a.getString(R.string.sg_right) -> setOf(false)
                    a.getString(R.string.sg_both) -> setOf(true, false); else -> emptySet()
                }
                assertEquals("bar $bar $side: $said", expected, lefts)
                assertEquals(expected.size, gauges(root).size)
            } finally { c.pause().stop().destroy() }
        }
    }

    /** No frame: along its four sides the gauge is the page itself. */
    @Test fun theEdgesAreThePage() {
        for (light in listOf(false, true)) {
            val (_, page) = openDriving(light = light)
            val back = app.mg4dash.ui.Themes.color(page.context, R.color.bg_bottom) or (0xFF shl 24)
            for (v in listOf<View>(page.gauge, PowerGaugeTextTest.openTabs(page.rootView).last().simple)) {
                val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888); bmp.eraseColor(back); v.draw(Canvas(bmp))
                fun near(c: Int) = listOf(16, 8, 0).all { kotlin.math.abs((c shr it and 255) - (back shr it and 255)) <= 6 }
                for (i in 0..20) {
                    val x = (v.width - 1) * i / 20; val y = (v.height - 1) * i / 20
                    for ((px, py) in listOf(x to 0, x to v.height - 1, 0 to y, v.width - 1 to y)) assertTrue("light $light ${v.javaClass.simpleName} $px,$py ${Integer.toHexString(bmp.getPixel(px, py))}", near(bmp.getPixel(px, py)))
                }
                bmp.recycle()
            }
        }
    }

    /** The gauge and nothing else on its tab: the drive mode and the regeneration are on the Driving tab. */
    @Test fun theGaugeFillsItsPaneAndPollingStopsOnHide() {
        val (a, page) = openDriving()
        assertTrue("polling running while visible", page.pollingActive)
        assertTrue("nothing but the gauges", all(page).none { it is TextView })
        assertEquals("the whole pane", listOf(page.width, page.height), listOf(page.gauge.width, page.gauge.height))
        val pane = page.parent as View
        assertEquals("no margin around", listOf(pane.width, pane.height), listOf(page.width, page.height))
        assertTrue("${page.width} x ${page.height}", page.height > 560 && page.width > 560)
        assertTrue(a.window.decorView.isShown)

        page.shown(false)
        assertFalse("polling cancelled when hidden", page.pollingActive)
    }

    @Test fun aGaugeTabOnEachSideAndTheUsualPanesStay() {
        prefs.raw.edit().clear().putInt("home_style", 1).putBoolean("simple_gauge", true).putBoolean("tutorial_shortcuts_seen", true).commit()
        val c = Robolectric.buildActivity(VehicleActivity::class.java).setup().visible()
        controllers += c
        val a = c.get(); val root = a.window.decorView
        bench.idle(1); layoutActivity(a)
        val pages = all(root).filterIsInstance<SimpleDrivingPage>()
        assertEquals("one gauge on each side", 2, pages.size)
        assertTrue("closed until asked for", pages.none { it.isShown || it.pollingActive })
        assertTrue("Driving is still the first tab", SimpleHomeBench.texts(root).contains(a.getString(R.string.vh_drive_mode)))
        assertEquals("the big dial for the driver, a simple gauge on the other side", listOf(GaugeKind.DIAL, GaugeKind.CONSUMPTION), pages.map { it.kind })
        val tabs = SimpleHomeBench.shown(root).filter { it.isClickable && it.contentDescription == a.getString(R.string.sg_tab) }.sortedBy { SimpleHomeBench.at(it).left }
        assertEquals(2, tabs.size)
        assertTrue("one on each side of the middle", SimpleHomeBench.at(tabs[0]).right < 960 && SimpleHomeBench.at(tabs[1]).left > 960)
        tabs[1].performClick(); bench.idle(1)
        assertEquals("only the side opened reads the car", 1, pages.count { it.pollingActive })
        tabs[0].performClick(); bench.idle(1)
        assertEquals(2, pages.count { it.pollingActive })
    }

    @Test fun pollingStopsOnAnotherTab() {
        prefs.raw.edit().clear().putInt("home_style", 1).putBoolean("simple_gauge", true).putBoolean("simple_gauge_sweep", false).putBoolean("tutorial_shortcuts_seen", true).commit()
        val c = Robolectric.buildActivity(VehicleActivity::class.java).setup().visible()
        try {
            val a = c.get()
            bench.idle(1)
            repeat(2) { ClimatePageBench.layout(a.window.decorView) }

            val page = PowerGaugeTextTest.openTabs(a.window.decorView).first()
            bench.idle(1)
            assertTrue("polling running while on the Gauge tab", page.pollingActive)
            draw(page.gauge)

            val aidsTab = SimpleHomeBench.shown(a.window.decorView).first {
                it.isClickable && SimpleHomeBench.at(it).top >= 600 && it.contentDescription == a.getString(R.string.simple_aids)
            }
            assertTrue(aidsTab.performClick())
            bench.idle(1)
            assertFalse("polling stops when switching to Assistance tab", page.pollingActive)
        } finally {
            c.pause().stop().destroy()
        }
    }

    @Test fun usualPaneUnlessChosenAndNothingMovesByDefault() {
        assertFalse("off by default", prefs.simpleGauge)
        val (a, page) = openDriving()
        for (mode in listOf(6, 2, 3, 4, 7)) {
            bench.car.value = bench.car.value.copy(driveMode = mode); bench.idle()
            assertEquals(app.mg4dash.ui.DriftGaugeThemes.FxLevel.OFF, page.activeTheme().fxLevel)
        }
        prefs.raw.edit().clear().putInt("home_style", 1).putBoolean("tutorial_shortcuts_seen", true).commit()
        val c = Robolectric.buildActivity(VehicleActivity::class.java).setup().visible()
        controllers += c
        bench.idle(1)
        val views = all(c.get().window.decorView)
        assertTrue("no gauge", views.none { it is SimpleDrivingPage })
        assertTrue("no tab", views.none { it.contentDescription == a.getString(R.string.sg_tab) })
        assertTrue("usual pane", views.any { it is TextView && it.text.toString() == a.getString(R.string.vh_drive_mode) })
    }
}
