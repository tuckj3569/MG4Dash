package app.mg4dash

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import androidx.core.graphics.ColorUtils
import app.mg4dash.cluster.ClusterGaugeKind
import app.mg4dash.cluster.ClusterGaugeView
import app.mg4dash.cluster.ClusterHardware
import app.mg4dash.cluster.ClusterOverlayController
import app.mg4dash.cluster.ClusterPolicy
import app.mg4dash.cluster.ClusterPolicy.DisplayInfo
import app.mg4dash.cluster.ClusterPolicy.JoystickStepper
import app.mg4dash.cluster.ClusterTab
import app.mg4dash.cluster.NightDim
import app.mg4dash.car.CarProps
import app.mg4dash.system.Prefs
import app.mg4dash.system.Profiles
import app.mg4dash.ui.DriftGaugeThemes
import app.mg4dash.ui.Gauge
import app.mg4dash.ui.GaugeLook
import app.mg4dash.ui.GaugePlace
import app.mg4dash.ui.ColourTheme
import app.mg4dash.ui.GaugeSet
import app.mg4dash.ui.ShortcutTiles
import app.mg4dash.ui.Themes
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
    private val spot get() = set.spot(GaugePlace.CLUSTER)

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
        spot.on = true; set.gauges = listOf(Gauge.TWIN); assertNull("only one", ClusterOverlayController.cycleGauge(ctx, +1))
        set.gauges = listOf(Gauge.TYRES, Gauge.TWIN, Gauge.HAND); spot.now = Gauge.HAND; set.spot(GaugePlace.TYRES).apply { on = true; now = Gauge.TWIN }
        assertEquals(listOf(Gauge.TWIN, Gauge.TYRES, Gauge.HAND), List(3) { ClusterOverlayController.cycleGauge(ctx, +1) })
        assertEquals(Gauge.TYRES, ClusterOverlayController.cycleGauge(ctx, -1))
        assertEquals("the last one is there again", Gauge.TYRES, spot.now)
        assertEquals("the Tyres tab is not touched", Gauge.TWIN, set.spot(GaugePlace.TYRES).now)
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
        val base = ClusterHardware.demoSnapshot(ctx, spot, 0L)
        for (kind in ClusterGaugeKind.entries) check(kind, base, "$kind")
        for (g in Gauge.entries) for (c in ColourTheme.entries) for ((mode, kw) in listOf(DriftGaugeThemes.MODE_ECO to -32.4f, DriftGaugeThemes.MODE_SPORT to 148.5f))
            check(g.onCluster, base.copy(driveMode = mode, powerKw = kw, driftTheme = GaugeLook().with(c).theme(g, mode)), "$g $c $mode $kw")
        bmp.recycle()
    }

    /** The lights decide, once they have stayed so: a bridge or a flash changes nothing, an answer missed neither. */
    @Test fun nightFollowsTheLights() {
        val hold = ClusterPolicy.NightHold()
        assertTrue("not known yet: never dazzling", hold.update(null, 0))
        assertFalse("the first answer at once", hold.update(false, 500))
        assertFalse(hold.update(true, 1_000)); assertFalse("a bridge", hold.update(true, 5_900)); assertFalse(hold.update(false, 6_000))
        assertFalse("counted again from the start", hold.update(true, 7_000)); assertFalse(hold.update(true, 11_900)); assertTrue(hold.update(true, 12_000))
        assertTrue("no answer: as it was", hold.update(null, 60_000))
        assertTrue(hold.update(false, 61_000)); assertFalse(hold.update(false, 66_000))
    }

    /** The side lights, as the app's theme takes them (the simulated car has no day / night mode to read). */
    @Test fun theLightsAreRead() {
        fun car(side: Int, mode: Int) { CarProps.setIntArea(Themes.SIDE_LIGHTS, 0, side, "test"); CarProps.setIntArea(Themes.DAY_NIGHT, 0x1000000, mode, "test") }
        try {
            prefs.nightBySun = false; Themes.readyForTest = true
            car(3, 1); assertEquals(true, ClusterHardware.readNight(ctx))
            car(0, 1); assertEquals(false, ClusterHardware.readNight(ctx))
            Themes.readyForTest = false; assertNull("the car does not answer yet", ClusterHardware.readNight(ctx))
        } finally { Themes.readyForTest = null; car(0, 1) }
    }

    /** On by itself, kept as chosen, each touch the next one. */
    @Test fun theNightDimmingChosen() {
        assertEquals(NightDim.MEDIUM, prefs.clusterNightDim)
        val seen = List(NightDim.entries.size) { prefs.clusterNightDim.also { prefs.clusterNightDim = it.next() } }
        assertEquals(NightDim.entries.toSet(), seen.toSet()); assertEquals(NightDim.MEDIUM, prefs.clusterNightDim)
        NightDim.entries.zipWithNext { a, b -> assertTrue("$b dims more than $a", b.veil > a.veil && b.glow < a.glow) }
    }

    /** Every gauge gives less light the stronger the choice, on the same black all around, and its figures are still read. */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun everyGaugeDimmedAtNight() {
        val view = ClusterGaugeView(ctx); val exact = View.MeasureSpec.makeMeasureSpec(260, View.MeasureSpec.EXACTLY)
        view.measure(exact, exact); view.layout(0, 0, 260, 260)
        val bmp = Bitmap.createBitmap(260, 260, Bitmap.Config.ARGB_8888); val px = IntArray(260 * 260)
        fun light(kind: ClusterGaugeKind, snap: app.mg4dash.cluster.ClusterSnapshot): Pair<Double, Double> {
            bmp.eraseColor(0); view.bind(kind, snap, animateMs = 0L); view.draw(Canvas(bmp)); bmp.getPixels(px, 0, 260, 0, 0, 260, 260)
            for (at in listOf(0, 259, 259 * 260, 260 * 260 - 1)) assertEquals("$kind ${snap.dim}: the black", ClusterGaugeView.CLUSTER_BG, px[at])
            val black = ColorUtils.calculateLuminance(ClusterGaugeView.CLUSTER_BG)
            return px.sumOf { ColorUtils.calculateLuminance(it) - black } to px.maxOf { ColorUtils.calculateContrast(it, ClusterGaugeView.CLUSTER_BG) }
        }
        val base = ClusterHardware.demoSnapshot(ctx, spot, 0L).copy(powerKw = 88f, driveMode = 3)
        val shown = Gauge.entries.map { it.onCluster to base.copy(driftTheme = GaugeLook().theme(it, 3)) } + (ClusterGaugeKind.CHARGING to base.copy(charging = true))
        for ((kind, snap) in shown) {
            light(kind, snap)   // the first drawing after another gauge is left aside: the brushes are shared
            val all = NightDim.entries.map { light(kind, snap.copy(dim = it)) }
            all.zipWithNext { a, b -> assertTrue("$kind ${snap.driftTheme?.layout}: $all", b.first < a.first * 0.85) }
            assertTrue("$kind ${snap.driftTheme?.layout}: still read, $all", all.last().second >= 4.5)
            assertEquals("$kind ${snap.driftTheme?.layout}: by day as before", all.first(), light(kind, snap))
        }
        bmp.recycle()
    }

    @Test fun shortcutTileAndPopup() {
        assertFalse("off by default", prefs.clusterNavTakeover)
        set.gauges = listOf(Gauge.CHRONO, Gauge.BATTERY); assertFalse("chosen is not on", prefs.clusterNavTakeover)
        val before = ShortcutTiles.read(ctx, ShortcutTiles.Tile.CLUSTER)
        assertTrue(before.available); assertFalse(before.inverted)

        ShortcutTiles.act(ctx, ShortcutTiles.Tile.CLUSTER, before)
        shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS)
        assertTrue(prefs.clusterNavTakeover)
        assertEquals("the same gauges come back", listOf(Gauge.CHRONO, Gauge.BATTERY), spot.gauges)
        assertTrue(ShortcutTiles.read(ctx, ShortcutTiles.Tile.CLUSTER).inverted)

        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        a.setTheme(R.style.Theme_MG4Launcher)
        app.mg4dash.ui.GaugePopup.open(a)
        assertEquals("over the settings", app.mg4dash.settings.SettingsActivity::class.java.name, shadowOf(a).nextStartedActivity.component!!.className)

        spot.now = Gauge.BATTERY
        for (k in prefs.raw.all.keys.filter { it.startsWith("cluster_") } + "cluster_power_learned") {
            assertTrue("key $k must be classified", Profiles.classified(k)); assertFalse("$k: the car's, not the driver's", Profiles.isPersonal(k))
        }
    }
}
