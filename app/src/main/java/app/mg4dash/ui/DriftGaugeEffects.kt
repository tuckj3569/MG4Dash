package app.mg4dash.ui

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import androidx.core.graphics.ColorUtils
import app.mg4dash.ui.DriftGaugeThemes.FaceFinish
import app.mg4dash.ui.DriftGaugeThemes.ResolvedTheme
import kotlin.math.abs
import kotlin.math.max

/**
 * What [DriftPowerGaugeView] and [ClassicDials] draw with: the textures of a dial's background, glowing strokes and the needles.
 * No blur filter, so that it is quick; textures and gradients are made once and kept.
 */
object DriftGaugeEffects {

    // Cached procedural face textures keyed by FaceFinish ordinal.
    private val shaderCache = arrayOfNulls<BitmapShader>(FaceFinish.entries.size)
    private val shaderBuilt = BooleanArray(FaceFinish.entries.size)
    private val shaderLock = Any()

    // Shared zero-GC scratch paints/geometry (main UI thread).
    private val fillP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokeP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val texP = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { style = Paint.Style.FILL }
    private val lineP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val path = Path()
    private val path2 = Path()
    private val clipPath = Path()
    private val tmpRect = RectF()
    private val tmpMatrix = Matrix()

    // Cached ambient radial glow state so we don't recreate RadialGradient when geometry/color match.
    private var lastGlowCx = Float.NaN
    private var lastGlowCy = Float.NaN
    private var lastGlowR = Float.NaN
    private var lastGlowColor = 0
    private var cachedAmbientShader: RadialGradient? = null

    // Cached top glass sheen gradient.
    private var lastSheenTop = Float.NaN
    private var lastSheenH = Float.NaN
    private var cachedSheenShader: LinearGradient? = null

    // ─────────────────────────────────────────────────────────────────────────
    // Procedural Face Finish BitmapShader Cache
    // ─────────────────────────────────────────────────────────────────────────

