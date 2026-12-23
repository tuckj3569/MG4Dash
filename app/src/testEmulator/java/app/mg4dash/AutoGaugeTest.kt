package app.mg4dash

import app.mg4dash.cluster.AutoGauge
import app.mg4dash.cluster.ClusterGaugeKind
import app.mg4dash.cluster.ClusterPolicy
import app.mg4dash.cluster.ClusterRule
import app.mg4dash.cluster.ClusterTyre
import app.mg4dash.cluster.ClusterTyreAlert
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The cluster's gauge changing by itself: what takes the driver's place, for how long, and each rule on its own switch. */
class AutoGaugeTest {
    private val own = ClusterGaugeKind.DRIFT_POWER
    private val all = ClusterRule.entries.toSet()

    /** A car driven through time, a pass every half second as on the cluster. */
    private inner class Drive(var rules: Set<ClusterRule> = all) {
        val auto = AutoGauge()
        var now = 100_000L
        var car = AutoGauge.Car(screenOn = true, ready = true, gearRaw = DRIVE, charging = false, tyres = tyres())
        var seen = true
        fun pass() = auto.pick(own, rules, car, seen, now).also { now += 500 }
        /** Every gauge shown over [seconds], each once in a row. */
        fun run(seconds: Int): List<ClusterGaugeKind> = List(seconds * 2) { pass() }.fold(emptyList()) { l, k -> if (l.lastOrNull() == k) l else l + k }
        fun settled() = apply { run(70) }
    }

    private fun tyres(alert: ClusterTyreAlert = ClusterTyreAlert.NORMAL, wheel: Int = 0, kpa: Int? = 250) =
        List(4) { ClusterTyre(kpa, kpa?.toString(), 22, if (it == wheel) alert else ClusterTyreAlert.NORMAL) }

    @Test fun theTyresAtTheStart() {
        val d = Drive()
        assertEquals(List(12) { ClusterGaugeKind.TYRES } + own, List(13) { d.pass() })
        assertEquals("once", listOf(own), d.run(120))
        d.car = d.car.copy(ready = null); assertEquals("READY not read for a moment is no start", listOf(own), d.run(5))
        d.car = d.car.copy(ready = true); assertEquals(listOf(own), d.run(5))
        d.car = d.car.copy(ready = false); assertEquals(listOf(own), d.run(5))
        d.car = d.car.copy(ready = true); assertEquals("started again", listOf(ClusterGaugeKind.TYRES, own), d.run(20))
        d.car = d.car.copy(ready = null, screenOn = false); d.run(5)
        d.car = d.car.copy(screenOn = true); assertEquals("the screen on again, where READY is not said", listOf(ClusterGaugeKind.TYRES, own), d.run(20))
    }

    @Test fun theStartWaitsForThePageAndThePressures() {
        Drive().apply { car = car.copy(tyres = tyres(kpa = null)); assertEquals(listOf(own), run(10)); car = car.copy(tyres = tyres()); assertEquals(listOf(ClusterGaugeKind.TYRES, own), run(10)) }
        Drive().apply { seen = false; run(20); seen = true; assertEquals(listOf(ClusterGaugeKind.TYRES, own), run(10)) }
        Drive().apply { seen = false; run(61); seen = true; assertEquals("too late to be the start", listOf(own), run(10)) }
    }

    @Test fun anAlertOncePerWheelAndKind() {
        val d = Drive().settled()
        for (alert in listOf(ClusterTyreAlert.LOW, ClusterTyreAlert.SENSOR, ClusterTyreAlert.HOT)) {
            d.car = d.car.copy(tyres = tyres(alert)); assertEquals("$alert", listOf(own, ClusterGaugeKind.TYRES, own), d.run(30))
            d.car = d.car.copy(tyres = tyres()); d.run(5)
            d.car = d.car.copy(tyres = tyres(alert)); assertEquals("$alert around its limit", listOf(own), d.run(30))
        }
        d.car = d.car.copy(tyres = tyres(ClusterTyreAlert.LOW, wheel = 2)); assertEquals("another wheel", listOf(own, ClusterGaugeKind.TYRES, own), d.run(30))
        d.car = d.car.copy(tyres = tyres(ClusterTyreAlert.WATCH, wheel = 1)); assertEquals("only to watch", listOf(own), d.run(30))
        d.car = d.car.copy(tyres = tyres(ClusterTyreAlert.LOW, wheel = 3)); d.pass(); d.pass(); d.car = d.car.copy(tyres = tyres()); assertEquals("a single wrong reading", listOf(own), d.run(30))
    }

    @Test fun anAlertWaitsForThePage() {
        val d = Drive().settled(); d.seen = false
        d.car = d.car.copy(tyres = tyres(ClusterTyreAlert.LOW)); d.run(200)
        d.seen = true; assertEquals(listOf(ClusterGaugeKind.TYRES, own), d.run(30))
    }

