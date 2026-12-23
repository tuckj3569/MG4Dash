/*
 * MG4Dash — standalone instrument cluster gauges policy.
 * Cluster display geometry, tab IDs and ready-signal IDs informed by
 * MG4Control (GPL-3.0-or-later) and MG4Link (GPL-3.0-or-later).
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.mg4dash.cluster

import app.mg4dash.ui.GaugeKind
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** Tabs of the MG4 instrument cluster (`IPK_CLUSTER_TAB_BTN_STS`, 0x21407b18). */
enum class ClusterTab(val value: Int) {
    TRIP_COMPUTER(0),
    NAVIGATION(1),
    MEDIA(2),
    CALL(3),
    WARNINGS(4),
    SETTINGS(5),
    ADAS(6),
    RESERVED(7);

    companion object {
        fun fromValue(value: Int?): ClusterTab? = values().firstOrNull { it.value == value }
    }
}

/** Custom gauges that MG4Dash renders directly inside the 7" instrument cluster's 260×260 window. */
enum class ClusterGaugeKind(internal val simple: GaugeKind? = null) {
    /** One of the power dials. */
    DRIFT_POWER,
    POWER(GaugeKind.POWER),
    CONSUMPTION(GaugeKind.CONSUMPTION),
    BATTERY(GaugeKind.BATTERY),
    TYRES(GaugeKind.TYRES),
    HISTORY(GaugeKind.HISTORY),
    ENERGY(GaugeKind.ENERGY),
    LIVE(GaugeKind.LIVE),
    TRIP(GaugeKind.TRIP),
    /** Shown by itself while the car charges. */
    CHARGING
}

/**
 * How much the gauges are dimmed at night, by the driver's choice. [veil]: how far every colour goes towards the instruments' black
 * (0: as by day). [glow]: what is left of the neon halos, which spread light around them and go first. [id] is saved: never changed.
 */
enum class NightDim(val id: String, val veil: Float, val glow: Float) {
    OFF("off", 0f, 1f),
    LOW("low", 0.20f, 0.60f),
    MEDIUM("medium", 0.36f, 0.35f),
    HIGH("high", 0.50f, 0.15f);

    /** The next choice, round and round. */
    fun next(): NightDim = entries[(ordinal + 1) % entries.size]

    companion object {
        fun of(id: String?): NightDim = entries.firstOrNull { it.id == id } ?: MEDIUM
    }
}

/**
 * Pure policy, display geometry, and visibility rules for the MG4 7" instrument cluster.
 * Kept free of Android framework calls so every rule is exhaustively unit-tested.
 */
object ClusterPolicy {
    /** Visible square of SAIC's cluster projection app on Display #1 (800×480). */
    const val SIDE_PX = 260
    const val OFFSET_X_PX = 424
    const val OFFSET_Y_PX = 32

    /** Display.TYPE_BUILT_IN (1) and Display.TYPE_HDMI (2) — physical displays only, never virtual. */
    private val PHYSICAL_DISPLAY_TYPES = setOf(1, 2)

    /** Raw gear value for Reverse across all MG4 SWI firmwares (1=P, 2=R, 3=N, 4=D). */
    const val GEAR_REVERSE = 2

    /** Maximum age of a cached cluster tab reading before falling back. */
    const val TAB_STALE_MS = 5_000L

    /** Vendor properties for cluster tab & "image ready" handshake. */
    const val PROP_CLUSTER_TAB = 0x21407b18
    const val VPM_CLUSTER_TAB = 0x2030013
    const val PROP_MEDIA_READY = 0x21407b01
    const val PROP_NAVI_READY = 0x21407b16
    const val VPM_SWC_FUNCTION = 0x7010001
    const val SWC_MODE_CLUSTER = 1

    data class DisplayInfo(val id: Int, val type: Int?, val valid: Boolean = true)
    data class Placement(val x: Int, val y: Int, val side: Int)

    /**
     * Picks the physical cluster display among Android's displays:
     * Display #1 first (if physical or unknown type), otherwise the first non-default physical display.
     * Virtual displays (phone mirroring, screen capture) are never selected.
     */
    fun pickClusterDisplay(displays: List<DisplayInfo>): Int? {
        displays.firstOrNull { it.id == 1 && it.valid }?.let { d ->
            if (d.type == null || d.type in PHYSICAL_DISPLAY_TYPES) return d.id
        }
        return displays.firstOrNull { it.id != 0 && it.valid && it.type in PHYSICAL_DISPLAY_TYPES }?.id
    }

    /**
     * The gauge's square on a cluster display of [width] × [height] px, at its true pixels. A display that is itself (about)
     * a square is the place for the gauge and nothing else: filled. A wide one, 800 × 480, is mostly behind the instruments:
     * only the square on the side is seen, 260 px at (482, 126).
     */
    fun placement(width: Int, height: Int): Placement {
        val least = minOf(width, height).coerceAtLeast(0)
        if (maxOf(width, height) <= least * 1.25f) return Placement((width - least) / 2, (height - least) / 2, least)
        val side = minOf(SIDE_PX, least)
        val x = if (width >= OFFSET_X_PX + side) OFFSET_X_PX + (width - OFFSET_X_PX - side) / 2 else (width - side) / 2
        val y = if (height >= OFFSET_Y_PX + side) OFFSET_Y_PX + (height - OFFSET_Y_PX - side) / 2 else (height - side) / 2
        return Placement(x, y, side)
    }

