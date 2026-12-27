/*
 * MG4Dash — standalone instrument cluster hardware bridge.
 * Reads cluster display, active tab, steering-wheel focus, and live vehicle telemetry off the main thread,
 * and sends SAIC's cluster ready signal directly without requiring MG4Link or MG4Control.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.mg4dash.cluster

import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.view.Display
import app.mg4dash.BuildConfig
import app.mg4dash.car.CarBridge
import app.mg4dash.car.CarProps
import app.mg4dash.car.DriveSettings
import app.mg4dash.system.Firmware
import app.mg4dash.system.Log
import app.mg4dash.ui.DriftGaugeThemes
import app.mg4dash.ui.GaugeSet
import app.mg4dash.ui.GaugeSnapshot

/** What a [ClusterGaugeView] shows, read all at once: the gauge's own values, and what only the cluster tells. */
data class ClusterSnapshot(
    val gauge: GaugeSnapshot = GaugeSnapshot(),
    val packAmps: Float? = null,
    val socExact: Boolean = false,
    val chargeRemainMin: Int? = null,
    val chargeDone: Boolean = false,
    val theme: DriftGaugeThemes.ResolvedTheme? = null,
)

/** Hardware access for the MG4 7" instrument cluster (secondary display, tab, ready signal, telemetry). */
internal object ClusterHardware {
    private const val TAG = "ClusterHW"
    private const val AREA_GLOBAL = 0x1000000
    private const val MG4LINK_YIELD_ACTION = "com.allgo.app.androidauto.CLUSTER_YIELD"
    private val READY_AREAS = intArrayOf(0, AREA_GLOBAL)

    /** Finds the physical cluster display (Display #1 on MG4), or null if none is attached. */
    fun findClusterDisplay(context: Context): Display? {
        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager ?: return null
        val list = runCatching { dm.displays.toList() }.getOrNull().orEmpty()
        val infos = list.map { d -> ClusterPolicy.DisplayInfo(d.displayId, displayType(d), d.isValid) }
        val targetId = ClusterPolicy.pickClusterDisplay(infos)
            ?: if (BuildConfig.MOCK) list.firstOrNull { it.displayId != Display.DEFAULT_DISPLAY && it.isValid }?.displayId else null
            ?: return null
        return list.firstOrNull { it.displayId == targetId }
    }

    private fun displayType(d: Display): Int? =
        runCatching { d.javaClass.getMethod("getType").invoke(d) as? Int }.getOrNull()

    /**
     * Reads `IPK_CLUSTER_TAB_BTN_STS` (0=Trip, 1=Navigation, 2=Media, 4=Warnings/TPMS, 5=Settings)
     * off the main thread. Tries vendorinstrumentcluster first, then CarPropertyManager (global & 0),
     * then legacy VPM on SWI133.
     */
    fun readClusterTab(): Int? {
        if (BuildConfig.MOCK) return ClusterTab.NAVIGATION.value
        readTabVendor()?.let { return it }
        CarProps.readIntArea(ClusterPolicy.PROP_CLUSTER_TAB, AREA_GLOBAL)?.takeIf { it in 0..7 }?.let { return it }
        CarProps.getInt(ClusterPolicy.PROP_CLUSTER_TAB)?.takeIf { it in 0..7 }?.let { return it }
        if (Firmware.gen == Firmware.Gen.SWI133) {
            DriveSettings.vpmInt(ClusterPolicy.VPM_CLUSTER_TAB).takeIf { it in 0..7 }?.let { return it }
        }
        return null
    }

