/* Copyright (C) 2026 The ArkUI Project; SPDX-License-Identifier: Apache-2.0 */
@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package org.arkui.assistant

import android.content.Context
import android.database.ContentObserver
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.SurfaceControl
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Surface
import androidx.compose.material3.contentColorFor
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import java.util.LinkedHashMap
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Matches ArkUI's frosted surface proportions (Launcher LiveFrostedBackdrop / FrostedSurfaceDrawable):
 * airy dynamic tint, crisp 0.5dp luminous rim, zero drop-shadow mud behind translucent glass.
 */
internal object AssistantGlassDefaults {
    val PillBlurRadius = 32.dp
    val SheetBlurRadius = 44.dp
    val AmbientProgressiveRadius = 38.dp
    val VoiceProgressiveRadius = 54.dp
}

internal enum class FrostedTone {
    Sheet,
    Card,
    Pill,
}

internal val LocalAssistantBlur = staticCompositionLocalOf<AssistantBlurController?> { null }
internal val LocalBlurEnabled = staticCompositionLocalOf { false }
internal val LocalAdvancedMaterialEnabled = staticCompositionLocalOf { true }

@Composable
internal fun AssistantTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val dark = isSystemInDarkTheme()
    val colors = remember(context, dark) {
        if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    }
    MaterialExpressiveTheme(
        colorScheme = colors,
        motionScheme = MotionScheme.expressive(),
        content = content,
    )
}

/** Boost muted wallpaper seeds slightly so wake glow and voice aura stay luminous and expressive. */
internal fun harmonizeGlowColor(color: Color, minSaturation: Float = 0.68f, minValue: Float = 0.94f): Color {
    val hsv = FloatArray(3)
    AndroidColor.colorToHSV(color.toArgb(), hsv)
    hsv[1] = maxOf(hsv[1], minSaturation).coerceAtMost(0.95f)
    hsv[2] = maxOf(hsv[2], minValue).coerceAtMost(1f)
    return Color(AndroidColor.HSVToColor(hsv))
}

internal data class GlowPalette(val primary: Color, val secondary: Color, val tertiary: Color)

@Composable
internal fun rememberGlowPalette(): GlowPalette {
    val scheme = MaterialTheme.colorScheme
    return remember(scheme.primary, scheme.tertiary, scheme.secondary) {
        GlowPalette(
            primary = harmonizeGlowColor(scheme.primary, minSaturation = 0.76f, minValue = 0.96f),
            secondary = harmonizeGlowColor(scheme.tertiary, minSaturation = 0.72f, minValue = 0.98f),
            tertiary = harmonizeGlowColor(scheme.secondary, minSaturation = 0.60f, minValue = 0.92f),
        )
    }
}

internal fun ColorScheme.frostedContainerColor(
    tone: FrostedTone,
    blurEnabled: Boolean,
    advancedMaterial: Boolean = false,
): Color {
    val dark = background.luminance() < 0.5f
    if (!blurEnabled) {
        return when (tone) {
            FrostedTone.Sheet -> surfaceContainerLow.copy(alpha = 0.97f)
            FrostedTone.Card, FrostedTone.Pill -> surfaceContainerHigh.copy(alpha = 0.96f)
        }
    }
    return when (tone) {
        FrostedTone.Sheet -> surfaceContainerLow.copy(
            alpha = if (dark) (if (advancedMaterial) 0.56f else 0.76f) else (if (advancedMaterial) 0.48f else 0.70f),
        )
        FrostedTone.Card -> surfaceContainerLow.copy(
            alpha = if (dark) (if (advancedMaterial) 0.48f else 0.72f) else (if (advancedMaterial) 0.40f else 0.64f),
        )
        FrostedTone.Pill -> surfaceContainerLowest.copy(
            alpha = if (dark) (if (advancedMaterial) 0.44f else 0.70f) else (if (advancedMaterial) 0.36f else 0.62f),
        )
    }
}

