/*
 * MG4Dash — standalone 7" instrument cluster overlay & background render controller.
 * Renders custom live gauges (including the Drive-Mode Drift Power Gauge) directly onto the MG4's
 * secondary Android display (Display #1, 800×480, 260×260 center cutout) in the background whenever
 * Navigation takeover is enabled, even when the head unit is on Simple Home or in another app.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.mg4dash.cluster

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import app.mg4dash.BuildConfig
import app.mg4dash.car.ReadyState
import app.mg4dash.system.Log
import app.mg4dash.system.Maintenance
import app.mg4dash.system.Prefs
import app.mg4dash.ui.Gauge
import app.mg4dash.ui.GaugePlace
import app.mg4dash.ui.GaugeSpot

@SuppressLint("StaticFieldLeak")
object ClusterOverlayController {
    private const val TAG = "ClusterGauges"
    private const val READY_DELAY_MS = 2_500L
    private const val YIELD_REFRESH_MS = 30_000L
    private const val REFRESH_MS = 500L
    private val RETRY_DELAYS_MS = longArrayOf(1_500L, 4_000L, 9_000L)

    private val main = Handler(Looper.getMainLooper())
    private val workerThread by lazy { HandlerThread("mg4-cluster").apply { start() } }
    private val io by lazy { Handler(workerThread.looper) }

    @Volatile private var appContext: Context? = null
    @Volatile private var running = false
    @Volatile private var currentlyVisible: ClusterGaugeKind? = null
    @Volatile private var currentlyChargingOverride = false

    // Main-thread window state
    private var wm: WindowManager? = null
    private var view: ClusterGaugeView? = null
    private var attachedDisplayId: Int? = null
    private var displayListenerRegistered = false

    // Worker-thread telemetry state
    private val stepper = ClusterPolicy.JoystickStepper()
    private val auto = AutoGauge()
    private var lastTabRaw: Int? = null
    private var lastTabAtMs = 0L
    private var prevTab: ClusterTab? = null
    private var prevVisible: ClusterGaugeKind? = null
    private var smoothedKw: Float? = null
    private var lastKwAtMs = 0L
    private var lastYieldNavMs = 0L
    private var yieldedNav = false

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {
            if (view == null) main.post { sync("display $displayId added") }
        }

        override fun onDisplayRemoved(displayId: Int) {
            if (displayId == attachedDisplayId) main.post { detach("display $displayId removed") }
        }

        override fun onDisplayChanged(displayId: Int) {
            if (displayId == attachedDisplayId) main.post { verifyAttached("display $displayId changed") }
        }
    }

    /** Called once from [app.mg4dash.LauncherApp.onCreate]. */
    fun start(context: Context) {
        val app = context.applicationContext
        appContext = app
        if (Maintenance.blocks(app, TAG)) return
        sync("start")
    }

    /** Master toggle for replacing the 7" instrument cluster's default Navigation display tile. */
    fun setNavTakeover(context: Context, enabled: Boolean) {
        val app = context.applicationContext
        appContext = app
        Prefs(app).clusterNavTakeover = enabled
        sync(if (enabled) "nav takeover enabled" else "nav takeover disabled")
        if (enabled) {
            io.post {
                val tab = ClusterPolicy.effectiveTab(ClusterHardware.readClusterTab(), lastTabRaw, SystemClock.elapsedRealtime() - lastTabAtMs)
                ClusterHardware.sendReadySignal(tab ?: ClusterTab.NAVIGATION, "toggle on")
            }
        }
    }

    /** Re-evaluates prefs, maintenance mode, and cluster display attachment. */
    fun sync(reason: String = "settings") {
        val app = appContext ?: return
        main.post {
            val prefs = Prefs(app)
            val wanted = !Maintenance.on(app) && prefs.clusterNavTakeover
            if (wanted) {
                registerDisplays(app)
                attachIfPresent(app, reason)
                if (view == null && !BuildConfig.MOCK) {
                    RETRY_DELAYS_MS.forEach { delay ->
                        main.postDelayed({ if (view == null) attachIfPresent(app, "$reason (+${delay}ms)") }, delay)
                    }
                }
                startPolling(app)
            } else {
                unregisterDisplays(app)
                stopPolling(app)
                detach(reason)
            }
        }
    }

    /** The next gauge of the cluster's own set (+1) or the one before (−1), from the steering wheel; null when there is one only. */
    fun cycleGauge(context: Context, step: Int): Gauge? {
        val app = context.applicationContext
        appContext = app
        val next = GaugeSpot(Prefs(app), GaugePlace.CLUSTER).step(step) ?: return null
        Log.i(TAG, "cycled gauge: ${next.id}")
        nudge()
        return next
    }

    /** Triggers an immediate telemetry refresh & redraw (e.g., after a setting or drive mode change). */
    fun nudge() {
        if (running) io.post {
            io.removeCallbacks(tick)
            io.post(tick)
        }
    }

    /** Returns true while a custom gauge is actively shown on the instrument cluster. */
    fun isGaugeVisible(): Boolean = currentlyVisible != null

    /**
     * Called from [app.mg4dash.system.StarKey] on right-joystick Up (297) / Down (298) broadcasts
     * when `SWC_FUNCTION == 1` (driver's display focus).
     */
    fun onSteeringWheelKey(context: Context, keyCode: Int, down: Boolean, longPress: Boolean, swcFunction: Int?) {
        val app = context.applicationContext
        appContext = app
        val step = stepper.onKey(keyCode, down, longPress, SystemClock.elapsedRealtime()) ?: return
        io.post {
            val mode = swcFunction ?: ClusterHardware.readSwcFocus()
            val canMove = ClusterPolicy.JoystickStepper.canStep(
                swcMode = mode,
                gaugeVisible = currentlyVisible != null,
                chargingOverride = currentlyChargingOverride,
            )
            if (!canMove) return@post
            // Over the tyres or the battery come by themselves, a first press brings the driver's gauge back
            if (auto.dismiss()) { Log.i(TAG, "back to the driver's gauge"); nudge() } else cycleGauge(app, step)
        }
    }

    // ── Display & overlay window management (main thread) ──

    private fun registerDisplays(app: Context) {
        if (displayListenerRegistered) return
        displayListenerRegistered = true
        runCatching {
            (app.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)
                ?.registerDisplayListener(displayListener, main)
        }
    }

    private fun unregisterDisplays(app: Context) {
        if (!displayListenerRegistered) return
        displayListenerRegistered = false
        runCatching {
            (app.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)
                ?.unregisterDisplayListener(displayListener)
        }
    }

    private fun verifyAttached(reason: String) {
        val app = appContext ?: return
        if (Maintenance.on(app) || !Prefs(app).clusterNavTakeover) return
        val display = ClusterHardware.findClusterDisplay(app) ?: return
        val v = view
        if (v == null || !v.isAttachedToWindow || attachedDisplayId != display.displayId) {
            detach("$reason (re-attach)")
            attachIfPresent(app, reason)
        }
    }

    private fun attachIfPresent(app: Context, reason: String) {
        if (view != null || Maintenance.on(app)) return
        val display = ClusterHardware.findClusterDisplay(app)
        if (display == null) {
            if (!BuildConfig.MOCK) Log.i(TAG, "$reason: no physical cluster display found yet")
            return
        }
        val size = Point().also { display.getRealSize(it) }
        val place = ClusterPolicy.placement(size.x, size.y)
        if (place.side <= 0) return

        try {
            val displayContext = app.createDisplayContext(display)
            val displayWm = displayContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val gaugeView = ClusterGaugeView(displayContext).apply { visibility = View.INVISIBLE }
            val params = WindowManager.LayoutParams(
                place.side,
                place.side,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = place.x
                y = place.y
                title = "MG4Dash cluster"
            }
            displayWm.addView(gaugeView, params)
            wm = displayWm
            view = gaugeView
            attachedDisplayId = display.displayId
            Log.i(TAG, "$reason: attached ${place.side}x${place.side} at (${place.x},${place.y}) on display ${display.displayId} (${size.x}x${size.y})")

            // Follow up with SAIC's cluster ready signal so the cluster MCU shows Display #1 after cold boots.
            io.removeCallbacks(delayedReady)
            io.postDelayed(delayedReady, READY_DELAY_MS)
        } catch (e: Throwable) {
            Log.w(TAG, "$reason: attach failed on display ${display.displayId}: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private fun detach(reason: String) {
        val v = view ?: return
        runCatching { wm?.removeViewImmediate(v) }
            .onFailure { Log.w(TAG, "$reason: detach failed: ${it.message}") }
        view = null
        wm = null
        attachedDisplayId = null
        currentlyVisible = null
        currentlyChargingOverride = false
        Log.i(TAG, "$reason: cluster overlay detached")
    }

    // ── Background polling & render loop (worker thread) ──

    private fun startPolling(app: Context) {
        io.post {
            if (running) {
                io.removeCallbacks(tick)
                io.post(tick)
                return@post
            }
            running = true
            prevTab = null
            prevVisible = null
            smoothedKw = null
            lastKwAtMs = 0L
            io.removeCallbacks(tick)
            io.post(tick)
        }
    }

    private fun stopPolling(app: Context) {
        io.post {
            running = false
            io.removeCallbacks(tick)
            io.removeCallbacks(delayedReady)
            releaseYield(app)
        }
    }

    private val delayedReady = Runnable {
        if (!running) return@Runnable
        val tab = ClusterPolicy.effectiveTab(ClusterHardware.readClusterTab(), lastTabRaw, SystemClock.elapsedRealtime() - lastTabAtMs)
        if (tab != null && ClusterPolicy.readySignalsFor(tab) != null) {
            ClusterHardware.sendReadySignal(tab, "post-attach")
        }
    }

    private val tick: Runnable = object : Runnable {
        override fun run() {
            if (!running) return
            val app = appContext ?: return
            val now = SystemClock.elapsedRealtime()
            val prefs = Prefs(app)
            val spot = GaugeSpot(prefs, GaugePlace.CLUSTER)

            if (Maintenance.on(app)) {
                releaseYield(app)
                main.post { detach("maintenance") }
                return
            }

            val rawTab = ClusterHardware.readClusterTab()
            if (rawTab != null) {
                lastTabRaw = rawTab
                lastTabAtMs = now
            }
            val tab = ClusterPolicy.effectiveTab(rawTab, lastTabRaw, now - lastTabAtMs)
            val gearRaw = if (BuildConfig.MOCK) 4 else ReadyState.gearRaw()
            val power = app.getSystemService(Context.POWER_SERVICE) as? PowerManager
            val screenOn = power?.isInteractive != false

            val rawSnap = if (!BuildConfig.MOCK) {
                ClusterHardware.readTelemetry(app, spot)
            } else {
                ClusterHardware.demoSnapshot(app, spot, now)
            }

            // Smoothed to be read; a power past the scale widens it, here and on the Vehicle page
            val kw = rawSnap.powerKw
            var scale = rawSnap.scale
            if (kw != null && kw.isFinite()) {
                smoothedKw = ClusterPolicy.smooth(smoothedKw, kw, now - lastKwAtMs)
                lastKwAtMs = now
                if (!BuildConfig.MOCK && !rawSnap.charging) scale.widenFor(kw).takeIf { it.maxDrawKw > scale.maxDrawKw }?.let {
                    scale = scale.copy(maxDrawKw = it.maxDrawKw)
                    prefs.raw.edit().putFloat("power_scale_kw", scale.maxDrawKw).apply()
                }
            } else if (now - lastKwAtMs > 3_000L) {
                smoothedKw = null
            }

            val seen = ClusterPolicy.gaugeSeen(on = prefs.clusterNavTakeover, tab = tab, gearRaw = gearRaw, screenOn = screenOn, maintenance = false)
            val rules = spot.set.auto
            val own = spot.now ?: Gauge.ARC
            val ready = if (BuildConfig.MOCK || ClusterRule.START !in rules && ClusterRule.TYRE_ALERT !in rules) null else ReadyState.ready()
            val picked = auto.pick(own.onCluster, rules, AutoGauge.Car(screenOn, ready, gearRaw, rawSnap.charging, rawSnap.tyres), seen, now)
            val visibleKind = picked.takeIf { seen }
            // One come by itself has its own theme, not the one of the gauge it replaces
            val shown = if (picked == own.onCluster) own else Gauge.entries.firstOrNull { !it.dial && it.onCluster == picked } ?: own
            val snap = rawSnap.copy(powerKw = smoothedKw, scale = scale, driftTheme = if (shown == own) rawSnap.driftTheme else spot.theme(rawSnap.driveMode, shown))

            // Maintain harmless MG4Link yield broadcasts while taking over Navigation
            syncYield(app, prefs.clusterNavTakeover, now)

            if (tab != prevTab || visibleKind != prevVisible) {
                Log.i(TAG, "tab=${tab?.name ?: "?"} -> gauge=${visibleKind?.name ?: "stock"}")
                if (tab != null && visibleKind != null && ClusterPolicy.readySignalsFor(tab) != null) {
                    ClusterHardware.sendReadySignal(tab, "tab ${tab.name}")
                }
                prevTab = tab
                prevVisible = visibleKind
            }

            currentlyVisible = visibleKind
            currentlyChargingOverride = visibleKind == ClusterGaugeKind.CHARGING

            main.post {
                val v = view ?: return@post
                if (visibleKind == null) {
                    v.visibility = View.INVISIBLE
                } else {
                    v.visibility = View.VISIBLE
                    v.bind(visibleKind, snap)
                }
            }

            io.postDelayed(this, REFRESH_MS)
        }
    }

    private fun syncYield(app: Context, want: Boolean, now: Long) {
        if (want && (!yieldedNav || now - lastYieldNavMs >= YIELD_REFRESH_MS)) {
            ClusterHardware.sendMg4LinkYield(app, hidden = true, page = "navigation")
            yieldedNav = true
            lastYieldNavMs = now
        } else if (!want) releaseYield(app)
    }

    private fun releaseYield(app: Context) {
        if (!yieldedNav) return
        ClusterHardware.sendMg4LinkYield(app, hidden = false, page = "navigation")
        yieldedNav = false
    }
}
