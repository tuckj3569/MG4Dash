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
import app.mg4dash.ui.DriftGaugeThemes.NeedleStyle
import app.mg4dash.ui.DriftGaugeThemes.ResolvedTheme
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * What [DriftPowerGaugeView] and [ClassicDials] draw with: the textures of a dial's background, glowing strokes and the needles.
 * No blur filter, so that it is quick; textures and gradients are made once and kept.
 */
object DriftGaugeEffects {

    private const val TWO_PI = (PI * 2.0).toFloat()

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
     * Returns a repeating [BitmapShader] for the given [finish], or `null` for clean glass/OLED
     * finishes (`SMOKED_GLASS`, `OLED_PURE`) so the underlying radial well shines cleanly.
     */
    fun textureShader(finish: FaceFinish): BitmapShader? {
        val idx = finish.ordinal
        if (shaderBuilt[idx]) return shaderCache[idx]
        synchronized(shaderLock) {
            if (shaderBuilt[idx]) return shaderCache[idx]
            val bmp = when (finish) {
                FaceFinish.CARBON_WEAVE -> buildCarbonWeaveTile(64)
                FaceFinish.FORGED_CARBON -> buildForgedCarbonTile(96)
                FaceFinish.BRUSHED_ALLOY -> buildBrushedAlloyTile(96)
                FaceFinish.CRT_GRID -> buildCrtGridTile(32)
                FaceFinish.SMOKED_GLASS, FaceFinish.OLED_PURE -> null
            }
            val shader = bmp?.let {
                BitmapShader(it, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
            }
            shaderCache[idx] = shader
            shaderBuilt[idx] = true
            return shader
        }
    }

    /** Crisp 2×2 diagonal twill carbon weave with directional fiber sheen & bevel highlights. */
    private fun buildCarbonWeaveTile(size: Int): Bitmap {
        val px = IntArray(size * size)
        val cell = 8 // 8px per tow -> 32px full 2x2 twill period, tiles cleanly in 64px
        for (y in 0 until size) {
            for (x in 0 until size) {
                val tx = x / cell
                val ty = y / cell
                val lx = x % cell
                val ly = y % cell
                val phase = (tx + ty) and 3
                val warp = phase < 2
                // Normalized position across the tow (0..1)
                val across = if (warp) ly / (cell - 1f) else lx / (cell - 1f)
                val along = if (warp) lx / (cell - 1f) else ly / (cell - 1f)
                // Curved convex crown of carbon bundle + subtle edge trough
                val crown = sin(across * PI).toFloat()
                val microFiber = 0.90f + 0.10f * sin((along * 6f + across * 2f) * PI).toFloat()
                val bevel = if (across < 0.16f || across > 0.84f) 0.58f else 1f
                // Warp tows catch slightly brighter specular sheen than weft tows
                val base = if (warp) 26f + 34f * crown * microFiber else 12f + 21f * crown * microFiber
                val specular = if (warp && across in 0.25f..0.46f) 14f * (1f - abs(along - 0.38f) * 1.4f).coerceAtLeast(0f) else 0f
                val lum = (base * bevel + specular).toInt().coerceIn(8, 86)
                val b = (lum + 5).coerceAtMost(255)
                val g = (lum + 2).coerceAtMost(255)
                px[y * size + x] = Color.argb(145, lum, g, b)
            }
        }
        return Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888)
    }

