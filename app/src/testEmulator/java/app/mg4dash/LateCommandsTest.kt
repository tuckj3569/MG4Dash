package app.mg4dash

import android.content.Context
import android.os.Looper
import android.provider.Settings
import app.mg4dash.brightness.SmartBrightness
import app.mg4dash.car.CarBridge
import app.mg4dash.climate.ClimateHold
import app.mg4dash.system.Prefs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList

/** Smart brightness switched off, "Keep climate on" stopped: nothing they had started is sent afterwards. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class LateCommandsTest {
    private val ctx: Context get() = RuntimeEnvironment.getApplication()
    private val cr get() = ctx.contentResolver
    /** The absolute climate commands sent (power, A/C). */
    private val sent = CopyOnWriteArrayList<Pair<String, Int>>()
    private val before = CarBridge.state.value

    @Before fun clean() {
        ctx.getSharedPreferences("mg4launcher", Context.MODE_PRIVATE).edit().clear().commit()
        SmartBrightness.resumeForTest()
        // The clock starts again with each test: a slider moved in another one would still hold the changes back
        SmartBrightness::class.java.getDeclaredField("userUntil").apply { isAccessible = true }.setLong(SmartBrightness, 0L)
        ClimateHold.stop("test")
        CarBridge.cycleSink = { label, target -> sent += label to target }
    }

    @After fun reset() {
        ClimateHold.stop("test")
        CarBridge.cycleSink = null
        CarBridge.testState { before }
    }

    private fun brightness() = Settings.System.getInt(cr, "screen_brightness")
    private fun mode() = Settings.System.getInt(cr, "screen_brightness_mode")

    /** True once [what] holds, within [ms] of real time (the workers run on it). */
    private fun within(ms: Long, what: () -> Boolean): Boolean {
        val end = System.nanoTime() + ms * 1_000_000
        while (System.nanoTime() < end) { if (what()) return true; Thread.sleep(20) }
        return what()
    }

    // ── Smart brightness ──

    /** The worker's looper, whose delayed steps only run when the test moves the clock. */
    private fun worker(): Looper = (SmartBrightness::class.java.getDeclaredMethod("getWorker").apply { isAccessible = true }
        .invoke(SmartBrightness) as android.os.Handler).looper

    @Test fun brightnessSwitchedOffStopsTheChangeInProgress() {
        Settings.System.putInt(cr, "screen_brightness", 50)
        Settings.System.putInt(cr, "screen_brightness_mode", 1)
        SmartBrightness.ramp(ctx, 50, 220, 1_000)
        shadowOf(worker()).idleFor(Duration.ofMillis(300))
        val reached = brightness()
        assertTrue("the change had started ($reached)", reached in 51..219)
        assertEquals(0, mode())

        SmartBrightness.setEnabled(ctx, false)
        shadowOf(worker()).idleFor(Duration.ofSeconds(2))
        assertEquals("no step after the switch", reached, brightness())
        assertEquals("Android's automatic mode", 1, mode())
    }

    @Test fun brightnessChangeAskedOnceOffDoesNothing() {
        Settings.System.putInt(cr, "screen_brightness", 50)
        SmartBrightness.setEnabled(ctx, false)
        SmartBrightness.ramp(ctx, 50, 220, 300)
        shadowOf(worker()).idleFor(Duration.ofSeconds(1))
        assertEquals(50, brightness())
        assertEquals(1, mode())
    }

    @Test fun correctionNotLearntOnceBrightnessIsOff() {
        SmartBrightness.userSet(ctx, 240, final = true)
        SmartBrightness.setEnabled(ctx, false)
        shadowOf(worker()).idleFor(Duration.ofMillis(SmartBrightness.STABLE_MS + 500))
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(SmartBrightness.curve(ctx).points.isEmpty())
    }

    // ── Keep climate on ──

    private fun climate(hvac: Boolean = true) =
        CarBridge.testState { it.copy(hvacOn = hvac, acOn = false, autoOn = false, driverTemp = 19f, fanSpeed = 1, speedKmh = 0f, batteryPercent = 80) }

    private fun choose() { Prefs(ctx).climateHoldTemp = 23f; Prefs(ctx).climateHoldFan = 5 }

    @Test fun climateChoiceSentWhileTheModeRuns() {
        choose(); climate()
        ClimateHold.start(ctx, 0, 60)
        assertTrue(within(6_000) { CarBridge.state.value.driverTemp == 23f && CarBridge.state.value.fanSpeed == 5 })
    }

    @Test fun climateStoppedSendsNothingMore() {
        choose(); climate()
        ClimateHold.start(ctx, 0, 60)
        ClimateHold.stop("test")
        // The driver then turns the climate off: a late fan level would turn it back on
        climate(hvac = false)
        sent.clear()
        Thread.sleep(4_000)
        assertEquals(19f, CarBridge.state.value.driverTemp)
        assertEquals(1, CarBridge.state.value.fanSpeed)
        assertEquals("nothing sent", emptyList<Pair<String, Int>>(), sent.toList())
    }

    @Test fun compressorNotTurnedOnOnceACycleIsStopped() {
        climate()
        ClimateHold.schedule(ctx, System.currentTimeMillis(), 1, 15, 0, 0)
        assertTrue("the cycle started", within(6_000) { ClimateHold.status.value.phase == ClimateHold.Phase.ON })
        ClimateHold.stop("test")
        Thread.sleep(3_500)
        assertTrue("A/C sent after the stop: $sent", sent.none { it.first == "ac" })
    }

    @Test fun climateEndingSendsNothingBehindItsPowerOff() {
        choose(); climate()
        ClimateHold.start(ctx, 1, 0)
        assertTrue(within(3_000) { ClimateHold.status.value.phase == ClimateHold.Phase.ON })
        assertNotEquals("the choice still to come", 23f, CarBridge.state.value.driverTemp)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(61))
        assertTrue("the end", within(3_000) { sent.lastOrNull() == "power" to 0 })
        Thread.sleep(3_000)
        assertEquals(19f, CarBridge.state.value.driverTemp)
        assertEquals(1, CarBridge.state.value.fanSpeed)
        assertEquals("power" to 0, sent.last())
    }
}
