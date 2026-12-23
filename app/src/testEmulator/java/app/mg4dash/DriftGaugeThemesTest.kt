package app.mg4dash

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import app.mg4dash.ui.DriftGaugeEffects
import app.mg4dash.ui.DriftGaugeThemes
import app.mg4dash.ui.DriftGaugeThemes.FaceFinish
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

    @Test fun eachDrawnDialHasItsOwnLook() {
        val drawn = ModeLayout.entries.filter { !it.classic }
        for (l in ModeLayout.entries) assertEquals(l, DriftGaugeThemes.design(l).layout)
        assertEquals("a look each", drawn.size, drawn.map { DriftGaugeThemes.design(it).wellTop }.toSet().size)
    }

    @Test fun lerpInterpolatesCleanlyAndSnapsDiscreteEnumsAtHalf() {
        val a = DriftGaugeThemes.design(ModeLayout.SNOW_DIAL)
        val b = DriftGaugeThemes.design(ModeLayout.CUSTOM_DRIFT)

        assertNotEquals(a.layout, b.layout)
        assertNotEquals(a.needleStyle, b.needleStyle)
        assertNotEquals(a.faceFinish, b.faceFinish)

        assertEquals(a, DriftGaugeThemes.lerp(a, b, 0f))
        assertEquals(a, DriftGaugeThemes.lerp(a, b, -0.5f))
        assertEquals(b, DriftGaugeThemes.lerp(a, b, 1f))
        assertEquals(b, DriftGaugeThemes.lerp(a, b, 2f))

        val before = DriftGaugeThemes.lerp(a, b, 0.49f)
        assertEquals(a.layout, before.layout)
        assertEquals(a.needleStyle, before.needleStyle)
        assertEquals(a.faceFinish, before.faceFinish)

        val mid = DriftGaugeThemes.lerp(a, b, 0.5f)
        assertEquals(b.layout, mid.layout)
        assertEquals(b.needleStyle, mid.needleStyle)
        assertEquals(b.faceFinish, mid.faceFinish)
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

        assertTrue(DriftGaugeThemes.sameVisuals(a, a.copy()))
        assertFalse(DriftGaugeThemes.sameVisuals(a, a.copy(accent = a.accent xor 0x001100)))
    }

    @Test fun everyFinishAndNeedleIsDrawn() {
        val bmp = Bitmap.createBitmap(512, 320, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val bounds = RectF(0f, 0f, 512f, 320f)
        val base = DriftGaugeThemes.design(ModeLayout.CUSTOM_DRIFT)

        try {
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
                    theme = base.copy(faceFinish = finish),
                    powerFrac = 0.8f,
                    redlineAmt = 0.6f,
                    density = 1f,
                )
            }

            for (style in NeedleStyle.entries) {
                DriftGaugeEffects.drawNeedle(canvas, 256f, 160f, 120f, 22f, 0.4f, Color.WHITE, Color.CYAN, style, 1f)
                DriftGaugeEffects.drawRimNeedle(canvas, 256f, 160f, 68f, 120f, -0.5f, Color.WHITE, Color.MAGENTA, style, 1f)
            }
        } finally {
            bmp.recycle()
        }
    }
}
