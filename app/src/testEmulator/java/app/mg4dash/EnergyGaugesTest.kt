package app.mg4dash

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import app.mg4dash.energy.ConsumptionCurve.Curves
import app.mg4dash.energy.DriveEnergy
import app.mg4dash.energy.EnergyMonitor.Totals
import app.mg4dash.energy.PowerTrace
import app.mg4dash.ui.ColourTheme
import app.mg4dash.ui.DriftGaugeThemes
import app.mg4dash.ui.EnergyGauges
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
        val trip = Totals(outKwh = 4f, regenKwh = 1f, climKwh = 0.6f, accKwh = 0.2f, heatKwh = 0.2f, km = 20, dist = 20f); val charge = Totals(outKwh = 30f, regenKwh = 5f, km = 125, dist = 125f)
        fun of(t: Totals = trip, c: Curves = Curves(trip = listOf(15f, 16f), charge = List(40) { it.toFloat() } + listOf(15f, 16f)), soc: Float? = 50f, price: Float = 0.25f) = DriveEnergy.of(t, charge, c, soc, 60f, price)
        val e = of()
        assertEquals(DriveEnergy.KMS, e.lastKms.size); assertEquals("the trips before too", listOf(39f, 15f, 16f), e.lastKms.takeLast(3)); assertEquals(2, e.thisTrip)
        assertEquals(15f, e.tripPer100!!, 0.01f); assertEquals("half of 60 kWh at 15", 200f, e.rangeKm!!, 0.1f)
        assertEquals("driving without what was recovered: they add up to what was used", listOf(2f, 0.6f, 0.2f, 0.2f), e.parts.map { Math.round(it * 100) / 100f }); assertEquals(e.usedKwh, e.parts.sum(), 0.01f)
        assertEquals(3f, e.usedKwh, 0f); assertEquals(1f, e.recoveredKwh, 0f); assertEquals(20f, e.km, 0f); assertEquals(0.75f, e.cost!!, 0.001f)
        assertNull("no price, no cost", of(price = 0f).cost)
        assertEquals("charged on the way: this trip has more", listOf(3f, 4f, 5f), of(c = Curves(trip = listOf(3f, 4f, 5f), charge = listOf(5f))).lastKms)
        assertEquals("just started: as since the charge, 20", 150f, of(t = Totals(outKwh = 0.6f, km = 1, dist = 1f)).rangeKm!!, 0.1f)
        assertNull(of(soc = null).rangeKm); assertNull(DriveEnergy.of(Totals(), Totals(), Curves(), 50f, 60f, 0f).rangeKm)
        // Hardly any heating is none
        assertEquals(0f, of(t = trip.copy(heatKwh = 0.02f)).parts[3], 0f)
    }

    /** The parts of the ring can be told apart, whatever the theme, the drive mode and the page. */
    @Test fun fourColours() {
        for (page in listOf(0xFF05070A.toInt(), 0xFFF2F3F5.toInt())) for (c in ColourTheme.entries) for (m in DriftGaugeThemes.MODES) {
            val shades = EnergyGauges.shades(DriftGaugeThemes.onPage(GaugeLook().with(c).theme(Gauge.ENERGY, m), page), page)
            assertEquals(4, shades.size)
            for (i in shades.indices) for (j in 0 until i) assertTrue("$c $m ${Integer.toHexString(page)} $i $j: ${shades.map(Integer::toHexString)}", EnergyGauges.apart(shades[i], shades[j]) >= 80)
        }
    }

    private fun drawn(g: Gauge, e: DriveEnergy): Pair<SimpleGaugeView, Bitmap> {
        val v = SimpleGaugeView(RuntimeEnvironment.getApplication()); val side = View.MeasureSpec.makeMeasureSpec(588, View.MeasureSpec.EXACTLY)
        v.measure(side, side); v.layout(0, 0, 588, 588); v.kind = g.kind; v.theme = GaugeLook().theme(g, 3); v.snapshot = PowerGaugeTextTest.sample(20f).copy(energy = e)
        return v to Bitmap.createBitmap(588, 588, Bitmap.Config.ARGB_8888).also { v.draw(Canvas(it)) }
    }
    private fun Bitmap.count(colour: Int, x: IntRange = 0 until width, y: IntRange = 0 until height) = x.sumOf { i -> y.count { getPixel(i, it) == colour } }
    private val base = DriveEnergy.demo(4_000L, 76f, 61f, 0f) { 20f }

    /** Less than the average to the left, more to the right; nothing while standing. */
    @Test fun lessIsLeft() {
        val left = 0 until 280; val right = 308 until 588; val arc = 0 until 280
        for ((now, less) in listOf(6f to true, 30f to false, -10f to true, 80f to false)) {
            val (v, b) = drawn(Gauge.LIVE, base.copy(nowPer100 = now, power = emptyList()))
            val good = b.count(v.theme.cruise, left, arc) to b.count(v.theme.cruise, right, arc); val bad = b.count(v.theme.redline, left, arc) to b.count(v.theme.redline, right, arc)
            assertTrue("$now: $good $bad", if (less) good.first > 1_000 && good.second == 0 && bad == 0 to 0 else bad.second > 1_000 && bad.first == 0 && good == 0 to 0)
        }
        val (v, b) = drawn(Gauge.LIVE, base.copy(nowPer100 = null, power = emptyList())); assertEquals(0, b.count(v.theme.cruise) + b.count(v.theme.redline, y = arc))
        // Drawn above the line, recovered under it
        fun half(kw: Float) = drawn(Gauge.LIVE, base.copy(nowPer100 = null, power = List(120) { kw })).let { (g, p) -> p.count(g.theme.cruise, y = 420 until 588) to p.count(g.theme.regen, y = 420 until 588) }
        assertTrue("${half(40f)}", half(40f).let { it.first > 400 && it.second == 0 }); assertTrue("${half(-20f)}", half(-20f).let { it.first == 0 && it.second > 400 })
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
        assertEquals("History: 24.4 kWh/100 km", drawn(Gauge.HISTORY, base).first.contentDescription); assertEquals("Energy: 301 km", drawn(Gauge.ENERGY, base).first.contentDescription)
        assertTrue(drawn(Gauge.TRIP, base).first.contentDescription.let { "Used 2.9 kWh" in it && "Recovered 1.2 kWh" in it && "Distance 18.6 km" in it && "Average 15.4" in it })
        assertTrue("with a price, the cost", drawn(Gauge.TRIP, base.copy(cost = 0.72f)).first.contentDescription.let { "Cost" in it && "0.72" in it && "Average" !in it })
        for (g in listOf(Gauge.HISTORY, Gauge.ENERGY, Gauge.LIVE)) assertTrue("$g", "—" in drawn(g, DriveEnergy()).first.contentDescription); drawn(Gauge.TRIP, DriveEnergy())
    }
}