    /**
     * Returns a repeating [BitmapShader] for the given [finish], or `null` for the clean one
     * (`OLED_PURE`) so the underlying radial well shines cleanly.
     */
    fun textureShader(finish: FaceFinish): BitmapShader? {
        val idx = finish.ordinal
        if (shaderBuilt[idx]) return shaderCache[idx]
        synchronized(shaderLock) {
            if (shaderBuilt[idx]) return shaderCache[idx]
            val bmp = when (finish) {
                FaceFinish.CRT_GRID -> buildCrtGridTile(32)
                FaceFinish.OLED_PURE -> null
            }
            val shader = bmp?.let {
                BitmapShader(it, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
            }
            shaderCache[idx] = shader
            shaderBuilt[idx] = true
            return shader
        }
    }

    /** Subtle CRT aperture-grille phosphor dot micro-grid texture. */
    private fun buildCrtGridTile(size: Int): Bitmap {
        val px = IntArray(size * size)
        for (y in 0 until size) {
            val scan = y % 4 == 0
            for (x in 0 until size) {
                val triad = x % 3
                val gridLine = (x % 8 == 0) || (y % 8 == 0)
                if (scan) {
                    px[y * size + x] = Color.argb(90, 2, 4, 6)
                } else if (gridLine) {
                    px[y * size + x] = Color.argb(56, 36, 56, 68)
                } else {
                    val r = if (triad == 0) 26 else 6
                    val g = if (triad == 1) 28 else 8
                    val b = if (triad == 2) 32 else 10
                    px[y * size + x] = Color.argb(38, r, g, b)
                }
            }
        }
        return Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888)
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Cockpit Face Overlay (Finish + Glow + Scanlines + Grid + Vignette)
    // ─────────────────────────────────────────────────────────────────────────

    /**
     * Renders the complete layered cockpit surface treatment clipped to `rect`/`cornerRadius`:
     *  1. Procedural [FaceFinish] texture tile shader.
     *  2. Reactive radial ambient glow inside the well.
     *  3. Subtle micro-grid (`theme.gridAlpha`).
     *  4. Subtle CRT scanlines (`theme.scanlineAlpha`).
     *  5. Redline edge vignette (`theme.vignettePulse * redlineAmt`).
     *  6. Curved smoked-glass top specular reflection.
     */
    fun drawFaceOverlay(
        canvas: Canvas,
        rect: RectF,
        cornerRadius: Float,
        theme: ResolvedTheme,
        powerFrac: Float,
        redlineAmt: Float,
        density: Float = 1f,
    ) {
        if (rect.width() <= 1f || rect.height() <= 1f) return
        val pFrac = powerFrac.coerceIn(0f, 1.35f)
        val rAmt = redlineAmt.coerceIn(0f, 1f)
        val d = density.coerceAtLeast(0.75f)

        clipPath.reset()
        clipPath.addRoundRect(rect, cornerRadius, cornerRadius, Path.Direction.CW)
        val save = canvas.save()
        canvas.clipPath(clipPath)

        // 1. Procedural face finish shader
        val finishShader = textureShader(theme.faceFinish)
        if (finishShader != null) {
            tmpMatrix.reset()
            tmpMatrix.setScale(d, d)
            finishShader.setLocalMatrix(tmpMatrix)
            texP.shader = finishShader
            texP.alpha = 132
            canvas.drawRect(rect, texP)
        }

        // 2. Reactive ambient radial bloom inside the well (kept whisper-subtle on a clean OLED face)
        val isMinimalClean = theme.faceFinish == FaceFinish.OLED_PURE &&
            theme.scanlineAlpha <= 0.005f &&
            theme.gridAlpha <= 0.005f
        val cx = rect.centerX()
        val cy = rect.centerY()
        val glowR = max(rect.width(), rect.height()) * 0.68f
        val glowBaseColor = if (rAmt > 0.35f) {
            ColorUtils.blendARGB(theme.wellAmbient, theme.redline, (rAmt - 0.35f) * 0.85f)
        } else {
            theme.wellAmbient
        }
        val bloom = (0.65f + 0.35f * theme.bloomStrength).coerceIn(0.4f, 1.45f)
        val glowAlpha = if (isMinimalClean) {
            ((22f + 22f * pFrac) * bloom).toInt().coerceIn(0, 62)
        } else {
            ((44f + 42f * pFrac + 48f * rAmt) * bloom).toInt().coerceIn(0, 145)
        }
        if (glowAlpha > 2) {
            if (cachedAmbientShader == null || lastGlowCx != cx || lastGlowCy != cy ||
                lastGlowR != glowR || lastGlowColor != glowBaseColor
            ) {
                lastGlowCx = cx
                lastGlowCy = cy
                lastGlowR = glowR
                lastGlowColor = glowBaseColor
                cachedAmbientShader = RadialGradient(
                    cx, cy, glowR,
                    intArrayOf(
                        ColorUtils.setAlphaComponent(glowBaseColor, 170),
                        ColorUtils.setAlphaComponent(glowBaseColor, 58),
                        Color.TRANSPARENT,
                    ),
                    floatArrayOf(0f, 0.52f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
            fillP.shader = cachedAmbientShader
            fillP.alpha = glowAlpha
            canvas.drawRect(rect, fillP)
            fillP.shader = null
            fillP.alpha = 255
        }

        // 3. Subtle technical cockpit grid
        if (theme.gridAlpha > 0.005f) {
            val gridA = (theme.gridAlpha * 255f * 0.72f).toInt().coerceIn(0, 130)
            if (gridA > 2) {
                lineP.color = ColorUtils.setAlphaComponent(theme.accent, gridA)
                lineP.strokeWidth = max(0.75f, 0.8f * d)
                val step = max(14f, 24f * d)
                var gx = rect.left + step
                while (gx < rect.right) {
                    canvas.drawLine(gx, rect.top, gx, rect.bottom, lineP)
                    gx += step
                }
                var gy = rect.top + step
                while (gy < rect.bottom) {
                    canvas.drawLine(rect.left, gy, rect.right, gy, lineP)
                    gy += step
                }
            }
        }

        // 4. Subtle CRT scanlines
        if (theme.scanlineAlpha > 0.005f) {
            val scanA = (theme.scanlineAlpha * 255f).toInt().coerceIn(0, 110)
            if (scanA > 2) {
                lineP.color = Color.argb(scanA, 0, 0, 0)
                val step = max(3f, 3.2f * d)
                lineP.strokeWidth = max(1f, 1.25f * d)
                var sy = rect.top + step * 0.5f
                while (sy < rect.bottom) {
                    canvas.drawLine(rect.left, sy, rect.right, sy, lineP)
                    sy += step
                }
            }
        }

        // 5. Redline edge vignette
        if (theme.vignettePulse > 0.005f && rAmt > 0.01f) {
            val intensity = (theme.vignettePulse * rAmt * 0.62f).coerceIn(0f, 1f)
            val baseA = (intensity * 165f).toInt().coerceIn(0, 190)
            if (baseA > 2) {
                strokeP.strokeCap = Paint.Cap.ROUND
                strokeP.strokeJoin = Paint.Join.ROUND
                // 3 nested translucent border passes produce a buttery additive redline glow
                strokeP.strokeWidth = 22f * d
                strokeP.color = ColorUtils.setAlphaComponent(theme.redline, (baseA * 0.24f).toInt())
                canvas.drawRoundRect(rect, cornerRadius, cornerRadius, strokeP)
                strokeP.strokeWidth = 10f * d
                strokeP.color = ColorUtils.setAlphaComponent(theme.redline, (baseA * 0.44f).toInt())
                canvas.drawRoundRect(rect, cornerRadius, cornerRadius, strokeP)
                strokeP.strokeWidth = 3f * d
                strokeP.color = ColorUtils.setAlphaComponent(
                    ColorUtils.blendARGB(theme.redline, Color.WHITE, 0.28f),
                    (baseA * 0.80f).toInt(),
                )
                canvas.drawRoundRect(rect, cornerRadius, cornerRadius, strokeP)
            }
        }

        // 6. Crisp curved smoked-glass upper sheen (very subtle on OLED_PURE)
        val sheenH = rect.height() * 0.38f
        if (cachedSheenShader == null || lastSheenTop != rect.top || lastSheenH != sheenH) {
            lastSheenTop = rect.top
            lastSheenH = sheenH
            cachedSheenShader = LinearGradient(
                0f, rect.top, 0f, rect.top + sheenH,
                Color.argb(30, 255, 255, 255),
                Color.TRANSPARENT,
                Shader.TileMode.CLAMP,
            )
        }
        fillP.shader = cachedSheenShader
        fillP.alpha = when {
            isMinimalClean -> 85
            theme.faceFinish == FaceFinish.OLED_PURE -> 120
            else -> 255
        }
        tmpRect.set(rect.left, rect.top, rect.right, rect.top + sheenH)
        canvas.drawRect(tmpRect, fillP)
        fillP.shader = null
        fillP.alpha = 255

        canvas.restoreToCount(save)
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Multi-Pass Additive-Feel Neon Bloom Helpers (Robolectric-Safe)
    // ─────────────────────────────────────────────────────────────────────────

    /**
     * Draws a crisp arc, wrapped in 3 layered translucent halo strokes as strong as [bloomStrength]; 0: none.
     */
    fun drawBloomArc(
        canvas: Canvas,
        oval: RectF,
        startAngle: Float,
        sweepAngle: Float,
        strokeWidth: Float,
        color: Int,
        bloomStrength: Float = 0f,
        strokeCap: Paint.Cap = Paint.Cap.BUTT,
    ) {
        if (abs(sweepAngle) < 0.05f || strokeWidth <= 0f) return
        strokeP.strokeCap = strokeCap
        val bloomMult = bloomStrength.coerceIn(0f, 1.5f) * 0.45f
        if (bloomMult > 0.04f) {
            // Outer soft haze
            strokeP.strokeWidth = strokeWidth * (2.65f + bloomMult * 0.35f)
            strokeP.color = ColorUtils.setAlphaComponent(color, (26f * bloomMult).toInt().coerceIn(0, 75))
            canvas.drawArc(oval, startAngle, sweepAngle, false, strokeP)

            // Mid neon halo
            strokeP.strokeWidth = strokeWidth * (1.75f + bloomMult * 0.18f)
            strokeP.color = ColorUtils.setAlphaComponent(color, (56f * bloomMult).toInt().coerceIn(0, 125))
            canvas.drawArc(oval, startAngle, sweepAngle, false, strokeP)

            // Tight bright corona
            strokeP.strokeWidth = strokeWidth * 1.24f
            strokeP.color = ColorUtils.setAlphaComponent(color, (96f * bloomMult).toInt().coerceIn(0, 175))
            canvas.drawArc(oval, startAngle, sweepAngle, false, strokeP)
        }
        // Crisp primary arc core
        strokeP.strokeWidth = strokeWidth
        strokeP.color = color
        canvas.drawArc(oval, startAngle, sweepAngle, false, strokeP)

        // Inner hot specular filament for unmistakable arcade neon tube glow
        if (bloomMult > 0.55f && strokeWidth >= 2.2f) {
            strokeP.strokeWidth = (strokeWidth * 0.32f).coerceAtLeast(1f)
            strokeP.color = ColorUtils.setAlphaComponent(
                ColorUtils.blendARGB(color, Color.WHITE, 0.58f),
                (115f * (bloomMult - 0.3f)).toInt().coerceIn(0, 195),
            )
            canvas.drawArc(oval, startAngle, sweepAngle, false, strokeP)
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    // The arcade cockpit's needle
    // ─────────────────────────────────────────────────────────────────────────

    /**
     * Draws a rim-floating motorsport needle from [innerR] to [outerR] so the center digital
     * hero readout remains 100% unobstructed.
     */
    fun drawRimNeedle(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        innerR: Float,
        outerR: Float,
        angleRad: Float,
        coreColor: Int,
        glowColor: Int,
        density: Float = 1f,
    ) {
        val d = density.coerceAtLeast(0.75f)
        val save = canvas.save()
        canvas.translate(cx, cy)
        canvas.rotate(Math.toDegrees(angleRad.toDouble()).toFloat())
        drawTwinArrow(canvas, innerR, outerR, (outerR - innerR).coerceAtLeast(4f), d, coreColor, glowColor, ColorUtils.blendARGB(coreColor, Color.WHITE, 0.55f))
        canvas.restoreToCount(save)
    }

    private fun drawTwinArrow(
        c: Canvas, startR: Float, endR: Float, len: Float, d: Float,
        coreColor: Int, glowColor: Int, hotCore: Int,
    ) {
        val wingHalf = 6.4f * d
        val shaftHalf = 2.2f * d
        val headBack = endR - len * 0.42f
        val notchX = headBack + len * 0.14f

        // Forward-swept aggressive dart/chevron arrowhead
        path.reset()
        path.moveTo(endR + 2f * d, 0f)
        path.lineTo(headBack, -wingHalf)
        path.lineTo(notchX, -shaftHalf)
        path.lineTo(startR, -shaftHalf * 0.85f)
        path.lineTo(startR + len * 0.08f, 0f)
        path.lineTo(startR, shaftHalf * 0.85f)
        path.lineTo(notchX, shaftHalf)
        path.lineTo(headBack, wingHalf)
        path.close()

        // Glow halo
        strokeP.strokeJoin = Paint.Join.MITER
        strokeP.strokeWidth = 8.5f * d
        strokeP.color = ColorUtils.setAlphaComponent(glowColor, 46)
        c.drawPath(path, strokeP)
        strokeP.strokeWidth = 4.0f * d
        strokeP.color = ColorUtils.setAlphaComponent(glowColor, 112)
        c.drawPath(path, strokeP)

        fillP.shader = null
        fillP.color = coreColor
        c.drawPath(path, fillP)

        // Inner rear stabilizer chevron (second arrow echo!)
        val tailFinX = startR + len * 0.24f
        path2.reset()
        path2.moveTo(tailFinX + 4f * d, 0f)
        path2.lineTo(tailFinX - 4f * d, -wingHalf * 0.72f)
        path2.lineTo(tailFinX - 1f * d, 0f)
        path2.lineTo(tailFinX - 4f * d, wingHalf * 0.72f)
        path2.close()
        fillP.color = ColorUtils.setAlphaComponent(hotCore, 200)
        c.drawPath(path2, fillP)

        // Glowing spine vein
        strokeP.strokeCap = Paint.Cap.ROUND
        strokeP.strokeWidth = 1.6f * d
        strokeP.color = hotCore
        c.drawLine(startR + len * 0.14f, 0f, endR + 0.5f * d, 0f, strokeP)

        fillP.color = Color.WHITE
        c.drawCircle(endR + 1.5f * d, 0f, 1.35f * d, fillP)
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Deterministic Utils
    // ─────────────────────────────────────────────────────────────────────────

}
