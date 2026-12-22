package app.mg4dash

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import app.mg4dash.ui.DriftFxEngine
import app.mg4dash.ui.DriftGaugeEffects
import app.mg4dash.ui.DriftGaugeThemes
import app.mg4dash.ui.DriftGaugeThemes.FaceFinish
import app.mg4dash.ui.DriftGaugeThemes.FxKind
import app.mg4dash.ui.DriftGaugeThemes.FxLevel
import app.mg4dash.ui.DriftGaugeThemes.ModeLayout
import app.mg4dash.ui.DriftGaugeThemes.NeedleStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [28])
class DriftGaugeThemesTest {

    @Test fun fiveModesHaveUniqueLayoutsAndDistinctPalettes() {
        assertEquals(5, DriftGaugeThemes.ALL_MODES.size)
        val layouts = DriftGaugeThemes.ALL_MODES.map { it.layout }.toSet()
        assertEquals("every mode must have a unique ModeLayout", 5, layouts.size)
        val accents = DriftGaugeThemes.ALL_MODES.map { it.accent }.toSet()
        assertEquals("every mode must have a distinct accent", 5, accents.size)
        val keys = DriftGaugeThemes.ALL_MODES.map { it.key }.toSet()
        assertEquals(5, keys.size)

        assertEquals(ModeLayout.SNOW_DIAL, DriftGaugeThemes.resolve(DriftGaugeThemes.MODE_SNOW).layout)
        assertEquals(ModeLayout.ECO_BALANCE, DriftGaugeThemes.resolve(DriftGaugeThemes.MODE_ECO).layout)
        assertEquals(ModeLayout.NORMAL_ARC, DriftGaugeThemes.resolve(DriftGaugeThemes.MODE_NORMAL).layout)
        assertEquals(ModeLayout.SPORT_IMPACT, DriftGaugeThemes.resolve(DriftGaugeThemes.MODE_SPORT).layout)
        assertEquals(ModeLayout.CUSTOM_DRIFT, DriftGaugeThemes.resolve(DriftGaugeThemes.MODE_CUSTOM).layout)

        // Normal is ultra-clean: FX off, NONE, zero scanlines/grid/vignette
        val normal = DriftGaugeThemes.resolve(DriftGaugeThemes.MODE_NORMAL)
        assertEquals(FxLevel.OFF, normal.fxLevel)
        assertEquals(FxKind.NONE, normal.fxKind)
        assertEquals(0f, normal.scanlineAlpha, 0.0001f)
        assertEquals(0f, normal.gridAlpha, 0.0001f)
        assertEquals(0f, normal.vignettePulse, 0.0001f)

        // null and unknown fall back to NORMAL_ARC
        assertEquals(ModeLayout.NORMAL_ARC, DriftGaugeThemes.resolve(null).layout)
        assertEquals(ModeLayout.NORMAL_ARC, DriftGaugeThemes.resolve(99).layout)
        assertTrue(DriftGaugeThemes.sameVisuals(normal, DriftGaugeThemes.resolve(null)))
    }

    @Test fun lerpInterpolatesCleanlyAndSnapsDiscreteEnumsAtHalf() {
        val a = DriftGaugeThemes.resolve(DriftGaugeThemes.MODE_SNOW)
        val b = DriftGaugeThemes.resolve(DriftGaugeThemes.MODE_CUSTOM)

        assertNotEquals(a.layout, b.layout)
        assertNotEquals(a.needleStyle, b.needleStyle)
        assertNotEquals(a.faceFinish, b.faceFinish)
        assertNotEquals(a.fxKind, b.fxKind)

        assertEquals(a, DriftGaugeThemes.lerp(a, b, 0f))
        assertEquals(a, DriftGaugeThemes.lerp(a, b, -0.5f))
        assertEquals(b, DriftGaugeThemes.lerp(a, b, 1f))
        assertEquals(b, DriftGaugeThemes.lerp(a, b, 2f))

        val before = DriftGaugeThemes.lerp(a, b, 0.49f)
        assertEquals(a.layout, before.layout)
        assertEquals(a.needleStyle, before.needleStyle)
        assertEquals(a.faceFinish, before.faceFinish)
        assertEquals(a.fxKind, before.fxKind)
        assertEquals(a.fxLevel, before.fxLevel)

        val mid = DriftGaugeThemes.lerp(a, b, 0.5f)
        assertEquals(b.layout, mid.layout)
        assertEquals(b.needleStyle, mid.needleStyle)
        assertEquals(b.faceFinish, mid.faceFinish)
        assertEquals(b.fxKind, mid.fxKind)
        assertEquals(b.fxLevel, mid.fxLevel)
        assertEquals((a.bloomStrength + b.bloomStrength) * 0.5f, mid.bloomStrength, 0.0005f)
        assertEquals((a.scanlineAlpha + b.scanlineAlpha) * 0.5f, mid.scanlineAlpha, 0.0005f)
        assertEquals((a.gridAlpha + b.gridAlpha) * 0.5f, mid.gridAlpha, 0.0005f)
        assertEquals((a.vignettePulse + b.vignettePulse) * 0.5f, mid.vignettePulse, 0.0005f)

        val expectedRed = (Color.red(a.accent) + Color.red(b.accent)) / 2
        val expectedGreen = (Color.green(a.accent) + Color.green(b.accent)) / 2
        val expectedBlue = (Color.blue(a.accent) + Color.blue(b.accent)) / 2
        assertEquals(expectedRed.toFloat(), Color.red(mid.accent).toFloat(), 1.1f)
        assertEquals(expectedGreen.toFloat(), Color.green(mid.accent).toFloat(), 1.1f)
        assertEquals(expectedBlue.toFloat(), Color.blue(mid.accent).toFloat(), 1.1f)

        val clone = a.copy(sourceId = 999, nameRes = 0, hasOverrides = true)
        assertTrue(DriftGaugeThemes.sameVisuals(a, clone))
        assertFalse(DriftGaugeThemes.sameVisuals(a, a.copy(accent = a.accent xor 0x001100)))
    }