    /** Deterministic tileable Voronoi/shard forged carbon flakes in dark graphite tones. */
    private fun buildForgedCarbonTile(size: Int): Bitmap {
        val count = 34
        val sx = FloatArray(count)
        val sy = FloatArray(count)
        val tone = IntArray(count)
        val ang = FloatArray(count)
        for (i in 0 until count) {
            sx[i] = hash01(i * 197 + 13) * size
            sy[i] = hash01(i * 353 + 29) * size
            tone[i] = 16 + (hash01(i * 613 + 7) * 46f).toInt()
            ang[i] = hash01(i * 887 + 41) * TWO_PI
        }
        val px = IntArray(size * size)
        val half = size * 0.5f
        for (y in 0 until size) {
            for (x in 0 until size) {
                var d1 = Float.MAX_VALUE
                var d2 = Float.MAX_VALUE
                var best = 0
                for (i in 0 until count) {
                    var dx = x - sx[i]
                    var dy = y - sy[i]
                    if (dx > half) dx -= size else if (dx < -half) dx += size
                    if (dy > half) dy -= size else if (dy < -half) dy += size
                    // Mild anisotropic stretch gives angular chopped-tow carbon shard feel
                    val ca = cos(ang[i])
                    val sa = sin(ang[i])
                    val rx = dx * ca - dy * sa
                    val ry = (dx * sa + dy * ca) * 1.38f
                    val dist = rx * rx + ry * ry
                    if (dist < d1) {
                        d2 = d1
                        d1 = dist
                        best = i
                    } else if (dist < d2) {
                        d2 = dist
                    }
                }
                val edgeDiff = sqrt(d2) - sqrt(d1)
                val edgeShadow = if (edgeDiff < 1.35f) 0.52f else 1f
                val rimHighlight = if (edgeDiff in 1.35f..2.6f && tone[best] > 42) 12 else 0
                val lum = (tone[best] * edgeShadow + rimHighlight).toInt().coerceIn(8, 88)
                val a = if (lum > 46) 150 else 118
                px[y * size + x] = Color.argb(a, lum, lum + 2, (lum + 6).coerceAtMost(255))
            }
        }
        return Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888)
    }

    /** Fine anisotropic horizontal brushed titanium/alloy hairlines. */
    private fun buildBrushedAlloyTile(size: Int): Bitmap {
        val px = IntArray(size * size)
        for (y in 0 until size) {
            val rowBase = 24f + hash01(y * 131 + 5) * 24f
            val rowPhase = hash01(y * 271 + 19) * size
            val brightStreak = if (hash01(y * 419 + 3) > 0.86f) 18f else 0f
            val darkStreak = if (hash01(y * 509 + 11) > 0.88f) -10f else 0f
            for (x in 0 until size) {
                val u = ((x + rowPhase) % size) / size
                val wave = sin(u * TWO_PI) * 5f + sin(u * TWO_PI * 3f + y * 0.4f) * 3f
                val grain = (hash01(x * 73 + y * 997) - 0.5f) * 7f
                val lum = (rowBase + brightStreak + darkStreak + wave + grain).toInt().coerceIn(10, 92)
                px[y * size + x] = Color.argb(122, lum, lum + 2, (lum + 5).coerceAtMost(255))
            }
        }
        return Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888)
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
            val scale = when (theme.faceFinish) {
                FaceFinish.CARBON_WEAVE -> 0.85f * d
                FaceFinish.FORGED_CARBON -> 1.0f * d
                FaceFinish.BRUSHED_ALLOY -> 1.0f * d
                FaceFinish.CRT_GRID -> 1.0f * d
                else -> 1.0f * d
            }
            tmpMatrix.setScale(scale, scale)
            finishShader.setLocalMatrix(tmpMatrix)
            texP.shader = finishShader
            texP.alpha = when (theme.faceFinish) {
                FaceFinish.CARBON_WEAVE -> 148
                FaceFinish.FORGED_CARBON -> 165
                FaceFinish.BRUSHED_ALLOY -> 126
                FaceFinish.CRT_GRID -> 132
                else -> 0
            }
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

    /** Multi-pass glowing rounded rectangle (handy for LED tach segments & active chips). */
    fun drawBloomRoundRect(
        canvas: Canvas,
        oval: RectF,
        cornerRadius: Float,
        color: Int,
        bloomStrength: Float = 0f,
    ) {
        val bloomMult = bloomStrength.coerceIn(0f, 1.5f) * 0.45f
        if (bloomMult > 0.04f) {
            val expandOuter = max(2f, cornerRadius * 0.7f + 2.5f)
            tmpRect.set(oval.left - expandOuter, oval.top - expandOuter, oval.right + expandOuter, oval.bottom + expandOuter)
            fillP.shader = null
            fillP.color = ColorUtils.setAlphaComponent(color, (36f * bloomMult).toInt().coerceIn(0, 86))
            canvas.drawRoundRect(tmpRect, cornerRadius + expandOuter * 0.5f, cornerRadius + expandOuter * 0.5f, fillP)

            val expandInner = max(1f, cornerRadius * 0.35f + 1f)
            tmpRect.set(oval.left - expandInner, oval.top - expandInner, oval.right + expandInner, oval.bottom + expandInner)
            fillP.color = ColorUtils.setAlphaComponent(color, (82f * bloomMult).toInt().coerceIn(0, 145))
            canvas.drawRoundRect(tmpRect, cornerRadius + expandInner * 0.5f, cornerRadius + expandInner * 0.5f, fillP)
        }
        fillP.shader = null
        fillP.color = color
        canvas.drawRoundRect(oval, cornerRadius, cornerRadius, fillP)
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Custom Motorsport Needle Geometry Renderers (All 5 NeedleStyles)
    // ─────────────────────────────────────────────────────────────────────────

    /**
     * Draws a full center-pivoting motorsport needle extending from `-tailR` to `+outerR`
     * at angle [angleRad] (standard Canvas screen radians: `0 = right`, `PI/2 = down`).
     */
    fun drawNeedle(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        outerR: Float,
        tailR: Float,
        angleRad: Float,
        coreColor: Int,
        glowColor: Int,
        style: NeedleStyle,
        density: Float = 1f,
    ) {
        drawNeedleSpan(canvas, cx, cy, startR = -tailR.coerceAtLeast(0f), endR = outerR, angleRad, coreColor, glowColor, style, density, isRim = false)
    }

    /**
     * Draws a rim-floating motorsport needle from [innerR] to [outerR] so the center digital
     * hero readout remains 100% unobstructed while showcasing the full custom [style] silhouette!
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
        style: NeedleStyle,
        density: Float = 1f,
    ) {
        drawNeedleSpan(canvas, cx, cy, startR = innerR, endR = outerR, angleRad, coreColor, glowColor, style, density, isRim = true)
    }

    /** False on the 7" cluster and on the classic dials: a needle without its halo. */
    var needleHalo = true
    private fun halo(color: Int, alpha: Int) = ColorUtils.setAlphaComponent(color, if (needleHalo) alpha else 0)

    private fun drawNeedleSpan(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        startR: Float,
        endR: Float,
        angleRad: Float,
        coreColor: Int,
        glowColor: Int,
        style: NeedleStyle,
        density: Float,
        isRim: Boolean,
    ) {
        val d = density.coerceAtLeast(0.75f)
        val deg = Math.toDegrees(angleRad.toDouble()).toFloat()
        val hotCore = ColorUtils.blendARGB(coreColor, Color.WHITE, 0.55f)
        val save = canvas.save()
        canvas.translate(cx, cy)
        canvas.rotate(deg)

        val len = (endR - startR).coerceAtLeast(4f)
        when (style) {
            NeedleStyle.CLASSIC_TAPER -> drawClassicTaper(canvas, startR, endR, len, d, coreColor, glowColor, hotCore, isRim)
            NeedleStyle.KATANA_BLADE -> drawKatanaBlade(canvas, startR, endR, len, d, coreColor, glowColor, hotCore, isRim)
            NeedleStyle.LASER_HALO -> drawLaserHalo(canvas, startR, endR, len, d, coreColor, glowColor, hotCore)
            NeedleStyle.SPLIT_HOLLOW -> drawSplitHollow(canvas, startR, endR, len, d, coreColor, glowColor, hotCore, isRim)
            NeedleStyle.TWIN_ARROW -> drawTwinArrow(canvas, startR, endR, len, d, coreColor, glowColor, hotCore, isRim)
            NeedleStyle.LONG_HAND -> drawHand(canvas, startR, endR, len, d, coreColor, ring = false)
            NeedleStyle.RING_HAND -> drawHand(canvas, startR, endR, len, d, coreColor, ring = true)
        }

        canvas.restoreToCount(save)
    }

    /** A hand of a watch or of an old car: plain, thin, its tail wider; [ring] near its tip. */
    private fun drawHand(c: Canvas, startR: Float, endR: Float, len: Float, d: Float, color: Int, ring: Boolean) {
        val base = 3.0f * d; val tip = 0.9f * d
        fillP.shader = null; fillP.color = color
        val hole = (len * 0.055f).coerceAtLeast(3.4f * d)
        val at = endR - len * 0.24f
        path.reset()
        path.moveTo(startR, -base); path.lineTo(if (ring) at - hole else endR, -tip); path.lineTo(if (ring) at - hole else endR, tip); path.lineTo(startR, base); path.close()
        c.drawPath(path, fillP)
        if (startR < 0f) c.drawRect(startR, -base * 1.7f, startR * 0.45f, base * 1.7f, fillP)
        if (ring) {
            strokeP.strokeWidth = 2.2f * d; strokeP.color = color
            c.drawCircle(at, 0f, hole, strokeP)
            path.reset(); path.moveTo(at + hole, -tip * 1.6f); path.lineTo(endR, -tip * 0.5f); path.lineTo(endR, tip * 0.5f); path.lineTo(at + hole, tip * 1.6f); path.close()
            c.drawPath(path, fillP)
        }
    }

    private fun drawClassicTaper(
        c: Canvas, startR: Float, endR: Float, len: Float, d: Float,
        coreColor: Int, glowColor: Int, hotCore: Int, isRim: Boolean,
    ) {
        val baseHalf = (if (isRim) 4.4f else 4.8f) * d
        val tipHalf = 0.7f * d

        // Multi-pass soft neon shadow/halo
        path.reset()
        path.moveTo(startR, -baseHalf)
        path.lineTo(endR, -tipHalf)
        path.lineTo(endR + 1.2f * d, 0f)
        path.lineTo(endR, tipHalf)
        path.lineTo(startR, baseHalf)
        path.close()

        strokeP.strokeJoin = Paint.Join.ROUND
        strokeP.strokeCap = Paint.Cap.ROUND
        strokeP.strokeWidth = 9.5f * d
        strokeP.color = halo(glowColor, 46)
        c.drawPath(path, strokeP)
        strokeP.strokeWidth = 4.6f * d
        strokeP.color = halo(glowColor, 108)
        c.drawPath(path, strokeP)

        // Primary needle body
        fillP.shader = null
        fillP.color = coreColor
        c.drawPath(path, fillP)

        // Subtle beveled lower dark flank for crisp 3D Defi realism
        path2.reset()
        path2.moveTo(startR, 0f)
        path2.lineTo(endR + 1.2f * d, 0f)
        path2.lineTo(endR, tipHalf)
        path2.lineTo(startR, baseHalf)
        path2.close()
        fillP.color = Color.argb(56, 0, 0, 0)
        c.drawPath(path2, fillP)

        // Glowing luminous spine
        strokeP.strokeWidth = 1.65f * d
        strokeP.color = hotCore
        c.drawLine(startR + len * 0.08f, 0f, endR, 0f, strokeP)

        // Crisp illuminated tip bead
        fillP.color = Color.WHITE
        c.drawCircle(endR, 0f, 1.45f * d, fillP)
    }

    private fun drawKatanaBlade(
        c: Canvas, startR: Float, endR: Float, len: Float, d: Float,
        coreColor: Int, glowColor: Int, hotCore: Int, isRim: Boolean,
    ) {
        val spineY = -(if (isRim) 2.2f else 2.6f) * d
        val bellyY = (if (isRim) 5.2f else 5.8f) * d
        val kissakiX = endR - len * 0.22f

        // Swept single-bevel Japanese katana silhouette
        path.reset()
        path.moveTo(startR, spineY)
        path.lineTo(endR - len * 0.08f, spineY * 0.45f)
        path.lineTo(endR + 2.2f * d, -spineY * 0.25f) // sharp swept tip (kissaki)
        path.lineTo(kissakiX, bellyY * 0.72f)
        path.quadTo(startR + len * 0.35f, bellyY, startR + len * 0.08f, bellyY * 0.78f)
        path.lineTo(startR, 0f)
        path.close()

        // Outer neon hamon glow along blade
        strokeP.strokeJoin = Paint.Join.ROUND
        strokeP.strokeWidth = 9.0f * d
        strokeP.color = halo(glowColor, 44)
        c.drawPath(path, strokeP)
        strokeP.strokeWidth = 4.2f * d
        strokeP.color = halo(glowColor, 102)
        c.drawPath(path, strokeP)

        // Dark brushed steel mune/body
        fillP.shader = null
        fillP.color = ColorUtils.blendARGB(coreColor, Color.rgb(18, 22, 28), 0.52f)
        c.drawPath(path, fillP)

        // Luminous razor cutting edge (ha)
        path2.reset()
        path2.moveTo(startR + len * 0.08f, bellyY * 0.78f)
        path2.quadTo(startR + len * 0.35f, bellyY, kissakiX, bellyY * 0.72f)
        path2.lineTo(endR + 2.2f * d, -spineY * 0.25f)
        strokeP.strokeCap = Paint.Cap.ROUND
        strokeP.strokeWidth = 2.4f * d
        strokeP.color = coreColor
        c.drawPath(path2, strokeP)
        strokeP.strokeWidth = 1.15f * d
        strokeP.color = ColorUtils.blendARGB(hotCore, Color.WHITE, 0.45f)
        c.drawPath(path2, strokeP)

        // Subtle tsuba guard tick near base
        if (!isRim) {
            strokeP.strokeWidth = 2.4f * d
            strokeP.color = hotCore
            c.drawLine(startR + len * 0.16f, spineY * 1.4f, startR + len * 0.16f, bellyY * 1.05f, strokeP)
        }
        // Tip flash glint
        fillP.color = Color.WHITE
        c.drawCircle(endR + 1.8f * d, -spineY * 0.22f, 1.35f * d, fillP)
    }

    private fun drawLaserHalo(
        c: Canvas, startR: Float, endR: Float, len: Float, d: Float,
        coreColor: Int, glowColor: Int, hotCore: Int,
    ) {
        strokeP.strokeCap = Paint.Cap.ROUND
        // 4-pass incandescent plasma beam bloom
        strokeP.strokeWidth = 15f * d
        strokeP.color = halo(glowColor, 26)
        c.drawLine(startR, 0f, endR, 0f, strokeP)

        strokeP.strokeWidth = 9.0f * d
        strokeP.color = halo(glowColor, 58)
        c.drawLine(startR, 0f, endR, 0f, strokeP)

        strokeP.strokeWidth = 4.6f * d
        strokeP.color = ColorUtils.setAlphaComponent(coreColor, 145)
        c.drawLine(startR, 0f, endR, 0f, strokeP)

        strokeP.strokeWidth = 2.1f * d
        strokeP.color = hotCore
        c.drawLine(startR, 0f, endR + 1f * d, 0f, strokeP)

        strokeP.strokeWidth = 1.05f * d
        strokeP.color = Color.WHITE
        c.drawLine(startR + len * 0.04f, 0f, endR + 1.2f * d, 0f, strokeP)

        // Diamond laser focus flare at the tip
        val flare = 5.4f * d
        fillP.shader = null
        fillP.color = halo(glowColor, 95)
        c.drawCircle(endR, 0f, flare * 1.15f, fillP)
        strokeP.strokeWidth = 1.2f * d
        strokeP.color = Color.WHITE
        c.drawLine(endR, -flare, endR, flare, strokeP)
        c.drawLine(endR - flare * 0.65f, 0f, endR + flare * 0.85f, 0f, strokeP)
        fillP.color = Color.WHITE
        c.drawCircle(endR, 0f, 1.8f * d, fillP)
    }

    private fun drawSplitHollow(
        c: Canvas, startR: Float, endR: Float, len: Float, d: Float,
        coreColor: Int, glowColor: Int, hotCore: Int, isRim: Boolean,
    ) {
        val outerHalf = (if (isRim) 4.8f else 5.4f) * d
        val innerHalf = (if (isRim) 2.2f else 2.5f) * d
        val convergeX = endR - len * 0.16f

        // Soft glowing core slot aura
        strokeP.strokeCap = Paint.Cap.ROUND
        strokeP.strokeWidth = 7.5f * d
        strokeP.color = halo(glowColor, 44)
        c.drawLine(startR, 0f, endR, 0f, strokeP)

        // Top rail
        path.reset()
        path.moveTo(startR, -outerHalf)
        path.lineTo(convergeX, -innerHalf * 0.92f)
        path.lineTo(endR + 1.5f * d, 0f)
        path.lineTo(convergeX, -innerHalf * 0.25f)
        path.lineTo(startR, -innerHalf)
        path.close()

        // Bottom rail
        path2.reset()
        path2.moveTo(startR, outerHalf)
        path2.lineTo(convergeX, innerHalf * 0.92f)
        path2.lineTo(endR + 1.5f * d, 0f)
        path2.lineTo(convergeX, innerHalf * 0.25f)
        path2.lineTo(startR, innerHalf)
        path2.close()

        // Outer neon stroke around both twin rails
        strokeP.strokeJoin = Paint.Join.ROUND
        strokeP.strokeWidth = 3.2f * d
        strokeP.color = halo(glowColor, 92)
        c.drawPath(path, strokeP)
        c.drawPath(path2, strokeP)

        fillP.shader = null
        fillP.color = coreColor
        c.drawPath(path, fillP)
        c.drawPath(path2, fillP)

        // Subtle glowing hollow core slot line
        strokeP.strokeWidth = 1.4f * d
        strokeP.color = ColorUtils.setAlphaComponent(hotCore, 210)
        c.drawLine(startR + len * 0.08f, 0f, convergeX, 0f, strokeP)

        // Bright nose bridge
        fillP.color = Color.WHITE
        c.drawCircle(endR + 1.2f * d, 0f, 1.5f * d, fillP)
    }

    private fun drawTwinArrow(
        c: Canvas, startR: Float, endR: Float, len: Float, d: Float,
        coreColor: Int, glowColor: Int, hotCore: Int, isRim: Boolean,
    ) {
        val wingHalf = (if (isRim) 6.4f else 7.2f) * d
        val shaftHalf = (if (isRim) 2.2f else 2.5f) * d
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
        strokeP.color = halo(glowColor, 46)
        c.drawPath(path, strokeP)
        strokeP.strokeWidth = 4.0f * d
        strokeP.color = halo(glowColor, 112)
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

    internal fun hash01(seed: Int): Float {
        var h = seed
        h = (h xor 61) xor (h ushr 16)
        h += (h shl 3)
        h = h xor (h ushr 4)
        h *= 0x27d4eb2d
        h = h xor (h ushr 15)
        return (h and 0x7FFFFFFF).toFloat() / 2147483647f
    }
}