    private fun readTabVendor(): Int? {
        val mgr = CarProps.vendorClusterManager() ?: return null
        return try {
            var value: Any? = mgr.javaClass
                .getMethod("getGlobalProperty", Class::class.java, Int::class.javaPrimitiveType)
                .invoke(mgr, Integer::class.java, ClusterPolicy.PROP_CLUSTER_TAB)
            if (value != null && value !is Int) {
                val status = runCatching { value.javaClass.getMethod("getStatus").invoke(value) as? Int }.getOrNull()
                if (status != null && status != 0) return null
                value = value.javaClass.getMethod("getValue").invoke(value)
            }
            (value as? Int)?.takeIf { it in 0..7 }
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Reads `SWC_FUNCTION` (0=head unit, 1=instrument cluster, 2=climate popup) across VPM and CPM,
     * preferring any non-zero valid value.
     */
    fun readSwcFocus(): Int? {
        if (BuildConfig.MOCK) return ClusterPolicy.SWC_MODE_CLUSTER
        val vpm = if (Firmware.gen == Firmware.Gen.SWI133) {
            DriveSettings.vpmInt(ClusterPolicy.VPM_SWC_FUNCTION).takeIf { it in 0..2 }
        } else null
        val cpm0 = CarProps.getInt(CarProps.SWC_FUNCTION)?.takeIf { it in 0..2 }
        val cpmG = CarProps.readIntArea(CarProps.SWC_FUNCTION, AREA_GLOBAL)?.takeIf { it in 0..2 }
        val valid = listOfNotNull(vpm, cpm0, cpmG)
        return valid.firstOrNull { it != 0 } ?: valid.firstOrNull()
    }

    /**
     * Sends SAIC's cluster "image ready" handshake (`PROP_MEDIA_READY` / `PROP_NAVI_READY` = 1)
     * so the cluster MCU switches the center tile to Display #1 reliably even after a cold boot.
     */
    fun sendReadySignal(tab: ClusterTab, reason: String): Boolean {
        val signals = ClusterPolicy.readySignalsFor(tab) ?: return false
        if (BuildConfig.MOCK) return true
        var allOk = true
        for (propId in signals) {
            var wrote = false
            for (area in READY_AREAS) {
                if (CarProps.setIntArea(propId, area, 1, "cluster ready ($reason)")) {
                    wrote = true
                    break
                }
            }
            if (!wrote) allOk = false
        }
        Log.i(TAG, "ready signal ($reason, tab=${tab.name}): ok=$allOk")
        return allOk
    }

    /**
     * Courtesy broadcast for MG4Link (if it happens to be installed on the head unit) so it yields
     * the cluster page cleanly while MG4Dash is drawing there. Zero dependency — harmless if absent.
     */
    fun sendMg4LinkYield(context: Context, hidden: Boolean, page: String) {
        runCatching {
            context.sendBroadcast(Intent(MG4LINK_YIELD_ACTION).apply {
                putExtra("hidden", hidden)
                putExtra("page", page)
            })
        }
    }

    /** Reads the car off the main thread, for the gauge [set] has on the cluster. */
    fun readTelemetry(context: Context, set: GaugeSet): ClusterSnapshot {
        val s = CarBridge.state.value
        val gauge = GaugeSnapshot.read(context)
        val plugged = CarProps.getInt(CarProps.PLUG_AC) == 2 || CarProps.getInt(CarProps.PLUG_DC) == 2
        val precise = s.socPrecise?.takeIf { v -> s.batteryPercent == null || kotlin.math.abs(v - s.batteryPercent) < 1.5f }
        return ClusterSnapshot(
            gauge = gauge,
            packAmps = CarProps.getFloat(CarProps.BMS_PACK_CRNT)?.takeIf { it in -600f..1200f },
            socExact = precise != null && gauge.socPercent != null,
            chargeRemainMin = s.chargeRemainMin?.takeIf { it > 0 },
            chargeDone = !gauge.charging && plugged && s.chargeStatus == 2,
            theme = set.look.theme(set.clusterNow, s.driveMode),
        )
    }

    /** Made-up values, moving with [nowMs]: the simulated car only, never what a real car shows. */
    fun demoSnapshot(context: Context, set: GaugeSet, nowMs: Long): ClusterSnapshot {
        val gauge = GaugeSnapshot.demo(context, nowMs); val kw = gauge.powerKw ?: 0f
        return ClusterSnapshot(
            gauge = gauge,
            packAmps = kw * 1000f / (372f - kw * 0.16f),
            socExact = true,
            chargeRemainMin = 24,
            theme = set.look.theme(set.clusterNow, CarBridge.state.value.driveMode ?: DriftGaugeThemes.MODE_NORMAL),
        )
    }
}