internal fun ColorScheme.frostedInnerContainerColor(blurEnabled: Boolean): Color {
    val dark = background.luminance() < 0.5f
    return if (blurEnabled) {
        surfaceContainerHighest.copy(alpha = if (dark) 0.42f else 0.52f)
    } else {
        surfaceContainerHigh
    }
}

internal fun ColorScheme.frostedBorder(blurEnabled: Boolean, emphasized: Boolean = false): BorderStroke {
    val dark = background.luminance() < 0.5f
    if (!blurEnabled) {
        return BorderStroke(
            width = 0.75.dp,
            color = outlineVariant.copy(alpha = if (emphasized) 0.60f else 0.40f),
        )
    }
    val top = if (dark) {
        Color.White.copy(alpha = if (emphasized) 0.22f else 0.14f)
    } else {
        Color.White.copy(alpha = if (emphasized) 0.68f else 0.46f)
    }
    val bottom = if (dark) {
        Color.White.copy(alpha = if (emphasized) 0.10f else 0.05f)
    } else {
        Color.White.copy(alpha = if (emphasized) 0.28f else 0.16f)
    }
    return BorderStroke(
        width = 0.5.dp,
        brush = Brush.verticalGradient(listOf(top, bottom)),
    )
}

internal data class BlurSurfaceEntry(
    var coordinates: LayoutCoordinates,
    val radiusPx: Float,
    val tlPx: Float,
    val trPx: Float,
    val blPx: Float,
    val brPx: Float,
    val useOverlayStrength: Boolean,
    val alphaProvider: () -> Float,
)

/**
 * Coordinates cross-window SurfaceFlinger blur regions for every frosted Compose surface and the
 * smooth bottom progressive backdrop ramp in one frame-synchronized Transaction.
 */
internal class AssistantBlurController {
    var blurEnabled by mutableStateOf(false)
        internal set
    var advancedMaterialEnabled by mutableStateOf(true)
        internal set

    private val entries = LinkedHashMap<Any, BlurSurfaceEntry>()
    private var view: AssistantBackdropView? = null
    internal var overlayStrength = 0f
        private set
    internal var voiceMode = false
        private set
    internal var ambientStrength = 1f
        private set
    internal var scrimColor = 0
        private set
    internal var bottomInset = 0
        private set

    fun attach(backdrop: AssistantBackdropView) {
        view = backdrop
        backdrop.invalidate()
    }

    fun detach(backdrop: AssistantBackdropView) {
        if (view === backdrop) view = null
    }

    fun setOverlayStrength(value: Float) {
        val clamped = value.coerceIn(0f, 1f)
        if (overlayStrength == clamped) return
        overlayStrength = clamped
        view?.invalidate()
    }

    /**
     * Configures the bottom progressive bokeh ramp: active in compact & voice modes to melt
     * underlying dock/app clutter smoothly, and faded out when the expanded frosted sheet covers it.
     */
    fun configureBackdrop(voice: Boolean, ambientStrength: Float, color: Int, bottomInset: Int) {
        val clamped = ambientStrength.coerceIn(0f, 1f)
        if (voiceMode == voice && this.ambientStrength == clamped &&
            scrimColor == color && this.bottomInset == bottomInset) return
        voiceMode = voice
        this.ambientStrength = clamped
        scrimColor = color
        this.bottomInset = bottomInset
        view?.invalidate()
    }

    fun register(token: Any, entry: BlurSurfaceEntry) {
        entries[token] = entry
        view?.invalidate()
    }

    fun unregister(token: Any) {
        if (entries.remove(token) != null) view?.invalidate()
    }

    fun clear() {
        entries.clear()
        overlayStrength = 0f
        voiceMode = false
        ambientStrength = 0f
        view?.invalidate()
    }

    internal fun activeEntries(): Collection<BlurSurfaceEntry> = entries.values
}

/**
 * Registers a Compose surface's live transformed bounds as a rounded-corner SurfaceFlinger blur
 * region, staying aligned during springs, drags, and IME insets without triggering recomposition.
 */
