package app.mg4dash

import android.os.Looper
import android.view.View
import android.widget.TextView
import app.mg4dash.pages.VehicleActivity
import app.mg4dash.system.Prefs
import app.mg4dash.ui.ColourTheme
import app.mg4dash.ui.DriftGaugeThemes.Swatch
import app.mg4dash.ui.Gauge
import app.mg4dash.ui.GaugePart
import app.mg4dash.ui.GaugePlace
import app.mg4dash.ui.GaugePopup
import app.mg4dash.ui.GaugeSet
import app.mg4dash.ui.SimpleDrivingPage
import app.mg4dash.ui.Themes
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.TimeUnit

/** The gauges' popup over the Vehicle page: every choice in one place, seen at once on the page around it; everything fits in every language. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [28], qualifiers = "en-w1920dp-h720dp-land-mdpi")
class GaugePopupTest {
    private val prefs get() = Prefs(RuntimeEnvironment.getApplication())
    private val set get() = GaugeSet(prefs)
    private val sides = setOf(GaugePlace.DRIVER, GaugePlace.OTHER)

    @After fun off() {
        Themes.recreateForTest = null
        app.mg4dash.cluster.ClusterOverlayController.setNavTakeover(RuntimeEnvironment.getApplication(), false); shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS)
    }

    /** The popup open on its page, built again when the page is. */
    class Open(private val c: org.robolectric.android.controller.ActivityController<VehicleActivity>) {
        var rebuilt = 0
        val a: VehicleActivity get() = c.get()
        val page: View get() = a.window.decorView
        internal val popup: GaugePopup? get() = GaugePopup.on(a)
        val box: View get() = popup!!.getChildAt(0)
        fun s(res: Int, vararg with: Any): String = a.getString(res, *with)
        fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)
        fun lay() = repeat(2) { ClimatePageBench.layout(page); pass(20) }
        fun views() = ClimatePageBench.all(box).filter { it.isShown }
        fun texts() = views().filterIsInstance<TextView>()
        fun gauges() = ClimatePageBench.all(page).filterIsInstance<SimpleDrivingPage>().filter { it.isShown }
        /** What is touched when [label] is: the text itself, the card or the line it is in. */
        fun key(label: String): View {
            var v: View? = views().firstOrNull { it.contentDescription == label && it.hasOnClickListeners() } ?: texts().last { it.text.toString() == label }
            while (v != null && v.isEnabled && !v.hasOnClickListeners()) v = v.parent as? View
            return v!!
        }
        fun press(res: Int) = press(s(res))
        fun press(label: String) { key(label).performClick(); lay() }
        fun has(res: Int) = texts().any { it.text.toString() == s(res) }
        fun hold(res: Int) { assertTrue(views().first { it.contentDescription == s(res) && it.isLongClickable }.performLongClick()); lay() }
        /** A finger down on the page at [x], [y], and up again [ms] later. */
        fun touch(x: Float, y: Float, ms: Long) {
            val t = android.os.SystemClock.uptimeMillis()
            fun send(action: Int) = android.view.MotionEvent.obtain(t, android.os.SystemClock.uptimeMillis(), action, x, y, 0).let { page.dispatchTouchEvent(it); it.recycle() }
            send(android.view.MotionEvent.ACTION_DOWN); pass(ms); send(android.view.MotionEvent.ACTION_UP); lay()
        }
    }

    companion object {
        /** The popup opened over the page; [before] sets what was chosen. */
        fun window(light: Boolean = false, classic: Boolean = false, before: (GaugeSet) -> Unit = { it.gauges = listOf(Gauge.HAND, Gauge.ROUND, Gauge.BATTERY); it.places = GaugePlace.entries.toSet() }, test: (Open) -> Unit) {
            val prefs = Prefs(RuntimeEnvironment.getApplication())
            prefs.raw.edit().clear().putBoolean("tutorial_shortcuts_seen", true).putInt("home_style", 1).putInt("bar_side", 1).putInt("vehicle_layout", if (classic) 2 else 1)
                .putInt("theme_style", if (light) 1 else 2).putInt("theme_mode", if (light) 2 else 1).commit()
            before(GaugeSet(prefs))
            val c = Robolectric.buildActivity(VehicleActivity::class.java, android.content.Intent(RuntimeEnvironment.getApplication(), VehicleActivity::class.java)).setup().visible()
            try {
                val w = Open(c)
                // Built again as Android does it, said to the page
                Themes.recreateForTest = { w.rebuilt++; it.window.decorView.post { org.robolectric.util.ReflectionHelpers.setField(android.app.Activity::class.java, it, "mChangingConfigurations", true); c.recreate() } }
                w.lay(); GaugePopup.open(c.get()); w.lay()
                test(w)
                w.popup?.close()
            } finally { Themes.recreateForTest = null; c.pause().stop().destroy() }
        }
    }

    /** One set of gauges for all, each place on the one it was left on. */
    @Test fun oneChoiceForAll() = window { w ->
        assertEquals("both sides seen around it", 2, w.gauges().size)
        w.press(R.string.sg_t_twin); assertEquals(listOf(Gauge.HAND, Gauge.ROUND, Gauge.TWIN, Gauge.BATTERY), set.gauges)
        assertEquals("the one just ticked, on the left", listOf(Gauge.TWIN, Gauge.HAND, Gauge.HAND), GaugePlace.entries.map { set.spot(it).now })
        w.press(R.string.sg_t_twin); assertEquals("ticked off", listOf(Gauge.HAND, Gauge.ROUND, Gauge.BATTERY), set.gauges); assertEquals(Gauge.HAND, set.spot(GaugePlace.DRIVER).now)
        for (g in listOf(R.string.sg_t_hand, R.string.sg_t_round, R.string.vh_battery)) w.press(g)
        assertEquals("the last one stays", listOf(Gauge.BATTERY), set.gauges)
        assertEquals("no page built again for a gauge", 0, w.rebuilt)
        for (p in w.gauges()) assertEquals(Gauge.BATTERY.kind, p.kind)
    }

    /** Left, Right and Cluster: on or off, the page following; the popup is still there. */
    @Test fun whereTheyAre() = window(before = {}) { w ->
        assertEquals("off until chosen", emptySet<GaugePlace>(), set.places); assertEquals(0, w.gauges().size)
        w.press(R.string.sg_right); w.lay(); assertEquals(1, set.places.size); assertNotNull(w.popup); assertEquals(1, w.gauges().size); assertTrue(w.gauges().single().demo)
        w.press(R.string.sg_left); w.lay(); assertEquals(sides, set.places); assertEquals(2, w.gauges().size); assertEquals(2, w.rebuilt)
        w.press(R.string.cluster_tile); assertTrue(prefs.clusterNavTakeover); assertEquals("the cluster is not on the page", 2, w.rebuilt)
        w.press(R.string.sg_undo); assertFalse(prefs.clusterNavTakeover); assertEquals(sides, set.places)
        w.press(R.string.sg_undo); w.press(R.string.sg_undo); w.lay(); assertEquals(emptySet<GaugePlace>(), set.places); assertEquals(0, w.gauges().size)
        w.press(R.string.sg_t_racing); w.lay(); assertEquals("a gauge chosen while off: on again, where they were", 1, set.places.size); assertTrue(set.places.single() in sides); assertTrue(Gauge.RACING in set.gauges)
    }

    /** A theme changes the lit power in each drive mode and the accents of all the gauges, and nothing of the app around them. */
    @Test fun aThemeForAllTheGauges() = window { w ->
        prefs.themeAccent = 4; val built = w.rebuilt
        assertTrue("the first one as it was", w.key(w.s(R.string.sg_preset)).isSelected)
        for (t in ColourTheme.entries.drop(1) + ColourTheme.ORIGINAL) {
            val before = Themes.select(w.a)
            w.press(t.nameRes); w.lay()
            assertEquals(t, set.look.theme); assertNotNull("still open", w.popup)
            assertEquals("$t: the app's own colour", 4, prefs.themeAccent); assertEquals("$t: the page's buttons", before, Themes.select(w.a)); assertEquals("nothing to build again", built, w.rebuilt); assertTrue(w.key(w.s(t.nameRes)).isSelected)
            for (p in w.gauges()) assertEquals("$t", set.look.theme(p.spot.now!!, 3).cruise, set.spot(p.spot.place).theme(3).cruise)
            assertEquals(1, ColourTheme.entries.count { w.key(w.s(it.nameRes)).isSelected })
        }
    }

    /** The app's own colour and the three accents, one by one; another theme takes the accents back. */
    @Test fun colourByColour() = window { w ->
        for ((i, part) in GaugePart.ACCENTS.withIndex()) {
            val others = set.look
            w.press(w.s(R.string.sg_accent, i + 1)); assertTrue(w.has(R.string.tu_done)); assertFalse("in place of the gauges", w.has(R.string.sg_t_twin)); assertTrue(w.key(w.s(R.string.sg_theme)).isSelected)
            w.press(w.s(Swatch.IVORY.labelRes)); assertEquals(Swatch.IVORY.argb, set.look[part]); assertEquals("only that one", others, set.look.with(part, null))
            assertEquals("$part: seen at once", set.look.theme(Gauge.HAND, app.mg4dash.car.CarBridge.state.value.driveMode), w.gauges().first().activeTheme())
        }
        assertEquals("the lit power follows the drive mode by itself", 5, listOf(2, 3, 4, 6, 7).map { set.look.theme(Gauge.HAND, it).cruise }.toSet().size)
        assertTrue("no longer a theme as it is", ColourTheme.entries.none { w.key(w.s(it.nameRes)).isSelected })
        w.press(R.string.tu_done); assertTrue(w.has(R.string.sg_t_twin))
        w.press(R.string.st_tab_home); assertTrue("said what it is", w.has(R.string.st_theme_accent)); val gauges = set.look; w.press("5"); w.lay()
        assertEquals(4, prefs.themeAccent); assertEquals("the gauges keep theirs", gauges, set.look); assertTrue("the colours are still there to choose", w.has(R.string.st_theme_accent)); w.press(R.string.st_tab_home); assertTrue(w.has(R.string.sg_t_twin))
        w.press(R.string.sg_c_emerald); assertTrue(set.look.untouched); assertEquals(4, prefs.themeAccent)
        // One back to the theme's own
        w.press(w.s(R.string.sg_accent, 3)); w.press(R.string.sg_c_cyan); assertEquals(Swatch.CYAN.argb, set.look[GaugePart.REGEN]); w.press(R.string.sg_theme); assertNull(set.look[GaugePart.REGEN])
        for (gone in listOf(R.string.dm_eco, R.string.dm_sport, R.string.sh_more)) assertFalse(w.has(gone))
    }

    /** A gauge held has colours of its own: the others keep theirs, and it keeps its own whatever is chosen for all. */
    @Test fun aGaugeHeld() = window { w ->
        val before = set.look
        w.hold(R.string.sg_t_round)
        assertTrue(w.has(R.string.sg_t_round) && w.has(R.string.tu_done)); assertFalse("nothing for all the gauges meanwhile", w.has(R.string.sr_random) || w.has(R.string.sg_c_emerald) || w.has(R.string.sg_t_twin))
        assertEquals("neither ticked nor unticked", listOf(Gauge.HAND, Gauge.ROUND, Gauge.BATTERY), set.gauges); assertEquals("seen on the page too", Gauge.ROUND, w.gauges().first().spot.now)
        val picked = mapOf(GaugePart.NEEDLE_COLOUR to Swatch.CYAN, GaugePart.REDLINE to Swatch.MAGENTA, GaugePart.REGEN to Swatch.YELLOW)
        for ((part, colour) in picked) {
            w.press(part.labelRes); assertTrue(w.key(w.s(part.labelRes)).isSelected); assertTrue(w.key(w.s(R.string.sg_theme)).isSelected)
            w.press(colour.labelRes); assertEquals(colour.argb, set.look.of(Gauge.ROUND, part)); assertTrue(w.key(w.s(colour.labelRes)).isSelected)
            assertEquals("seen at once", set.look.theme(Gauge.ROUND, app.mg4dash.car.CarBridge.state.value.driveMode), w.gauges().first().activeTheme())
        }
        for (g in Gauge.entries - Gauge.ROUND) assertEquals("$g", before.theme(g, 3), set.look.theme(g, 3))
        w.press(R.string.tu_done); assertTrue("back to the gauges", w.has(R.string.sg_t_twin) && w.has(R.string.sg_hold))
        w.press(R.string.sg_c_emerald); w.lay(); assertTrue("the theme is chosen all the same", w.key(w.s(R.string.sg_c_emerald)).isSelected)
        w.press(w.s(R.string.sg_accent, 2)); w.press(R.string.sg_c_ivory); w.press(R.string.tu_done)
        assertEquals(picked.mapValues { it.value.argb }, set.look.own[Gauge.ROUND])
        // Back to the theme's, one by one, and undone
        w.hold(R.string.sg_t_round); w.press(R.string.sg_theme); assertNull(set.look.of(Gauge.ROUND, GaugePart.NEEDLE_COLOUR)); w.press(R.string.sg_undo); assertEquals(Swatch.CYAN.argb, set.look.of(Gauge.ROUND, GaugePart.NEEDLE_COLOUR)); w.press(R.string.tu_done)
        // One that is not ticked: its picture only
        w.hold(R.string.sg_t_ribbon); assertFalse(Gauge.RIBBON in set.gauges); w.press(R.string.sg_c_acid); assertEquals(Swatch.ACID.argb, set.look.of(Gauge.RIBBON, GaugePart.NEEDLE_COLOUR)); assertFalse(Gauge.RIBBON in set.gauges)
    }

    /** Held on the page itself: its colours at once, and nothing else once done. A touch or a swipe is not that. */
    @Test fun heldOnThePage() = window { w ->
        w.popup!!.close(); w.lay(); val (left, right) = w.gauges().sortedBy { SimpleHomeBench.at(it).left }; left.spot.now = Gauge.ROUND; right.spot.now = Gauge.BATTERY; w.page.let { w.gauges().forEach(SimpleDrivingPage::refreshOptions) }
        val at = SimpleHomeBench.at(left); val other = SimpleHomeBench.at(right)
        w.touch(at.exactCenterX(), at.exactCenterY(), 80); assertNull("a touch does nothing", w.popup)
        w.touch(at.exactCenterX(), at.exactCenterY(), 900); assertNotNull(w.popup); assertTrue(w.has(R.string.sg_t_round) && w.has(R.string.sg_k_needle)); assertTrue(w.gauges().all { it.demo })
        w.press(R.string.sg_c_acid); assertEquals(Swatch.ACID.argb, set.look.of(Gauge.ROUND, GaugePart.NEEDLE_COLOUR))
        w.touch(other.exactCenterX(), other.exactCenterY(), 900); assertTrue("the one on the other side, meanwhile", w.has(R.string.vh_battery)); assertFalse("no needle on it", w.has(R.string.sg_k_needle))
        w.press(R.string.tu_done); assertNull("back to the page", w.popup); assertFalse(w.a.isFinishing); assertTrue(w.gauges().none { it.demo })
        GaugePopup.open(w.a); w.lay(); assertTrue("the next time as usual", w.has(R.string.sg_t_twin))
    }

    /** An accent is offered when it is seen on the gauge, on the page and on the cluster, and only then. */
    @Test fun theAccentsOffered() {
        val ctx = RuntimeEnvironment.getApplication(); prefs.raw.edit().clear().commit()
        fun exact(w: Int) = View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY)
        fun <T : View> T.at(w: Int, h: Int) = apply { measure(exact(w), exact(h)); layout(0, 0, w, h) }
        val dial = app.mg4dash.ui.DriftPowerGaugeView(ctx).at(280, 295); val simple = app.mg4dash.ui.SimpleGaugeView(ctx).at(560, 590); val tile = app.mg4dash.cluster.ClusterGaugeView(ctx).at(260, 260)
        fun pixels(v: View): Int { val b = android.graphics.Bitmap.createBitmap(v.width, v.height, android.graphics.Bitmap.Config.ARGB_8888); v.draw(android.graphics.Canvas(b)); val p = IntArray(v.width * v.height); b.getPixels(p, 0, v.width, 0, 0, v.width, v.height); b.recycle(); return p.contentHashCode() }
        val demo = app.mg4dash.cluster.ClusterHardware.demoSnapshot(ctx, set.spot(GaugePlace.CLUSTER), 4_000L)
        fun shown(g: Gauge, look: app.mg4dash.ui.GaugeLook, pose: GaugePart?): Pair<Int, Int> {
            val theme = look.theme(g, 3); val s = app.mg4dash.ui.GaugePictures.posed(demo, pose).copy(driftTheme = theme)
            tile.bind(g.onCluster, s, animateMs = 0L)
            if (g.dial) { dial.setThemeForTest(theme); dial.setSnapshotForTest(app.mg4dash.ui.DriftGaugeMath.DriftGaugeTelemetry(kw = s.powerKw, volts = s.packVolts, amps = s.packAmps, consPer100 = s.consPer100)) }
            else { simple.kind = g.kind; simple.theme = theme; simple.maxKw = s.scale.peakKw; simple.snapshot = s }
            return pixels(if (g.dial) dial else simple) to pixels(tile)
        }
        val bad = mutableListOf<String>()
        for (g in Gauge.entries) for (part in GaugePart.ACCENTS) {
            val plain = app.mg4dash.ui.GaugeLook().with(ColourTheme.CRIMSON); val own = plain.with(g, part, Swatch.ACID.argb)
            if (part in g.accents) { val a = shown(g, plain, part); val b = shown(g, own, part); if (a.first == b.first) bad += "$g $part: not seen on the page"; if (a.second == b.second) bad += "$g $part: not seen on the cluster" }
            else for (pose in listOf(null, GaugePart.REDLINE, GaugePart.REGEN)) if (shown(g, plain, pose) != shown(g, own, pose)) bad += "$g $part: seen ($pose), not offered"
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    /** The names on the pills are read, all along the shade under them. */
    @Test fun whatIsOnAPillIsRead() {
        val shades = ColourTheme.entries.map { t -> val look = app.mg4dash.ui.GaugeLook().with(t); listOf(look.colourOf(GaugePart.NORMAL, Gauge.ARC), look.colourOf(GaugePart.NEEDLE_COLOUR, Gauge.ARC)) } +
            (Swatch.entries.map { it.argb } + Themes.accentDots(RuntimeEnvironment.getApplication()).toList()).map { listOf(it) } + listOf(listOf(0xFF000000.toInt(), 0xFFFFFFFF.toInt()), listOf(0xFFFF0000.toInt(), 0xFF00FFFF.toInt()))
        for (colours in shades) {
            val (shade, ink) = GaugePopup.inked(colours)
            for ((a, b) in shade.toList().zipWithNext()) for (k in 0..4) assertTrue("$colours", androidx.core.graphics.ColorUtils.calculateContrast(ink, androidx.core.graphics.ColorUtils.blendARGB(a, b, k / 4f)) >= 4.2)
        }
        val blue = 0xFF339DFF.toInt(); assertEquals("as chosen when it can be read", blue, GaugePopup.inked(listOf(blue)).first[0])
    }

    /** Random: two dials and a theme; Undo goes back one touch at a time, the page built again or not in between. */
    @Test fun randomAndUndo() = window(before = { it.gauges = listOf(Gauge.HAND, Gauge.TYRES); it.places = sides }) { w ->
        assertFalse(w.key(w.s(R.string.sg_undo)).isEnabled)
        val states = mutableListOf(set.all)
        repeat(8) {
            w.press(R.string.sr_random); w.lay()
            assertEquals(2, set.gauges.size); assertTrue(set.gauges.all { it.dial }); assertTrue("others than before", set.gauges.none { it in states.last().gauges })
            assertEquals("one on each side", set.gauges.toSet(), w.gauges().map { it.spot.now }.toSet())
            assertNotEquals(states.last().look.theme, set.look.theme); assertEquals("not the app's own colour", states.first().home, prefs.themeAccent)
            states += set.all
        }
        w.press(R.string.sg_t_half); if (set.all != states.last()) states += set.all
        for (state in states.dropLast(1).reversed()) { w.press(R.string.sg_undo); w.lay(); assertEquals(state, set.all) }
        assertFalse("nothing left to undo", w.key(w.s(R.string.sg_undo)).isEnabled)
    }

    /** Around the popup the page is the preview: moving by itself while it is open only, and a swipe goes to the next gauge as in the car. */
    @Test fun thePageIsThePreview() = window { w ->
        val page = w.gauges().first(); val seen = mutableSetOf<Int>()
        val canvas = android.graphics.Canvas(android.graphics.Bitmap.createBitmap(page.width, page.height, android.graphics.Bitmap.Config.ARGB_8888))
        repeat(75) { w.pass(200); page.draw(canvas); seen += page.gauge.currentShownKw.toInt() }
        assertTrue("power and regeneration: $seen", seen.any { it > 120 } && seen.any { it < -30 } && seen.size > 15)
        val at = IntArray(2).also { page.getLocationInWindow(it) }; val t = android.os.SystemClock.uptimeMillis(); val was = page.spot.now
        for (i in 0..9) android.view.MotionEvent.obtain(t, t + i * 20, when (i) { 0 -> android.view.MotionEvent.ACTION_DOWN; 9 -> android.view.MotionEvent.ACTION_UP; else -> android.view.MotionEvent.ACTION_MOVE }, at[0] + 250f, at[1] + 450f - i * 30, 0).let { w.page.dispatchTouchEvent(it); it.recycle() }
        w.pass(100); w.lay(); assertNotEquals("through the page around it", was, page.spot.now); assertFalse("a swipe is nothing to undo", w.key(w.s(R.string.sg_undo)).isEnabled)
        // The gauges' dials stay in sight, on the left and on the right
        val box = SimpleHomeBench.at(w.box)
        for (p in w.gauges()) assertTrue("${SimpleHomeBench.at(p)} $box", SimpleHomeBench.at(p).let { (if (it.centerX() < box.centerX()) box.left - it.left else it.right - box.right) } > p.width * 0.85f)
        assertTrue("not the whole screen", box.width() < 1920 * 0.4f)
        w.a.onBackPressedDispatcher.onBackPressed(); w.pass(50)
        assertNull("Back closes it, not the page", w.popup); assertFalse(w.a.isFinishing); assertTrue(w.gauges().none { it.demo })
    }

    /** Opened from the settings, they come back once it is closed; the page left, it is gone. */
    @Test fun openedFromElsewhere() {
        val app = RuntimeEnvironment.getApplication(); prefs.raw.edit().clear().putBoolean("tutorial_shortcuts_seen", true).putInt("home_style", 1).commit(); set.turn(true)
        for (back in listOf(true, false)) {
            GaugePopup.open(app, back)
            val asked = shadowOf(app).nextStartedActivity; assertEquals(VehicleActivity::class.java.name, asked.component!!.className)
            val c = Robolectric.buildActivity(VehicleActivity::class.java, asked).setup().visible()
            try { assertNotNull(GaugePopup.on(c.get())); GaugePopup.on(c.get())!!.close(); assertEquals(back, c.get().isFinishing); assertNull(GaugePopup.on(c.get())) } finally { c.pause().stop().destroy() }
            val left = Robolectric.buildActivity(VehicleActivity::class.java, GaugePopup.run { open(app, false); shadowOf(app).nextStartedActivity }).setup().visible()
            left.pause().stop(); assertNull("the page left", GaugePopup.on(left.get())); left.destroy()
        }
    }

    /** With the other layout of the Vehicle page there are no sides: the cluster only, and it is said. */
    @Test fun theOtherLayout() = window(classic = true, before = { it.gauges = listOf(Gauge.ARC); it.places = GaugePlace.entries.toSet() }) { w ->
        assertFalse(w.has(R.string.sg_left)); assertTrue(w.has(R.string.cluster_tile) && w.has(R.string.sg_where_desc))
        w.press(R.string.sg_t_twin); assertEquals("seen where it can be, the sides left as they were", listOf(Gauge.ARC, Gauge.ARC, Gauge.TWIN), GaugePlace.entries.map { set.spot(it).now }); assertEquals(0, w.rebuilt)
    }

    private fun fits() {
        val bad = linkedSetOf<String>()
        for (light in listOf(false, true)) window(light, classic = light, before = { it.gauges = Gauge.entries; it.places = GaugePlace.entries.toSet() }) { w ->
            for (at in listOf("gauges", "home", "accent", "live", "tyres", "chrono")) {
                when (at) {
                    "home" -> w.press(R.string.st_tab_home); "accent" -> { w.press(w.s(R.string.sg_accent, 3)); w.pass(20) }
                    "live" -> { w.press(R.string.tu_done); w.hold(R.string.sg_t_live) }
                    "tyres", "chrono" -> { w.press(R.string.tu_done); w.hold(if (at == "tyres") R.string.flow_opt_tyres else R.string.sg_t_chrono) }
                }
                val room = SimpleHomeBench.at(w.box)
                assertTrue("$room", room.top >= 0 && room.bottom <= 720 && room.width() == 700)
                for (t in w.texts().filter { it.text.isNotEmpty() }) {
                    if (t.textSize < 19.9f) bad += "$at ${t.text}: ${t.textSize}"
                    val l = t.layout ?: continue
                    if (l.lineCount > t.maxLines || (0 until l.lineCount).any { l.getEllipsisCount(it) > 0 }) bad += "$at ${t.text}: cut, ${l.lineCount} lines"
                    if (l.height > t.height - t.compoundPaddingTop - t.compoundPaddingBottom + 1) bad += "$at ${t.text}: ${l.height} high in ${t.height}"
                    if ((0 until l.lineCount).any { l.getLineWidth(it) > t.width - t.compoundPaddingLeft - t.compoundPaddingRight + 1 }) bad += "$at ${t.text}: too wide for ${t.width}"
                    for (i in 0 until l.lineCount - 1) { val e = l.getLineEnd(i); if (e in 1 until t.text.length && t.text[e - 1].isLetter() && t.text[e].isLetter()) bad += "$at ${t.text}: broken word" }
                    if (!room.contains(SimpleHomeBench.at(t))) bad += "$at ${t.text}: out of the popup ${SimpleHomeBench.at(t)}"
                }
                for (v in w.views().filter { it.hasOnClickListeners() && it.isEnabled }) if (v.height < 48 || v.width < 48) bad += "$at ${v.contentDescription}: ${v.width} x ${v.height} to touch"
            }
        }
        assertTrue("${bad.size}:\n" + bad.joinToString("\n"), bad.isEmpty())
    }
    @Test fun en() = fits()
    @Config(qualifiers = "fr-w1920dp-h720dp-land-mdpi") @Test fun fr() = fits()
    @Config(qualifiers = "de-w1920dp-h720dp-land-mdpi") @Test fun de() = fits()
    @Config(qualifiers = "es-w1920dp-h720dp-land-mdpi") @Test fun es() = fits()
    @Config(qualifiers = "it-w1920dp-h720dp-land-mdpi") @Test fun it() = fits()
    @Config(qualifiers = "nl-w1920dp-h720dp-land-mdpi") @Test fun nl() = fits()
    @Config(qualifiers = "tr-w1920dp-h720dp-land-mdpi") @Test fun tr() = fits()
    @Config(qualifiers = "cs-w1920dp-h720dp-land-mdpi") @Test fun cs() = fits()
    @Config(qualifiers = "el-w1920dp-h720dp-land-mdpi") @Test fun el() = fits()
}
