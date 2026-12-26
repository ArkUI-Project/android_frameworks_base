/* Copyright (C) 2026 The ArkUI Project; SPDX-License-Identifier: Apache-2.0 */
package org.arkui.assistant

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.KeyguardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RuntimeShader
import android.util.Log
import android.view.Gravity
import android.view.RoundedCorner
import android.view.Surface
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.view.animation.LinearInterpolator
import androidx.compose.ui.graphics.toArgb

internal enum class AssistantInvocationEffect { EDGE, SCREEN, POWER }

/** Keep invocation and listening surfaces in the same blue/cyan color family. */
internal object AssistantGlowPalette {
    val Blue = 0xff207bff.toInt()
    val Cyan = 0xff19bfff.toInt()
    val BrightCyan = 0xff19c5ff.toInt()
    val Violet = 0xff677fff.toInt()
}

/** A display-sized, transient surface above the system bars. It never receives input. */
internal class AssistantWakeWindow(private val service: Context, displayContext: Context) {
    private val context = displayContext.createWindowContext(LayoutParams.TYPE_SECURE_SYSTEM_OVERLAY, null)
    private val manager = context.getSystemService(WindowManager::class.java)
    private val glow = AssistantInvocationGlow(context, ::stop).apply {
        val palette = themeGlowPalette(displayContext)
        setPalette(palette.primary.toArgb(), palette.secondary.toArgb(), palette.tertiary.toArgb())
    }
    private var added = false
    private val params = LayoutParams(
        LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT,
        LayoutParams.TYPE_SECURE_SYSTEM_OVERLAY,
        LayoutParams.FLAG_NOT_TOUCHABLE or LayoutParams.FLAG_NOT_FOCUSABLE or
            LayoutParams.FLAG_LAYOUT_IN_SCREEN or LayoutParams.FLAG_HARDWARE_ACCELERATED,
        PixelFormat.TRANSLUCENT,
    ).apply {
        title = "ArkAI wake perimeter"
        gravity = Gravity.TOP or Gravity.LEFT
        setFitInsetsTypes(0)
        layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        // This app window crosses IWindowSession Binder. Keep its output channel
        // allocated on Android 16; NOT_TOUCHABLE and NOT_FOCUSABLE prevent input.
    }

    fun play(effect: AssistantInvocationEffect) {
        if (!ValueAnimator.areAnimatorsEnabled() ||
            service.getSystemService(KeyguardManager::class.java).isKeyguardLocked) {
            stop()
            return
        }
        if (!added) {
            try {
                manager.addView(glow, params)
                added = true
            } catch (failure: WindowManager.BadTokenException) {
                Log.w("ArkAI", "Could not attach wake perimeter", failure)
                return
            } catch (failure: WindowManager.InvalidDisplayException) {
                Log.w("ArkAI", "Wake perimeter display unavailable", failure)
                return
            } catch (failure: SecurityException) {
                Log.w("ArkAI", "Wake perimeter window permission unavailable", failure)
                return
            }
        }
        glow.play(effect)
    }

    fun stop() {
        glow.stop()
        if (!added) return
        added = false
        manager.removeViewImmediate(glow)
    }

    fun setVoiceReveal(value: Float) = glow.setVoiceReveal(value)

    /** Follow the system theme palette, matching the drawer wake glow. */
    fun setPalette(primary: Int, secondary: Int, tertiary: Int) =
        glow.setPalette(primary, secondary, tertiary)
}

