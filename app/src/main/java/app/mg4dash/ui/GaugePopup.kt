package app.mg4dash.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.core.graphics.ColorUtils
import app.mg4dash.R
import app.mg4dash.cluster.ClusterGaugeView
import app.mg4dash.cluster.ClusterHardware
import app.mg4dash.cluster.ClusterOverlayController
import app.mg4dash.cluster.ClusterPolicy
import app.mg4dash.cluster.ClusterRule
import app.mg4dash.pages.VehicleActivity
import app.mg4dash.settings.SettingsActivity
import app.mg4dash.system.Prefs
import app.mg4dash.ui.DriftGaugeMath.DriftGaugeTelemetry
import app.mg4dash.ui.DriftGaugeThemes.ResolvedTheme

/**
 * The gauges' settings, in one window over the Settings: a gauge in a made-up drive on its left, as large as on the Vehicle page, and
 * beside it where they are, which ones, and a theme for them all; the app's own colour is chosen apart. A gauge held gets a theme of
 * its own, the same wherever it is seen. Held on the Vehicle page itself, it is chosen in a small one over the page's middle, the
 * page being the preview.
 * Part of the screen's own window, so that a change of the buttons' colour fades from one to the other with it.
 */
@SuppressLint("ViewConstructor")
internal class GaugePopup private constructor(private val a: Activity) : FrameLayout(a) {
    private enum class Part { GAUGES, HOME, AUTO, ONE }

    /** What outlives the page, built again for another colour or another side. */
    private class Kept {
        val undo = ArrayDeque<GaugeSet.Saved>()
        var part = Part.GAUGES
        /** The gauge whose own theme is being chosen, and whether it was opened for them alone, on the page. */
        var gauge = Gauge.ARC
        var alone = false
    }

    private val prefs = Prefs(a)
    private val set = GaugeSet(prefs)
    private val k = Kit(a)
    /** The page under the small one; null in the settings. */
    private val page = (a as? VehicleActivity)?.simpleView
    private val roomy = a !is VehicleActivity
    /** Whether the Vehicle page has a Tyres tab for them: the cluster only otherwise. */
    private val sided = page != null || prefs.simpleLayout(prefs.vehicleLayout)
    private val pictures = GaugePictures(a)
    private val narrow = Typeface.create("sans-serif-condensed", Typeface.NORMAL)
    private val stage = FrameLayout(a)
    private val box = k.column().apply {
        background = Rows.windowBackground(a); elevation = k.dp(24).toFloat()
        setPadding(k.dp(14), k.dp(10), k.dp(14), k.dp(10))
    }
    /** What is seen: the choices, with the gauge beside them in the settings. */
    private val window: View = if (!roomy) box else k.row().apply {
        background = box.background; elevation = box.elevation; box.background = null; box.elevation = 0f
        isBaselineAligned = false
        addView(stage, k.lp(simplePaneSize(a).first, -1, l = 20, t = 14, b = 14))
        addView(box, k.lp(0, -1, 1f))
    }
    private var live: SimpleDrivingPage? = null
    private val back = object : OnBackPressedCallback(true) { override fun handleOnBackPressed() = if (kept.part == Part.GAUGES || kept.alone) close() else show(kept.part) }

    private fun s(res: Int) = a.getString(res)
    private fun col(res: Int) = Themes.color(a, res)

    private fun open() {
        window.isClickable = true
        if (roomy) { setBackgroundColor(SCRIM); setOnClickListener { close() } }
        addView(window, LayoutParams(if (roomy) Rows.windowWidth(a, ROOMY_WIDTH) else k.dp(WIDTH), -1, Gravity.CENTER_HORIZONTAL).apply { topMargin = k.dp(8); bottomMargin = k.dp(8) })
        a.findViewById<ViewGroup>(android.R.id.content).addView(this, LayoutParams(-1, -1))
        (a as ComponentActivity).onBackPressedDispatcher.addCallback(a, back)
        page?.preview(true) { render() }
        refresh()
    }

    fun close() {
        if (parent == null) return
        kept = Kept()
        back.remove()
        a.intent.removeExtra(EXTRA)
        page?.preview(false)
        (parent as ViewGroup).removeView(this)
        (a as? SettingsActivity)?.refreshSummaries()
    }

