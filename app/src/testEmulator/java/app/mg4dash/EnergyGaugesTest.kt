package app.mg4dash

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import app.mg4dash.energy.ConsumptionCurve.Curves
import app.mg4dash.energy.DriveEnergy
import app.mg4dash.energy.EnergyMonitor.Totals
import app.mg4dash.energy.PowerTrace
import app.mg4dash.ui.Gauge
import app.mg4dash.ui.GaugeLook
import app.mg4dash.ui.SimpleGaugeView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The gauges of the drive's energy: the right figures, drawn the right way round. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [28], qualifiers = "en-w1920dp-h720dp-land-mdpi")
class EnergyGaugesTest {
    @After fun clear() = PowerTrace.clearForTest()

    /** Two minutes, a value a second; a hole where nothing was read; now only while driving. */
    @Test fun theLastTwoMinutes() {
        PowerTrace.clearForTest()
        assertTrue(PowerTrace.kw(1_000_000L).all { it == null }); assertNull(PowerTrace.per100(1_000_000L))
        // A second and a bit between readings, as the car gives them
        var at = 1_000_000L; repeat(200) { at += 1_012; PowerTrace.add(at, it.toFloat(), 80f) }
        val kw = PowerTrace.kw(at)
        assertEquals(PowerTrace.SECONDS, kw.size); assertEquals(199f, kw.last()!!, 0f); assertTrue("no hole: $kw", kw.none { it == null })
        assertEquals("the oldest first", kw.map { it!! }.sorted(), kw); assertEquals(199f - 119 / 1.012f, kw.first()!!, 1.5f)
        assertEquals("over five seconds", 197f / 80f * 100f, PowerTrace.per100(at)!!, 1.5f)
        PowerTrace.add(at + 1_000, 12f, 4f); assertNull("standing, none", PowerTrace.per100(at + 1_000))
        PowerTrace.add(at + 31_000, 5f, 50f); val later = PowerTrace.kw(at + 31_000)
        assertEquals(5f, later.last()!!, 0f); assertTrue("asleep meanwhile", later.subList(95, 117).all { it == null }); assertTrue(later.take(80).none { it == null })
        assertNull("too old to be now", PowerTrace.per100(at + 40_000))
    }

    @Test fun theDrivesFigures() {
        val trip = Totals(outKwh = 4f, regenKwh = 1f, km = 20, dist = 20f)
        val e = DriveEnergy.of(trip, Curves(trip = listOf(15f, 16f), charge = List(40) { it.toFloat() } + listOf(15f, 16f)))
        assertEquals(DriveEnergy.KMS, e.lastKms.size); assertEquals("the trips before too", listOf(39f, 15f, 16f), e.lastKms.takeLast(3)); assertEquals(2, e.thisTrip)
        assertEquals(15f, e.tripPer100!!, 0.01f)
        assertEquals("charged on the way: this trip has more", listOf(3f, 4f, 5f), DriveEnergy.of(trip, Curves(trip = listOf(3f, 4f, 5f), charge = listOf(5f))).lastKms)
    }

    private fun drawn(g: Gauge, e: DriveEnergy): Pair<SimpleGaugeView, Bitmap> {
        val v = SimpleGaugeView(RuntimeEnvironment.getApplication()); val side = View.MeasureSpec.makeMeasureSpec(588, View.MeasureSpec.EXACTLY)
        v.measure(side, side); v.layout(0, 0, 588, 588); v.kind = g.kind; v.theme = GaugeLook().theme(g, 3); v.snapshot = PowerGaugeTextTest.sample(20f).copy(energy = e)
        return v to Bitmap.createBitmap(588, 588, Bitmap.Config.ARGB_8888).also { v.draw(Canvas(it)) }
    }
    private fun Bitmap.count(colour: Int, x: IntRange = 0 until width, y: IntRange = 0 until height) = x.sumOf { i -> y.count { getPixel(i, it) == colour } }
    private val base = DriveEnergy.demo(4_000L) { 20f }

    /** The two minutes under the dial: what was drawn above the line, what was recovered under it, in their own colours. */
    @Test fun drawnAboveRecoveredUnder() {
        fun near(p: Int, c: Int) = listOf(16, 8, 0).all { kotlin.math.abs((p shr it and 255) - (c shr it and 255)) < 12 }
        for (gauge in listOf(Gauge.LIVE, Gauge.ORB)) {
            fun half(kw: Float) = drawn(gauge, base.copy(power = List(120) { kw })).let { (g, p) -> listOf(g.theme.cruise, g.theme.regen).map { c -> (120 until 540).sumOf { x -> (430 until 588).count { y -> near(p.getPixel(x, y), c) } } } }
            half(40f).let { assertTrue("$it", it[0] > 400 && it[1] == 0) }; half(-20f).let { assertTrue("$it", it[1] > 400 && it[0] < it[1] / 4) }
        }
    }

    /** The more a km took the higher its bar, in the red zone's colour over the average; the trips before have none of it. */
    @Test fun aBarForEachKm() {
        fun bars(kms: List<Float>, mine: Int = kms.size) = drawn(Gauge.HISTORY, base.copy(lastKms = kms, thisTrip = mine)).let { (v, b) -> b.count(v.theme.cruise, y = 170 until 540) to b.count(v.theme.redline, y = 170 until 540) }
        val low = bars(List(20) { 8f }); val high = bars(List(20) { 14f }); val over = bars(List(20) { 25f })
        assertTrue("$low $high", high.first > low.first * 1.5f && low.second == 0 && high.second == 0); assertTrue("$over", over.second > 5_000 && over.first > 10_000)
        assertEquals("fainter", 0 to 0, bars(List(20) { 25f }, mine = 0)); val one = bars(listOf(14f)); assertTrue("one km, one bar: $one", one.first in high.first / 30..high.first / 12)
        assertEquals(0 to 0, bars(emptyList()))
    }

    /** What is said of them, for who does not see them; and nothing known yet draws all the same. */
    @Test fun saidAndEmpty() {
        assertEquals("History: 24.4 kWh/100 km", drawn(Gauge.HISTORY, base).first.contentDescription)
        assertEquals("Liquid orb: 20.0 kW", drawn(Gauge.ORB, base).first.contentDescription)
        assertEquals("Electric ring: 20.0 kW", drawn(Gauge.LIVE, base).first.contentDescription)
        assertTrue("—" in drawn(Gauge.HISTORY, DriveEnergy()).first.contentDescription); for (g in listOf(Gauge.LIVE, Gauge.ORB)) drawn(g, DriveEnergy())
    }
}
