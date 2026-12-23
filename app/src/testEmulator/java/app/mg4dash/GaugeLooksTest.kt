package app.mg4dash

import androidx.core.graphics.ColorUtils
import app.mg4dash.system.Prefs
import app.mg4dash.system.Profiles
import app.mg4dash.ui.DriftGaugeThemes
import app.mg4dash.ui.DriftGaugeThemes.NeedleStyle
import app.mg4dash.ui.DriftGaugeThemes.Numerals
import app.mg4dash.ui.DriftGaugeThemes.ResolvedTheme
import app.mg4dash.ui.Gauge
import app.mg4dash.ui.GaugeKind
import app.mg4dash.ui.GaugeLook
import app.mg4dash.ui.GaugePart
import app.mg4dash.ui.GaugePlace
import app.mg4dash.ui.ColourTheme
import app.mg4dash.ui.GaugeSet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The gauges and their look: one choice for every place, kept, always readable, the drive mode changing one colour only. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class GaugeLooksTest {
    private val prefs get() = Prefs(RuntimeEnvironment.getApplication())
    private val set get() = GaugeSet(prefs)
    private fun spot(p: GaugePlace) = set.spot(p)
    private val modes = listOf(DriftGaugeThemes.MODE_ECO, DriftGaugeThemes.MODE_NORMAL, DriftGaugeThemes.MODE_SPORT, DriftGaugeThemes.MODE_SNOW, DriftGaugeThemes.MODE_CUSTOM)

    @Before fun fresh() { prefs.raw.edit().clear().commit() }

    @Test fun nothingUntilChosen() {
        for (p in GaugePlace.entries) { assertEquals(emptyList<Gauge>(), spot(p).gauges); assertNull(spot(p).now); assertNull(spot(p).step(1)) }
    }

    /** The Tyres tab and the cluster share the gauges and the look; each is on or off and on its own gauge. */
    @Test fun oneChoiceForEveryPlace() {
        val all = GaugePlace.entries.toSet()
        set.gauges = listOf(Gauge.TYRES, Gauge.ROUND, Gauge.BARS); set.look = GaugeLook().with(ColourTheme.VIOLET)
        assertEquals("chosen, still off", emptySet<GaugePlace>(), set.places); assertNull(spot(GaugePlace.TYRES).now)
        set.turn(true); assertEquals("everywhere the first time", all, set.places)
        for (p in all) {
            assertEquals("in their own order", listOf(Gauge.BARS, Gauge.ROUND, Gauge.TYRES), spot(p).gauges); assertEquals(Gauge.BARS, spot(p).now)
            assertEquals(set.look.theme(Gauge.BARS, 3).cruise, spot(p).theme(3).cruise)
        }
        assertEquals("round and round", listOf(Gauge.ROUND, Gauge.TYRES, Gauge.BARS, Gauge.ROUND), List(4) { spot(GaugePlace.TYRES).step(1) })
        assertEquals("the other stays", listOf(Gauge.ROUND, Gauge.BARS), GaugePlace.entries.map { spot(it).now })
        assertEquals(Gauge.TYRES, spot(GaugePlace.CLUSTER).step(-1))
        set.gauges -= Gauge.ROUND; assertEquals("no longer ticked: the first of the others", Gauge.BARS, spot(GaugePlace.TYRES).now); assertEquals(Gauge.TYRES, spot(GaugePlace.CLUSTER).now)
        set.gauges = emptyList(); assertEquals("never none", listOf(Gauge.BARS, Gauge.TYRES), set.gauges)
        // Off and on again: where they were
        set.places = setOf(GaugePlace.TYRES); set.turn(false); assertEquals(emptySet<GaugePlace>(), set.places); set.turn(true); assertEquals(setOf(GaugePlace.TYRES), set.places)
        set.places = setOf(GaugePlace.CLUSTER); set.turn(false); assertFalse(prefs.clusterNavTakeover); set.turn(true); assertEquals(setOf(GaugePlace.CLUSTER), set.places)
        // Turned on or chosen, a gauge is seen, whatever the tab was left on
        for (seen in listOf<() -> Unit>({ set.places = all }, { spot(GaugePlace.TYRES).now = Gauge.TYRES })) { spot(GaugePlace.TYRES).onTyres = true; seen(); assertFalse(spot(GaugePlace.TYRES).onTyres) }
        set.turn(false); prefs.raw.edit().putString("gauge_places", "DRIVER,OTHER").commit(); set.turn(true); assertEquals("places there are no more", all, set.places)
        // All of it comes back at once
        val was = set.all; set.turn(false); set.gauges = listOf(Gauge.HALF); set.look = GaugeLook(); prefs.themeAccent = 2; spot(GaugePlace.CLUSTER).now = Gauge.HALF
        set.all = was; assertEquals(was, set.all)
    }

    /** The gauges of the versions before stay where they were, the big dial being the first one now. */
    @Test fun whatWasThereBefore() {
        fun shown() = GaugePlace.entries.map { spot(it).now }
        prefs.raw.edit().putBoolean("simple_gauge", true).commit()
        assertEquals(listOf(Gauge.CONSUMPTION, null), shown()); assertEquals(listOf(Gauge.CONSUMPTION), set.gauges)
        prefs.raw.edit().putInt("simple_gauge_sides", 1).putInt("simple_gauge_driver", 3).commit(); assertEquals("on the driver's side only: it moves over", listOf(Gauge.BATTERY, null), shown())
        prefs.raw.edit().putInt("simple_gauge_sides", 2).commit(); assertEquals(listOf(Gauge.CONSUMPTION, null), shown())
        prefs.raw.edit().putBoolean("cluster_nav_takeover", true).putString("cluster_nav_gauge", "tyres").commit(); assertEquals(listOf(Gauge.CONSUMPTION, Gauge.TYRES), shown())
        prefs.raw.edit().putString("cluster_nav_gauge", "drift_lite").commit(); assertEquals(listOf(Gauge.CONSUMPTION, Gauge.ARC), shown())
        // Taken away for good
        set.turn(false); assertEquals(listOf(null, null), shown())
    }

    private fun lit(t: ResolvedTheme) = t.copy(accent = 0, cruise = 0, boost = 0, needleGlow = 0, wellAmbient = 0, dial = t.dial.copy(cruise = 0))

    /** The drive mode gives the lit power its colour and changes nothing else, the waves' left as it is; each of the five can be told apart in every theme. */
    @Test fun theDriveModeChangesOneColour() {
        for (g in Gauge.entries - Gauge.WAVES) for (c in ColourTheme.entries) {
            val look = GaugeLook().with(c); val normal = look.theme(g, DriftGaugeThemes.MODE_NORMAL)
            assertEquals("not known yet: Normal", normal, look.theme(g, null))
            for (m in modes) assertEquals("$g $c $m", lit(normal), lit(look.theme(g, m)))
            fun shown(l: GaugeLook, m: Int) = l.theme(g, m).let { t -> if (t.layout.classic) t.dial.cruise else t.cruise }
            for (i in modes.indices) for (j in 0 until i) assertTrue("$g $c: ${modes[i]} and ${modes[j]} told apart", listOf(16, 8, 0).sumOf { b -> kotlin.math.abs((shown(look, modes[i]) shr b and 255) - (shown(look, modes[j]) shr b and 255)) } > 70)
            for (m in modes) { val own = look.with(GaugePart.ofMode(m), 0xFFB8FF00.toInt()); for (o in modes) assertEquals("$g $c $m $o", if (o == m) 0xFFB8FF00.toInt() else shown(look, o), shown(own, o).let { if (o == m && g.layout.classic) 0xFFB8FF00.toInt() else it }) }
        }
    }

    @Test fun everyPartIsSeenAndKept() {
        for (g in listOf(Gauge.ARC, Gauge.DRIFT, Gauge.ROUND, Gauge.RIBBON)) for (part in GaugePart.entries) {
            if (!g.layout.classic && part in listOf(GaugePart.NUMERALS, GaugePart.MARKS, GaugePart.BEZEL, GaugePart.FACE)) continue
            val mode = if (part in GaugePart.MODES) modes.first { GaugePart.ofMode(it) == part } else 3
            val before = GaugeLook().theme(g, mode)
            val value = when (part) {
                GaugePart.THEME -> ColourTheme.AMBER.id
                GaugePart.NEEDLE -> NeedleStyle.entries.first { it != before.needleStyle }.id
                GaugePart.NUMERALS -> Numerals.entries.first { it != before.dial.numerals }.id
                GaugePart.MARKS -> DriftGaugeThemes.Marks.entries.first { it != before.dial.marks }.id
                GaugePart.BEZEL -> DriftGaugeThemes.Bezel.entries.first { it != before.dial.bezel }.id
                else -> 0xFF9B5CFF.toInt()
            }
            val look = GaugeLook().with(part, value)
            assertNotEquals("$g $part changes nothing", before, look.theme(g, mode))
            set.look = look; assertEquals("$part: kept when it can be chosen", if (part == GaugePart.THEME) look else GaugeLook(), set.look)
            assertEquals("as drawn again", before, look.with(part, null).theme(g, mode))
        }
        // Another theme for all leaves a gauge its own
        val own = GaugeLook().with(Gauge.HAND, ColourTheme.VIOLET).with(ColourTheme.AMBER)
        assertEquals(ColourTheme.AMBER, own.theme); assertEquals(ColourTheme.VIOLET, own.themeOf(Gauge.HAND)); assertEquals(ColourTheme.AMBER, own.themeOf(Gauge.ROUND))
    }

    /** The theme of one gauge: on it alone, over the theme of all, and back to it. */
    @Test fun oneGaugeAlone() {
        for (g in Gauge.entries) for (c in ColourTheme.entries) {
            val all = GaugeLook().with(c)
            for (t in ColourTheme.entries) {
                val its = all.with(g, t); assertEquals(its, GaugeLook.decode(its.encode())); assertEquals(all, its.with(g, null)); assertEquals(t, its.themeOf(g))
                for (o in Gauge.entries) assertEquals("$g $c $t: $o", (if (o == g) GaugeLook().with(t) else all).theme(o, 4), its.theme(o, 4))
            }
        }
    }

    private fun readable(t: ResolvedTheme, at: String) {
        fun read(c: Int, on: Int) = ColorUtils.calculateContrast(c or (0xFF shl 24), on or (0xFF shl 24))
        for (c in listOf(t.textHero, t.textSub, t.chipText)) assertTrue(at, read(c, t.wellTop) >= 4.5)
        for (c in listOf(t.accent, t.cruise, t.boost, t.redline, t.regen, t.hv, t.needleCore)) assertTrue(at, read(c, t.wellTop) >= 3.0)
        for (dial in listOf(t.dial, t.dial.over(0xFF0C0C0C.toInt()))) {
            for (c in listOf(dial.ink, dial.sub, dial.tick)) assertTrue("$at: written", read(c, dial.face) >= 4.5)
            for (c in listOf(dial.redline, dial.cruise, dial.regen, dial.hv, dial.needle)) assertTrue("$at: ${Integer.toHexString(c)} on ${Integer.toHexString(dial.face)}", read(c, dial.face) >= 3.0)
        }
    }

    /** Whatever Random gives, and whatever is picked by hand: black on black is lightened, white on white darkened. */
    @Test fun alwaysReadable() {
        for (g in Gauge.entries) for (c in ColourTheme.entries) for (m in modes) readable(GaugeLook().with(c).theme(g, m), "$g $c $m")
        val picks = listOf(0xFFF2F7FF, 0xFFF3EAD3, 0xFFFFE600, 0xFFFF2A44, 0xFF9B5CFF, 0xFF8EEAFF, 0xFF00E676, 0xFFB8FF00, 0xFF000000, 0xFF0000FF, 0xFFFFFFFF, 0xFF7F7F7F).map { it.toInt() }
        for (g in listOf(Gauge.ARC, Gauge.DRIFT, Gauge.ROUND)) for (back in picks) for (ink in picks) for (m in modes) {
            val inks = GaugePart.COLOURS.associateWith { ink }
            readable(GaugeLook(inks + (GaugePart.BACKGROUND to back)).theme(g, m), "$g back ${Integer.toHexString(back)} ink ${Integer.toHexString(ink)}")
            readable(GaugeLook(inks + (GaugePart.FACE to back)).theme(g, m), "$g face ${Integer.toHexString(back)} ink ${Integer.toHexString(ink)}")
        }
    }

    @Test fun savedTextAndProfiles() {
        val look = GaugeLook().with(ColourTheme.AMBER).with(Gauge.ROUND, ColourTheme.VIOLET).with(Gauge.TRIP, ColourTheme.ORIGINAL)
        assertEquals(look, GaugeLook.decode(look.encode()))
        assertEquals("what another version adds is left aside", GaugeLook().with(Gauge.HALF, ColourTheme.EMERALD), GaugeLook.decode("red=4;new=3;needle=5;m3=8;fx=1;ndl=x;half.regen=2;half.needle=1;half.set=3;arc.set=99;later.red=1;.red=2;;"))
        assertEquals(GaugeLook(), GaugeLook.decode(null)); assertEquals("and a set not known", ColourTheme.ORIGINAL, GaugeLook.decode("set=99").theme)
        prefs.raw.edit().putString("gauge_set", "arc,later,tyres").commit(); assertEquals(listOf(Gauge.ARC, Gauge.TYRES), set.gauges)
        set.all = GaugeSet.Saved(GaugePlace.entries.toSet(), listOf(Gauge.ARC, Gauge.HALF), listOf(Gauge.HALF, Gauge.ARC), look, home = 4, night = app.mg4dash.cluster.NightDim.HIGH); assertEquals(app.mg4dash.cluster.NightDim.HIGH, prefs.clusterNightDim); set.turn(false); set.turn(true)
        val keys = prefs.raw.all.keys
        for (key in keys) { assertTrue(key, Profiles.classified(key)); assertEquals("$key: the gauges are the driver's, what the cluster shows the car's", !key.startsWith("cluster_"), Profiles.isPersonal(key)) }
        assertEquals(keys.toString(), setOf("gauge_set", "gauge_look", "gauge_places", "gauge_other_on", "gauge_other_now", "gauge_on_tyres", "cluster_now", "cluster_nav_takeover", "cluster_night_dim", "theme_accent"), keys)
        for (ids in listOf(Gauge.entries.map { it.id }, ColourTheme.entries.map { it.id }, GaugeKind.entries.map { it.id }, GaugePart.entries.map { it.key })) assertEquals("ids saved", ids.size, ids.toSet().size)
        assertFalse("each dial has a name of its own", Gauge.entries.groupBy { it.nameRes }.any { it.value.size > 1 })
    }
}