    /**
     * Resolves the effective cluster tab, keeping [lastTab] for [TAB_STALE_MS] if the latest read
     * failed transiently so brief binder hiccups never flicker the gauge.
     */
    fun effectiveTab(readNow: Int?, lastTab: Int?, lastTabAgeMs: Long): ClusterTab? {
        val raw = readNow ?: lastTab?.takeIf { lastTabAgeMs in 0L..TAB_STALE_MS }
        return ClusterTab.fromValue(raw)
    }

    /**
     * Signals to write for the cluster MCU's "image ready" handshake (target tab written last,
     * matching SAIC's `McuDataRepository.sendFicmReady`). Null for tabs drawn by the cluster itself.
     */
    fun readySignalsFor(tab: ClusterTab?): List<Int>? = when (tab) {
        ClusterTab.NAVIGATION -> listOf(PROP_MEDIA_READY, PROP_NAVI_READY)
        ClusterTab.MEDIA -> listOf(PROP_NAVI_READY, PROP_MEDIA_READY)
        else -> null
    }

    /**
     * Decides which gauge to render on the cluster right now, or `null` to leave the overlay transparent so the stock page
     * shows cleanly underneath: the driver's on the Navigation tab, the charge's while the car charges.
     */
    fun resolveVisibleGauge(on: Boolean, gauge: ClusterGaugeKind, charging: Boolean, tab: ClusterTab?, gearRaw: Int?, screenOn: Boolean, maintenance: Boolean): ClusterGaugeKind? =
        if (!on || maintenance || !screenOn || gearRaw == GEAR_REVERSE || tab != ClusterTab.NAVIGATION) null
        else if (charging) ClusterGaugeKind.CHARGING else gauge

    /** Exponential smoothing towards [target] given elapsed [dtMs] and time constant [tauMs]. */
    fun smooth(previous: Float?, target: Float, dtMs: Long, tauMs: Long = 350L): Float {
        if (previous == null || !previous.isFinite() || dtMs <= 0L) return target
        val alpha = (dtMs.toFloat() / tauMs.coerceAtLeast(1L)).coerceIn(0.15f, 1f)
        return previous + (target - previous) * alpha
    }

    /** Format power magnitude cleanly (one decimal under 10, whole integer from 10+). */
    fun formatPower(value: Float, locale: Locale = Locale.getDefault()): String {
        val v = abs(value)
        return if (v < 9.95f) String.format(locale, "%.1f", v) else String.format(locale, "%d", v.roundToInt())
    }

    /**
     * Day or night for the cluster, from the lights as read: a change is kept only once it has lasted [NIGHT_HOLD_MS], so that a
     * bridge or a flash of the lights does not blink the gauge. Its own state, apart from the app's theme: it is read on another thread.
     */
    class NightHold {
        private var night: Boolean? = null
        private var since: Long? = null

        /** [raw]: the lights on, off, or null when not known; night until they are known once, never to dazzle. */
        fun update(raw: Boolean?, nowMs: Long): Boolean {
            val held = night
            if (raw == null || raw == held) since = null
            else if (held == null) night = raw
            else {
                val from = since ?: nowMs.also { since = it }
                if (nowMs - from >= NIGHT_HOLD_MS) { night = raw; since = null }
            }
            return night ?: true
        }
    }

    /** As long as the app's own theme waits for the lights. */
    const val NIGHT_HOLD_MS = 5_000L

    /**
     * Steering-wheel right joystick stepper for cycling cluster gauges on short Up/Down releases.
     * Only active when `SWC_FUNCTION == 1` (driver's display focus) and a cluster gauge is visible.
     */
    class JoystickStepper {
        private val longHeld = HashSet<Int>()
        private var lastCode = 0
        private var lastReleaseMs = Long.MIN_VALUE / 2

        /** Returns -1 (Up), +1 (Down), or null if ignored. */
        fun onKey(keyCode: Int, down: Boolean, longPress: Boolean, nowMs: Long): Int? {
            val step = when (keyCode) {
                KEY_UP -> -1
                KEY_DOWN -> 1
                else -> return null
            }
            if (longPress) {
                longHeld += keyCode
                return null
            }
            if (down) {
                longHeld -= keyCode
                return null
            }
            if (longHeld.remove(keyCode)) return null
            val duplicate = keyCode == lastCode && nowMs - lastReleaseMs < DUPLICATE_WINDOW_MS
            lastCode = keyCode
            lastReleaseMs = nowMs
            return step.takeUnless { duplicate }
        }

        companion object {
            const val KEY_UP = 297
            const val KEY_DOWN = 298
            const val DUPLICATE_WINDOW_MS = 100L

            fun canStep(swcMode: Int?, gaugeVisible: Boolean, chargingOverride: Boolean): Boolean =
                gaugeVisible && !chargingOverride && swcMode == SWC_MODE_CLUSTER
        }
    }
}
