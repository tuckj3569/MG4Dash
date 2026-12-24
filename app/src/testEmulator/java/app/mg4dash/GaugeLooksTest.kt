package app.mg4dash

import androidx.core.graphics.ColorUtils
import app.mg4dash.system.Prefs
import app.mg4dash.system.Profiles
import app.mg4dash.ui.DriftGaugeThemes
import app.mg4dash.ui.DriftGaugeThemes.ResolvedTheme
import app.mg4dash.ui.Gauge
import app.mg4dash.ui.GaugeKind
import app.mg4dash.ui.GaugeLook
import app.mg4dash.ui.GaugePart
import app.mg4dash.ui.GaugePlace
import app.mg4dash.ui.ColourTheme
import app.mg4dash.ui.GaugeSet
import app.mg4dash.ui.Strip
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
        set.gauges = listOf(Gauge.WAVES, Gauge.BATTERY, Gauge.DRIFT); set.look = GaugeLook().with(ColourTheme.VIOLET)
        assertEquals("chosen, still off", emptySet<GaugePlace>(), set.places); assertNull(spot(GaugePlace.TYRES).now)
        set.turn(true); assertEquals("everywhere the first time", all, set.places)
        for (p in all) {
            assertEquals("in their own order", listOf(Gauge.WAVES, Gauge.DRIFT, Gauge.BATTERY), spot(p).gauges); assertEquals(Gauge.WAVES, spot(p).now)
            assertEquals(set.look.theme(Gauge.WAVES, 3).cruise, spot(p).theme(3).cruise)
        }
        assertEquals("round and round", listOf(Gauge.DRIFT, Gauge.BATTERY, Gauge.WAVES, Gauge.DRIFT), List(4) { spot(GaugePlace.TYRES).step(1) })
        assertEquals("the other stays", listOf(Gauge.DRIFT, Gauge.WAVES), GaugePlace.entries.map { spot(it).now })
        assertEquals(Gauge.BATTERY, spot(GaugePlace.CLUSTER).step(-1))
        set.gauges -= Gauge.DRIFT; assertEquals("no longer ticked: the first of the others", Gauge.WAVES, spot(GaugePlace.TYRES).now); assertEquals(Gauge.BATTERY, spot(GaugePlace.CLUSTER).now)
        set.gauges = emptyList(); assertEquals("never none", listOf(Gauge.WAVES, Gauge.BATTERY), set.gauges)
        // Off and on again: where they were
        set.places = setOf(GaugePlace.TYRES); set.turn(false); assertEquals(emptySet<GaugePlace>(), set.places); set.turn(true); assertEquals(setOf(GaugePlace.TYRES), set.places)
        set.places = setOf(GaugePlace.CLUSTER); set.turn(false); assertFalse(prefs.clusterNavTakeover); set.turn(true); assertEquals(setOf(GaugePlace.CLUSTER), set.places)
        // Turned on or chosen, a gauge is seen, whatever the tab was left on
        for (seen in listOf<() -> Unit>({ set.places = all }, { spot(GaugePlace.TYRES).now = Gauge.WAVES })) { spot(GaugePlace.TYRES).onTyres = true; seen(); assertFalse(spot(GaugePlace.TYRES).onTyres) }
        set.turn(false); prefs.raw.edit().putString("gauge_places", "DRIVER,OTHER").commit(); set.turn(true); assertEquals("places there are no more", all, set.places)
        // All of it comes back at once
        val was = set.all; set.turn(false); set.gauges = listOf(Gauge.ORB); set.look = GaugeLook(); prefs.themeAccent = 2; spot(GaugePlace.CLUSTER).now = Gauge.ORB
        set.all = was; assertEquals(was, set.all)
    }

    /** The gauges of the versions before stay where they were, the big dial being the first one now. */
    @Test fun whatWasThereBefore() {
        fun shown() = GaugePlace.entries.map { spot(it).now }
        prefs.raw.edit().putBoolean("simple_gauge", true).commit()
        assertEquals(listOf(Gauge.CONSUMPTION, null), shown()); assertEquals(listOf(Gauge.CONSUMPTION), set.gauges)
        prefs.raw.edit().putInt("simple_gauge_sides", 1).putInt("simple_gauge_driver", 3).commit(); assertEquals("on the driver's side only: it moves over", listOf(Gauge.BATTERY, null), shown())
        prefs.raw.edit().putInt("simple_gauge_sides", 2).commit(); assertEquals(listOf(Gauge.CONSUMPTION, null), shown())
        prefs.raw.edit().putBoolean("cluster_nav_takeover", true).putString("cluster_nav_gauge", "battery").commit(); assertEquals(listOf(Gauge.CONSUMPTION, Gauge.BATTERY), shown())
        prefs.raw.edit().putString("cluster_nav_gauge", "drift_lite").commit(); assertEquals(listOf(Gauge.CONSUMPTION, Gauge.ARC), shown())
        // Taken away for good
        set.turn(false); assertEquals(listOf(null, null), shown())
    }

    /** A gauge that was taken away: the others of the choice stay, the first one is there when none is left, in every place and from every version. */
    @Test fun whatIsNoLongerThere() {
        val gone = listOf("balance", "bars", "hand", "round", "racing", "twin", "chrono", "half", "ribbon", "power", "tyres", "energy", "trip")
        for (id in gone) {
            assertNull(id, Gauge.of(id))
            fun was(all: String) = prefs.raw.edit().clear().putString("gauge_set", all).putBoolean("gauge_other_on", true).putString("gauge_other_now", id).putBoolean("cluster_nav_takeover", true).putString("cluster_now", id).putString("gauge_look", "set=6;$id.set=4").commit()
            was(id); assertEquals(id, listOf(Gauge.ARC), set.gauges); for (p in GaugePlace.entries) { assertEquals(id, Gauge.ARC, spot(p).now); assertEquals(ColourTheme.AMBER, set.look.themeOf(Gauge.ARC)) }
            was("$id,waves,battery"); assertEquals(id, listOf(Gauge.WAVES, Gauge.BATTERY), set.gauges); for (p in GaugePlace.entries) assertEquals(id, Gauge.WAVES, spot(p).now)
        }
        // The simple ones of the first version, by their number: the power and the tyres
        for (kind in listOf(1, 4, 6, 8)) { prefs.raw.edit().clear().putBoolean("simple_gauge", true).putInt("simple_gauge_other", kind).commit(); assertEquals("$kind", Gauge.ARC, spot(GaugePlace.TYRES).now) }
        for (id in gone) { prefs.raw.edit().clear().putBoolean("cluster_nav_takeover", true).putString("cluster_nav_gauge", id).commit(); assertEquals(id, Gauge.ARC, spot(GaugePlace.CLUSTER).now) }
    }

    private fun lit(t: ResolvedTheme) = t.copy(accent = 0, cruise = 0, boost = 0, needleGlow = 0, wellAmbient = 0)

    /** The drive mode gives the lit power its colour and changes nothing else, the waves' left as it is; each of the five can be told apart in every theme. */
    @Test fun theDriveModeChangesOneColour() {
        for (g in Gauge.entries - Gauge.WAVES) for (c in ColourTheme.entries) {
            val look = GaugeLook().with(c); val normal = look.theme(g, DriftGaugeThemes.MODE_NORMAL)
            assertEquals("not known yet: Normal", normal, look.theme(g, null))
            for (m in modes) assertEquals("$g $c $m", lit(normal), lit(look.theme(g, m)))
            fun shown(l: GaugeLook, m: Int) = l.theme(g, m).cruise
            for (i in modes.indices) for (j in 0 until i) assertTrue("$g $c: ${modes[i]} and ${modes[j]} told apart", listOf(16, 8, 0).sumOf { b -> kotlin.math.abs((shown(look, modes[i]) shr b and 255) - (shown(look, modes[j]) shr b and 255)) } > 70)
            for (m in modes) { val own = look.with(GaugePart.ofMode(m), 0xFFB8FF00.toInt()); for (o in modes) assertEquals("$g $c $m $o", if (o == m) 0xFFB8FF00.toInt() else shown(look, o), shown(own, o)) }
        }
    }

    @Test fun everyPartIsSeenAndKept() {
        for (g in listOf(Gauge.ARC, Gauge.DRIFT)) for (part in GaugePart.entries - GaugePart.STRIP - GaugePart.PEAK) {
            val mode = if (part in GaugePart.MODES) modes.first { GaugePart.ofMode(it) == part } else 3
            val before = GaugeLook().theme(g, mode)
            val value = when (part) {
                GaugePart.THEME -> ColourTheme.AMBER.id
                else -> 0xFF9B5CFF.toInt()
            }
            val look = GaugeLook().with(part, value)
            assertNotEquals("$g $part changes nothing", before, look.theme(g, mode))
            set.look = look; assertEquals("$part: kept when it can be chosen", if (part == GaugePart.THEME) look else GaugeLook(), set.look)
            assertEquals("as drawn again", before, look.with(part, null).theme(g, mode))
        }
        // Another theme for all leaves a gauge its own
        val own = GaugeLook().with(Gauge.DRIFT, ColourTheme.VIOLET).with(ColourTheme.AMBER)
        assertEquals(ColourTheme.AMBER, own.theme); assertEquals(ColourTheme.VIOLET, own.themeOf(Gauge.DRIFT)); assertEquals(ColourTheme.AMBER, own.themeOf(Gauge.BATTERY))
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

    /** By what they are about, a group after the other: in the settings and when swiped, whatever order they were saved in. */
    @Test fun sortedByType() {
        assertEquals(listOf(Gauge.ARC, Gauge.WAVES, Gauge.LIVE, Gauge.ORB, Gauge.DRIFT, Gauge.CONSUMPTION, Gauge.HISTORY, Gauge.BATTERY), Gauge.entries.toList())
        assertEquals(Gauge.entries.toList(), Gauge.entries.sortedBy { it.group })
        prefs.raw.edit().putString("gauge_set", "drift,battery,live").putString("gauge_other_now", "battery").putBoolean("gauge_other_on", true).commit()
        assertEquals("the ticks stay", listOf(Gauge.LIVE, Gauge.DRIFT, Gauge.BATTERY), set.gauges); assertEquals("and what is shown", Gauge.BATTERY, set.spot(GaugePlace.TYRES).now)
    }

    /** The small graph of one gauge: on it alone, beside its theme and not lost with it; one it cannot have is left aside. */
    @Test fun aSmallGraphOfItsOwn() {
        assertEquals(listOf(Gauge.LIVE, Gauge.ORB), Gauge.entries.filter { GaugeLook().stripOf(it) != Strip.OFF })
        for (g in Gauge.entries) for (s in g.strips) {
            val look = GaugeLook().with(ColourTheme.AMBER).with(g, ColourTheme.VIOLET).with(g, s)
            assertEquals(look, GaugeLook.decode(look.encode())); assertEquals(s, look.stripOf(g)); assertEquals(s, look.theme(g, 3).strip); assertEquals(ColourTheme.VIOLET, look.themeOf(g))
            assertEquals("the theme goes, it stays", s, look.with(g, null).stripOf(g)); for (o in Gauge.entries - g) assertEquals(o.strip, look.stripOf(o))
            assertEquals("as it came: nothing kept", GaugeLook(), GaugeLook().with(g, s).with(g, g.strip))
        }
        for (g in Gauge.entries) {
            val look = GaugeLook().withPeak(g, true); assertEquals(listOf(g), Gauge.entries.filter { look.theme(it, 3).peak }); assertEquals(look, GaugeLook.decode(look.encode())); assertEquals(g.strip, look.stripOf(g)); assertEquals(GaugeLook(), look.withPeak(g, false))
        }
        assertEquals(GaugeLook(), GaugeLook.decode("peak=1;arc.peak=2")); assertEquals("arc.strip=3", GaugeLook().with(Gauge.ARC, Strip.BATTERY).encode())
        assertEquals(GaugeLook(), GaugeLook.decode("strip=1;history.strip=2;arc.strip=9;later.strip=1")); assertEquals(Strip.entries.size, Strip.entries.map { it.id }.toSet().size)
    }

    private fun readable(t: ResolvedTheme, at: String) {
        fun read(c: Int, on: Int) = ColorUtils.calculateContrast(c or (0xFF shl 24), on or (0xFF shl 24))
        for (c in listOf(t.textHero, t.textSub, t.chipText)) assertTrue(at, read(c, t.wellTop) >= 4.5)
        for (c in listOf(t.accent, t.cruise, t.boost, t.redline, t.regen, t.hv, t.needleCore)) assertTrue(at, read(c, t.wellTop) >= 3.0)
    }

    /** Whatever Random gives, and whatever is picked by hand: black on black is lightened, white on white darkened. */
    @Test fun alwaysReadable() {
        for (g in Gauge.entries) for (c in ColourTheme.entries) for (m in modes) readable(GaugeLook().with(c).theme(g, m), "$g $c $m")
        val picks = listOf(0xFFF2F7FF, 0xFFF3EAD3, 0xFFFFE600, 0xFFFF2A44, 0xFF9B5CFF, 0xFF8EEAFF, 0xFF00E676, 0xFFB8FF00, 0xFF000000, 0xFF0000FF, 0xFFFFFFFF, 0xFF7F7F7F).map { it.toInt() }
        for (g in listOf(Gauge.ARC, Gauge.DRIFT, Gauge.WAVES)) for (back in picks) for (ink in picks) for (m in modes) {
            val inks = GaugePart.COLOURS.associateWith { ink }
            readable(GaugeLook(inks + (GaugePart.BACKGROUND to back)).theme(g, m), "$g back ${Integer.toHexString(back)} ink ${Integer.toHexString(ink)}")
        }
    }

    @Test fun savedTextAndProfiles() {
        val look = GaugeLook().with(ColourTheme.AMBER).with(Gauge.BATTERY, ColourTheme.VIOLET).with(Gauge.HISTORY, ColourTheme.ORIGINAL)
        assertEquals(look, GaugeLook.decode(look.encode()))
        assertEquals("what another version adds is left aside", GaugeLook().with(Gauge.ORB, ColourTheme.EMERALD), GaugeLook.decode("red=4;new=3;needle=5;m3=8;fx=1;ndl=x;orb.regen=2;orb.needle=1;orb.set=3;round.set=4;arc.set=99;later.red=1;.red=2;;"))
        assertEquals(GaugeLook(), GaugeLook.decode(null)); assertEquals("and a set not known", ColourTheme.ORIGINAL, GaugeLook.decode("set=99").theme)
        prefs.raw.edit().putString("gauge_set", "arc,later,orb").commit(); assertEquals(listOf(Gauge.ARC, Gauge.ORB), set.gauges)
        set.all = GaugeSet.Saved(GaugePlace.entries.toSet(), listOf(Gauge.ARC, Gauge.ORB), listOf(Gauge.ORB, Gauge.ARC), look, home = 4); set.turn(false); set.turn(true)
        val keys = prefs.raw.all.keys
        for (key in keys) { assertTrue(key, Profiles.classified(key)); assertEquals("$key: the gauges are the driver's, what the cluster shows the car's", !key.startsWith("cluster_"), Profiles.isPersonal(key)) }
        assertEquals(keys.toString(), setOf("gauge_set", "gauge_look", "gauge_places", "gauge_other_on", "gauge_other_now", "gauge_on_tyres", "cluster_now", "cluster_nav_takeover", "theme_accent"), keys)
        for (ids in listOf(Gauge.entries.map { it.id }, ColourTheme.entries.map { it.id }, GaugeKind.entries.map { it.id }, GaugePart.entries.map { it.key })) assertEquals("ids saved", ids.size, ids.toSet().size)
        assertFalse("each dial has a name of its own", Gauge.entries.groupBy { it.nameRes }.any { it.value.size > 1 })
    }
}
