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
import androidx.activity.OnBackPressedCallback
import androidx.core.graphics.ColorUtils
import app.mg4dash.R
import app.mg4dash.cluster.ClusterGaugeView
import app.mg4dash.cluster.ClusterHardware
import app.mg4dash.cluster.ClusterOverlayController
import app.mg4dash.cluster.ClusterPolicy
import app.mg4dash.cluster.ClusterSnapshot
import app.mg4dash.cluster.ClusterTyreAlert
import app.mg4dash.pages.VehicleActivity
import app.mg4dash.system.Prefs
import app.mg4dash.ui.DriftGaugeMath.DriftGaugeTelemetry
import app.mg4dash.ui.DriftGaugeThemes.ResolvedTheme
import app.mg4dash.ui.DriftGaugeThemes.Swatch

/**
 * The gauges' settings, in one popup over the middle of the Vehicle page: where they are, which ones, and the colours; a gauge held
 * gets colours of its own. The page around it is the preview: its gauges go through a made-up drive and take each choice at once, and
 * still answer to a swipe. A theme is the gauges' alone; the app's own colour is chosen apart.
 * Part of the page's own window, so that a change of the buttons' colour fades from one page to the other with it.
 */
@SuppressLint("ViewConstructor")
internal class GaugePopup private constructor(private val a: VehicleActivity) : FrameLayout(a) {
    private enum class Part { GAUGES, COLOUR, ONE }

    /** What outlives the page, built again for another colour or another side. */
    private class Kept {
        val undo = ArrayDeque<GaugeSet.Saved>()
        var part = Part.GAUGES
        /** The colour being chosen; null: the buttons'. */
        var colour: GaugePart? = null
        /** The gauge whose own colours are being chosen, and whether the popup was opened for them alone. */
        var gauge = Gauge.ARC
        var alone = false
    }

    private val prefs = Prefs(a)
    private val set = GaugeSet(prefs)
    private val k = Kit(a)
    private val page = a.simpleView
    private val pictures = GaugePictures(a)
    private val narrow = Typeface.create("sans-serif-condensed", Typeface.NORMAL)
    private val box = k.column().apply {
        background = Rows.windowBackground(a); elevation = k.dp(24).toFloat()
        setPadding(k.dp(14), k.dp(10), k.dp(14), k.dp(10)); isClickable = true
    }
    private val back = object : OnBackPressedCallback(true) { override fun handleOnBackPressed() = close() }

    private fun s(res: Int) = a.getString(res)
    private fun col(res: Int) = Themes.color(a, res)

    private fun open() {
        addView(box, LayoutParams(k.dp(WIDTH), -1).apply { topMargin = k.dp(8); bottomMargin = k.dp(8) })
        a.findViewById<ViewGroup>(android.R.id.content).addView(this, LayoutParams(-1, -1))
        a.onBackPressedDispatcher.addCallback(a, back)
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
        // Asked from the settings: back to them
        if (a.intent.getBooleanExtra(EXTRA_BACK, false)) a.finish()
    }