internal fun Modifier.assistantBlurRegion(
    topStart: Dp,
    topEnd: Dp = topStart,
    bottomEnd: Dp = topStart,
    bottomStart: Dp = topStart,
    radius: Dp = AssistantGlassDefaults.PillBlurRadius,
    enabled: Boolean = true,
    useOverlayStrength: Boolean = true,
    alpha: () -> Float = { 1f },
): Modifier = composed {
    val controller = LocalAssistantBlur.current
    if (controller == null || !enabled) return@composed this
    val token = remember { Any() }
    val density = LocalDensity.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val radiusPx = with(density) { radius.toPx() }
    val tlPx = with(density) { (if (rtl) topEnd else topStart).toPx() }
    val trPx = with(density) { (if (rtl) topStart else topEnd).toPx() }
    val blPx = with(density) { (if (rtl) bottomEnd else bottomStart).toPx() }
    val brPx = with(density) { (if (rtl) bottomStart else bottomEnd).toPx() }
    DisposableEffect(controller, token) {
        onDispose { controller.unregister(token) }
    }
    this.onGloballyPositioned { coords ->
        if (coords.isAttached) {
            controller.register(
                token,
                BlurSurfaceEntry(
                    coordinates = coords,
                    radiusPx = radiusPx,
                    tlPx = tlPx,
                    trPx = trPx,
                    blPx = blPx,
                    brPx = brPx,
                    useOverlayStrength = useOverlayStrength,
                    alphaProvider = alpha,
                ),
            )
        } else {
            controller.unregister(token)
        }
    }
}

@Composable
internal fun AssistantFrostedSurface(
    modifier: Modifier = Modifier,
    topStart: Dp = 28.dp,
    topEnd: Dp = topStart,
    bottomEnd: Dp = topStart,
    bottomStart: Dp = topStart,
    tone: FrostedTone = FrostedTone.Card,
    blurRadius: Dp = AssistantGlassDefaults.PillBlurRadius,
    blurEnabledOverride: Boolean = true,
    useOverlayStrength: Boolean = true,
    blurAlpha: () -> Float = { 1f },
    emphasizedBorder: Boolean = false,
    contentColor: Color? = null,
    content: @Composable () -> Unit,
) {
    val blurEnabled = LocalBlurEnabled.current && blurEnabledOverride
    val advancedMaterial = LocalAdvancedMaterialEnabled.current && blurEnabled
    val scheme = MaterialTheme.colorScheme
    val containerColor = scheme.frostedContainerColor(tone, blurEnabled, advancedMaterial)
    val resolvedContentColor = contentColor ?: contentColorFor(containerColor)
    val shape = remember(topStart, topEnd, bottomEnd, bottomStart) {
        RoundedCornerShape(topStart = topStart, topEnd = topEnd, bottomEnd = bottomEnd, bottomStart = bottomStart)
    }
    // Never add shadowElevation onto translucent blurred glass; Compose draws elevation shadows
    // directly behind the translucent fill, muddying the refracted backdrop.
    Surface(
        modifier = modifier.assistantBlurRegion(
            topStart = topStart,
            topEnd = topEnd,
            bottomEnd = bottomEnd,
            bottomStart = bottomStart,
            radius = blurRadius,
            enabled = blurEnabledOverride,
            useOverlayStrength = useOverlayStrength,
            alpha = blurAlpha,
        ),
        shape = shape,
        color = containerColor,
        contentColor = resolvedContentColor,
        border = scheme.frostedBorder(blurEnabled, emphasized = emphasizedBorder),
        shadowElevation = if (blurEnabled) 0.dp else 4.dp,
        content = content,
    )
}

/**
 * Full-window backdrop view that synchronizes the ambient progressive bottom bokeh ramp and all
 * registered rounded-rect frosted SurfaceFlinger blur regions in one frame-accurate Transaction.
 */
