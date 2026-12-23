package app.mg4dash

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.TextView
import app.mg4dash.SimpleHomeBench.all
import app.mg4dash.pages.VehicleActivity
import app.mg4dash.ui.DriftGaugeMath.DriftGaugeTelemetry
import app.mg4dash.ui.DriftGaugeThemes
import app.mg4dash.ui.Gauge
import app.mg4dash.ui.GaugeKind
import app.mg4dash.ui.GaugeLook
import app.mg4dash.ui.GaugePlace
import app.mg4dash.ui.GaugePopup
import app.mg4dash.ui.GaugeSet
import app.mg4dash.ui.SimpleDrivingPage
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
    private val set get() = GaugeSet(prefs)

    private val controllers = mutableListOf<org.robolectric.android.controller.ActivityController<VehicleActivity>>()

    @Before fun fresh() {
        bench.reset()
        ShadowDialog.reset()
    }

    @org.junit.After fun closeActivities() {
        controllers.forEach { runCatching { it.pause().stop().destroy() } }
        controllers.clear()
    }

    /** The Vehicle page with [chosen] after the tyres, on the first of them. */
    private fun openDriving(style: Int = 2, light: Boolean = false, chosen: List<Gauge> = listOf(Gauge.ARC)): Pair<VehicleActivity, SimpleDrivingPage> {
        prefs.raw.edit().clear().putInt("home_style", 1).putInt("theme_style", style).putInt("theme_mode", if (light) 2 else 1).putBoolean("tutorial_shortcuts_seen", true).commit()
        PowerGaugeTextTest.choose(prefs, chosen.first(), chosen)
        val c = Robolectric.buildActivity(VehicleActivity::class.java).setup().visible()
        controllers += c
        val a = c.get()
        bench.idle(1)
        repeat(2) { ClimatePageBench.layout(a.window.decorView) }
        val page = PowerGaugeTextTest.gauges(a.window.decorView)!!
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

    @Test fun everyDialRendersAcrossThemes() {
        for ((themeStyle, light) in listOf(2 to false, 2 to true, 1 to false, 1 to true)) {
            bench.reset()
            val (a, page) = openDriving(themeStyle, light)
            page.gauge.setSnapshotForTest(
                DriftGaugeTelemetry(kw = 128f, volts = 341.2f, amps = 375f, consPer100 = 21.4f, tripAvgPer100 = 16.2f),
                peakDrawKw = 142f,
            )
            for (g in Gauge.DIALS) {
                page.gauge.setThemeForTest(GaugeLook().theme(g, DriftGaugeThemes.MODE_CUSTOM))
                layoutActivity(a)
                draw(page.gauge)
            }
        }
    }

    /** The drive mode colours the lit power, the dial stays the one chosen; a touch changes nothing and opens nothing. */
    @Test fun theDriveModeColoursTheDialOnly() {
        val (a, page) = openDriving(chosen = listOf(Gauge.HAND))
        page.gauge.setSnapshotForTest(DriftGaugeTelemetry(kw = 42f, volts = 392f, amps = 107f, consPer100 = 16.4f))
        for (mode in listOf(6, 2, 3, 4, 7)) {
            bench.car.value = bench.car.value.copy(driveMode = mode); bench.idle()
            assertEquals(Gauge.HAND.layout, page.activeTheme().layout); assertEquals(GaugeLook().theme(Gauge.HAND, mode).cruise, page.activeTheme().cruise)
            layoutActivity(a); draw(page.gauge)
        }
        val before = prefs.raw.all
        for (v in listOf(page.gauge, page.simple)) {
            assertFalse(v.isClickable)
            for (x in listOf(0.1f, 0.5f, 0.95f)) for (y in listOf(0.05f, 0.5f, 0.8f)) tapAt(v, v.width * x, v.height * y)
        }
        assertEquals(before, prefs.raw.all)
        assertTrue("no window", ShadowDialog.getLatestDialog() == null)
    }

    private fun swipe(v: View, dx: Float, dy: Float) {
        val t = SystemClock.uptimeMillis(); val x = v.width / 2f; val y = v.height / 2f
        fun send(action: Int, k: Float) = MotionEvent.obtain(t, t + (k * 160).toLong(), action, x + dx * k, y + dy * k, 0).let { v.dispatchTouchEvent(it); it.recycle() }
        send(MotionEvent.ACTION_DOWN, 0f); for (i in 1..8) send(MotionEvent.ACTION_MOVE, i / 8f); send(MotionEvent.ACTION_UP, 1f)
        bench.idle(1)
    }

    /** What the tab with the tyres is called: its name read out, the same as written. */
    private fun tabName(root: View): Int = listOf(R.string.flow_opt_tyres, R.string.sg_gauges).single { n ->
        val said = root.context.getString(n)
        SimpleHomeBench.shown(root).any { v -> v.isClickable && v.contentDescription == said && all(v).any { it is TextView && it.text.toString() == said } }
    }

    private fun tyresSeen(root: View) = SimpleHomeBench.texts(root).contains(root.context.getString(R.string.vh_tire_fl))

    /** Up and down on the Tyres tab: the tyres, then the gauges chosen, round and round; the last one is there the next time. */
    @Test fun swipeUpAndDown() {
        val chosen = listOf(Gauge.HAND, Gauge.CHRONO, Gauge.BATTERY)
        var (a, page) = openDriving(chosen = chosen)
        fun check(g: Gauge?) {
            layoutActivity(a); assertEquals("$g", g == null, page.onTyres); assertEquals("$g", g == null, tyresSeen(a.window.decorView))
            if (g != null) { assertEquals(g, page.spot.now); assertEquals(if (g.dial) g.layout else g.kind, if (page.simple.isShown) page.simple.kind else page.activeTheme().layout) }
            assertEquals("$g: the tab says it", if (g == null) R.string.flow_opt_tyres else R.string.sg_gauges, tabName(a.window.decorView))
            assertEquals("$g: one at a time", if (g == null) 0 else 1, listOf(page.gauge, page.simple).count { it.isShown })
        }
        check(Gauge.HAND)
        for (g in listOf(Gauge.CHRONO, Gauge.BATTERY, null, Gauge.HAND, Gauge.CHRONO)) { swipe(page, 0f, -250f); check(g) }
        for (g in listOf(Gauge.HAND, null, Gauge.BATTERY)) { swipe(page, 0f, 250f); check(g) }
        swipe(page, -250f, 10f); assertEquals("sideways is not for the gauges", Gauge.BATTERY, page.spot.now)
        for (left in listOf(Gauge.BATTERY, null)) {
            if (left == null) { swipe(page, 0f, -250f); check(null) }
            controllers.removeLast().pause().stop().destroy()
            val c = Robolectric.buildActivity(VehicleActivity::class.java).setup().visible(); controllers += c; bench.idle(1); a = c.get(); page = PowerGaugeTextTest.gauges(a.window.decorView)!!; check(left)
        }
    }

    /** One dot for the tyres and one per gauge, there when one comes up and gone soon after. */
    @Test fun theDotsFadeAway() {
        fun wait(ms: Long) = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(ms, java.util.concurrent.TimeUnit.MILLISECONDS)
        val (_, page) = openDriving(chosen = listOf(Gauge.HAND, Gauge.CHRONO, Gauge.BATTERY))
        assertEquals(4, page.dots.count); assertEquals(1, page.dots.at); assertTrue("there on opening: ${page.dots.alpha}", page.dots.alpha > 0.9f)
        wait(2_500); assertEquals(0f, page.dots.alpha, 0.01f)
        swipe(page, 0f, 250f); assertEquals("the tyres", 0, page.dots.at); assertTrue(page.dots.alpha > 0.9f)
        wait(2_500); assertEquals(0f, page.dots.alpha, 0.01f)
    }

    /** A tyre to look at is said in the middle while a gauge is over the tyres, and a touch on it shows them. */
    @Test fun aTyreWarningIsNotHidden() {
        val (a, page) = openDriving(); val simple = a.simpleView!!
        fun warn() = simple.tyre(3, "1.6", 20, app.mg4dash.showroom.TyreStatus.LOW_PRESSURE)
        fun said() = SimpleHomeBench.shown(a.window.decorView).filterIsInstance<TextView>().firstOrNull { it.text.startsWith(a.getString(R.string.vh_tire_rr) + " · ") }
        warn(); layoutActivity(a); val line = said(); assertTrue("said", line != null)
        line!!.performClick(); layoutActivity(a); assertTrue(page.onTyres && tyresSeen(a.window.decorView)); assertTrue("the tyres say it themselves", said() == null); assertEquals(R.string.flow_opt_tyres, tabName(a.window.decorView))
        swipe(page, 0f, -250f); assertTrue("over them again", said() != null)
    }

    private fun row(root: View, label: String): View {
        var v: View? = all(root).first { it is TextView && it.text.toString() == label }
        while (v != null && !v.hasOnClickListeners()) v = v.parent as? View
        return v!!
    }

    private fun gauges(root: View) = all(root).filterIsInstance<SimpleDrivingPage>()

    /** One line in Settings › Car: its switch turns the gauges on and opens their popup, or off; a touch on the line opens it too. */
    @Test fun oneLineInTheSettings() {
        prefs.raw.edit().clear().putInt("home_style", 1).putInt("bar_side", 1).putBoolean("tutorial_shortcuts_seen", true).commit()
        val sc = Robolectric.buildActivity(app.mg4dash.settings.SettingsActivity::class.java,
            android.content.Intent().putExtra(app.mg4dash.settings.SettingsActivity.EXTRA_TAB, app.mg4dash.settings.SettingsActivity.TAB_CAR)).setup().visible()
        try {
            val a = sc.get(); bench.idle(); val name = a.getString(R.string.sg_gauges)
            val line = row(a.window.decorView, name); val switch = all(line).first { it.contentDescription == name && it !== line && it.hasOnClickListeners() }
            fun said() = all(line).filterIsInstance<TextView>().map { it.text.toString() }
            /** Whether the window is open over the settings, closed again. */
            fun opened() = GaugePopup.on(a).let { it?.close(); bench.idle(); assertEquals("no other screen", null, org.robolectric.Shadows.shadowOf(a).nextStartedActivity); it != null }
            assertTrue("${said()}", a.getString(R.string.sg_fx_off) in said()); assertFalse(opened())
            switch.performClick(); bench.idle()
            assertEquals(GaugePlace.entries.toSet(), set.places); assertTrue(opened()); assertTrue("the line follows: ${said()}", said().any { a.getString(R.string.sg_t_arc) in it })
            switch.performClick(); bench.idle(); assertEquals(emptySet<GaugePlace>(), set.places); assertFalse("off opens nothing", opened())
            line.performClick(); bench.idle(); assertTrue(opened()); assertEquals("looking turns nothing on", emptySet<GaugePlace>(), set.places)
            // Changed elsewhere meanwhile
            set.gauges = listOf(Gauge.CHRONO); set.places = setOf(GaugePlace.CLUSTER); sc.pause().resume(); bench.idle()
            assertTrue("${said()}", a.getString(R.string.cluster_tile) + " · " + a.getString(R.string.sg_t_chrono) in said())
        } finally { app.mg4dash.cluster.ClusterOverlayController.setNavTakeover(sc.get(), false); sc.pause().stop().destroy() }
    }

    @Test fun asChosen() {
        for (bar in listOf(1, 2)) for (chosen in listOf(emptySet(), setOf(GaugePlace.TYRES), setOf(GaugePlace.CLUSTER), GaugePlace.entries.toSet())) {
            prefs.raw.edit().clear().putInt("home_style", 1).putBoolean("tutorial_shortcuts_seen", true).commit()
            prefs.barSide = bar
            set.gauges = listOf(Gauge.HALF, Gauge.POWER); set.places = chosen
            val c = Robolectric.buildActivity(VehicleActivity::class.java).setup().visible()
            try {
                val a = c.get(); bench.idle(1); layoutActivity(a)
                val said = GaugePopup.summary(a); val on = GaugePlace.TYRES in chosen
                assertEquals("bar $bar $chosen", if (on) 1 else 0, gauges(a.window.decorView).size); assertEquals(!on, tyresSeen(a.window.decorView))
                assertEquals(said, on, a.getString(R.string.flow_opt_tyres) in said); assertEquals(said, GaugePlace.CLUSTER in chosen, a.getString(R.string.cluster_tile) in said)
                assertEquals("which ones: $said", chosen.isNotEmpty(), a.getString(R.string.sg_t_half) + ", " + a.getString(R.string.wc_power) in said)
            } finally { c.pause().stop().destroy(); set.places = emptySet() }
        }
    }

    /** Each side opens again on the tab it was left on, with gauges only. */
    @Test fun theLastTabOnlyWithGauges() {
        for (on in listOf(true, false)) {
            prefs.raw.edit().clear().putInt("home_style", 1).putBoolean("tutorial_shortcuts_seen", true).commit()
            if (on) PowerGaugeTextTest.choose(prefs, Gauge.ARC)
            fun page(test: (VehicleActivity, View) -> Unit) {
                val c = Robolectric.buildActivity(VehicleActivity::class.java).setup().visible()
                try { val a = c.get(); bench.idle(1); layoutActivity(a); test(a, a.window.decorView) } finally { c.pause().stop().destroy() }
            }
            fun tab(root: View, name: Int) = SimpleHomeBench.shown(root).first { it.isClickable && it.contentDescription == root.context.getString(name) }
            fun open(root: View, name: Int) = (tab(root, name) as android.view.ViewGroup).let { t -> (0 until t.childCount).map(t::getChildAt).filterIsInstance<TextView>().first().currentTextColor }
            var usual = 0
            page { a, root ->
                usual = open(root, R.string.wc_driving)
                assertEquals("first the usual ones", usual, open(root, if (on) R.string.sg_gauges else R.string.flow_opt_tyres))
                assertFalse(usual == open(root, R.string.tr_filter_trips))
                tab(root, R.string.simple_access).performClick(); tab(root, R.string.tr_filter_trips).performClick(); bench.idle(1)
            }
            page { _, root ->
                assertEquals("gauges $on", on, usual == open(root, R.string.tr_filter_trips))
                assertEquals("gauges $on", !on, usual == open(root, R.string.wc_driving))
                if (on) assertFalse("behind another tab it reads nothing", gauges(root).single().pollingActive)
            }
            // Turned off since: the first tab, nothing broken
            if (on) { set.places = emptySet(); page { _, root -> assertEquals(usual, open(root, R.string.wc_driving)) } }
        }
    }

    /** Charging: what goes into the battery, counted up; only plugged in: nothing. Never a peak of the drive. */
    @Test fun chargingPower() {
        val math = app.mg4dash.ui.DriftGaugeMath
        assertEquals(7.2f, math.shownKw(-7.2f, plugged = true, charging = true), 0f)
        assertEquals(0f, math.shownKw(-7.2f, plugged = true, charging = false), 0f)
        assertEquals(0f, math.shownKw(1.1f, plugged = true, charging = true), 0f)
        assertEquals(-30f, math.shownKw(-30f, plugged = false, charging = false), 0f)
        assertEquals(0f, math.shownKw(null, plugged = true, charging = true), 0f)
        val (_, page) = openDriving()
        page.gauge.setSnapshotForTest(DriftGaugeTelemetry(kw = -87f, volts = 390f, amps = -223f, plugged = true, charging = true))
        assertEquals(87f, page.gauge.currentShownKw, 0f)
    }

    /** No frame: along its four sides the gauge is the page itself. */
    @Test fun theEdgesAreThePage() {
        for (light in listOf(false, true)) {
            val (_, page) = openDriving(light = light)
            val back = app.mg4dash.ui.Themes.color(page.context, R.color.bg_bottom) or (0xFF shl 24)
            for (v in listOf<View>(page.gauge, openDriving(light = light, chosen = listOf(Gauge.CONSUMPTION)).second.simple)) {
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

    /** The gauge and nothing else over the tyres. */
    @Test fun theGaugeFillsItsPaneAndPollingStopsOnHide() {
        val (a, page) = openDriving()
        assertTrue("polling running while visible", page.pollingActive)
        assertTrue("nothing but the gauges", all(page).none { it is TextView && it.isShown })
        assertEquals("the whole pane", listOf(page.width, page.height), listOf(page.gauge.width, page.gauge.height))
        val pane = page.parent as View
        assertEquals("no margin around", listOf(pane.width, pane.height), listOf(page.width, page.height))
        assertTrue("${page.width} x ${page.height}", page.height > 560 && page.width > 560)
        assertTrue(a.window.decorView.isShown)

        page.shown(false)
        assertFalse("polling cancelled when hidden", page.pollingActive)
    }

    @Test fun pollingStopsOnAnotherTab() {
        prefs.raw.edit().clear().putInt("home_style", 1).putBoolean("tutorial_shortcuts_seen", true).commit()
        PowerGaugeTextTest.choose(prefs, Gauge.ARC)
        val c = Robolectric.buildActivity(VehicleActivity::class.java).setup().visible()
        try {
            val a = c.get()
            bench.idle(1)
            repeat(2) { ClimatePageBench.layout(a.window.decorView) }

            val page = PowerGaugeTextTest.gauges(a.window.decorView)!!
            bench.idle(1)
            assertTrue("polling running while on the Tyres tab", page.pollingActive)
            draw(page.gauge)

            val other = SimpleHomeBench.shown(a.window.decorView).first {
                it.isClickable && SimpleHomeBench.at(it).top >= 600 && it.contentDescription == a.getString(R.string.tr_filter_trips)
            }
            assertTrue(other.performClick())
            bench.idle(1)
            assertFalse("polling stops when switching to the Trips tab", page.pollingActive)
        } finally {
            c.pause().stop().destroy()
        }
    }

    @Test fun usualPaneUnlessChosen() {
        for (p in GaugePlace.entries) assertTrue("off by default", set.spot(p).gauges.isEmpty())
        val (a, _) = openDriving()
        prefs.raw.edit().clear().putInt("home_style", 1).putBoolean("tutorial_shortcuts_seen", true).commit()
        val c = Robolectric.buildActivity(VehicleActivity::class.java).setup().visible()
        controllers += c
        bench.idle(1)
        val views = all(c.get().window.decorView)
        assertTrue("no gauge", views.none { it is SimpleDrivingPage })
        assertTrue("usual pane", views.any { it is TextView && it.text.toString() == a.getString(R.string.vh_drive_mode) })
    }
}
