package app.mg4dash.ui

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import app.mg4dash.R
import app.mg4dash.car.CarBridge
import app.mg4dash.cluster.ClusterGaugeKind
import app.mg4dash.cluster.ClusterGaugeView
import app.mg4dash.cluster.ClusterOverlayController
import app.mg4dash.cluster.ClusterSnapshot
import app.mg4dash.cluster.ClusterTyre
import app.mg4dash.cluster.ClusterTyreAlert
import app.mg4dash.system.Prefs
import app.mg4dash.system.Units
import app.mg4dash.ui.DriftGaugeMath.DriftGaugeTelemetry
import app.mg4dash.ui.DriftGaugeThemes.Bezel
import app.mg4dash.ui.DriftGaugeThemes.Marks
import app.mg4dash.ui.DriftGaugeThemes.Numerals
import app.mg4dash.ui.DriftGaugeThemes.FaceFinish
import app.mg4dash.ui.DriftGaugeThemes.FxKind
import app.mg4dash.ui.DriftGaugeThemes.FxLevel
import app.mg4dash.ui.DriftGaugeThemes.ModeLayout
import app.mg4dash.ui.DriftGaugeThemes.NeedleStyle
import app.mg4dash.ui.DriftGaugeThemes.OverrideColor

/**
 * The gauges' look, made by the driver: on the left the page's gauge and the 7" cluster's as they will be, on the right every
 * part of the look, for the drive mode chosen at the top. Each change is shown at once and kept.
 */
class GaugeLookWindow private constructor(private val a: Activity, private var mode: Int, private val kind: GaugeKind, private val changed: () -> Unit) {
    private val prefs = Prefs(a)
    private val looks = GaugeLooks(prefs)
    private val k = Kit(a)
    private val dial = DriftPowerGaugeView(a)
    private val simple = SimpleGaugeView(a)
    private val cluster = ClusterGaugeView(a)
    private val content = k.column()
    private val modes = k.row()
    private val tabs = k.row()
    private var tab = 0
    private var part = GaugePart.ACCENT
    private var tryKw = 42
    private lateinit var dialog: android.app.Dialog

    private fun s(res: Int) = a.getString(res)
    private fun col(res: Int) = Themes.color(a, res)
    private val look get() = looks.look(mode)
    private val theme get() = looks.theme(mode)

    private fun set(vararg parts: Pair<GaugePart, Int?>) = save(parts.fold(look) { l, (p, v) -> l.with(p, v) })
    private fun save(l: GaugeLook) { looks.save(mode, l); refresh() }
    /** The previews, the page behind and the cluster follow; the choices are painted again. */
    private fun refresh() { preview(); render(); changed(); ClusterOverlayController.nudge() }

    private fun open() {
        // The mode whose look rules them all is the one to change
        if (looks.oneForAll > 0) mode = looks.oneForAll
        dial.isEnabled = false; simple.isEnabled = false
        val root = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setBackgroundColor(col(R.color.bg_bottom) or (0xFF shl 24)) }

        val left = k.column().apply { setPadding(k.dp(24), k.dp(20), k.dp(12), k.dp(20)) }
        left.addView(if (kind == GaugeKind.DIAL) dial else simple, k.lp(-1, 0, 1f))
        val under = k.row()
        under.addView(cluster, k.lp(k.dp(CLUSTER_DP), k.dp(CLUSTER_DP)))
        under.addView(k.column().apply {
            addView(k.text(s(R.string.sg_on_cluster), 20f, R.color.text_sub).apply { maxLines = 2 })
            addView(k.text(s(R.string.sg_try_power), 20f), k.lp(-1, -2, t = 26))
            addView(bar(200, tryKw + TRY_MIN) { v, _ -> tryKw = v - TRY_MIN; preview() }, k.lp(-1, k.dp(56), t = 4))
        }, k.lp(0, -2, 1f, l = 24))
        left.addView(under, k.lp(-1, -2, t = 14))
        root.addView(left, LinearLayout.LayoutParams(0, -1, 1f))

