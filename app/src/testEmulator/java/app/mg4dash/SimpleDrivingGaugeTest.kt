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

    /** The Vehicle page with [driver] and [other] ticked for its sides, both Gauge tabs opened; the driver's gauge. */
    private fun openDriving(style: Int = 2, light: Boolean = false, driver: List<Gauge> = listOf(Gauge.ARC), other: Gauge = Gauge.CONSUMPTION): Pair<VehicleActivity, SimpleDrivingPage> {
        prefs.raw.edit().clear().putInt("home_style", 1).putInt("theme_style", style).putInt("theme_mode", if (light) 2 else 1).putBoolean("tutorial_shortcuts_seen", true).commit()
        PowerGaugeTextTest.choose(prefs, driver.first(), other); set.gauges = driver + other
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
        val (a, page) = openDriving(driver = listOf(Gauge.HAND))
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

    /** Up and down through the gauges chosen, the other side staying as it is; the last one is there the next time. */
    @Test fun swipeUpAndDown() {
        val chosen = listOf(Gauge.HAND, Gauge.CHRONO, Gauge.BATTERY)
        val (a, page) = openDriving(driver = chosen, other = Gauge.CHRONO)
        val other = gauges(a.window.decorView).last()
        fun shows(p: SimpleDrivingPage) = if (p.simple.isShown) p.simple.kind else p.activeTheme().layout
        fun seen(g: Gauge) = if (g.dial) g.layout else g.kind
        for (g in listOf(Gauge.CHRONO, Gauge.BATTERY, Gauge.HAND, Gauge.CHRONO)) {
            swipe(page, 0f, -250f)
            assertEquals(g, page.spot.now); assertEquals(seen(g), shows(page)); assertEquals("only one is there", 1, listOf(page.gauge, page.simple).count { it.isShown })
            assertEquals("the other side stays", seen(Gauge.CHRONO), shows(other))
        }
        swipe(page, 0f, 250f); assertEquals(Gauge.HAND, page.spot.now)
        swipe(page, 0f, 250f); assertEquals(Gauge.BATTERY, page.spot.now)
        swipe(page, -250f, 10f); assertEquals("sideways is not for the gauges", Gauge.BATTERY, page.spot.now)
        swipe(other, 0f, 250f); assertEquals(seen(Gauge.HAND), shows(other)); assertEquals(Gauge.BATTERY, page.spot.now)
        controllers.removeLast().pause().stop().destroy()
        val c = Robolectric.buildActivity(VehicleActivity::class.java).setup().visible(); controllers += c; bench.idle(1); layoutActivity(c.get())
        assertEquals(listOf(Gauge.BATTERY, Gauge.HAND), PowerGaugeTextTest.openTabs(c.get().window.decorView).map { it.spot.now })
    }

    /** One dot per gauge, there when a gauge comes up and gone soon after; none for a single one. */
    @Test fun theDotsFadeAway() {
        fun wait(ms: Long) = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(ms, java.util.concurrent.TimeUnit.MILLISECONDS)
        val (_, page) = openDriving(driver = listOf(Gauge.HAND, Gauge.CHRONO, Gauge.BATTERY), other = Gauge.HAND)
        assertEquals(3, page.dots.count); assertEquals(0, page.dots.at); assertTrue("there on opening: ${page.dots.alpha}", page.dots.alpha > 0.9f)
        wait(2_500); assertEquals(0f, page.dots.alpha, 0.01f)
        swipe(page, 0f, -250f); assertEquals(1, page.dots.at); assertTrue(page.dots.alpha > 0.9f)
        wait(2_500); assertEquals(0f, page.dots.alpha, 0.01f)
        val (_, alone) = openDriving(driver = listOf(Gauge.TYRES), other = Gauge.TYRES)
        assertEquals("no other gauge, no dots", 0f, alone.dots.alpha, 0f); swipe(alone, 0f, -250f); assertEquals(0f, alone.dots.alpha, 0f)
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
            fun opened() = org.robolectric.Shadows.shadowOf(a).nextStartedActivity?.component?.className
            assertTrue("${said()}", a.getString(R.string.sg_fx_off) in said()); assertEquals(null, opened())
            switch.performClick(); bench.idle()
            assertEquals(GaugePlace.entries.toSet(), set.places); assertEquals(VehicleActivity::class.java.name, opened()); assertTrue("the line follows: ${said()}", said().any { a.getString(R.string.sg_t_arc) in it })
            switch.performClick(); bench.idle(); assertEquals(emptySet<GaugePlace>(), set.places); assertEquals("off opens nothing", null, opened())
            line.performClick(); bench.idle(); assertEquals(VehicleActivity::class.java.name, opened()); assertEquals("looking turns nothing on", emptySet<GaugePlace>(), set.places)
            // Changed over the Vehicle page meanwhile
            set.gauges = listOf(Gauge.CHRONO); set.places = setOf(GaugePlace.CLUSTER); sc.pause().resume(); bench.idle()
            assertTrue("${said()}", a.getString(R.string.cluster_tile) + " · " + a.getString(R.string.sg_t_chrono) in said())
        } finally { app.mg4dash.cluster.ClusterOverlayController.setNavTakeover(sc.get(), false); sc.pause().stop().destroy() }
    }

    @Test fun leftRightOrBothAsChosen() {
        for (bar in listOf(1, 2)) for (chosen in listOf(emptyList(), listOf(GaugePlace.DRIVER), listOf(GaugePlace.OTHER), listOf(GaugePlace.DRIVER, GaugePlace.OTHER))) {
            prefs.raw.edit().clear().putInt("home_style", 1).putBoolean("tutorial_shortcuts_seen", true).commit()
            prefs.barSide = bar
            set.gauges = listOf(Gauge.HALF, Gauge.POWER); set.places = chosen.toSet()
            val c = Robolectric.buildActivity(VehicleActivity::class.java).setup().visible()
            try {
                val a = c.get(); bench.idle(1); layoutActivity(a)
                val root = a.window.decorView
                val lefts = SimpleHomeBench.shown(root).filter { it.isClickable && it.contentDescription == a.getString(R.string.sg_tab) }.map { SimpleHomeBench.at(it).left < 960 }.toSet()
                val said = GaugePopup.summary(a)
                val expected = setOfNotNull(true.takeIf { a.getString(R.string.sg_left) in said }, false.takeIf { a.getString(R.string.sg_right) in said })
                assertEquals("bar $bar $chosen: $said", expected, lefts); assertEquals(chosen.size, lefts.size)
                assertEquals(expected.size, gauges(root).size)
                assertEquals("which ones: $said", chosen.isNotEmpty(), a.getString(R.string.sg_t_half) + ", " + a.getString(R.string.wc_power) in said)
            } finally { c.pause().stop().destroy() }
        }
    }

    /** Each side opens again on the tab it was left on, with gauges only. */
    @Test fun theLastTabOnlyWithGauges() {
        for (on in listOf(true, false)) {
            prefs.raw.edit().clear().putInt("home_style", 1).putBoolean("tutorial_shortcuts_seen", true).commit()
            if (on) PowerGaugeTextTest.choose(prefs, Gauge.ARC, null)
            fun page(test: (VehicleActivity, View) -> Unit) {
                val c = Robolectric.buildActivity(VehicleActivity::class.java).setup().visible()
                try { val a = c.get(); bench.idle(1); layoutActivity(a); test(a, a.window.decorView) } finally { c.pause().stop().destroy() }
            }
            fun tab(root: View, name: Int) = SimpleHomeBench.shown(root).first { it.isClickable && it.contentDescription == root.context.getString(name) }
            fun open(root: View, name: Int) = (tab(root, name) as android.view.ViewGroup).let { t -> (0 until t.childCount).map(t::getChildAt).filterIsInstance<TextView>().first().currentTextColor }
            var usual = 0
            page { a, root ->
                usual = open(root, R.string.wc_driving)
                assertEquals("first the usual ones", usual, open(root, R.string.flow_opt_tyres))
                assertFalse(usual == open(root, R.string.tr_filter_trips))
                tab(root, if (on) R.string.sg_tab else R.string.simple_access).performClick(); tab(root, R.string.tr_filter_trips).performClick(); bench.idle(1)
            }
            page { _, root ->
                assertEquals("gauges $on", on, usual == open(root, R.string.tr_filter_trips))
                assertEquals("gauges $on", !on, usual == open(root, R.string.wc_driving))
                if (on) assertTrue("the gauge reads the car at once", gauges(root).single().pollingActive)
            }
            // The gauge's side turned off since: the first tab, nothing broken
            if (on) { set.places = setOf(GaugePlace.OTHER); page { _, root -> assertEquals(usual, open(root, R.string.wc_driving)) } }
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
        prefs.raw.edit().clear().putInt("home_style", 1).putBoolean("tutorial_shortcuts_seen", true).commit()
        PowerGaugeTextTest.choose(prefs, Gauge.ARC, Gauge.CONSUMPTION)
        val c = Robolectric.buildActivity(VehicleActivity::class.java).setup().visible()
        controllers += c
        val a = c.get(); val root = a.window.decorView
        bench.idle(1); layoutActivity(a)
        val pages = all(root).filterIsInstance<SimpleDrivingPage>()
        assertEquals("one gauge on each side", 2, pages.size)
        assertTrue("closed until asked for", pages.none { it.isShown || it.pollingActive })
        assertTrue("Driving is still the first tab", SimpleHomeBench.texts(root).contains(a.getString(R.string.vh_drive_mode)))
        assertEquals("each side its own", listOf(GaugeKind.DIAL, GaugeKind.CONSUMPTION), pages.map { it.kind })
        val tabs = SimpleHomeBench.shown(root).filter { it.isClickable && it.contentDescription == a.getString(R.string.sg_tab) }.sortedBy { SimpleHomeBench.at(it).left }
        assertEquals(2, tabs.size)
        assertTrue("one on each side of the middle", SimpleHomeBench.at(tabs[0]).right < 960 && SimpleHomeBench.at(tabs[1]).left > 960)
        tabs[1].performClick(); bench.idle(1)
        assertEquals("only the side opened reads the car", 1, pages.count { it.pollingActive })
        tabs[0].performClick(); bench.idle(1)
        assertEquals(2, pages.count { it.pollingActive })
    }

    @Test fun pollingStopsOnAnotherTab() {
        prefs.raw.edit().clear().putInt("home_style", 1).putBoolean("tutorial_shortcuts_seen", true).commit()
        PowerGaugeTextTest.choose(prefs, Gauge.ARC, null)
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

    @Test fun usualPaneUnlessChosen() {
        for (p in GaugePlace.entries) assertTrue("off by default", set.spot(p).gauges.isEmpty())
        val (a, _) = openDriving()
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