    @Test fun theBatteryInP() {
        val d = Drive().settled()
        d.car = d.car.copy(gearRaw = PARK); assertEquals(listOf(ClusterGaugeKind.BATTERY), d.run(30))
        d.car = d.car.copy(gearRaw = null); assertEquals("not read for a moment", ClusterGaugeKind.BATTERY, d.pass()); assertEquals("not read any more", listOf(ClusterGaugeKind.BATTERY, own), d.run(10))
        d.car = d.car.copy(gearRaw = PARK); d.run(5); d.car = d.car.copy(gearRaw = DRIVE); assertEquals("at once when leaving P", own, d.pass())
        d.car = d.car.copy(gearRaw = PARK, tyres = tyres(ClusterTyreAlert.LOW)); assertEquals("an alert over it", listOf(ClusterGaugeKind.BATTERY, ClusterGaugeKind.TYRES, ClusterGaugeKind.BATTERY), d.run(30))
    }

    @Test fun theChargeBeforeTheRest() {
        val d = Drive().settled(); d.car = d.car.copy(gearRaw = PARK, charging = true, tyres = tyres(ClusterTyreAlert.LOW))
        assertEquals(listOf(ClusterGaugeKind.CHARGING), d.run(30))
        d.car = d.car.copy(charging = false); assertEquals("the alert was kept", listOf(ClusterGaugeKind.TYRES, ClusterGaugeKind.BATTERY), d.run(30))
    }

    /** The stick brings the driver's gauge back, until the car is parked again; it then goes through the gauges as before. */
    @Test fun backToTheDriversGauge() {
        val d = Drive(); d.pass(); assertTrue(d.auto.dismiss()); assertEquals(listOf(own), d.run(5)); assertFalse("already there", d.auto.dismiss())
        d.car = d.car.copy(gearRaw = PARK); assertEquals(ClusterGaugeKind.BATTERY, d.pass()); assertTrue(d.auto.dismiss()); assertFalse("pressed again before it is drawn", d.auto.dismiss())
        assertEquals(listOf(own), d.run(30))
        d.car = d.car.copy(gearRaw = DRIVE); d.pass(); d.car = d.car.copy(gearRaw = PARK); assertEquals(ClusterGaugeKind.BATTERY, d.pass())
        // The battery being the driver's own gauge: the next one at the first press, and seen
        val b = Drive().settled(); b.car = b.car.copy(gearRaw = PARK)
        assertEquals(ClusterGaugeKind.BATTERY, b.auto.pick(ClusterGaugeKind.BATTERY, all, b.car, true, b.now)); assertFalse(b.auto.dismiss()); assertEquals(own, b.pass())
    }

    @Test fun eachRuleOnItsOwn() {
        fun shown(rules: Set<ClusterRule>): Set<ClusterGaugeKind> {
            val d = Drive(rules); val seen = d.run(70).toMutableSet()
            d.car = d.car.copy(tyres = tyres(ClusterTyreAlert.LOW)); val alert = d.run(30); d.car = d.car.copy(gearRaw = PARK); seen += d.run(30); d.car = d.car.copy(charging = true); seen += d.run(30)
            assertEquals("$rules", ClusterRule.TYRE_ALERT in rules, ClusterGaugeKind.TYRES in alert)
            return seen - own
        }
        assertEquals(emptySet<ClusterGaugeKind>(), shown(emptySet()))
        assertEquals(setOf(ClusterGaugeKind.CHARGING), shown(setOf(ClusterRule.CHARGING)))
        assertEquals(setOf(ClusterGaugeKind.TYRES), shown(setOf(ClusterRule.START)))
        assertEquals(setOf(ClusterGaugeKind.BATTERY), shown(setOf(ClusterRule.PARKED)))
        assertEquals(emptySet<ClusterGaugeKind>(), shown(setOf(ClusterRule.TYRE_ALERT)))
        assertEquals(setOf(ClusterGaugeKind.TYRES, ClusterGaugeKind.BATTERY, ClusterGaugeKind.CHARGING), shown(all))
    }

    @Test fun whatATyreAlertIs() {
        fun of(kpa: Int?, state: Int? = 0, temp: Int? = 30) = ClusterPolicy.tyreAlert(kpa, state, temp)
        assertEquals(ClusterTyreAlert.NORMAL, of(250)); assertEquals(ClusterTyreAlert.NORMAL, of(null, null, null))
        assertEquals(ClusterTyreAlert.WATCH, of(230)); assertEquals(ClusterTyreAlert.LOW, of(219)); assertEquals(ClusterTyreAlert.SENSOR, of(250, state = 1))
        assertEquals(ClusterTyreAlert.NORMAL, of(290, temp = ClusterPolicy.TYRE_HOT_C - 1)); assertEquals(ClusterTyreAlert.HOT, of(290, temp = ClusterPolicy.TYRE_HOT_C))
        assertEquals("the pressure first", ClusterTyreAlert.LOW, of(200, temp = 95)); assertEquals(ClusterTyreAlert.HOT, of(230, temp = 95))
    }

    private companion object { const val PARK = 1; const val DRIVE = 4 }
}