    /** The gauge beside the choices: the one just chosen, or the one whose colours are being chosen. */
    private fun live() {
        if (!roomy) return
        val place = first() ?: GaugePlace.TYRES
        if (live?.spot?.place != place) {
            stage.removeAllViews()
            live = SimpleDrivingPage(a, place).also { it.demo = true; it.flicked = { render() }; stage.addView(it, LayoutParams(-1, -1)); it.shown(true) }
        }
        live?.apply { only = kept.gauge.takeIf { kept.part == Part.ONE }; refreshOptions() }
    }

    /** The small one is over the page's middle, whichever side the bar is on. */
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        val middle = page?.middle ?: return
        val at = IntArray(2).also { middle.getLocationInWindow(it) }; val here = IntArray(2).also { getLocationInWindow(it) }
        val x = (at[0] - here[0] + (middle.width - box.measuredWidth) / 2).coerceIn(0, maxOf(0, width - box.measuredWidth))
        box.layout(x, box.top, x + box.measuredWidth, box.bottom)
    }

    // ── What each touch does ──

    /** [edit] shown everywhere at once and kept, with the way back. */
    private fun change(edit: GaugeSet.() -> Unit) {
        val was = set.all
        set.edit()
        if (set.all == was) return
        kept.undo.addLast(was)
        applied(was)
    }

    private fun applied(was: GaugeSet.Saved) {
        val now = set.all
        val cluster = GaugePlace.CLUSTER in now.places
        if (cluster != GaugePlace.CLUSTER in was.places) ClusterOverlayController.setNavTakeover(a, cluster) else ClusterOverlayController.nudge()
        refresh()
        if (was.home != now.home || !roomy && was.places - GaugePlace.CLUSTER != now.places - GaugePlace.CLUSTER) { Themes.publish(a); Themes.recreateSmooth(a) }
    }

    private fun undo() {
        val now = set.all
        set.all = kept.undo.removeLastOrNull() ?: return
        applied(now)
    }

    /** Where a gauge is brought to be seen: the Tyres tab when it has gauges, else the cluster. */
    private fun first() = set.places.minByOrNull { if (!sided && it == GaugePlace.CLUSTER) -1 else it.ordinal }

    /** One more gauge is seen at once, the other places keep theirs; the last one stays. */
    private fun tick(g: Gauge) = change {
        if (places.isEmpty()) turn(true)
        if (g !in gauges) { gauges += g; first()?.let { spot(it).now = g } } else if (gauges.size > 1) gauges -= g
    }

    /** Two dials and a theme. */
    private fun random() = change {
        turn(true)
        val two = (Gauge.DIALS - gauges.toSet()).shuffled().take(2)
        gauges = two
        for (p in GaugePlace.entries) spot(p).now = two[0]
        val t = (ColourTheme.entries - look.theme).random()
        look { with(t) }
    }

    /** The colours of [g] alone. */
    private fun one(g: Gauge) {
        kept.part = Part.ONE; kept.gauge = g
        // Seen on the page as well while they change, when it is one of those chosen
        if (g in set.gauges && set.places.none { set.spot(it).now == g }) first()?.let { set.spot(it).now = g; ClusterOverlayController.nudge() }
        refresh()
    }

    private fun show(part: Part) {
        // Touched again: the gauges are back
        kept.part = if (kept.part == part) Part.GAUGES else part
        refresh()
    }

    /** The page and the popup as chosen. */
    private fun refresh() {
        page?.refreshGauges()
        render()
    }

    // ── What is on it ──

    private fun render() {
        live()
        box.removeAllViews()
        if (kept.part == Part.ONE) { themes(kept.gauge); return }
        val cluster = GaugePlace.CLUSTER in set.places
        if (kept.part == Part.AUTO && !cluster) kept.part = Part.GAUGES
        head()
        val middle = k.column()
        // How to see them, in each place
        for (said in listOf(if (sided) R.string.sg_where_tyres else R.string.sg_where_desc, R.string.sg_where_cluster))
            box.addView(k.text(s(said), 20f, R.color.text_sub).apply { typeface = narrow; maxLines = 1; gravity = Gravity.CENTER_VERTICAL; includeFontPadding = false }, k.lp(-1, k.dp(26), l = 6, t = 2))
        box.addView(middle, k.lp(-1, 0, 1f, t = 6))
        when (kept.part) { Part.HOME -> home(middle); Part.AUTO -> auto(middle); else -> gauges(middle) }
        line(54, 6, ColourTheme.entries.map { theme(it) })
        line(54, 6, listOf(pill(s(R.string.st_tab_home), listOf(Themes.accentDots(a).getOrElse(prefs.themeAccent) { Themes.select(a) }), kept.part == Part.HOME) { show(Part.HOME) },
            chip(s(R.string.cluster_auto), kept.part == Part.AUTO, enabled = cluster) { show(Part.AUTO) }, chip(s(R.string.sr_random), false) { random() }, undoChip()))
    }

    private fun undoChip() = chip(s(R.string.sg_undo), false, enabled = kept.undo.isNotEmpty()) { undo() }

    private fun head() = box.addView(k.row().apply {
        addView(k.text(s(R.string.sg_gauges), 28f).apply { FitText.apply(this, 28f, 20f) }, k.lp(0, -2, 1f, l = 6, r = 8))
        val on = set.places
        for ((p, name) in NAMES) if (sided || p == GaugePlace.CLUSTER)
            addView(chip(s(name), p in on) { change { places = if (p in on) on - p else on + p } }, k.lp(k.dp(136), -1, r = 6))
        addView(Rows.closeButton(a) { close() }, k.lp(k.dp(58), k.dp(58), l = 6))
    }, k.lp(-1, k.dp(58)))

    private fun gauges(into: LinearLayout) {
        val ticked = set.gauges
        Gauge.entries.chunked(COLUMNS).forEachIndexed { i, five -> into.addView(row(6, five.map { g -> card(g, g in ticked) }, COLUMNS), k.lp(-1, 0, 1f, t = if (i > 0) 6 else 0)) }
        into.addView(name(s(R.string.sg_hold)).apply { setTextColor(col(R.color.text_sub)) }, k.lp(-1, k.dp(26), t = 6))
    }

    private fun card(g: Gauge, on: Boolean): View = FrameLayout(a).apply {
        background = outline(on); isSelected = on; contentDescription = s(g.nameRes)
        addView(k.column().apply {
            setPadding(k.dp(3), k.dp(4), k.dp(3), k.dp(2))
            addView(picture(g, set.look, false), k.lp(-1, 0, 1f))
            addView(name(s(g.nameRes)), k.lp(-1, k.dp(26)))
        }, LayoutParams(-1, -1))
        if (on) addView(TextView(a).apply {
            text = "✓"; textSize = 20f; gravity = Gravity.CENTER; includeFontPadding = false; setTextColor(if (ColorUtils.calculateLuminance(Themes.select(a)) > 0.35) Color.BLACK else Color.WHITE)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Themes.select(a)) }
        }, LayoutParams(k.dp(28), k.dp(28), Gravity.TOP or Gravity.END).apply { setMargins(0, k.dp(5), k.dp(5), 0) })
        touchable(this, hold = { one(g) }) { tick(g) }
    }

    private fun picture(g: Gauge, look: GaugeLook, large: Boolean) = ImageView(a).apply { scaleType = ImageView.ScaleType.FIT_CENTER; pictures.put(this, g, look, !sided, large) }

    /** A theme, shaded from the lit power's colour to the first accent. */
    private fun theme(t: ColourTheme): View {
        val look = GaugeLook().with(t)
        return pill(s(t.nameRes), listOf(look.colourOf(GaugePart.NORMAL, Gauge.ARC), look.colourOf(GaugePart.NEEDLE_COLOUR, Gauge.ARC)), set.look.theme == t) { change { look { with(t) } } }
    }

    private fun GaugeSet.look(edit: GaugeLook.() -> GaugeLook) { look = look.edit() }

    /** The colours for the app's buttons. */
    private fun home(into: LinearLayout) {
        into.addView(title(s(R.string.st_theme_accent)) { show(Part.GAUGES) }, k.lp(-1, k.dp(52)))
        grid(into, 6, Themes.accentDots(a).mapIndexed { i, c -> swatch(c, i == prefs.themeAccent, "${i + 1}") { change { prefs.themeAccent = i } } })
    }

    /** What changes the cluster's gauge by itself, each on its own switch. */
    private fun auto(into: LinearLayout) {
        into.addView(title(s(R.string.cluster_auto)) { show(Part.GAUGES) }, k.lp(-1, k.dp(52)))
        for (r in ClusterRule.entries) into.addView(k.row().apply {
            val on = r in set.auto
            background = outline(false); isSelected = on; contentDescription = s(r.nameRes); setPadding(k.dp(18), 0, k.dp(18), 0)
            addView(k.column().apply {
                addView(k.text(s(r.nameRes), 24f).apply { includeFontPadding = false; FitText.apply(this, 24f, 20f) }, k.lp(-1, -2))
                addView(k.text(s(r.descRes), 20f, R.color.text_sub).apply { typeface = narrow; includeFontPadding = false; FitText.apply(this, 20f, 20f) }, k.lp(-1, -2, t = 4))
            }, k.lp(0, -2, 1f, r = 18))
            addView(SwitchView(a).apply { this.on = on })
            touchable(this) { change { auto = if (on) auto - r else auto + r } }
        }, k.lp(-1, 0, 1f, t = 8))
    }

    /** [g] alone, as it is in each theme: the same as the others first, then one of its own. */
    private fun themes(g: Gauge) {
        box.addView(title(s(g.nameRes), undoChip()) { if (kept.alone) close() else show(Part.GAUGES) }, k.lp(-1, k.dp(58)))
        val its = set.look.of(g, GaugePart.THEME)
        (listOf<ColourTheme?>(null) + ColourTheme.entries).map { t -> look(g, t, its == t?.id) }.chunked(3)
            .forEachIndexed { i, some -> box.addView(row(10, some), k.lp(-1, 0, 1f, t = 10)) }
    }

    private fun look(g: Gauge, t: ColourTheme?, on: Boolean): View = k.column().apply {
        val name = s(t?.nameRes ?: R.string.sg_same)
        background = outline(on); isSelected = on; contentDescription = name
        setPadding(k.dp(8), k.dp(10), k.dp(8), k.dp(8))
        addView(picture(g, set.look.with(g, t), true), k.lp(-1, 0, 1f))
        addView(name(name), k.lp(-1, k.dp(30), t = 4))
        touchable(this) { change { look { with(g, t) } } }
    }

    private fun title(said: String, beside: View? = null, done: () -> Unit) = k.row().apply {
        addView(k.text(said, 24f).apply { FitText.apply(this, 24f, 20f) }, k.lp(0, -2, 1f, l = 6, r = 8))
        beside?.let { addView(it, k.lp(k.dp(150), -1, r = 8)) }
        addView(chip(s(R.string.tu_done), false, click = done), k.lp(k.dp(150), -1))
    }

    private fun grid(into: LinearLayout, columns: Int, cells: List<View>) = cells.chunked(columns).forEach { into.addView(row(8, it, columns), k.lp(-1, 0, 1f, t = 8)) }

    private fun swatch(c: Int, on: Boolean, said: String, click: () -> Unit) = View(a).apply {
        background = GradientDrawable().apply { setColor(c); corners(a, k.dp(14).toFloat()); setStroke(k.dp(if (on) 5 else 1), col(if (on) R.color.text_value else R.color.text_sub)) }
        contentDescription = said; isSelected = on
        touchable(this, click = click)
    }

    // ── What they are made of ──

    private fun line(height: Int, gap: Int, cells: List<View>) = box.addView(row(gap, cells), k.lp(-1, k.dp(height), t = 6))

    private fun row(gap: Int, cells: List<View>, columns: Int = cells.size) = k.row().apply {
        isBaselineAligned = false
        repeat(columns) { x -> addView(cells.getOrNull(x) ?: android.widget.Space(a), k.lp(0, -1, 1f, l = if (x > 0) gap else 0)) }
    }

    private fun name(said: String) = k.text(said, 20f).apply { typeface = narrow; gravity = Gravity.CENTER; includeFontPadding = false; FitText.apply(this, 20f, 20f) }

    /** [colours] from one side to the other of it, and [label] on them. */
    private fun pill(label: String, colours: List<Int>, on: Boolean, click: () -> Unit): TextView = chip(label, on, click = click).apply {
        val (shades, ink) = inked(colours)
        typeface = narrow; FitText.apply(this, 22f, 20f); setTextColor(ink)
        background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, shades).apply {
            corners(a, k.dp(14).toFloat()); setStroke(k.dp(if (on) 5 else 1), col(if (on) R.color.text_value else R.color.panel_border))
        }
    }

    private fun outline(on: Boolean) = GradientDrawable().apply {
        setColor(col(if (on) R.color.panel_raised else R.color.button_idle)); corners(a, k.dp(14).toFloat())
        // The outline says what is chosen, in every theme
        setStroke(k.dp(if (on) 3 else 1), if (on) Themes.select(a) else col(R.color.panel_border))
    }

    private fun touchable(v: View, hold: (() -> Unit)? = null, click: () -> Unit) {
        v.foreground = android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(col(R.color.button_pressed)), null, GradientDrawable().apply { corners(a, k.dp(14).toFloat()); setColor(Color.BLACK) })
        v.isClickable = true; v.isFocusable = true; v.setOnClickListener { click() }
        if (hold != null) v.setOnLongClickListener { hold(); true }
    }

    private fun chip(label: String, on: Boolean, enabled: Boolean = true, click: () -> Unit): TextView = TextView(a).apply {
        text = label; textSize = 22f; gravity = Gravity.CENTER; includeFontPadding = false
        setPadding(k.dp(8), 0, k.dp(8), 0)
        setTextColor(col(if (enabled) R.color.text_value else R.color.text_disabled))
        background = outline(on)
        FitText.apply(this, 22f, 20f)
        isSelected = on; isEnabled = enabled
        if (enabled) touchable(this, click = click)
    }

    companion object {
        private const val WIDTH = 700
        private const val ROOMY_WIDTH = 1760
        private const val COLUMNS = 7
        private const val SCRIM = 0x99000000.toInt()
        private const val EXTRA = "gauges"

        private val NAMES = mapOf(GaugePlace.TYRES to R.string.flow_opt_tyres, GaugePlace.CLUSTER to R.string.cluster_tile)

        private var kept = Kept()

        /** The popup on [a], if it is open. */
        fun on(a: Activity): GaugePopup? = a.findViewById<ViewGroup>(android.R.id.content)?.let { c -> (0 until c.childCount).firstNotNullOfOrNull { c.getChildAt(it) as? GaugePopup } }

        /** Opened over the settings, from wherever. */
        fun open(c: Context) {
            if (c is SettingsActivity) { if (on(c) == null) { kept = Kept(); show(c) }; return }
            c.startActivity(Intent(c, SettingsActivity::class.java).putExtra(SettingsActivity.EXTRA_OPEN, SettingsActivity.OPEN_GAUGES).apply { if (c !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
        }

        private fun show(a: Activity) { a.intent.putExtra(EXTRA, true); attach(a) }

        /** The colours of [gauge], held: alone when it is on the page. */
        fun colours(a: Activity, gauge: Gauge) {
            if (on(a) == null) { if (a !is VehicleActivity) return; kept = Kept().apply { alone = true; part = Part.ONE; this.gauge = gauge }; show(a) }
            on(a)?.one(gauge)
        }

        /**
         * [colours] as a shade from one side to the other, each lighter or darker as reading a word on them needs, and the black or
         * white it is written in.
         */
        internal fun inked(colours: List<Int>): Pair<IntArray, Int> {
            val all = if (colours.size < 2) listOf(colours[0], colours[0]) else (0..STEPS).map { i ->
                val at = i * (colours.size - 1f) / STEPS; val from = at.toInt().coerceAtMost(colours.size - 2)
                ColorUtils.blendARGB(colours[from], colours[from + 1], at - from)
            }
            fun read(ink: Int, on: Int) = ColorUtils.calculateContrast(ink, on or Color.BLACK)
            val ink = if (all.minOf { read(Color.BLACK, it) } >= all.minOf { read(Color.WHITE, it) }) Color.BLACK else Color.WHITE
            return all.map { c ->
                var shade = c
                while (read(ink, shade) < 4.5) shade = ColorUtils.blendARGB(shade, if (ink == Color.BLACK) Color.WHITE else Color.BLACK, 0.06f)
                shade
            }.toIntArray() to ink
        }
        private const val STEPS = 8

        /** The screen is built, or built again: the popup asked for, or that was there. */
        fun attach(a: Activity) { if (a.intent.hasExtra(EXTRA) && on(a) == null) GaugePopup(a).open() }

        /** The gauges on, where they were, or off. */
        fun turn(c: Context, on: Boolean) {
            val set = GaugeSet(Prefs(c)); val was = set.spot(GaugePlace.CLUSTER).on
            set.turn(on)
            val now = set.spot(GaugePlace.CLUSTER).on
            if (now != was) ClusterOverlayController.setNavTakeover(c, now)
        }

        /** For the line in the settings: the gauges, and where. */
        fun summary(a: Activity): String {
            val set = GaugeSet(Prefs(a)); val on = set.places
            if (on.isEmpty()) return a.getString(R.string.sg_fx_off)
            return NAMES.filter { it.key in on }.values.joinToString(", ") { a.getString(it) } +
                " · " + set.gauges.joinToString(", ") { a.getString(it.nameRes) }
        }
    }
}

/** Small pictures of the gauges, drawn once each by the gauges themselves, one after the other so that the screen stays quick. */
internal class GaugePictures(private val a: Activity) {
    private data class Key(val gauge: Gauge, val cluster: Boolean, val theme: ResolvedTheme, val large: Boolean)

    /** The last ones; those of colours tried and left go first. */
    private val made = object : LinkedHashMap<Key, Bitmap>(64, 0.75f, true) { override fun removeEldestEntry(eldest: Map.Entry<Key, Bitmap>) = size > MOST }
    private val pane = simplePaneSize(a)
    private val dial = DriftPowerGaugeView(a)
    private val simple = SimpleGaugeView(a)
    private val tile = ClusterGaugeView(a)

    fun put(into: ImageView, gauge: Gauge, look: GaugeLook, cluster: Boolean, large: Boolean) {
        val key = Key(gauge, cluster, look.theme(gauge, app.mg4dash.car.CarBridge.state.value.driveMode), large)
        into.tag = key
        made[key]?.let { into.setImageBitmap(it); return }
        a.window.decorView.post { if (into.tag == key) into.setImageBitmap(made.getOrPut(key) { draw(key) }) }
    }

    private fun draw(key: Key): Bitmap {
        val snap = ClusterHardware.demoSnapshot(a, GaugeSpot(Prefs(a), GaugePlace.CLUSTER), SAMPLE_MS).let { it.copy(powerKw = KW, consPer100 = PER_100, energy = it.energy.copy(nowPer100 = PER_100), driftTheme = key.theme) }
        val v: View = if (key.cluster) tile else if (key.gauge.dial) dial else simple
        val w = if (key.cluster) ClusterPolicy.SIDE_PX else pane.first; val h = if (key.cluster) ClusterPolicy.SIDE_PX else pane.second
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)); v.layout(0, 0, w, h)
        when {
            key.cluster -> tile.bind(key.gauge.onCluster, snap, animateMs = 0L)
            key.gauge.dial -> {
                dial.powerScale = snap.scale
                dial.setThemeForTest(key.theme)
                dial.setSnapshotForTest(DriftGaugeTelemetry(kw = snap.powerKw, volts = snap.packVolts, amps = snap.packAmps, consPer100 = snap.consPer100, tripAvgPer100 = 15.4f, speedKmh = 80f))
            }
            else -> { simple.kind = key.gauge.kind; simple.theme = key.theme; simple.maxKw = snap.scale.peakKw; simple.snapshot = snap }
        }
        val scale = (if (key.large) LARGE_PX else PX) * a.resources.displayMetrics.density / maxOf(w, h)
        return Bitmap.createBitmap((w * scale).toInt(), (h * scale).toInt(), Bitmap.Config.ARGB_8888).also { b -> v.draw(Canvas(b).apply { scale(scale, scale) }) }
    }

    companion object {
        private const val PX = 180f
        private const val LARGE_PX = 300f
        private const val MOST = 60
        private const val KW = 64f
        private const val PER_100 = 16.2f
        private const val SAMPLE_MS = 4_000L
    }
}