    @Test fun fxEnginePoolBoundedAndSafeAcrossAllKindsAndLevels() {
        val engine = DriftFxEngine()
        assertEquals(0, engine.activeCount(FxLevel.OFF))
        assertTrue(engine.activeCount(FxLevel.SUBTLE) in 1..DriftFxEngine.POOL_SIZE)
        assertTrue(engine.activeCount(FxLevel.SUBTLE) < engine.activeCount(FxLevel.ARCADE_MAX))
        assertEquals(DriftFxEngine.POOL_SIZE, engine.activeCount(FxLevel.ARCADE_MAX))

        val bmp = Bitmap.createBitmap(512, 320, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val bounds = RectF(0f, 0f, 512f, 320f)
        val base = DriftGaugeThemes.resolve(DriftGaugeThemes.MODE_CUSTOM)

        try {
            bmp.eraseColor(Color.BLACK)
            engine.draw(canvas, bounds, base.copy(fxKind = FxKind.EMBERS, fxLevel = FxLevel.OFF), 0.9f, 0.8f, 1_500L, 1f)
            assertEquals("OFF must draw nothing", Color.BLACK, bmp.getPixel(256, 160))

            for (kind in FxKind.entries) {
                for (level in FxLevel.entries) {
                    val theme = base.copy(fxKind = kind, fxLevel = level)
                    for (t in longArrayOf(0L, 1_250L, 9_999L)) {
                        for (pf in floatArrayOf(0f, 0.55f, 1f)) {
                            engine.draw(canvas, bounds, theme, pf, pf, t, 1f)
                        }
                    }
                    assertTrue(engine.activeCount(level) in 0..DriftFxEngine.POOL_SIZE)
                }
            }

            for (finish in FaceFinish.entries) {
                val s1 = DriftGaugeEffects.textureShader(finish)
                val s2 = DriftGaugeEffects.textureShader(finish)
                when (finish) {
                    FaceFinish.SMOKED_GLASS, FaceFinish.OLED_PURE -> assertNull("$finish should have null shader", s1)
                    else -> {
                        assertNotNull("$finish should build a cached shader", s1)
                        assertSame("$finish shader must be cached", s1, s2)
                    }
                }
                DriftGaugeEffects.drawFaceOverlay(
                    canvas = canvas,
                    rect = bounds,
                    cornerRadius = 24f,
                    theme = base.copy(faceFinish = finish, fxKind = FxKind.RETRO_GRID, fxLevel = FxLevel.ARCADE_MAX),
                    powerFrac = 0.8f,
                    redlineAmt = 0.6f,
                    timeMs = 1_650L,
                    density = 1f,
                    drawFx = true,
                    fxEngine = engine,
                )
            }

            for (style in NeedleStyle.entries) {
                DriftGaugeEffects.drawNeedle(canvas, 256f, 160f, 120f, 22f, 0.4f, Color.WHITE, Color.CYAN, style, 1f)
                DriftGaugeEffects.drawRimNeedle(canvas, 256f, 160f, 68f, 120f, -0.5f, Color.WHITE, Color.MAGENTA, style, 1f)
            }
            DriftGaugeEffects.drawHubCap(canvas, 256f, 160f, 18f, Color.CYAN, Color.DKGRAY, Color.BLACK, 1f)
        } finally {
            bmp.recycle()
        }
    }
}
