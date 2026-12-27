package app.mg4dash

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import app.mg4dash.cluster.ClusterGaugeKind
import app.mg4dash.cluster.ClusterGaugeView
import app.mg4dash.cluster.ClusterHardware
import app.mg4dash.cluster.ClusterOverlayController
import app.mg4dash.cluster.ClusterPolicy
import app.mg4dash.cluster.ClusterPolicy.DisplayInfo
import app.mg4dash.cluster.ClusterPolicy.JoystickStepper
import app.mg4dash.cluster.ClusterTab
import app.mg4dash.system.Prefs
import app.mg4dash.system.Profiles
import app.mg4dash.ui.DriftGaugeThemes
import app.mg4dash.ui.Gauge
import app.mg4dash.ui.GaugeLook
import app.mg4dash.ui.ColourTheme
import app.mg4dash.ui.GaugeSet
import app.mg4dash.ui.ShortcutTiles
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "en-w1920dp-h720dp-land-mdpi")
class ClusterGaugesTest {
    private val ctx: Context get() = RuntimeEnvironment.getApplication()
    private val prefs get() = Prefs(ctx)
    private val set get() = GaugeSet(prefs)

    @Before fun clean() {
        prefs.raw.edit().clear().commit()
    }

    @After fun tearDown() {
        ClusterOverlayController.setNavTakeover(ctx, false)
        shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS)
    }

    @Test fun picksPhysicalClusterDisplayAndIgnoresVirtualOnes() {
        assertEquals(1, ClusterPolicy.pickClusterDisplay(listOf(
            DisplayInfo(0, 1),
            DisplayInfo(1, 1),
            DisplayInfo(2, 5),
        )))
        assertEquals(2, ClusterPolicy.pickClusterDisplay(listOf(
            DisplayInfo(0, 1),
            DisplayInfo(2, 2),
        )))
        assertNull(ClusterPolicy.pickClusterDisplay(listOf(
            DisplayInfo(0, 1),
            DisplayInfo(1, 5),
            DisplayInfo(3, 5),
        )))
        assertNull(ClusterPolicy.pickClusterDisplay(listOf(
            DisplayInfo(0, 1),
            DisplayInfo(1, 1, valid = false),
        )))
    }

    @Test fun computesExactMg4ClusterSquarePlacement() {
        val p = ClusterPolicy.placement(800, 480)
        assertEquals(ClusterPolicy.Placement(482, 126, 260), p)
        // A display that is the square itself: filled, at its own resolution
        for (side in listOf(260, 300, 480)) assertEquals(ClusterPolicy.Placement(0, 0, side), ClusterPolicy.placement(side, side))
        assertEquals(ClusterPolicy.Placement(20, 0, 260), ClusterPolicy.placement(300, 260))
    }

    /** The driver's gauge on the Navigation tab only, the charge's while charging; the car's own page in reverse, screen off, in maintenance. */
    @Test fun shownOnTheNavigationTabOnly() {
        fun shown(on: Boolean = true, charging: Boolean = false, tab: ClusterTab? = ClusterTab.NAVIGATION, gear: Int? = 4, screen: Boolean = true, maintenance: Boolean = false) =
            ClusterPolicy.resolveVisibleGauge(on, ClusterGaugeKind.BATTERY, charging, tab, gear, screen, maintenance)
        assertEquals(ClusterGaugeKind.BATTERY, shown())
        assertEquals(ClusterGaugeKind.BATTERY, shown(gear = null))
        assertEquals(ClusterGaugeKind.CHARGING, shown(charging = true, gear = 1))
        for (tab in ClusterTab.entries + null) if (tab != ClusterTab.NAVIGATION) for (charging in listOf(false, true)) assertNull("$tab", shown(charging = charging, tab = tab))
        assertNull(shown(on = false)); assertNull(shown(on = false, charging = true))
        assertNull(shown(gear = ClusterPolicy.GEAR_REVERSE)); assertNull(shown(screen = false)); assertNull(shown(maintenance = true))
    }

    @Test fun readySignalsOrderMatchesSaicHandshake() {
        assertEquals(
            listOf(ClusterPolicy.PROP_MEDIA_READY, ClusterPolicy.PROP_NAVI_READY),
            ClusterPolicy.readySignalsFor(ClusterTab.NAVIGATION),
        )
        assertEquals(
            listOf(ClusterPolicy.PROP_NAVI_READY, ClusterPolicy.PROP_MEDIA_READY),
            ClusterPolicy.readySignalsFor(ClusterTab.MEDIA),
        )
        assertNull(ClusterPolicy.readySignalsFor(ClusterTab.TRIP_COMPUTER))
        assertNull(ClusterPolicy.readySignalsFor(null))
    }

    @Test fun joystickStepperCyclesOnlyOnShortReleasesInClusterFocus() {
        val stepper = JoystickStepper()
        assertNull(stepper.onKey(JoystickStepper.KEY_DOWN, down = true, longPress = false, nowMs = 1000L))
        assertEquals(1, stepper.onKey(JoystickStepper.KEY_DOWN, down = false, longPress = false, nowMs = 1060L))
        assertNull(stepper.onKey(JoystickStepper.KEY_DOWN, down = false, longPress = false, nowMs = 1100L))
        assertNull(stepper.onKey(JoystickStepper.KEY_UP, down = true, longPress = false, nowMs = 1300L))
        assertEquals(-1, stepper.onKey(JoystickStepper.KEY_UP, down = false, longPress = false, nowMs = 1350L))
        assertNull(stepper.onKey(JoystickStepper.KEY_DOWN, down = true, longPress = true, nowMs = 1600L))
        assertNull(stepper.onKey(JoystickStepper.KEY_DOWN, down = false, longPress = false, nowMs = 1800L))

        val focus = ClusterPolicy.SWC_MODE_CLUSTER
        assertTrue(JoystickStepper.canStep(focus, gaugeVisible = true, chargingOverride = false))
        for (other in listOf(null, 0, 2)) assertFalse(JoystickStepper.canStep(other, gaugeVisible = true, chargingOverride = false))
        assertFalse(JoystickStepper.canStep(focus, gaugeVisible = false, chargingOverride = false))
        assertFalse(JoystickStepper.canStep(focus, gaugeVisible = true, chargingOverride = true))
    }

    /** Up and down on the wheel's stick: the gauges ticked for the cluster, round and round, and no other. */
    @Test fun theStickGoesThroughTheChosenOnes() {
        assertEquals("nothing chosen, nothing to go through", null, ClusterOverlayController.cycleGauge(ctx, +1))
        set.cluster = true; set.gauges = listOf(Gauge.DRIFT); assertNull("only one", ClusterOverlayController.cycleGauge(ctx, +1))
        set.gauges = listOf(Gauge.BATTERY, Gauge.DRIFT, Gauge.ARC); set.clusterNow = Gauge.ARC; set.on = true; set.now = Gauge.DRIFT
        assertEquals(listOf(Gauge.DRIFT, Gauge.BATTERY, Gauge.ARC), List(3) { ClusterOverlayController.cycleGauge(ctx, +1) })
        assertEquals(Gauge.BATTERY, ClusterOverlayController.cycleGauge(ctx, -1))
        assertEquals("the last one is there again", Gauge.BATTERY, set.clusterNow)
        assertEquals("the Tyres tab is not touched", Gauge.DRIFT, set.now)
    }

    /** What an earlier version saved is found again: the cluster comes back on the gauge it was left on, without a touch. */
    @Test fun comesBackAsItWasLeft() {
        prefs.raw.edit().putBoolean("cluster_nav_takeover", true).putString("gauge_set", "arc,waves,live").putString("cluster_now", "live").commit()
        assertTrue(set.cluster); assertEquals(Gauge.LIVE, set.clusterNow)
        assertFalse("the Vehicle page has its own switch", set.on)
        prefs.raw.edit().putString("cluster_now", "gone").commit()
        assertEquals("one no longer there: the first", Gauge.ARC, set.clusterNow)
    }

    /** With a cluster display there, the gauge is on it, seen, and goes away when switched off. */
    @Test fun attachedToTheClusterDisplay() {
        val id = org.robolectric.shadows.ShadowDisplayManager.addDisplay("w800dp-h480dp-land-mdpi")
        fun wait() = repeat(40) { Thread.sleep(25); shadowOf(Looper.getMainLooper()).idleFor(50, TimeUnit.MILLISECONDS) }
        fun shown() = org.robolectric.util.ReflectionHelpers.getField<ClusterGaugeView?>(ClusterOverlayController, "view")
        set.gauges = listOf(Gauge.BATTERY)
        ClusterOverlayController.setNavTakeover(ctx, true); wait()
        val v = shown()
        assertTrue("on the cluster", v != null); assertEquals(id, v!!.context.getSystemService(android.view.WindowManager::class.java).defaultDisplay.displayId)
        assertEquals(View.VISIBLE, v.visibility); assertEquals(ClusterGaugeKind.BATTERY, v.gaugeKind)
        assertTrue(ClusterOverlayController.isGaugeVisible())
        ClusterOverlayController.setNavTakeover(ctx, false); wait()
        assertNull(shown())
    }

    /** On the instruments' black and nothing else around, whatever the gauge, the colours and the drive mode. */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun everyGaugeOnTheClusterBlack() {
        val view = ClusterGaugeView(ctx)
        val exact = View.MeasureSpec.makeMeasureSpec(260, View.MeasureSpec.EXACTLY)
        view.measure(exact, exact); view.layout(0, 0, 260, 260)
        val bmp = Bitmap.createBitmap(260, 260, Bitmap.Config.ARGB_8888)
        fun check(kind: ClusterGaugeKind, snap: app.mg4dash.cluster.ClusterSnapshot, at: String) {
            bmp.eraseColor(0); view.bind(kind, snap, animateMs = 0L); view.draw(Canvas(bmp))
            for ((x, y) in listOf(2 to 2, 257 to 2, 2 to 257, 257 to 257)) assertEquals(at, ClusterGaugeView.CLUSTER_BG, bmp.getPixel(x, y))
            assertTrue("$at: drawn", (0 until 260 step 4).any { x -> (0 until 260 step 4).any { y -> bmp.getPixel(x, y) != ClusterGaugeView.CLUSTER_BG } })
        }
        val base = ClusterHardware.demoSnapshot(ctx, set, 0L)
        for (kind in ClusterGaugeKind.entries) check(kind, base, "$kind")
        for (g in Gauge.entries) for (c in ColourTheme.entries) for ((mode, kw) in listOf(DriftGaugeThemes.MODE_ECO to -32.4f, DriftGaugeThemes.MODE_SPORT to 148.5f))
            check(g.onCluster, base.copy(gauge = base.gauge.copy(powerKw = kw), theme = GaugeLook().with(c).theme(g, mode)), "$g $c $mode $kw")
        bmp.recycle()
    }

    @Test fun shortcutTileAndPopup() {
        assertFalse("off by default", prefs.clusterNavTakeover)
        set.gauges = listOf(Gauge.DRIFT, Gauge.BATTERY); assertFalse("chosen is not on", prefs.clusterNavTakeover)
        val before = ShortcutTiles.read(ctx, ShortcutTiles.Tile.CLUSTER)
        assertTrue(before.available); assertFalse(before.inverted)

        ShortcutTiles.act(ctx, ShortcutTiles.Tile.CLUSTER, before)
        shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS)
        assertTrue(prefs.clusterNavTakeover)
        assertEquals("the same gauges come back", listOf(Gauge.DRIFT, Gauge.BATTERY), set.gauges)
        assertTrue(ShortcutTiles.read(ctx, ShortcutTiles.Tile.CLUSTER).inverted)

        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        a.setTheme(R.style.Theme_MG4Launcher)
        app.mg4dash.ui.GaugePopup.open(a)
        assertEquals("over the settings", app.mg4dash.settings.SettingsActivity::class.java.name, shadowOf(a).nextStartedActivity.component!!.className)

        set.clusterNow = Gauge.BATTERY
        for (k in prefs.raw.all.keys.filter { it.startsWith("cluster_") } + "cluster_power_learned") {
            assertTrue("key $k must be classified", Profiles.classified(k)); assertFalse("$k: the car's, not the driver's", Profiles.isPersonal(k))
        }
    }
}