    /** Over the page's middle, whichever side the bar is on. */
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        val at = IntArray(2).also { a.middle.getLocationInWindow(it) }; val here = IntArray(2).also { getLocationInWindow(it) }
        val x = (at[0] - here[0] + (a.middle.width - box.measuredWidth) / 2).coerceIn(0, maxOf(0, width - box.measuredWidth))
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
        if (was.home != now.home || page != null && was.places - GaugePlace.CLUSTER != now.places - GaugePlace.CLUSTER) { Themes.publish(a); Themes.recreateSmooth(a) }
    }

    private fun undo() {
        val now = set.all
        set.all = kept.undo.removeLastOrNull() ?: return
        applied(now)
    }

    /** Where a gauge is brought to be seen: the first side that has gauges, the cluster when the page has no sides. */
    private fun first() = set.places.minByOrNull { if (page == null && it == GaugePlace.CLUSTER) -1 else it.ordinal }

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
        spot(GaugePlace.DRIVER).now = two[0]; spot(GaugePlace.OTHER).now = two[1]; spot(GaugePlace.CLUSTER).now = two[0]
        val t = (ColourTheme.entries - look.theme).random()
        look { with(t) }
    }

    /** The colours of [g] alone. */
    private fun one(g: Gauge) {
        kept.part = Part.ONE; kept.gauge = g; kept.colour = g.accents.first()
        // Seen on the page as well while they change, when it is one of those chosen
        if (g in set.gauges && set.places.none { set.spot(it).now == g }) first()?.let { set.spot(it).now = g; ClusterOverlayController.nudge() }
        refresh()
    }

    private fun show(part: Part, colour: GaugePart? = null) {
        // Touched again: the gauges are back
        val same = kept.part == part && kept.colour == colour
        kept.part = if (same) Part.GAUGES else part; kept.colour = if (same) null else colour
        refresh()
    }

    /** The page and the popup as chosen. */
    private fun refresh() {
        page?.refreshGauges()
        render()
    }

    // ── What is on it ──

    private fun render() {
        box.removeAllViews()
        head()
        val middle = k.column()
        if (kept.part == Part.ONE) { box.addView(middle, k.lp(-1, 0, 1f, t = 6)); one(middle, kept.gauge); return }
        if (page == null) box.addView(k.text(s(R.string.sg_where_desc), 20f, R.color.text_sub).apply { maxLines = 2 }, k.lp(-1, -2, t = 8))
        box.addView(middle, k.lp(-1, 0, 1f, t = 6))
        if (kept.part == Part.GAUGES) gauges(middle) else palette(middle)
        line(54, 6, ColourTheme.entries.map { theme(it) })
        line(54, 6, listOf(shared(s(R.string.st_tab_home), Themes.accentDots(a).getOrElse(prefs.themeAccent) { Themes.select(a) }, null)) +
            GaugePart.ACCENTS.mapIndexed { i, p -> shared(a.getString(R.string.sg_accent, i + 1), set.look.shared.colourOf(p, sample()), p) })
        line(50, 8, listOf(chip(s(R.string.sr_random), false) { random() }, undoChip()))
    }

    /** The gauge the colours of all are shown as, when the theme leaves each its own: the one on the left. */
    private fun sample() = GaugePlace.entries.firstNotNullOfOrNull { set.spot(it).now } ?: set.gauges.first()

    private fun shared(name: String, colour: Int, part: GaugePart?) = pill(name, listOf(colour), kept.part == Part.COLOUR && kept.colour == part) { show(Part.COLOUR, part) }

    private fun undoChip() = chip(s(R.string.sg_undo), false, enabled = kept.undo.isNotEmpty()) { undo() }

    private fun head() = box.addView(k.row().apply {
        addView(k.text(s(R.string.sg_gauges), 28f).apply { FitText.apply(this, 28f, 20f) }, k.lp(0, -2, 1f, l = 6, r = 8))
        val left = if (Dock.rightSide(a)) GaugePlace.OTHER else GaugePlace.DRIVER
        val sides = if (page == null) emptyList() else listOf(left to R.string.sg_left, (if (left == GaugePlace.DRIVER) GaugePlace.OTHER else GaugePlace.DRIVER) to R.string.sg_right)
        val on = set.places
        for ((p, name) in sides + (GaugePlace.CLUSTER to R.string.cluster_tile))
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
            addView(ImageView(a).apply { scaleType = ImageView.ScaleType.FIT_CENTER; pictures.put(this, g, set, page == null) }, k.lp(-1, 0, 1f))
            addView(name(s(g.nameRes)), k.lp(-1, k.dp(26)))
        }, LayoutParams(-1, -1))
        if (on) addView(TextView(a).apply {
            text = "✓"; textSize = 20f; gravity = Gravity.CENTER; includeFontPadding = false; setTextColor(if (ColorUtils.calculateLuminance(Themes.select(a)) > 0.35) Color.BLACK else Color.WHITE)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Themes.select(a)) }
        }, LayoutParams(k.dp(28), k.dp(28), Gravity.TOP or Gravity.END).apply { setMargins(0, k.dp(5), k.dp(5), 0) })
        touchable(this, hold = { one(g) }) { tick(g) }
    }

    /** A theme, shaded from the lit power's colour to the first accent. */
    private fun theme(t: ColourTheme): View {
        val look = GaugeLook().with(t)
        return pill(s(t.nameRes), listOf(look.colourOf(GaugePart.NORMAL, Gauge.ARC), look.colourOf(GaugePart.NEEDLE_COLOUR, Gauge.ARC)), set.look.theme == t && set.look.untouched) { change { look { with(t) } } }
    }

    private fun GaugeSet.look(edit: GaugeLook.() -> GaugeLook) { look = look.edit() }

    /** The colours for the buttons, or for an accent of all the gauges. */
    private fun palette(into: LinearLayout) {
        val part = kept.colour
        into.addView(title(if (part == null) s(R.string.st_theme_accent) else a.getString(R.string.sg_accent, GaugePart.ACCENTS.indexOf(part) + 1) + " · " + s(part.labelRes)) { show(Part.GAUGES) }, k.lp(-1, k.dp(52)))
        val look = set.look
        if (part == null) grid(into, 6, Themes.accentDots(a).mapIndexed { i, c -> swatch(c, i == prefs.themeAccent, "${i + 1}") { change { prefs.themeAccent = i } } })
        else grid(into, 4, accents(look[part], look.shared.with(part, null).colourOf(part, sample())) { c -> change { look { with(part, c) } } })
    }

    /** [g] alone: its picture, its accents, and the colours for the one being chosen. */
    private fun one(into: LinearLayout, g: Gauge) {
        val part = kept.colour?.takeIf { it in g.accents } ?: g.accents.first(); val look = set.look
        into.addView(title(s(g.nameRes), undoChip()) { if (kept.alone) close() else show(Part.GAUGES) }, k.lp(-1, k.dp(52)))
        into.addView(k.row().apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(ImageView(a).apply { scaleType = ImageView.ScaleType.FIT_CENTER; pictures.put(this, g, set, page == null, part) }, k.lp(0, -1, 1f, r = 14))
            addView(k.column().apply {
                g.accents.forEachIndexed { i, p -> addView(pill(s(p.labelRes), listOf(look.colourOf(p, g)), p == part) { kept.colour = p; render() }, k.lp(-1, k.dp(64), t = if (i > 0) 12 else 0)) }
            }, k.lp(k.dp(220), -2))
        }, k.lp(-1, 0, 1f, t = 10))
        val colours = k.column(); into.addView(colours, k.lp(-1, k.dp(224), t = 6))
        grid(colours, 4, accents(look.of(g, part), look.with(g, part, null).colourOf(part, g)) { c -> change { look { with(g, part, c) } } })
    }

    private fun title(said: String, beside: View? = null, done: () -> Unit) = k.row().apply {
        addView(k.text(said, 24f).apply { FitText.apply(this, 24f, 20f) }, k.lp(0, -2, 1f, l = 6, r = 8))
        beside?.let { addView(it, k.lp(k.dp(150), -1, r = 8)) }
        addView(chip(s(R.string.tu_done), false, click = done), k.lp(k.dp(150), -1))
    }

    private fun grid(into: LinearLayout, columns: Int, cells: List<View>) = cells.chunked(columns).forEach { into.addView(row(8, it, columns), k.lp(-1, 0, 1f, t = 8)) }

    /** The theme's colour first, [theirs], then the others; [now] is the one chosen, null for the theme's. */
    private fun accents(now: Int?, theirs: Int, pick: (Int?) -> Unit) = listOf(pill(s(R.string.sg_theme), listOf(theirs), now == null) { pick(null) }) +
        (Swatch.entries - Swatch.BLACK).map { c -> swatch(c.argb, now == c.argb, s(c.labelRes)) { pick(c.argb) } }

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
        private const val COLUMNS = 5
        private const val EXTRA = "gauges"
        private const val EXTRA_BACK = "gauges_back"

        private var kept = Kept()

        /** The popup on [a], if it is open. */
        fun on(a: Activity): GaugePopup? = a.findViewById<ViewGroup>(android.R.id.content)?.let { c -> (0 until c.childCount).firstNotNullOfOrNull { c.getChildAt(it) as? GaugePopup } }

        /** Opened over the Vehicle page, from wherever; the settings come back once it is closed ([back]). */
        fun open(c: Context, back: Boolean = false) {
            if (c is VehicleActivity) { c.intent.putExtra(EXTRA, true); attach(c); return }
            c.startActivity(Intent(c, VehicleActivity::class.java).putExtra(EXTRA, true).putExtra(EXTRA_BACK, back).apply { if (c !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
        }

        /** The colours of [gauge] alone, held on the page. */
        fun colours(c: Activity, gauge: Gauge) {
            if (c !is VehicleActivity) return
            if (on(c) == null) { kept = Kept().apply { alone = true }; open(c) }
            on(c)?.one(gauge)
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

        /** The page is built, or built again: the popup asked for, or that was there. */
        fun attach(a: VehicleActivity) { if (a.intent.hasExtra(EXTRA) && on(a) == null) GaugePopup(a).open() }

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
            val left = if (Dock.rightSide(a)) GaugePlace.OTHER else GaugePlace.DRIVER
            return GaugePlace.entries.filter { it in on }.sortedBy { if (it == GaugePlace.CLUSTER) 2 else if (it == left) 0 else 1 }
                .joinToString(", ") { a.getString(if (it == GaugePlace.CLUSTER) R.string.cluster_tile else if (it == left) R.string.sg_left else R.string.sg_right) } +
                " · " + set.gauges.joinToString(", ") { a.getString(it.nameRes) }
        }
    }
}

/** Small pictures of the gauges, drawn once each by the gauges themselves, one after the other so that the screen stays quick. */
internal class GaugePictures(private val a: Activity) {
    private data class Key(val gauge: Gauge, val cluster: Boolean, val theme: ResolvedTheme, val part: GaugePart?)

    /** The last ones; those of colours tried and left go first. */
    private val made = object : LinkedHashMap<Key, Bitmap>(64, 0.75f, true) { override fun removeEldestEntry(eldest: Map.Entry<Key, Bitmap>) = size > MOST }
    private val pane = simplePaneSize(a)
    private val dial = DriftPowerGaugeView(a)
    private val simple = SimpleGaugeView(a)
    private val tile = ClusterGaugeView(a)

    /** With [part], a large one, where that accent is seen on it. */
    fun put(into: ImageView, gauge: Gauge, set: GaugeSet, cluster: Boolean, part: GaugePart? = null) {
        val key = Key(gauge, cluster, set.look.theme(gauge, app.mg4dash.car.CarBridge.state.value.driveMode), part)
        into.tag = key
        made[key]?.let { into.setImageBitmap(it); return }
        a.window.decorView.post { if (into.tag == key) into.setImageBitmap(made.getOrPut(key) { draw(key) }) }
    }

    private fun draw(key: Key): Bitmap {
        val snap = posed(ClusterHardware.demoSnapshot(a, GaugeSpot(Prefs(a), GaugePlace.CLUSTER), SAMPLE_MS), key.part).copy(driftTheme = key.theme)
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
        val scale = (if (key.part == null) PX else LARGE_PX) * a.resources.displayMetrics.density / maxOf(w, h)
        return Bitmap.createBitmap((w * scale).toInt(), (h * scale).toInt(), Bitmap.Config.ARGB_8888).also { b -> v.draw(Canvas(b).apply { scale(scale, scale) }) }
    }

    companion object {
        private const val PX = 180f
        private const val LARGE_PX = 360f
        private const val MOST = 60
        private const val KW = 64f
        private const val SAMPLE_MS = 4_000L

        /** [s] where [part] is seen: at full power and nearly empty for the red zone, slowing down for the regeneration. */
        internal fun posed(s: ClusterSnapshot, part: GaugePart?): ClusterSnapshot {
            fun at(kw: Float, per100: Float) = s.copy(powerKw = kw, consPer100 = per100, energy = s.energy.copy(nowPer100 = per100))
            return when (part) {
                GaugePart.REDLINE -> at(s.scale.peakKw, 32f).copy(socPercent = 8f, tyres = s.tyres.mapIndexed { i, t -> if (i == 3) t.copy(status = ClusterTyreAlert.LOW) else t })
                GaugePart.REGEN -> at(-38f, -12f)
                else -> at(KW, 16.2f)
            }
        }
    }
}