internal class AssistantBackdropView(
    context: Context,
    private val controller: AssistantBlurController,
) : View(context) {
    private val manager = context.getSystemService(WindowManager::class.java)
    private val scrimPaint = Paint(Paint.DITHER_FLAG)
    private val surfaceOrigin = IntArray(2)
    private var observer: ViewTreeObserver? = null
    private var appliedLayerId = -1
    private var appliedRegions: Array<FloatArray> = emptyArray()
    private var gradientTop = Float.NaN
    private var gradientBottom = Float.NaN
    private var gradientColor = 0
    private var gradientBlurred = false

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        isClickable = false
        isFocusable = false
    }

    private val blurEnabledListener = java.util.function.Consumer<Boolean> { enabled ->
        controller.blurEnabled = enabled
        invalidate()
    }
    private val materialObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            controller.advancedMaterialEnabled = readAdvancedMaterialEnabled()
            invalidate()
        }
    }

    private fun readAdvancedMaterialEnabled(): Boolean =
        Settings.Global.getInt(context.contentResolver, "arkui_advanced_material", 1) != 0

    private val preDraw = ViewTreeObserver.OnPreDrawListener {
        val root = viewRootImpl
        val surface = root?.surfaceControl
        if (surface != null && surface.isValid) {
            val regions = buildRegions()
            val layerId = surface.layerId
            if (layerId != appliedLayerId || !regionsEquivalent(appliedRegions, regions)) {
                SurfaceControl.Transaction().use { transaction ->
                    transaction.setBlurRegions(surface, regions)
                    root.applyTransactionOnDraw(transaction)
                }
                appliedLayerId = layerId
                appliedRegions = regions
            }
        }
        true
    }

    private fun progressiveDepth(bottom: Float): Float {
        val depthDp = if (controller.voiceMode) 320f else 280f
        return minOf(bottom, resources.displayMetrics.density * depthDp)
    }

    private fun buildRegions(): Array<FloatArray> {
        if (!controller.blurEnabled || width <= 0 || height <= 0) return emptyArray()
        getLocationInSurface(surfaceOrigin)
        val ox = surfaceOrigin[0].toFloat()
        val oy = surfaceOrigin[1].toFloat()
        val maxW = width.toFloat()
        val maxH = height.toFloat()
        val density = resources.displayMetrics.density
        val list = ArrayList<FloatArray>(controller.activeEntries().size + 1)

        // 1. Progressive bottom-edge bokeh ramp: scale radius with strength at full alpha so
        // invocation/dismissal grows blur smoothly instead of crossfading a full-radius blur seam.
        val progressiveStrength = (controller.overlayStrength * controller.ambientStrength).coerceIn(0f, 1f)
        if (progressiveStrength > 0.005f) {
            val bottom = (maxH - controller.bottomInset).coerceAtLeast(0f)
            val depth = progressiveDepth(bottom)
            if (depth > 1f) {
                val radiusDp = if (controller.voiceMode) {
                    AssistantGlassDefaults.VoiceProgressiveRadius.value
                } else {
                    AssistantGlassDefaults.AmbientProgressiveRadius.value
                }
                val radius = (density * radiusDp * progressiveStrength).roundToInt().coerceIn(0, 256)
                if (radius > 0) {
                    list.add(floatArrayOf(
                        radius.toFloat(), 1f, ox, oy + bottom - depth, ox + maxW, oy + bottom,
                        0f, 0f, 0f, 0f, 1f,
                    ))
                }
            }
        }

        // 2. Per-surface rounded-rect frosted glass regions (replaces progressive region cleanly).
        for (entry in controller.activeEntries()) {
            val coords = entry.coordinates
            if (!coords.isAttached) continue
            val rawAlpha = entry.alphaProvider().coerceIn(0f, 1f)
            val effectiveAlpha = if (entry.useOverlayStrength) rawAlpha * controller.overlayStrength else rawAlpha
            if (effectiveAlpha <= 0.01f) continue
            val rect = coords.boundsInWindow()
            val left = rect.left.coerceIn(0f, maxW)
            val top = rect.top.coerceIn(0f, maxH)
            val right = rect.right.coerceIn(0f, maxW)
            val bottom = rect.bottom.coerceIn(0f, maxH)
            val rw = right - left
            val rh = bottom - top
            if (rw < 2f || rh < 2f) continue
            val radius = entry.radiusPx.toInt().coerceIn(1, 256).toFloat()
            val maxCorner = minOf(rw, rh) * 0.5f
            list.add(floatArrayOf(
                radius,
                effectiveAlpha,
                ox + left,
                oy + top,
                ox + right,
                oy + bottom,
                entry.tlPx.coerceIn(0f, maxCorner),
                entry.trPx.coerceIn(0f, maxCorner),
                entry.blPx.coerceIn(0f, maxCorner),
                entry.brPx.coerceIn(0f, maxCorner),
            ))
        }
        return list.toTypedArray()
    }

    private fun regionsEquivalent(a: Array<FloatArray>, b: Array<FloatArray>): Boolean {
        if (a.size != b.size) return false
        for (i in a.indices) {
            val ra = a[i]
            val rb = b[i]
            if (ra.size != rb.size) return false
            if (ra[0] != rb[0]) return false
            if (abs(ra[1] - rb[1]) > 0.01f) return false
            for (j in 2 until ra.size) {
                if (abs(ra[j] - rb[j]) > 0.5f) return false
            }
        }
        return true
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        appliedLayerId = -1
        appliedRegions = emptyArray()
        controller.attach(this)
        observer = viewTreeObserver.also { it.addOnPreDrawListener(preDraw) }
        manager.addCrossWindowBlurEnabledListener(context.mainExecutor, blurEnabledListener)
        controller.blurEnabled = manager.isCrossWindowBlurEnabled
        controller.advancedMaterialEnabled = readAdvancedMaterialEnabled()
        context.contentResolver.registerContentObserver(
            Settings.Global.getUriFor("arkui_advanced_material"), false, materialObserver,
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (controller.voiceMode) return
        val strength = (controller.overlayStrength * controller.ambientStrength).coerceIn(0f, 1f)
        if (strength <= 0.01f) return
        val bottom = (height - controller.bottomInset).coerceAtLeast(0).toFloat()
        val depth = progressiveDepth(bottom)
        if (depth <= 0f) return
        val top = bottom - depth
        val rgb = controller.scrimColor and 0x00ffffff
        val blurred = controller.blurEnabled
        scrimPaint.alpha = (strength * 255).toInt()
        if (gradientTop != top || gradientBottom != bottom || gradientColor != rgb || gradientBlurred != blurred) {
            val maxAlpha = if (blurred) 0x3e else 0x76
            val stops = floatArrayOf(0f, 0.16f, 0.32f, 0.50f, 0.68f, 0.85f, 1f)
            val weights = floatArrayOf(0f, 0.015f, 0.06f, 0.16f, 0.34f, 0.64f, 1f)
            val colors = IntArray(stops.size) { index ->
                val a = (maxAlpha * weights[index]).roundToInt().coerceIn(0, 0xff)
                (a shl 24) or rgb
            }
            scrimPaint.shader = LinearGradient(
                0f, top, 0f, bottom,
                colors,
                stops,
                Shader.TileMode.CLAMP,
            )
            gradientTop = top; gradientBottom = bottom; gradientColor = rgb; gradientBlurred = blurred
        }
        canvas.drawRect(0f, top, width.toFloat(), bottom, scrimPaint)
    }

    override fun onDetachedFromWindow() {
        context.contentResolver.unregisterContentObserver(materialObserver)
        manager.removeCrossWindowBlurEnabledListener(blurEnabledListener)
        observer?.takeIf { it.isAlive }?.removeOnPreDrawListener(preDraw)
        observer = null
        controller.detach(this)
        viewRootImpl?.surfaceControl?.takeIf { it.isValid }?.let { surface ->
            SurfaceControl.Transaction().use { it.setBlurRegions(surface, emptyArray()).apply() }
        }
        appliedLayerId = -1
        appliedRegions = emptyArray()
        super.onDetachedFromWindow()
    }
}