private class AssistantInvocationGlow(context: Context, private val onFinished: () -> Unit) : View(context) {
    private val density = resources.displayMetrics.density
    private val shader = RuntimeShader(SHADER)
    private val paint = Paint().apply { shader = this@AssistantInvocationGlow.shader }
    private var cornerRadius = 0f
    private var voiceReveal = 0f
    private var pending: AssistantInvocationEffect? = null
    private var animator: ValueAnimator? = null
    private var primaryColor = AssistantGlowPalette.Blue
    private var secondaryColor = AssistantGlowPalette.Cyan
    private var tertiaryColor = AssistantGlowPalette.Violet

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        shader.setFloatUniform("density", density)
        shader.setFloatUniform("widthScale", WIDTH_SCALE)
        shader.setFloatUniform("corners", 0f, 0f, 0f, 0f)
        shader.setFloatUniform("voiceReveal", 0f)
        shader.setColorUniform("blue", primaryColor)
        shader.setColorUniform("cyan", secondaryColor)
        shader.setColorUniform("violet", tertiaryColor)
    }

    fun setPalette(primary: Int, secondary: Int, tertiary: Int) {
        if (primaryColor == primary && secondaryColor == secondary && tertiaryColor == tertiary) return
        primaryColor = primary
        secondaryColor = secondary
        tertiaryColor = tertiary
        shader.setColorUniform("blue", primary)
        shader.setColorUniform("cyan", secondary)
        shader.setColorUniform("violet", tertiary)
        if (animator != null) invalidate()
    }

    fun play(effect: AssistantInvocationEffect) {
        stop()
        pending = effect
        if (isLaidOut && isAttachedToWindow) startWhenLaidOut()
    }

    fun stop() {
        pending = null
        val previous = animator
        animator = null
        previous?.cancel()
    }

    fun setVoiceReveal(value: Float) {
        if (voiceReveal == value) return
        voiceReveal = value
        shader.setFloatUniform("voiceReveal", value)
        if (animator != null) invalidate()
    }

    private fun startWhenLaidOut() {
        val effect = pending ?: return
        if (!isAttachedToWindow || width == 0 || height == 0) return
        pending = null
        when (effect) {
            AssistantInvocationEffect.EDGE -> shader.setFloatUniform("origin", 0.32f, 1f)
            AssistantInvocationEffect.SCREEN -> shader.setFloatUniform("origin", 0.50f, 1f)
            AssistantInvocationEffect.POWER -> setPowerOrigin()
        }
        shader.setFloatUniform("phaseProgress", 0f, 0f)
        val animation = ValueAnimator.ofFloat(0f, (SWEEP_MS + BREATH_MS).toFloat()).apply {
            duration = SWEEP_MS + BREATH_MS
            interpolator = LinearInterpolator()
            addUpdateListener {
                val elapsed = it.animatedValue as Float
                shader.setFloatUniform("phaseProgress",
                    (elapsed / SWEEP_MS).coerceIn(0f, 1f),
                    ((elapsed - SWEEP_MS) / BREATH_MS).coerceIn(0f, 1f))
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (animator !== animation) return
                    animator = null
                    onFinished()
                }
            })
        }
        animator = animation
        animation.start()
    }

    private fun setPowerOrigin() {
        // Approximate the K60 key position along its right edge in natural orientation.
        val keyY = 0.38f
        when (display?.rotation) {
            Surface.ROTATION_90 -> shader.setFloatUniform("origin", keyY, 0f)
            Surface.ROTATION_180 -> shader.setFloatUniform("origin", 0f, 1f - keyY)
            Surface.ROTATION_270 -> shader.setFloatUniform("origin", 1f - keyY, 1f)
            else -> shader.setFloatUniform("origin", 1f, keyY)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        requestApplyInsets()
        startWhenLaidOut()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        shader.setFloatUniform("resolution", w.toFloat(), h.toFloat())
        startWhenLaidOut()
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        val tl = (insets.getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT)?.radius ?: 0).toFloat()
        val tr = (insets.getRoundedCorner(RoundedCorner.POSITION_TOP_RIGHT)?.radius ?: 0).toFloat()
        val br = (insets.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_RIGHT)?.radius ?: 0).toFloat()
        val bl = (insets.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_LEFT)?.radius ?: 0).toFloat()
        cornerRadius = maxOf(tl, tr, br, bl)
        shader.setFloatUniform("corners", tl, tr, br, bl)
        if (animator != null) invalidate()
        return super.onApplyWindowInsets(insets)
    }

    override fun onDraw(canvas: Canvas) {
        if (animator == null || !canvas.isHardwareAccelerated) return
        val w = width.toFloat()
        val h = height.toFloat()
        // Leave the center unshaded. The four bands include the rounded corners.
        val band = cornerRadius + 26f * density * WIDTH_SCALE
        val x = minOf(band, w / 2f)
        val y = minOf(band, h / 2f)
        canvas.drawRect(0f, 0f, w, y, paint)
        canvas.drawRect(0f, h - y, w, h, paint)
        if (h > y * 2f) {
            canvas.drawRect(0f, y, x, h - y, paint)
            canvas.drawRect(w - x, y, w, h - y, paint)
        }
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }

    companion object {
        private const val WIDTH_SCALE = 2f
        private const val SWEEP_MS = 720L
        private const val BREATH_MS = 1_000L

        // Measure the outline as four lines joined by quarter circles.
        private const val SHADER = """
            uniform float2 resolution;
            uniform float density;
            uniform float widthScale;
            uniform float4 corners;
            uniform float2 origin;
            uniform float2 phaseProgress;
            uniform float voiceReveal;
            layout(color) uniform half4 blue;
            layout(color) uniform half4 cyan;
            layout(color) uniform half4 violet;

            float perimeterDistance(float2 coord) {
                float2 halfSize = resolution * 0.5;
                float2 p = coord - halfSize;
                float r = p.x < 0.0 ? (p.y < 0.0 ? corners.x : corners.w)
                    : (p.y < 0.0 ? corners.y : corners.z);
                r = min(r, min(halfSize.x, halfSize.y));
                float inset = 2.2 * density * widthScale;
                float innerRadius = max(0.0, r - inset);
                float2 q = abs(p) - halfSize + inset + innerRadius;
                return abs(length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - innerRadius);
            }

            float perimeterPhase(float2 p) {
                float w = resolution.x;
                float h = resolution.y;
                float4 r = clamp(corners, 0.0, min(w, h) * 0.5);
                float quarter = 1.5707963;
                float top = w - r.x - r.y;
                float trEnd = top + quarter * r.y;
                float right = trEnd + h - r.y - r.z;
                float brEnd = right + quarter * r.z;
                float bottom = brEnd + w - r.z - r.w;
                float blEnd = bottom + quarter * r.w;
                float left = blEnd + h - r.w - r.x;
                float total = left + quarter * r.x;

                if (p.x > w - r.y && p.y < r.y) {
                    float arc = atan(p.x - w + r.y, r.y - p.y);
                    return (top + r.y * arc) / total;
                }
                if (p.x > w - r.z && p.y > h - r.z) {
                    float arc = atan(p.y - h + r.z, p.x - w + r.z);
                    return (right + r.z * arc) / total;
                }
                if (p.x < r.w && p.y > h - r.w) {
                    float arc = atan(r.w - p.x, p.y - h + r.w);
                    return (bottom + r.w * arc) / total;
                }
                if (p.x < r.x && p.y < r.x) {
                    float arc = atan(r.x - p.y, r.x - p.x);
                    return (left + r.x * arc) / total;
                }

                float nearest = min(min(p.y, h - p.y), min(p.x, w - p.x));
                if (p.y == nearest) return clamp(p.x - r.x, 0.0, top) / total;
                if (w - p.x == nearest) return (trEnd + clamp(p.y - r.y, 0.0, right - trEnd)) / total;
                if (h - p.y == nearest) return (brEnd + clamp(w - r.z - p.x, 0.0, bottom - brEnd)) / total;
                return (blEnd + clamp(h - r.w - p.y, 0.0, left - blEnd)) / total;
            }

            float wrappedDistance(float a, float b) {
                return abs(fract(a - b + 0.5) - 0.5);
            }

            half4 main(float2 coord) {
                float progress = phaseProgress.x;
                float breath = phaseProgress.y;
                float settled = smoothstep(0.76, 1.0, progress);
                float phase = perimeterPhase(coord);
                float start = perimeterPhase(origin * resolution);
                float fromStart = wrappedDistance(phase, start);
                float spread = smoothstep(0.03, 0.46, progress);
                float reach = mix(0.025, 0.535, spread);
                float coverage = 1.0 - smoothstep(reach - 0.016, reach + 0.012, fromStart);
                float front = 1.0 - smoothstep(0.009, 0.075, abs(fromStart - reach));
                float joined = smoothstep(0.44, 0.56, progress);
                float lead = start + 0.49 + max(0.0, progress - 0.46) * 0.78;
                float accent = mix(front, 1.0 - smoothstep(0.012, 0.17,
                    wrappedDistance(phase, lead)), joined) * (1.0 - settled);
                float echo = (1.0 - smoothstep(0.01, 0.14,
                    wrappedDistance(phase, lead - 0.39))) * joined * (1.0 - settled);
                float distance = perimeterDistance(coord) / (density * widthScale);
                float rim = (1.0 - smoothstep(0.7, 3.7, distance)) *
                    (0.53 + 0.40 * accent);
                float halo = 0.30 * (1.0 - smoothstep(2.0, 23.0, distance)) *
                    (0.40 + 0.60 * max(accent, echo));
                float3 color = mix(blue.rgb, violet.rgb, echo * 0.80);
                color = mix(color, cyan.rgb, accent * 0.88);
                float pulse = 0.78 + 0.22 * cos(breath * 6.2831853);
                float fade = smoothstep(0.0, 0.07, progress)
                    * (1.0 - smoothstep(0.84, 1.0, breath));
                float alpha = min(rim + halo, 0.94) * coverage * pulse * fade;
                alpha *= 1.0 - voiceReveal * smoothstep(0.64, 1.0, coord.y / resolution.y) * 0.28;
                return half4(color * alpha, alpha);
            }
        """
    }
}