        val right = k.column().apply { setPadding(k.dp(24), k.dp(16), k.dp(24), k.dp(12)); setBackgroundColor(col(R.color.panel) or (0xFF shl 24)) }
        right.addView(k.row().apply {
            addView(k.text(s(R.string.sg_look), 26f), k.lp(0, -2, 1f))
            addView(Rows.closeButton(a) { dialog.dismiss() })
        }, k.lp(-1, -2))
        right.addView(modes, k.lp(-1, -2, t = 8))
        right.addView(tabs, k.lp(-1, -2, t = 10))
        right.addView(android.widget.ScrollView(a).apply {
            isScrollbarFadingEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER; scrollBarStyle = View.SCROLLBARS_OUTSIDE_INSET
            addView(content)
        }, k.lp(-1, 0, 1f, t = 12))
        root.addView(right, LinearLayout.LayoutParams(k.dp(RIGHT_DP), -1))

        preview(); render()
        dialog = Windows.fullscreen(a, root)
    }

    private fun preview() {
        val t = theme; val kw = tryKw.toFloat()
        val per100 = (kw / 75f * 100f).coerceIn(-20f, 60f)
        val snap = ClusterSnapshot(powerKw = kw, packVolts = 374f - kw * 0.2f, packAmps = kw * 2.67f, battery12V = 13.4f, speedKmh = 75f, socPercent = 76f, rangeKm = 284, driveMode = mode,
            tripAvgPer100 = 15.6f, consPer100 = per100, miles = Units.miles(a), showHvPack = prefs.simpleGaugeHv, powerUnit = DriftGaugeMath.PowerUnit.of(prefs.simpleGaugeUnit),
            shiftLights = prefs.simpleGaugeShift, openingSweep = false, batteryModel = prefs.batteryModel, xpower = prefs.xpower,
            tyres = List(4) { ClusterTyre(250, Units.pressureNumber(a, 250), 22, ClusterTyreAlert.NORMAL) }, driftTheme = looks.clusterTheme(mode))
        if (kind == GaugeKind.DIAL) {
            dial.showHvGauge = prefs.simpleGaugeHv; dial.powerUnit = snap.powerUnit; dial.shiftLights = prefs.simpleGaugeShift; dial.openingSweep = false
            dial.setTheme(t)
            dial.updateTelemetry(DriftGaugeTelemetry(kw = kw, volts = snap.packVolts, amps = snap.packAmps, consPer100 = per100, tripAvgPer100 = 15.6f, speedKmh = 75f))
        } else { simple.kind = kind; simple.theme = t; simple.snapshot = snap }
        // What the driver has there, the big dial when it is the car's own tile
        cluster.bind(ClusterGaugeKind.fromIdOrNull(prefs.clusterNavGauge) ?: ClusterGaugeKind.DRIFT_POWER, snap)
    }

    // ── The choices ──

    private fun chip(label: CharSequence, on: Boolean, dot: Int? = null, enabled: Boolean = true, click: () -> Unit): TextView = TextView(a).apply {
        text = label; textSize = 20f; gravity = Gravity.CENTER; maxLines = 2; includeFontPadding = false
        hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE
        setPadding(k.dp(10), k.dp(4), k.dp(10), k.dp(4)); minHeight = k.dp(60)
        setTextColor(col(if (enabled) R.color.text_value else R.color.text_disabled))
        background = GradientDrawable().apply {
            setColor(col(if (on) R.color.panel_raised else R.color.button_idle)); corners(a, k.dp(14).toFloat())
            // The outline says what is chosen, in every theme
            setStroke(k.dp(if (on) 3 else 1), if (on) Themes.select(a) else col(R.color.panel_border))
        }
        dot?.let {
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            val size = k.dp(30)
            setCompoundDrawables(GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(it); setStroke(k.dp(2), col(R.color.text_sub)); setBounds(0, 0, size, size) }, null, null, null)
            compoundDrawablePadding = k.dp(10)
        }
        isSelected = on; isEnabled = enabled
        if (enabled) {
            foreground = android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(col(R.color.button_pressed)), null, GradientDrawable().apply { corners(a, k.dp(14).toFloat()); setColor(Color.BLACK) })
            isClickable = true; isFocusable = true; setOnClickListener { click() }
        }
    }

    private fun title(text: String, first: Boolean = false) = content.addView(k.text(text, 20f, R.color.text_sub).apply { maxLines = 3 }, k.lp(-1, -2, t = if (first) 0 else 18, b = 8))

    private fun grid(columns: Int, cells: List<View>) = cells.chunked(columns).forEachIndexed { i, line ->
        content.addView(k.row().apply {
            isBaselineAligned = false
            repeat(columns) { x -> addView(line.getOrNull(x) ?: android.widget.Space(a), k.lp(0, -1, 1f, l = if (x > 0) 8 else 0)) }
        }, k.lp(-1, -2, t = if (i > 0) 8 else 0))
    }

    private fun bar(max: Int, value: Int, enabled: Boolean = true, moved: (Int, Boolean) -> Unit) = SeekBar(a).apply {
        this.max = max; progress = value; isEnabled = enabled; alpha = if (enabled) 1f else 0.45f
        progressTintList = ColorStateList.valueOf(Themes.select(a)); thumbTintList = progressTintList
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(b: SeekBar, p: Int, user: Boolean) { if (user) moved(p, false) }
            override fun onStartTrackingTouch(b: SeekBar) { b.parent?.requestDisallowInterceptTouchEvent(true) }
            override fun onStopTrackingTouch(b: SeekBar) = moved(b.progress, true)
        })
    }

    /** A named level; [done] false while the finger is still on it: shown, the choices not painted again under it. */
    private fun slider(name: String, max: Int, value: Int, enabled: Boolean = true, moved: (Int, Boolean) -> Unit) {
        content.addView(k.row().apply {
            addView(k.text(name, 20f, if (enabled) R.color.text_value else R.color.text_disabled).apply { maxLines = 2 }, k.lp(k.dp(230), -2))
            addView(bar(max, value, enabled, moved), k.lp(0, k.dp(60), 1f))
        }, k.lp(-1, -2, t = 4))
    }

    private fun live(p: GaugePart, v: Int, done: Boolean) {
        looks.save(mode, look.with(p, v))
        if (done) refresh() else preview()
    }

    private fun render() {
        modes.removeAllViews()
        DriftGaugeThemes.ALL_MODES.zip(MODE_NAMES).forEachIndexed { i, (m, name) ->
            modes.addView(chip(s(name), m.id == mode) { mode = m.id; if (looks.oneForAll > 0) looks.oneForAll = mode; refresh() }, k.lp(0, -1, 1f, l = if (i > 0) 8 else 0))
        }
        tabs.removeAllViews()
        listOf(R.string.sg_tab_looks, R.string.sg_tab_dial, R.string.sg_tab_colours, R.string.sg_tab_effects).forEachIndexed { i, name ->
            tabs.addView(chip(s(name), i == tab) { tab = i; (content.parent as? View)?.scrollTo(0, 0); render() }, k.lp(0, -1, 1f, l = if (i > 0) 8 else 0))
        }
        content.removeAllViews()
        when (tab) { 0 -> looksTab(); 1 -> dialTab(); 2 -> coloursTab(); else -> effectsTab() }
        content.addView(View(a), k.lp(1, k.dp(16)))
    }

    private fun looksTab() {
        title(s(R.string.sg_start_from), first = true)
        val now = looks.whole(mode)
        grid(3, GaugeLooks.PRESETS.map { p -> chip(s(p.nameRes), now == p.look, p.look.resolve(mode).accent) { save(p.look) } })
        title(s(R.string.sg_h_classic))
        grid(3, GaugeLooks.CLASSICS.map { p -> chip(s(p.nameRes), now == p.look, GaugeLook.colourOf(GaugePart.FACE, p.look.resolve(mode))) { save(p.look) } })
        title(s(R.string.sg_my_looks))
        grid(3, (1..GaugeLooks.SLOTS).map { n ->
            val kept = looks.saved(n)
            chip(if (kept == null) a.getString(R.string.sg_slot_empty, n) else a.getString(R.string.sg_slot, n), kept != null && kept == now, kept?.resolve(mode)?.accent, kept != null) { kept?.let(::save) }
        })
        content.addView(View(a), k.lp(1, k.dp(8)))
        grid(3, (1..GaugeLooks.SLOTS).map { n ->
            chip(s(R.string.sg_slot_save), false) {
                val keep = { looks.keep(n, looks.whole(mode)); render() }
                if (looks.saved(n) == null) keep() else Windows.confirm(a, a.getString(R.string.sg_slot, n), s(R.string.sg_slot_ask), s(R.string.sg_slot_save), onOk = keep)
            }
        })
        title(s(R.string.sg_all_modes))
        content.addView(Rows.group(a).apply {
            val sw = SwitchView(a).apply { on = looks.oneForAll > 0 }
            Rows.add(this, Rows.row(a, s(R.string.sg_one_look), s(R.string.sg_one_look_desc), sw) { looks.oneForAll = if (looks.oneForAll > 0) 0 else mode; refresh() })
        }, k.lp(-1, -2))
        content.addView(View(a), k.lp(1, k.dp(10)))
        grid(2, listOf(
            chip(s(R.string.sg_copy_all), false) { Windows.confirm(a, s(R.string.sg_copy_all), s(R.string.sg_copy_ask), s(R.string.pf_copy)) { looks.copyToAll(mode); refresh() } },
            chip(s(R.string.sg_reset_look), false, enabled = look.values.isNotEmpty()) { save(GaugeLook()) },
        ))
    }

    private fun dialTab() {
        val t = theme
        if (kind != GaugeKind.DIAL) title(s(R.string.sg_dial_only), first = true)
        fun layouts(classic: Boolean) = grid(3, ModeLayout.entries.filter { it.classic == classic }.map { l -> chip(s(l.labelRes), t.layout == l) { set(GaugePart.LAYOUT to l.id) } })
        title(s(R.string.sg_h_classic), first = kind == GaugeKind.DIAL); layouts(true)
        title(s(R.string.sg_h_modern)); layouts(false)
        // Two dials are drawn without a needle: only the voltage's, when shown
        val needle = t.layout != ModeLayout.NORMAL_ARC && t.layout != ModeLayout.SPORT_IMPACT || prefs.simpleGaugeHv
        title(s(R.string.sg_needle) + if (needle) "" else " · " + s(R.string.sg_no_needle))
        grid(3, NeedleStyle.entries.map { n -> chip(s(n.labelRes), t.needleStyle == n) { set(GaugePart.NEEDLE to n.id) } })
        // What only a printed dial has
        val note = if (t.layout.classic) "" else " · " + s(R.string.sg_classic_only)
        title(s(R.string.sg_numerals) + note)
        grid(4, Numerals.entries.map { n -> chip(s(n.labelRes), t.dial.numerals == n, enabled = t.layout.classic) { set(GaugePart.NUMERALS to n.id) } })
        title(s(R.string.sg_marks) + note)
        grid(4, Marks.entries.map { m -> chip(s(m.labelRes), t.dial.marks == m, enabled = t.layout.classic) { set(GaugePart.MARKS to m.id) } })
        title(s(R.string.sg_bezel) + note)
        grid(3, Bezel.entries.map { b -> chip(s(b.labelRes), t.dial.bezel == b, enabled = t.layout.classic) { set(GaugePart.BEZEL to b.id) } })
        title(s(R.string.sg_finish))
        grid(3, FaceFinish.entries.map { f -> chip(s(f.labelRes), t.faceFinish == f) { set(GaugePart.FINISH to f.id) } })
    }

    private fun coloursTab() {
        val t = theme
        grid(3, GaugePart.COLOURS.map { p -> chip(s(p.labelRes), p == part, GaugeLook.colourOf(p, t)) { part = p; render() } })
        title(s(part.labelRes) + if (part == GaugePart.FACE && !t.layout.classic) " · " + s(R.string.sg_classic_only) else "")
        val picked = look[part]
        val offered = OverrideColor.entries.filter { it != OverrideColor.PRESET }
        grid(4, listOf(chip(s(R.string.sg_preset), picked == null) { set(part to null) }) + offered.map { c ->
            val argb = if (part == GaugePart.BACKGROUND) GaugeLook.dark(c.argb) else c.argb
            chip(s(c.labelRes), picked == argb, argb) { set(part to argb) }
        } + if (part == GaugePart.FACE) listOf(chip(s(R.string.sg_c_ivory), picked == IVORY, IVORY) { set(part to IVORY) }, chip(s(R.string.sg_c_black), picked == Color.BLACK, Color.BLACK) { set(part to Color.BLACK) }) else if (part == GaugePart.BACKGROUND) listOf(chip(s(R.string.sg_c_black), picked == Color.BLACK, Color.BLACK) { set(part to Color.BLACK) }) else emptyList())
        content.addView(View(a), k.lp(1, k.dp(8)))
        // Any colour: from the one shown now
        val hsv = FloatArray(3); Color.colorToHSV(picked ?: GaugeLook.colourOf(part, t), hsv)
        val most = if (part == GaugePart.BACKGROUND) GaugeLook.BACK_MAX else 1f
        fun now(done: Boolean) = live(part, Color.HSVToColor(hsv), done)
        slider(s(R.string.sg_hue), 359, hsv[0].toInt().coerceIn(0, 359)) { v, done -> hsv[0] = v.toFloat(); if (hsv[1] < 0.05f) hsv[1] = 0.8f; now(done) }
        slider(s(R.string.sg_saturation), 100, (hsv[1] * 100).toInt()) { v, done -> hsv[1] = v / 100f; now(done) }
        slider(s(R.string.br_title), 100, (hsv[2] / most * 100).toInt().coerceIn(0, 100)) { v, done -> hsv[2] = v / 100f * most; now(done) }
    }

    private fun effectsTab() {
        val t = theme
        title(s(R.string.sg_fx_note), first = true)
        grid(3, FxKind.entries.map { f ->
            // Choosing one starts it, softly
            chip(s(f.labelRes), t.fxKind == f) { if (f == FxKind.NONE || t.fxLevel != FxLevel.OFF) set(GaugePart.FX_KIND to f.id) else set(GaugePart.FX_KIND to f.id, GaugePart.FX_LEVEL to FxLevel.SUBTLE.id) }
        })
        title(s(R.string.sg_fx_strength))
        grid(3, FxLevel.entries.map { l -> chip(s(l.labelRes), t.fxLevel == l, enabled = t.fxKind != FxKind.NONE) { set(GaugePart.FX_LEVEL to l.id) } })
        content.addView(View(a), k.lp(1, k.dp(12)))
        GaugePart.LEVELS.forEach { p -> slider(s(p.labelRes), 100, GaugeLook.levelOf(p, t)) { v, done -> live(p, v, done) } }
    }

    companion object {
        private const val IVORY = 0xFFF3EAD3.toInt()
        private const val CLUSTER_DP = 230
        private const val RIGHT_DP = 1010
        /** The power tried goes from -[TRY_MIN] kW. */
        private const val TRY_MIN = 50
        private val MODE_NAMES = listOf(R.string.dm_snow, R.string.dm_eco, R.string.simple_mode_normal, R.string.dm_sport, R.string.simple_mode_custom)

        /** Opened on the drive mode the car is in, or [mode]; [changed] at each change. */
        fun show(a: Activity, kind: GaugeKind = GaugeKind.DIAL, mode: Int? = CarBridge.state.value.driveMode, changed: () -> Unit = {}) =
            GaugeLookWindow(a, DriftGaugeThemes.modeFor(mode).id, kind, changed).open()
    }
}
