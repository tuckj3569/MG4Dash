package app.mg4dash

import androidx.core.graphics.ColorUtils
import app.mg4dash.system.Prefs
import app.mg4dash.system.Profiles
import app.mg4dash.ui.DriftGaugeThemes
import app.mg4dash.ui.DriftGaugeThemes.NeedleStyle
import app.mg4dash.ui.DriftGaugeThemes.Numerals
import app.mg4dash.ui.DriftGaugeThemes.ResolvedTheme
import app.mg4dash.ui.DriftGaugeThemes.Swatch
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

    /** Left, right and the cluster share the gauges and the look; each is on or off and on its own gauge. */
    @Test fun oneChoiceForEveryPlace() {
        val all = GaugePlace.entries.toSet()
        set.gauges = listOf(Gauge.TYRES, Gauge.ROUND, Gauge.BARS); set.look = GaugeLook().with(ColourTheme.VIOLET)
        assertEquals("chosen, still off", emptySet<GaugePlace>(), set.places); assertNull(spot(GaugePlace.DRIVER).now)
        set.turn(true); assertEquals("everywhere the first time", all, set.places)
        for (p in all) {
            assertEquals("in their own order", listOf(Gauge.BARS, Gauge.ROUND, Gauge.TYRES), spot(p).gauges); assertEquals(Gauge.BARS, spot(p).now)
            assertEquals(set.look.theme(Gauge.BARS, 3).cruise, spot(p).theme(3).cruise)
        }
        assertEquals("round and round", listOf(Gauge.ROUND, Gauge.TYRES, Gauge.BARS, Gauge.ROUND), List(4) { spot(GaugePlace.OTHER).step(1) })
        assertEquals("the others stay", listOf(Gauge.BARS, Gauge.ROUND, Gauge.BARS), GaugePlace.entries.map { spot(it).now })
        assertEquals(Gauge.TYRES, spot(GaugePlace.CLUSTER).step(-1))
        set.gauges -= Gauge.ROUND; assertEquals("no longer ticked: the first of the others", Gauge.BARS, spot(GaugePlace.OTHER).now); assertEquals(Gauge.TYRES, spot(GaugePlace.CLUSTER).now)
        set.gauges = emptyList(); assertEquals("never none", listOf(Gauge.BARS, Gauge.TYRES), set.gauges)
        // Off and on again: where they were
        set.places = setOf(GaugePlace.OTHER, GaugePlace.CLUSTER); set.turn(false); assertEquals(emptySet<GaugePlace>(), set.places); assertFalse(prefs.clusterNavTakeover)
        set.turn(true); assertEquals(setOf(GaugePlace.OTHER, GaugePlace.CLUSTER), set.places); set.turn(true); assertEquals(setOf(GaugePlace.OTHER, GaugePlace.CLUSTER), set.places)
        // All of it comes back at once
        val was = set.all; set.turn(false); set.gauges = listOf(Gauge.HALF); set.look = GaugeLook(); prefs.themeAccent = 2; spot(GaugePlace.CLUSTER).now = Gauge.HALF
        set.all = was; assertEquals(was, set.all)
    }

    /** The gauges of the versions before stay where they were, the big dial being the first one now. */
    @Test fun whatWasThereBefore() {
        fun shown() = GaugePlace.entries.map { spot(it).now }
        prefs.raw.edit().putBoolean("simple_gauge", true).commit()
        assertEquals(listOf(Gauge.ARC, Gauge.CONSUMPTION, null), shown()); assertEquals(listOf(Gauge.ARC, Gauge.CONSUMPTION), set.gauges)
        prefs.raw.edit().putInt("simple_gauge_sides", 1).putInt("simple_gauge_driver", 3).commit(); assertEquals(listOf(Gauge.BATTERY, null, null), shown())
        prefs.raw.edit().putInt("simple_gauge_sides", 2).commit(); assertEquals(listOf(null, Gauge.CONSUMPTION, null), shown())
        prefs.raw.edit().putBoolean("cluster_nav_takeover", true).putString("cluster_nav_gauge", "tyres").commit(); assertEquals(listOf(null, Gauge.CONSUMPTION, Gauge.TYRES), shown())
        prefs.raw.edit().putString("cluster_nav_gauge", "drift_lite").commit(); assertEquals(listOf(null, Gauge.CONSUMPTION, Gauge.ARC), shown())
        // Taken away for good
        set.turn(false); assertEquals(listOf(null, null, null), shown())
    }

    private fun lit(t: ResolvedTheme) = t.copy(accent = 0, cruise = 0, boost = 0, needleGlow = 0, wellAmbient = 0, dial = t.dial.copy(cruise = 0))

    /** The drive mode gives the lit power its colour and changes nothing else; each of the five can be chosen, and told apart in every theme. */
    @Test fun theDriveModeChangesOneColour() {
        for (g in Gauge.entries) for (c in ColourTheme.entries) {
            val look = GaugeLook().with(c); val normal = look.theme(g, DriftGaugeThemes.MODE_NORMAL)
            assertEquals("not known yet: Normal", normal, look.theme(g, null))
            for (m in modes) assertEquals("$g $c $m", lit(normal), lit(look.theme(g, m)))
            fun shown(l: GaugeLook, m: Int) = l.theme(g, m).let { t -> if (t.layout.classic) t.dial.cruise else t.cruise }
            for (i in modes.indices) for (j in 0 until i) assertTrue("$g $c: ${modes[i]} and ${modes[j]} told apart", listOf(16, 8, 0).sumOf { b -> kotlin.math.abs((shown(look, modes[i]) shr b and 255) - (shown(look, modes[j]) shr b and 255)) } > 70)
            for (m in modes) { val own = look.with(GaugePart.ofMode(m), Swatch.ACID.argb); for (o in modes) assertEquals("$g $c $m $o", if (o == m) Swatch.ACID.argb else shown(look, o), shown(own, o).let { if (o == m && g.layout.classic) Swatch.ACID.argb else it }) }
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
                else -> Swatch.VIOLET.argb
            }
            val look = GaugeLook().with(part, value)
            assertNotEquals("$g $part changes nothing", before, look.theme(g, mode))
            set.look = look; assertEquals("$part: kept when it can be chosen", if (part == GaugePart.THEME || part in GaugePart.ACCENTS) look else GaugeLook(), set.look)
            assertEquals("as drawn again", before, look.with(part, null).theme(g, mode))
        }
        // Another theme takes the accents picked for all with it, not those of one gauge
        val own = GaugeLook().with(GaugePart.REDLINE, Swatch.ACID.argb).with(Gauge.HAND, GaugePart.REDLINE, Swatch.ICE.argb).with(ColourTheme.EMERALD)
        assertNull(own[GaugePart.REDLINE]); assertEquals(Swatch.ICE.argb, own.of(Gauge.HAND, GaugePart.REDLINE)); assertEquals(ColourTheme.EMERALD, own.theme); assertTrue(own.untouched); assertFalse(own.with(GaugePart.REGEN, 1).untouched)
    }

    /** The accents of one gauge: on it alone, over those of all, and back to them. */
    @Test fun oneGaugeAlone() {
        for (g in Gauge.entries) for (c in ColourTheme.entries) for (part in GaugePart.ACCENTS) {
            val all = GaugeLook().with(c).with(part, Swatch.YELLOW.argb); val own = all.with(g, part, Swatch.VIOLET.argb)
            for (o in Gauge.entries) if (o == g) assertEquals("$g $c $part", GaugeLook().with(c).with(part, Swatch.VIOLET.argb).theme(g, 4), own.theme(g, 4)) else assertEquals("$g $c $part: $o", all.theme(o, 4), own.theme(o, 4))
            assertEquals(all, own.with(g, part, null)); assertEquals(all, own.shared); assertEquals(Swatch.VIOLET.argb, own.colourOf(part, g)); assertEquals(Swatch.YELLOW.argb, own.shared.colourOf(part, g))
            assertEquals(own, GaugeLook.decode(own.encode()))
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
        val picks = Swatch.entries.map { it.argb } + listOf(0xFF0000FF, 0xFFFFFFFF, 0xFF7F7F7F).map { it.toInt() }
        for (g in listOf(Gauge.ARC, Gauge.DRIFT, Gauge.ROUND)) for (back in picks) for (ink in picks) for (m in modes) {
            val inks = GaugePart.COLOURS.associateWith { ink }
            readable(GaugeLook(inks + (GaugePart.BACKGROUND to back)).theme(g, m), "$g back ${Integer.toHexString(back)} ink ${Integer.toHexString(ink)}")
            readable(GaugeLook(inks + (GaugePart.FACE to back)).theme(g, m), "$g face ${Integer.toHexString(back)} ink ${Integer.toHexString(ink)}")
        }
    }

    @Test fun savedTextAndProfiles() {
        val look = GaugeLook().with(ColourTheme.AMBER).with(GaugePart.REGEN, Swatch.IVORY.argb).with(Gauge.TRIP, GaugePart.REGEN, 5).with(Gauge.ARC, GaugePart.REDLINE, 6)
        assertEquals(look, GaugeLook.decode(look.encode()))
        assertEquals("what another version adds is left aside", GaugeLook().with(GaugePart.REDLINE, 4).with(Gauge.HALF, GaugePart.REGEN, 2), GaugeLook.decode("red=4;new=3;needle=5;m3=8;fx=1;ndl=x;half.regen=2;half.needle=1;half.set=3;later.red=1;.red=2;;"))
        assertEquals(GaugeLook(), GaugeLook.decode(null)); assertEquals("and a set not known", ColourTheme.ORIGINAL, GaugeLook.decode("set=99").theme)
        prefs.raw.edit().putString("gauge_set", "arc,later,tyres").commit(); assertEquals(listOf(Gauge.ARC, Gauge.TYRES), set.gauges)
        set.all = GaugeSet.Saved(GaugePlace.entries.toSet(), listOf(Gauge.ARC, Gauge.HALF), listOf(Gauge.HALF, Gauge.ARC, Gauge.HALF), look, home = 4); set.turn(false); set.turn(true)
        val keys = prefs.raw.all.keys
        for (key in keys) { assertTrue(key, Profiles.classified(key)); assertEquals("$key: the gauges are the driver's, what the cluster shows the car's", !key.startsWith("cluster_"), Profiles.isPersonal(key)) }
        assertEquals(keys.toString(), setOf("gauge_set", "gauge_look", "gauge_places", "gauge_driver_on", "gauge_other_on", "gauge_driver_now", "gauge_other_now", "cluster_now", "cluster_nav_takeover", "theme_accent"), keys)
        for (ids in listOf(Gauge.entries.map { it.id }, ColourTheme.entries.map { it.id }, GaugeKind.entries.map { it.id }, GaugePart.entries.map { it.key })) assertEquals("ids saved", ids.size, ids.toSet().size)
        assertFalse("each dial has a name of its own", Gauge.entries.groupBy { it.nameRes }.any { it.value.size > 1 })
    }
}
