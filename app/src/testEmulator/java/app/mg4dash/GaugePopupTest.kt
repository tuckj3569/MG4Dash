package app.mg4dash

import android.os.Looper
import android.view.View
import android.widget.TextView
import app.mg4dash.pages.VehicleActivity
import app.mg4dash.settings.SettingsActivity
import app.mg4dash.system.Prefs
import app.mg4dash.ui.ColourTheme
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

/** The gauges' window over the settings: every choice in one place, seen at once on the gauge beside it; everything fits in every language. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [28], qualifiers = "en-w1920dp-h720dp-land-mdpi")
class GaugePopupTest {
    private val prefs get() = Prefs(RuntimeEnvironment.getApplication())
    private val set get() = GaugeSet(prefs)
    private val page = setOf(GaugePlace.TYRES)

    @After fun off() {
        Themes.recreateForTest = null
        app.mg4dash.cluster.ClusterOverlayController.setNavTakeover(RuntimeEnvironment.getApplication(), false); shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS)
    }

    /** The window open on its screen, built again when the screen is. */
    class Open(private val c: org.robolectric.android.controller.ActivityController<out android.app.Activity>) {
        var rebuilt = 0
        val a: android.app.Activity get() = c.get()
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
        /** The place of that name, above the gauge of the same one. */
        fun pill(res: Int): View = texts().first { it.text.toString() == s(res) }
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
        /** The window over the settings, or with [held] that gauge's small one over the Vehicle page; [before] sets what was chosen. */
        fun window(light: Boolean = false, classic: Boolean = false, held: Gauge? = null, before: (GaugeSet) -> Unit = { it.gauges = listOf(Gauge.DRIFT, Gauge.WAVES, Gauge.BATTERY); it.places = GaugePlace.entries.toSet() }, test: (Open) -> Unit) {
            val prefs = Prefs(RuntimeEnvironment.getApplication())
            prefs.raw.edit().clear().putBoolean("tutorial_shortcuts_seen", true).putInt("home_style", 1).putInt("bar_side", 1).putInt("vehicle_layout", if (classic) 2 else 1)
                .putInt("theme_style", if (light) 1 else 2).putInt("theme_mode", if (light) 2 else 1).commit()
            before(GaugeSet(prefs))
            val on = if (held == null) SettingsActivity::class.java else VehicleActivity::class.java
            val c = Robolectric.buildActivity(on, android.content.Intent(RuntimeEnvironment.getApplication(), on)).setup().visible()
            try {
                val w = Open(c)
                // Built again as Android does it, said to the page
                Themes.recreateForTest = { w.rebuilt++; it.window.decorView.post { org.robolectric.util.ReflectionHelpers.setField(android.app.Activity::class.java, it, "mChangingConfigurations", true); c.recreate() } }
                w.lay(); if (held == null) GaugePopup.open(w.a) else GaugePopup.colours(w.a, held); w.lay()
                test(w)
                w.popup?.close()
            } finally { Themes.recreateForTest = null; c.pause().stop().destroy() }
        }
    }

    /** One set of gauges for all, each place on the one it was left on. */
    @Test fun oneChoiceForAll() = window { w ->
        assertEquals("one beside the choices", 1, w.gauges().size)
        w.press(R.string.sg_t_orb); assertEquals(listOf(Gauge.WAVES, Gauge.ORB, Gauge.DRIFT, Gauge.BATTERY), set.gauges)
        assertEquals("the one just ticked, on the page", listOf(Gauge.ORB, Gauge.WAVES), GaugePlace.entries.map { set.spot(it).now })
        w.press(R.string.sg_t_orb); assertEquals("ticked off", listOf(Gauge.WAVES, Gauge.DRIFT, Gauge.BATTERY), set.gauges); assertEquals(Gauge.WAVES, set.spot(GaugePlace.TYRES).now)
        for (g in listOf(R.string.sg_t_drift, R.string.sg_t_waves, R.string.vh_battery)) w.press(g)
        assertEquals("the last one stays", listOf(Gauge.BATTERY), set.gauges)
        assertEquals("no page built again for a gauge", 0, w.rebuilt)
        for (p in w.gauges()) assertEquals(Gauge.BATTERY.kind, p.kind)
    }

    /** Tyres and Cluster, on or off, each with how to see it; in the settings all along. */
    @Test fun whereTheyAre() = window(before = {}) { w ->
        assertEquals("off until chosen", emptySet<GaugePlace>(), set.places); assertEquals("something to see all the same", 1, w.gauges().size)
        assertTrue("said how, before anything is on", w.has(R.string.sg_where_tyres) && w.has(R.string.sg_where_cluster))
        w.press(R.string.cluster_tile); assertTrue(prefs.clusterNavTakeover); assertEquals(setOf(GaugePlace.CLUSTER), set.places)
        w.press(R.string.sg_undo); assertEquals(emptySet<GaugePlace>(), set.places)
        w.pill(R.string.flow_opt_tyres).performClick(); w.lay(); assertEquals(page, set.places); assertTrue(w.gauges().single().demo)
        w.press(R.string.cluster_tile); assertEquals(GaugePlace.entries.toSet(), set.places)
        w.press(R.string.sg_undo); assertFalse(prefs.clusterNavTakeover); assertEquals(page, set.places)
        w.press(R.string.sg_undo); assertEquals(emptySet<GaugePlace>(), set.places)
        w.press(R.string.chg_history); assertEquals("a gauge chosen while off: on again, where they were", page, set.places); assertTrue(Gauge.HISTORY in set.gauges)
        assertEquals("nothing built again", 0, w.rebuilt); assertNull("no other screen", shadowOf(w.a).nextStartedActivity); assertEquals(1, w.gauges().size)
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

    /** All the gauges have a theme and nothing more; the app's own colour is apart. */
    @Test fun themesOnlyForAll() = window { w ->
        assertEquals("the lit power follows the drive mode by itself", 5, listOf(2, 3, 4, 6, 7).map { set.look.theme(Gauge.DRIFT, it).cruise }.toSet().size)
        w.press(R.string.st_tab_home); assertTrue("said what it is", w.has(R.string.st_theme_accent)); val gauges = set.look; w.press("5"); w.lay()
        assertEquals(4, prefs.themeAccent); assertEquals("the gauges keep theirs", gauges, set.look); assertTrue("the colours are still there to choose", w.has(R.string.st_theme_accent)); w.press(R.string.st_tab_home); assertTrue(w.has(R.string.sg_t_orb))
        w.press(R.string.sg_c_emerald); assertEquals(ColourTheme.EMERALD, set.look.theme); assertEquals(4, prefs.themeAccent)
        for (gone in listOf(R.string.dm_eco, R.string.dm_sport, R.string.sh_more)) assertFalse(w.has(gone))
    }

    /** Opening a gauge's options leaves the cluster on its own, with gauges on the page or not. */
    @Test fun heldLeavesTheCluster() {
        for (places in listOf(setOf(GaugePlace.CLUSTER), GaugePlace.entries.toSet())) window(before = { it.gauges = listOf(Gauge.ARC, Gauge.DRIFT); it.places = places; for (p in places) it.spot(p).now = Gauge.DRIFT }) { w ->
            w.hold(R.string.sg_t_arc); w.press(R.string.sg_peak_pin); w.press(R.string.sg_c_violet)
            assertEquals("$places", Gauge.DRIFT, set.spot(GaugePlace.CLUSTER).now); assertEquals("the one held is seen", Gauge.ARC.kind, w.gauges().first().kind)
            w.press(R.string.tu_done); assertEquals("$places", Gauge.DRIFT, set.spot(GaugePlace.CLUSTER).now)
        }
    }

    /** A gauge held has a theme of its own: the others keep theirs, and it keeps its own whatever is chosen for all. */
    @Test fun aGaugeHeld() = window { w ->
        val before = set.look; fun mode() = app.mg4dash.car.CarBridge.state.value.driveMode
        w.hold(R.string.sg_t_waves)
        assertTrue(w.has(R.string.sg_t_waves) && w.has(R.string.tu_done)); assertFalse("nothing for all the gauges meanwhile", w.has(R.string.sr_random) || w.has(R.string.st_tab_home) || w.has(R.string.sg_t_orb) || w.has(R.string.cluster_tile))
        assertEquals("neither ticked nor unticked", listOf(Gauge.WAVES, Gauge.DRIFT, Gauge.BATTERY), set.gauges); assertEquals("seen on the page too", Gauge.WAVES, w.gauges().first().spot.now)
        assertTrue(w.key(w.s(R.string.sg_same)).isSelected)
        for (t in ColourTheme.entries.drop(1)) {
            w.press(t.nameRes); assertEquals(t, set.look.themeOf(Gauge.WAVES)); assertEquals(ColourTheme.ORIGINAL, set.look.theme); assertTrue(w.key(w.s(t.nameRes)).isSelected); assertFalse(w.key(w.s(R.string.sg_same)).isSelected)
            assertEquals("seen at once", set.look.theme(Gauge.WAVES, mode()), w.gauges().first().activeTheme())
            assertEquals("the same on the page and on the cluster", 1, GaugePlace.entries.map { set.spot(it).theme(3, Gauge.WAVES) }.toSet().size)
        }
        for (g in Gauge.entries - Gauge.WAVES) assertEquals("$g", before.theme(g, 3), set.look.theme(g, 3))
        w.press(R.string.tu_done); assertTrue("back to the gauges", w.has(R.string.sg_t_orb) && w.has(R.string.sg_hold))
        w.press(R.string.sg_c_emerald); assertEquals("its own stays", ColourTheme.VIOLET, set.look.themeOf(Gauge.WAVES)); assertEquals(ColourTheme.EMERALD, set.look.themeOf(Gauge.DRIFT))
        // The same as all the others again, undone, and Back to the gauges
        // The small graph under one of them: beside its colours, seen at once, and undone like them
        w.hold(R.string.sg_t_waves); w.press(R.string.sg_strip_hv); assertEquals(app.mg4dash.ui.Strip.BATTERY, set.look.stripOf(Gauge.WAVES)); assertEquals(app.mg4dash.ui.Strip.BATTERY, w.gauges().single().activeTheme().strip)
        assertEquals("its colours stay", ColourTheme.VIOLET, set.look.themeOf(Gauge.WAVES)); w.press(R.string.sg_undo); assertEquals(app.mg4dash.ui.Strip.OFF, set.look.stripOf(Gauge.WAVES))
        w.press(R.string.sg_peak_pin); assertTrue(set.look.peakOf(Gauge.WAVES) && w.gauges().single().activeTheme().peak && w.key(w.s(R.string.sg_peak_pin)).isSelected); assertFalse(set.look.peakOf(Gauge.ARC)); w.press(R.string.sg_peak_pin); assertFalse(set.look.peakOf(Gauge.WAVES)); w.press(R.string.tu_done)
        w.hold(R.string.sg_t_waves); w.press(R.string.sg_same); assertEquals(ColourTheme.EMERALD, set.look.themeOf(Gauge.WAVES)); assertTrue(set.look.own.isEmpty()); w.press(R.string.sg_undo); assertEquals(ColourTheme.VIOLET, set.look.themeOf(Gauge.WAVES))
        (w.a as androidx.activity.ComponentActivity).onBackPressedDispatcher.onBackPressed(); w.lay(); assertNotNull(w.popup); assertTrue(w.has(R.string.sg_t_orb))
        // One that is not ticked: seen while its theme is chosen
        w.hold(R.string.sg_t_arc); w.press(R.string.sg_c_amber); assertEquals("seen all the same", set.look.theme(Gauge.ARC, mode()), w.gauges().single().activeTheme()); assertFalse(Gauge.ARC in set.gauges)
    }

    /** Held on the page itself: its themes at once, and nothing else once done. A touch or a swipe is not that. */
    @Test fun heldOnThePage() = window(held = Gauge.ARC) { w ->
        w.popup!!.close(); w.lay(); val there = w.gauges().single(); there.spot.now = Gauge.WAVES; there.refreshOptions()
        val at = SimpleHomeBench.at(there)
        w.touch(at.exactCenterX(), at.exactCenterY(), 80); assertNull("a touch does nothing", w.popup)
        w.touch(at.exactCenterX(), at.exactCenterY(), 900); assertNotNull(w.popup); assertTrue(w.has(R.string.sg_t_waves) && w.has(R.string.sg_same)); assertTrue(w.gauges().all { it.demo })
        w.press(R.string.sg_c_emerald); assertEquals(ColourTheme.EMERALD, set.look.themeOf(Gauge.WAVES)); assertEquals("seen on the page", set.look.theme(Gauge.WAVES, app.mg4dash.car.CarBridge.state.value.driveMode), there.activeTheme())
        w.press(R.string.tu_done); assertNull("back to the page", w.popup); assertFalse(w.a.isFinishing); assertTrue(w.gauges().none { it.demo })
    }

    /** The names on the pills are read, all along the shade under them. */
    @Test fun whatIsOnAPillIsRead() {
        val shades = ColourTheme.entries.map { t -> val look = app.mg4dash.ui.GaugeLook().with(t); listOf(look.colourOf(GaugePart.NORMAL, Gauge.ARC), look.colourOf(GaugePart.NEEDLE_COLOUR, Gauge.ARC)) } +
            Themes.accentDots(RuntimeEnvironment.getApplication()).toList().map { listOf(it) } + listOf(listOf(0xFF000000.toInt(), 0xFFFFFFFF.toInt()), listOf(0xFFFF0000.toInt(), 0xFF00FFFF.toInt()))
        for (colours in shades) {
            val (shade, ink) = GaugePopup.inked(colours)
            for ((a, b) in shade.toList().zipWithNext()) for (k in 0..4) assertTrue("$colours", androidx.core.graphics.ColorUtils.calculateContrast(ink, androidx.core.graphics.ColorUtils.blendARGB(a, b, k / 4f)) >= 4.2)
        }
        val blue = 0xFF339DFF.toInt(); assertEquals("as chosen when it can be read", blue, GaugePopup.inked(listOf(blue)).first[0])
    }

    /** Random: two gauges and a theme; Undo goes back one touch at a time, the page built again or not in between. */
    @Test fun randomAndUndo() = window(before = { it.gauges = listOf(Gauge.DRIFT, Gauge.BATTERY); it.places = page }) { w ->
        assertFalse(w.key(w.s(R.string.sg_undo)).isEnabled)
        val states = mutableListOf(set.all)
        repeat(8) {
            w.press(R.string.sr_random); w.lay()
            assertEquals(2, set.gauges.size); assertTrue("others than before", set.gauges.none { it in states.last().gauges })
            assertTrue(w.gauges().single().spot.now in set.gauges)
            assertNotEquals(states.last().look.theme, set.look.theme); assertEquals("not the app's own colour", states.first().home, prefs.themeAccent)
            states += set.all
        }
        w.press(R.string.sg_t_orb); if (set.all != states.last()) states += set.all
        for (state in states.dropLast(1).reversed()) { w.press(R.string.sg_undo); w.lay(); assertEquals(state, set.all) }
        assertFalse("nothing left to undo", w.key(w.s(R.string.sg_undo)).isEnabled)
    }

    /** All of them ticked: Random still finds two. */
    @Test fun randomFromAll() = window(before = { it.gauges = Gauge.entries; it.places = page }) { w ->
        w.press(R.string.sr_random); assertEquals(2, set.gauges.size); assertTrue(set.spot(GaugePlace.TYRES).now in set.gauges)
    }

    /** The gauge beside the choices: as large as on the page, moving by itself, and a swipe goes to the next one as in the car. */
    @Test fun thePreview() = window { w ->
        val page = w.gauges().single(); val seen = mutableSetOf<Int>()
        assertEquals("its real width", app.mg4dash.ui.simplePaneSize(w.a).first, page.width); assertTrue("${page.height}", page.height > 560)
        val canvas = android.graphics.Canvas(android.graphics.Bitmap.createBitmap(page.width, page.height, android.graphics.Bitmap.Config.ARGB_8888))
        repeat(75) { w.pass(200); page.draw(canvas); seen += page.gauge.currentShownKw.toInt() }
        assertTrue("power and regeneration: $seen", seen.any { it > 120 } && seen.any { it < -30 } && seen.size > 15)
        val at = IntArray(2).also { page.getLocationInWindow(it) }; val t = android.os.SystemClock.uptimeMillis(); val was = page.spot.now
        for (i in 0..9) android.view.MotionEvent.obtain(t, t + i * 20, when (i) { 0 -> android.view.MotionEvent.ACTION_DOWN; 9 -> android.view.MotionEvent.ACTION_UP; else -> android.view.MotionEvent.ACTION_MOVE }, at[0] + 250f, at[1] + 450f - i * 30, 0).let { w.page.dispatchTouchEvent(it); it.recycle() }
        w.pass(100); w.lay(); assertNotEquals(was, page.spot.now); assertFalse("a swipe is nothing to undo", w.key(w.s(R.string.sg_undo)).isEnabled)
        w.touch(960f, 360f, 50); assertNotNull("a touch between two choices", w.popup)
        (w.a as androidx.activity.ComponentActivity).onBackPressedDispatcher.onBackPressed(); w.pass(50)
        assertNull("Back closes it, not the settings", w.popup); assertFalse(w.a.isFinishing); assertFalse("no longer reads anything", page.pollingActive)
        GaugePopup.open(w.a); w.lay(); w.touch(20f, 360f, 50); assertNull("a touch beside it closes it", w.popup); assertFalse(w.a.isFinishing)
    }

    /** From wherever, it opens over the settings, never the Vehicle page; what is held on the page goes with the page. */
    @Test fun openedFromElsewhere() {
        val app = RuntimeEnvironment.getApplication(); prefs.raw.edit().clear().putBoolean("tutorial_shortcuts_seen", true).putInt("home_style", 1).commit(); set.turn(true)
        GaugePopup.open(app)
        val asked = shadowOf(app).nextStartedActivity; assertEquals(SettingsActivity::class.java.name, asked.component!!.className)
        val c = Robolectric.buildActivity(SettingsActivity::class.java, asked).setup().visible()
        try { shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS); assertNotNull(GaugePopup.on(c.get())); assertNull("no other screen", shadowOf(c.get()).nextStartedActivity); GaugePopup.on(c.get())!!.close(); assertFalse(c.get().isFinishing); assertNull(GaugePopup.on(c.get())) } finally { c.pause().stop().destroy() }
        val left = Robolectric.buildActivity(VehicleActivity::class.java).setup().visible(); GaugePopup.colours(left.get(), Gauge.ARC); assertNotNull(GaugePopup.on(left.get()))
        left.pause().stop(); assertNull("the page left", GaugePopup.on(left.get())); left.destroy()
    }

    /** With the other layout of the Vehicle page there are no sides: the cluster only, and it is said. */
    @Test fun theOtherLayout() = window(classic = true, before = { it.gauges = listOf(Gauge.ARC); it.places = GaugePlace.entries.toSet() }) { w ->
        assertTrue(w.has(R.string.cluster_tile) && w.has(R.string.sg_where_desc) && w.has(R.string.sg_where_cluster)); assertFalse(w.has(R.string.sg_where_tyres) || w.has(R.string.flow_opt_tyres))
        w.press(R.string.sg_t_orb); assertEquals("seen where it can be, the page left as it was", listOf(Gauge.ARC, Gauge.ORB), GaugePlace.entries.map { set.spot(it).now }); assertEquals(0, w.rebuilt)
    }

    private fun fits() {
        val bad = linkedSetOf<String>()
        for (g in listOf(Gauge.LIVE, Gauge.CONSUMPTION)) window(held = g) { w -> read(w, "held $g", 700, bad) }
        for (light in listOf(false, true)) window(light, classic = light, before = { it.gauges = Gauge.entries; it.places = GaugePlace.entries.toSet() }) { w ->
            for (at in listOf("gauges", "home", "live", "consumption")) {
                when (at) {
                    "home" -> w.press(R.string.st_tab_home);
                    "live" -> { w.press(R.string.tu_done); w.hold(R.string.sg_t_live) }
                    "consumption" -> { w.press(R.string.tu_done); w.hold(R.string.wc_consumption) }
                }
                read(w, at, 1840, bad)
            }
        }
        assertTrue("${bad.size}:\n" + bad.joinToString("\n"), bad.isEmpty())
    }
    private fun read(w: Open, at: String, wide: Int, bad: MutableSet<String>) {
        val room = SimpleHomeBench.at(w.box)
        assertTrue("$room", room.top >= 0 && room.bottom <= 720 && room.width() == wide)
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
