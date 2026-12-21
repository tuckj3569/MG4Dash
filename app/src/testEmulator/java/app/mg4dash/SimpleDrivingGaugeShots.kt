package app.mg4dash

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import android.view.View
import android.view.ViewGroup
import app.mg4dash.SimpleHomeBench.all
import app.mg4dash.SimpleHomeBench.home
import app.mg4dash.ui.DriftGaugeMath.DriftGaugeTelemetry
import app.mg4dash.ui.DriftGaugeMath.GaugeConsSource
import app.mg4dash.ui.DriftGaugeMath.GaugeStyle
import app.mg4dash.ui.SimpleDrivingPage
import app.mg4dash.ui.SimplePages.Page
import org.junit.Before
import org.junit.Test
import org.junit.experimental.categories.Category
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Generates high-resolution 1920x720 screenshots of all 4 Drift Power Gauge faces
 * (HV OFF & ON, Dark/Light, Soft/Classic, boost & regen) in app/build/screenshots/drift-gauge/.
 */
@Category(Screenshot::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [28], qualifiers = "en-w1920dp-h720dp-land-mdpi")
class SimpleDrivingGaugeShots {
    private val bench = SimpleHomeBench
    private val dir = File("build/screenshots/drift-gauge").apply { mkdirs() }

    private val cover: Bitmap by lazy {
        val n = 720
        val b = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(
            0f, 0f, n.toFloat(), n.toFloat(),
            intArrayOf(0xFF0E1330.toInt(), 0xFF7B2B88.toInt(), 0xFFFF8E53.toInt()),
            null, Shader.TileMode.CLAMP,
        )
        c.drawRect(0f, 0f, n.toFloat(), n.toFloat(), p)
        p.shader = null
        p.color = 0xFFFFE5A8.toInt()
        c.drawCircle(n * 0.62f, n * 0.4f, n * 0.16f, p)
        b
    }

    @Before fun fresh() = bench.reset()

    private fun clip(root: View, bmp: Bitmap, ground: Bitmap) {
        fun walk(v: View) {
            if (v.visibility != View.VISIBLE || v.width == 0 || v.alpha == 0f) return
            if (v.clipToOutline) {
                val o = android.graphics.Outline().also { v.outlineProvider?.getOutline(v, it) }
                val r = android.graphics.Rect()
                if (o.getRect(r) && o.radius > 0) {
                    val at = IntArray(2).also { v.getLocationInWindow(it) }
                    val piece = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
                    val c = Canvas(piece)
                    val p = Paint(Paint.ANTI_ALIAS_FLAG)
                    c.drawRoundRect(0f, 0f, v.width.toFloat(), v.height.toFloat(), o.radius, o.radius, p)
                    p.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
                    c.drawBitmap(bmp, -at[0].toFloat(), -at[1].toFloat(), p)
                    val out = Canvas(bmp)
                    out.save()
                    out.clipRect(at[0], at[1], at[0] + v.width, at[1] + v.height)
                    out.drawBitmap(ground, 0f, 0f, null)
                    out.restore()
                    out.drawBitmap(piece, at[0].toFloat(), at[1].toFloat(), null)
                }
            }
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(root)
    }

    private fun save(a: MainActivity, name: String) {
        bench.idle()
        bench.layout(a)
        val bmp = Bitmap.createBitmap(1920, 720, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLACK) }
        a.window.decorView.draw(Canvas(bmp))
        val ground = Bitmap.createBitmap(1920, 720, Bitmap.Config.ARGB_8888).apply { eraseColor(bmp.getPixel(1916, 1)) }
        clip(a.window.decorView, bmp, ground)
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
        ground.recycle()
    }

    private fun openPage(
        themeStyle: Int,
        light: Boolean,
        gaugeStyle: GaugeStyle,
        hv: Boolean,
        boost: Boolean = true,
        unit: Int = 2,
    ): MainActivity {
        bench.reset()
        val a = bench.open(themeStyle, light) {
            putInt("simple_start", Page.DRIVING.ordinal)
            putInt("simple_gauge_style", gaugeStyle.id)
            putBoolean("simple_gauge_hv", hv)
            putInt("simple_gauge_unit", unit)
            putBoolean("simple_gauge_sweep", false)
            putInt("battery_model", 64)
        }
        bench.car.value = bench.car.value.copy(driveMode = 4, regenLevel = 2, speedKmh = 84f)
        bench.play(cover)
        val page = all(home(a).pane.view).filterIsInstance<SimpleDrivingPage>().single()
        if (boost) {
            page.gauge.setSnapshotForTest(
                DriftGaugeTelemetry(
                    kw = 128f,
                    volts = 374.2f,
                    amps = 342f,
                    consPer100 = 22.8f,
                    tripAvgPer100 = 15.6f,
                    consSource = GaugeConsSource.INSTANT,
                    speedKmh = 84f,
                ),
                holdDrawKw = 144f,
                peakDrawKw = 144f,
                minVolts = 366f,
                restVolts = 398f,
            )
        } else {
            page.gauge.setSnapshotForTest(
                DriftGaugeTelemetry(
                    kw = -41.5f,
                    volts = 408.6f,
                    amps = -102f,
                    consPer100 = -9.4f,
                    tripAvgPer100 = 15.6f,
                    consSource = GaugeConsSource.INSTANT,
                    speedKmh = 68f,
                ),
                holdRegenKw = 46f,
                peakDrawKw = 132f,
                peakRegenKw = 46f,
                minVolts = 374f,
                restVolts = 398f,
            )
        }
        return a
    }

    @Test fun softDarkAllFaces() {
        for (gs in GaugeStyle.entries) {
            val tag = gs.name.lowercase()
            save(openPage(2, false, gs, hv = false), "${tag}_hv_off_soft_dark")
            save(openPage(2, false, gs, hv = true), "${tag}_hv_on_soft_dark")
        }
    }

    @Test fun softLightAndClassicDark() {
        for (gs in GaugeStyle.entries) {
            val tag = gs.name.lowercase()
            save(openPage(2, true, gs, hv = true), "${tag}_hv_on_soft_light")
            save(openPage(1, false, gs, hv = true), "${tag}_hv_on_classic_dark")
        }
    }

    @Test fun regenShowcases() {
        save(openPage(2, false, GaugeStyle.DEFI_DIAL, hv = true, boost = false), "dial_regen_soft_dark")
        save(openPage(2, false, GaugeStyle.LED_TACH, hv = true, boost = false), "tach_regen_soft_dark")
    }
}
