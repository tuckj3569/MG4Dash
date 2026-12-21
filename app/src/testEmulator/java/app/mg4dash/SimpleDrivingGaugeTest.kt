package app.mg4dash

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import app.mg4dash.SimpleHomeBench.all
import app.mg4dash.SimpleHomeBench.home
import app.mg4dash.pages.VehicleActivity
import app.mg4dash.ui.DriftGaugeMath.DriftGaugeTelemetry
import app.mg4dash.ui.DriftGaugeMath.GaugeConsSource
import app.mg4dash.ui.DriftGaugeMath.GaugeStyle
import app.mg4dash.ui.SimpleDrivingPage
import app.mg4dash.ui.SimplePages.Page
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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

    @Before fun fresh() {
        bench.reset()
        ShadowDialog.reset()
    }

    private fun openDriving(style: Int = 2, light: Boolean = false, edit: android.content.SharedPreferences.Editor.() -> Unit = {}): Pair<MainActivity, SimpleDrivingPage> {
        val a = bench.open(style, light) {
            putInt("simple_start", Page.DRIVING.ordinal)
            putBoolean("simple_gauge_sweep", false)
            edit()
        }
        val page = all(home(a).pane.view).filterIsInstance<SimpleDrivingPage>().single()
        return a to page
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

    @Test fun allFourStylesRenderWithHvOffAndOnAcrossThemes() {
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
            for (gs in GaugeStyle.entries) {
                for (hv in listOf(false, true)) {
                    page.gauge.style = gs
                    page.gauge.showHvGauge = hv
                    bench.layout(a)
                    draw(page.gauge)
                }
            }
        }
    }

    @Test fun stylePillAndConsumptionZoneCycleAndPersist() {
        val (a, page) = openDriving()
        page.gauge.setSnapshotForTest(
            DriftGaugeTelemetry(kw = 42f, volts = 392f, amps = 107f, consPer100 = 16.4f, consSource = GaugeConsSource.INSTANT),
        )
        bench.layout(a)
        draw(page.gauge)

        val sr = page.gauge.hitStyleRect
        assertFalse(sr.isEmpty)
        tapAt(page.gauge, sr.centerX(), sr.centerY())
        assertEquals(GaugeStyle.LED_TACH.id, prefs.simpleGaugeStyle)
        assertEquals(GaugeStyle.LED_TACH, page.gauge.style)

        draw(page.gauge)
        val cr = page.gauge.hitConsRect
        assertFalse(cr.isEmpty)
        tapAt(page.gauge, cr.centerX(), cr.centerY())
        assertEquals(GaugeConsSource.TRIP.id, prefs.simpleGaugeCons)
    }

    @Test fun optionsPopupOpensFromGearIconAndFitsScreen() {
        val (a, page) = openDriving()
        bench.layout(a)
        draw(page.gauge)

        val gr = page.gauge.hitGearRect
        assertFalse(gr.isEmpty)
        tapAt(page.gauge, gr.centerX(), gr.centerY())

        val d = ShadowDialog.getLatestDialog()
        assertNotNull("options dialog shown", d)
        assertTrue(d.isShowing)

        val dv = d.window!!.decorView
        dv.measure(
            View.MeasureSpec.makeMeasureSpec(if (d.window!!.attributes.width > 0) d.window!!.attributes.width else 1920, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.AT_MOST),
        )
        dv.layout(0, 0, dv.measuredWidth, dv.measuredHeight)
        assertTrue("dialog fits 720 px height (got ${dv.measuredHeight})", dv.measuredHeight <= 720)

        // Toggle Live HV voltage gauge row
        var row: View? = all(dv).first { it is TextView && it.text.toString() == a.getString(R.string.sg_hv) }
        while (row != null && !row.hasOnClickListeners()) row = row.parent as? View
        assertNotNull(row)
        row!!.performClick()
        bench.idle()
        assertTrue(prefs.simpleGaugeHv)
        d.dismiss()
        bench.idle()
        assertTrue(page.gauge.showHvGauge)

        // Any ScrollView inside dialog can scroll to bottom cleanly
        val scrollers = all(dv).filterIsInstance<ScrollView>()
        for (s in scrollers) {
            val child = s.getChildAt(0) ?: continue
            if (child.height > s.height) {
                s.scrollTo(0, child.height)
                assertTrue(s.scrollY + s.height >= child.height - 2)
            }
        }
    }

    @Test fun driveModeAndRegenChipsWorkAndPollingStopsOnHide() {
        val (a, page) = openDriving()
        assertTrue("polling running while visible", page.pollingActive)
        assertEquals(5, page.modeChips.size)
        assertTrue(page.regenChips.size >= 4)

        // Sport chip click (index 3)
        page.modeChips[3].performClick()
        bench.idle()
        assertEquals(4, bench.car.value.driveMode)

        // High regen chip click (index 2)
        page.regenChips[2].performClick()
        bench.idle()
        assertEquals(2, bench.car.value.regenLevel)

        // Switching away stops polling immediately
        page.shown(false)
        assertFalse("polling cancelled when hidden", page.pollingActive)
    }

    @Test fun simpleVehicleDrivingTabMirrorsDriftGauge() {
        prefs.raw.edit().clear().putInt("home_style", 1).putBoolean("simple_gauge_sweep", false).putBoolean("tutorial_shortcuts_seen", true).commit()
        val c = Robolectric.buildActivity(VehicleActivity::class.java).setup().visible()
        try {
            val a = c.get()
            bench.idle(1)
            repeat(2) { ClimatePageBench.layout(a.window.decorView) }

            val page = all(a.window.decorView).filterIsInstance<SimpleDrivingPage>().single()
            assertTrue("polling running while on Vehicle Driving tab", page.pollingActive)
            draw(page.gauge)

            val gr = page.gauge.hitGearRect
            assertFalse("gear hit target populated", gr.isEmpty)
            ShadowDialog.reset()
            tapAt(page.gauge, gr.centerX(), gr.centerY())

            val d = ShadowDialog.getLatestDialog()
            assertNotNull("opens SimpleGaugeOptions popup", d)
            assertTrue(d.isShowing)

            val dv = d.window!!.decorView
            var row: View? = all(dv).first { it is TextView && it.text.toString() == a.getString(R.string.sg_hv) }
            while (row != null && !row.hasOnClickListeners()) row = row.parent as? View
            assertNotNull(row)
            row!!.performClick()
            bench.idle()
            assertTrue(prefs.simpleGaugeHv)
            d.dismiss()
            bench.idle()
            assertTrue("HV option synced to mirrored Vehicle gauge", page.gauge.showHvGauge)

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
}
