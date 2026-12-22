package app.mg4dash

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import app.mg4dash.pages.VehicleActivity
import app.mg4dash.system.Prefs
import app.mg4dash.system.Profiles
import app.mg4dash.ui.DriftGaugeThemes
import app.mg4dash.ui.DriftGaugeThemes.FaceFinish
import app.mg4dash.ui.DriftGaugeThemes.FxKind
import app.mg4dash.ui.DriftGaugeThemes.FxLevel
import app.mg4dash.ui.DriftGaugeThemes.ModeLayout
import app.mg4dash.ui.DriftGaugeThemes.NeedleStyle
import app.mg4dash.ui.DriftGaugeThemes.OverrideColor
import app.mg4dash.ui.GaugeKind
import app.mg4dash.ui.GaugeLook
import app.mg4dash.ui.GaugeLookWindow
import app.mg4dash.ui.GaugeLooks
import app.mg4dash.ui.GaugePart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.File

/** The gauges' looks: every part can be changed in every drive mode, is kept, and stays readable; then the window that changes them. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [28], qualifiers = "en-w1920dp-h720dp-land-mdpi")
class GaugeLooksTest {
    private val prefs get() = Prefs(RuntimeEnvironment.getApplication())
    private val looks get() = GaugeLooks(prefs)
    private val modes = DriftGaugeThemes.ALL_MODES.map { it.id }

    @Before fun fresh() { prefs.raw.edit().clear().commit(); ShadowDialog.reset() }

    @Test fun everyPartInEveryMode() {
        for (mode in modes) for (part in GaugePart.entries) {
            val before = GaugeLook().resolve(mode)
            val value = when (part) {
                GaugePart.BASE -> modes.first { it != mode }
                GaugePart.LAYOUT -> ModeLayout.entries.first { it != before.layout }.id
                GaugePart.NEEDLE -> NeedleStyle.entries.first { it != before.needleStyle }.id
                GaugePart.FINISH -> FaceFinish.entries.first { it != before.faceFinish }.id
                GaugePart.NUMERALS, GaugePart.MARKS, GaugePart.BEZEL -> 1
                GaugePart.FX_KIND -> FxKind.entries.first { it != before.fxKind }.id
                GaugePart.FX_LEVEL -> FxLevel.entries.first { it != before.fxLevel }.id
                else -> if (part.kind == GaugePart.Kind.COLOUR) OverrideColor.VIOLET.argb else if (GaugeLook.levelOf(part, before) > 50) 10 else 90
            }
            val after = GaugeLook(mapOf(part to value)).resolve(mode)
            assertFalse("$part changes nothing in mode $mode", DriftGaugeThemes.sameVisuals(before, after))
            assertEquals("the name stays the drive mode's", before.nameRes, after.nameRes)
            if (part.kind == GaugePart.Kind.LEVEL) assertEquals(value.toFloat(), GaugeLook.levelOf(part, after).toFloat(), 1f)
            looks.save(mode, GaugeLook(mapOf(part to value)))
            assertEquals("kept", value, GaugeLooks(prefs).look(mode)[part])
            looks.save(mode, GaugeLook())
        }
    }

    @Test fun oneModeDoesNotTouchTheOthersUnlessAsked() {
        val others = modes.filter { it != 4 }.associateWith { looks.theme(it) }
        looks.save(4, GaugeLook(mapOf(GaugePart.ACCENT to OverrideColor.ACID.argb)))
        others.forEach { (m, t) -> assertEquals(t, looks.theme(m)) }
        looks.oneForAll = 4
        for (m in modes) { assertEquals(OverrideColor.ACID.argb, looks.theme(m).accent); assertEquals(ModeLayout.SPORT_IMPACT, looks.theme(m).layout); assertEquals(DriftGaugeThemes.modeFor(m).nameRes, looks.theme(m).nameRes) }
        looks.oneForAll = 0
        others.forEach { (m, t) -> assertEquals("each its own again", t, looks.theme(m)) }
        looks.copyToAll(4)
        for (m in modes) assertTrue("the same everywhere", DriftGaugeThemes.sameVisuals(looks.theme(4), looks.theme(m)))
    }

    /** The options of the versions before are not lost, and not brought back after a reset. */
    @Test fun theOptionsFromBefore() {
        prefs.simpleGaugeLayout = ModeLayout.SNOW_DIAL.id + 1; prefs.simpleGaugeAccent = OverrideColor.CYAN.id; prefs.simpleGaugeRegenColor = OverrideColor.ACID.id
        prefs.simpleGaugeNeedle = NeedleStyle.KATANA_BLADE.id + 1; prefs.simpleGaugeFinish = FaceFinish.CARBON_WEAVE.id + 1; prefs.simpleGaugeFx = FxLevel.SUBTLE.id
        val t = looks.theme(7)
        assertEquals(listOf(ModeLayout.SNOW_DIAL, OverrideColor.CYAN.argb, OverrideColor.ACID.argb, NeedleStyle.KATANA_BLADE, FaceFinish.CARBON_WEAVE, FxLevel.SUBTLE),
            listOf(t.layout, t.accent, t.regen, t.needleStyle, t.faceFinish, t.fxLevel))
        assertEquals("only in Custom", DriftGaugeThemes.modeFor(4).accent, looks.theme(4).accent)
        assertEquals("Normal had no effects", FxLevel.OFF, looks.theme(3).fxLevel)
        looks.save(7, GaugeLook())
        assertEquals(DriftGaugeThemes.modeFor(7).layout, looks.theme(7).layout)
    }

    @Test fun nothingMovesUntilChosenAndNeverOnTheCluster() {
        for (m in listOf(null) + modes) { assertEquals(FxLevel.OFF, looks.theme(m).fxLevel); assertEquals(FxLevel.OFF, looks.clusterTheme(m).fxLevel) }
        for (p in GaugeLooks.PRESETS + GaugeLooks.CLASSICS) { looks.save(3, p.look); assertEquals("a look given does not start it", FxLevel.OFF, looks.theme(3).fxLevel) }
        looks.save(4, GaugeLook(mapOf(GaugePart.FX_LEVEL to FxLevel.ARCADE_MAX.id)))
        assertEquals(FxLevel.ARCADE_MAX, looks.theme(4).fxLevel); assertEquals(FxLevel.OFF, looks.clusterTheme(4).fxLevel)
    }

    /** Black on black, white on white: what is picked is lightened or darkened as much as reading it needs. */
    @Test fun alwaysReadable() {
        val picks = listOf(0xFF000000, 0xFFFFFFFF, 0xFF0000FF, 0xFFFF0000, 0xFF00FF00, 0xFFFFFF00, 0xFF7F7F7F).map { it.toInt() }
        for (mode in modes) for (back in picks) for (ink in picks) {
            val t = GaugeLook(GaugePart.COLOURS.associateWith { ink } + (GaugePart.BACKGROUND to back)).resolve(mode)
            for (c in listOf(t.textHero, t.textSub, t.chipText)) assertTrue("$mode ${Integer.toHexString(back)} ${Integer.toHexString(ink)}", ColorUtils.calculateContrast(c or (0xFF shl 24), t.wellTop) >= 4.5)
            for (dial in listOf(GaugeLook(GaugePart.COLOURS.associateWith { ink } + (GaugePart.FACE to back)).resolve(mode).dial, t.dial.over(0xFF0C0C0C.toInt()))) {
                fun read(c: Int) = ColorUtils.calculateContrast(c, dial.face or (0xFF shl 24))
                for (c in listOf(dial.ink, dial.sub, dial.tick)) assertTrue("face ${Integer.toHexString(back)} ${Integer.toHexString(ink)}", read(c) >= 4.5)
                for (c in listOf(dial.redline, dial.cruise, dial.regen, dial.hv, dial.needle)) assertTrue(read(c) >= 3.0)
            }
            for (c in listOf(t.accent, t.cruise, t.boost, t.redline, t.regen, t.hv)) assertTrue(ColorUtils.calculateContrast(c or (0xFF shl 24), t.wellTop) >= 3.0)
        }
    }

    @Test fun savedTextAndProfiles() {
        val look = GaugeLooks.PRESETS.last().look.with(GaugePart.FX_LEVEL, 1)
        assertEquals(look, GaugeLook.decode(look.encode()))
        assertEquals("what a later version adds is left aside", GaugeLook(mapOf(GaugePart.GLOW to 40)), GaugeLook.decode("glow=40;new=3;accent=x;;"))
        looks.save(3, look); looks.keep(2, look); looks.oneForAll = 3
        assertEquals(look, looks.saved(2))
        for (key in prefs.raw.all.keys.filter { it.startsWith("gauge_look") }) assertTrue(key, Profiles.isPersonal(key))
        assertEquals(3, prefs.raw.all.keys.count { it.startsWith("gauge_look") })
        assertEquals("ids saved", GaugeKind.entries.size, GaugeKind.entries.map { it.id }.toSet().size)
        assertEquals("keys saved", GaugePart.entries.size, GaugePart.entries.map { it.key }.toSet().size)
    }

    private fun window(light: Boolean, kind: GaugeKind = GaugeKind.DIAL, mode: Int = 4, test: (VehicleActivity, View) -> Unit) {
        prefs.raw.edit().clear().putBoolean("tutorial_shortcuts_seen", true).putInt("home_style", 1).putInt("theme_style", if (light) 1 else 2).putInt("theme_mode", if (light) 2 else 1).commit()
        val c = Robolectric.buildActivity(VehicleActivity::class.java).setup().visible()
        try {
            GaugeLookWindow.show(c.get(), kind, mode)
            val root = ShadowDialog.getLatestDialog().window!!.decorView
            test(c.get(), root)
            ShadowDialog.getLatestDialog().dismiss()
        } finally { c.pause().stop().destroy() }
    }

    private fun lay(v: View) = repeat(2) {
        v.measure(View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY)); v.layout(0, 0, 1920, 720)
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
    }

    private fun texts(root: View) = ClimatePageBench.all(root).filterIsInstance<TextView>()
    /** The last of that name: the drive modes at the top have the names of some dials. */
    private fun press(root: View, label: String) { texts(root).last { it.text.toString() == label && it.hasOnClickListeners() }.performClick(); lay(root) }

    @Test fun theWindowChangesAnyMode() = window(false) { a, root ->
        lay(root)
        fun s(res: Int) = a.getString(res)
        val normal = looks.theme(3)
        texts(root).first { it.text.toString() == s(R.string.simple_mode_normal) }.performClick(); lay(root)
        press(root, s(R.string.sg_tab_dial)); press(root, s(R.string.sg_t_snow)); press(root, s(R.string.sg_f_carbon))
        press(root, s(R.string.sg_tab_colours)); press(root, s(R.string.sg_k_redline)); press(root, s(R.string.sg_c_violet))
        press(root, s(R.string.sg_tab_effects)); press(root, s(R.string.sg_e_embers))
        val t = looks.theme(3)
        assertEquals(listOf(ModeLayout.SNOW_DIAL, FaceFinish.CARBON_WEAVE, FxKind.EMBERS, FxLevel.SUBTLE), listOf(t.layout, t.faceFinish, t.fxKind, t.fxLevel))
        assertEquals(OverrideColor.VIOLET.argb, looks.look(3)[GaugePart.REDLINE])
        assertEquals("the others as they were", GaugeLook(), looks.look(4))
        press(root, s(R.string.sg_tab_looks)); press(root, s(R.string.sg_reset_look))
        assertEquals(normal, looks.theme(3))
    }

    private fun fits() {
        val bad = linkedSetOf<String>()
        for (light in listOf(false, true)) window(light) { a, root ->
            lay(root)
            for (tab in listOf(R.string.sg_tab_looks, R.string.sg_tab_dial, R.string.sg_tab_colours, R.string.sg_tab_effects)) {
                press(root, a.getString(tab))
                for (t in texts(root).filter { it.isShown && it.text.isNotEmpty() }) {
                    if (t.textSize < 19.9f) bad += "${t.text}: ${t.textSize}"
                    val l = t.layout ?: continue
                    if (l.lineCount > t.maxLines || (0 until l.lineCount).any { l.getEllipsisCount(it) > 0 } || l.height > t.height - t.compoundPaddingTop - t.compoundPaddingBottom) bad += "${t.text}: cut, ${l.lineCount} lines"
                    // A word broken in two
                    for (i in 0 until l.lineCount - 1) { val e = l.getLineEnd(i); if (e in 1 until t.text.length && t.text[e - 1].isLetter() && t.text[e].isLetter()) bad += "${t.text}: broken word" }
                }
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

    /** Pictures of the window, only when asked for (GAUGE_LOOK_DIR). */
    @Test fun pictures() {
        val dir = File(System.getenv("GAUGE_LOOK_DIR") ?: return).apply { mkdirs() }
        for (light in listOf(false, true)) for ((i, tab) in listOf(R.string.sg_tab_looks, R.string.sg_tab_dial, R.string.sg_tab_colours, R.string.sg_tab_effects).withIndex())
            window(light, if (i == 1 && light) GaugeKind.POWER else GaugeKind.DIAL) { a, root ->
                looks.save(4, GaugeLooks.PRESETS[if (light) 7 else 8].look); lay(root); texts(root).first { it.text.toString() == a.getString(R.string.dm_sport) }.performClick(); press(root, a.getString(tab))
                repeat(8) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(120, java.util.concurrent.TimeUnit.MILLISECONDS); root.draw(Canvas(Bitmap.createBitmap(1920, 720, Bitmap.Config.ARGB_8888))) }
                val b = Bitmap.createBitmap(1920, 720, Bitmap.Config.ARGB_8888); root.draw(Canvas(b))
                File(dir, "look-$i-${if (light) "light" else "dark"}.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        assertNotEquals(0, dir.list()!!.size)
    }
}
