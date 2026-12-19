/* Copyright (C) 2026 The ArkUI Project; SPDX-License-Identifier: Apache-2.0 */
package org.arkui.assistant

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.view.RoundedCorner
import android.view.View
import android.view.WindowInsets
import android.view.animation.LinearInterpolator

internal enum class AssistantInvocationEffect { AURORA, SCREEN, POWER }

/** Default luminous blue/cyan/violet family used until the dynamic M3E palette binds. */
internal object AssistantGlowPalette {
    val Blue = 0xff207bff.toInt()
    val Cyan = 0xff19bfff.toInt()
    val BrightCyan = 0xff19c5ff.toInt()
    val Violet = 0xff677fff.toInt()
}

/** A finite, hardware-accelerated wake lighting view rendered in the drawer's existing window. */
internal class AssistantInvocationGlow(context: Context) : View(context) {
    private val shader = RuntimeShader(SHADER)
    private val paint = Paint().apply { this.shader = this@AssistantInvocationGlow.shader }
    private var animator: ValueAnimator? = null
    private var pending: AssistantInvocationEffect? = null
    private var activeEffect = AssistantInvocationEffect.AURORA
    private var drawing = false
    private var bottomInset = 0
    private var voiceReveal = 0f
    private var cornerRadius = 0f
    private var primaryColor = AssistantGlowPalette.Blue
    private var secondaryColor = AssistantGlowPalette.Cyan
    private var tertiaryColor = AssistantGlowPalette.Violet

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        isClickable = false
        isFocusable = false
        val density = resources.displayMetrics.density
        // The shader computes multi-tier Gaussian falloff directly without an offscreen blur pass.
        shader.setFloatUniform("density", density)
        shader.setFloatUniform("corners", 0f, 0f, 0f, 0f)
        shader.setFloatUniform("bottomInset", 0f)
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
        if (drawing) invalidate()
    }

    fun play(effect: AssistantInvocationEffect) {
        stop()
        if (!ValueAnimator.areAnimatorsEnabled()) return
        pending = effect
        startWhenLaidOut()
    }

    fun stop() {
        pending = null
        val previous = animator
        animator = null
        previous?.cancel()
        drawing = false
        invalidate()
    }

    fun setPresentation(bottomInset: Int, voiceReveal: Float) {
        if (this.bottomInset == bottomInset && this.voiceReveal == voiceReveal) return
        this.bottomInset = bottomInset
        this.voiceReveal = voiceReveal
        shader.setFloatUniform("bottomInset", bottomInset.toFloat())
        shader.setFloatUniform("voiceReveal", voiceReveal)
        if (drawing) invalidate()
    }

    private fun startWhenLaidOut() {
        val effect = pending ?: return
        if (!isAttachedToWindow || width == 0 || height == 0) return
        pending = null
        activeEffect = effect
        drawing = true
        shader.setFloatUniform("effect", when (effect) {
            AssistantInvocationEffect.AURORA -> 0f
            AssistantInvocationEffect.SCREEN -> 1f
            AssistantInvocationEffect.POWER -> 2f
        })
        val durationMillis = when (effect) {
            AssistantInvocationEffect.AURORA -> 2600L
            AssistantInvocationEffect.SCREEN -> 3000L
            AssistantInvocationEffect.POWER -> 2800L
        }
        shader.setFloatUniform("duration", durationMillis.toFloat() / 1000f)
        shader.setFloatUniform("progress", 0f)
        val animation = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMillis
            interpolator = LinearInterpolator()
            addUpdateListener {
                shader.setFloatUniform("progress", it.animatedValue as Float)
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (animator !== animation) return
                    animator = null
                    drawing = false
                    invalidate()
                }
            })
        }
        animator = animation
        animation.start()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        requestApplyInsets()
        startWhenLaidOut()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        shader.setFloatUniform("resolution", w.toFloat(), h.toFloat())
        startWhenLaidOut()
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        val topLeft = (insets.getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT)?.radius ?: 0).toFloat()
        val topRight = (insets.getRoundedCorner(RoundedCorner.POSITION_TOP_RIGHT)?.radius ?: 0).toFloat()
        val bottomRight = (insets.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_RIGHT)?.radius ?: 0).toFloat()
        val bottomLeft = (insets.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_LEFT)?.radius ?: 0).toFloat()
        cornerRadius = maxOf(topLeft, topRight, bottomRight, bottomLeft)
        shader.setFloatUniform("corners", topLeft, topRight, bottomRight, bottomLeft)
        if (drawing) invalidate()
        return super.onApplyWindowInsets(insets)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!drawing || !canvas.isHardwareAccelerated) return
        val w = width.toFloat()
        val h = height.toFloat()
        val density = resources.displayMetrics.density
        if (activeEffect == AssistantInvocationEffect.AURORA) {
            val bottom = h - bottomInset
            val depth = minOf(h * 0.36f, 290f * density)
            val top = (bottom - depth * 1.9f).coerceAtLeast(0f)
            val end = (bottom + depth * 0.5f).coerceAtMost(h)
            if (end > top) canvas.drawRect(0f, top, w, end, paint)
        } else {
            // Draw four non-overlapping edge bands instead of shading transparent center pixels.
            val band = cornerRadius + 84f * density
            val x = minOf(band, w / 2f)
            val y = minOf(band, h / 2f)
            canvas.drawRect(0f, 0f, w, y, paint)
            canvas.drawRect(0f, h - y, w, h, paint)
            if (h > y * 2f) {
                canvas.drawRect(0f, y, x, h - y, paint)
                canvas.drawRect(w - x, y, w, h - y, paint)
            }
        }
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }

    companion object {
        // Premultiplied output lets the live screen remain visible through all three light modes.
        private const val SHADER = """
            uniform float2 resolution;
            uniform float density;
            uniform float4 corners;
            uniform float bottomInset;
            uniform float effect;
            uniform float progress;
            uniform float duration;
            uniform float voiceReveal;
            layout(color) uniform half4 blue;
            layout(color) uniform half4 cyan;
            layout(color) uniform half4 violet;

            float bell(float2 p, float2 center, float2 spread) {
                float2 d = (p - center) / spread;
                return exp(-dot(d, d) * 2.0);
            }

            float dither(float2 coord) {
                return (fract(sin(dot(coord, float2(12.9898, 78.233))) * 43758.5453) - 0.5) / 255.0;
            }

            float edgeDistance(float2 p) {
                float2 halfSize = resolution * 0.5;
                float radius = p.x < halfSize.x
                    ? (p.y < halfSize.y ? corners.x : corners.w)
                    : (p.y < halfSize.y ? corners.y : corners.z);
                radius = min(radius, min(halfSize.x, halfSize.y));
                float2 q = abs(p - halfSize) - halfSize + radius + density;
                return abs(length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - radius);
            }

            half4 main(float2 coord) {
                float2 uv = coord / resolution;
                float time = progress * duration;
                float enter = smoothstep(0.0, 0.14, time);
                float leave = 1.0 - smoothstep(duration - 1.05, duration, time);
                leave = leave * leave * (3.0 - 2.0 * leave);
                float envelope = enter * leave;

                if (effect < 0.5) {
                    // Flowing liquid-aurora bloom rising from the bottom with organic wave motion.
                    float springOpen = clamp(1.0 - exp(-time * 6.2) * cos(time * 5.0), 0.0, 1.12);
                    float breathe = 1.0 + 0.05 * sin(time * 3.4);
                    float depth = min(resolution.y * 0.34, 270.0 * density);
                    float wave = sin(uv.x * 5.2 - time * 2.5) * 0.12 + cos(uv.x * 8.6 + time * 1.9) * 0.05;
                    float2 p = float2(uv.x, (resolution.y - bottomInset - coord.y) / depth + wave * 0.35);

                    float driftA = sin(time * 2.2) * 0.12;
                    float driftB = cos(time * 1.7 + 1.1) * 0.11;
                    float primaryLobe = bell(p, float2(0.28 + driftA, 0.04 + springOpen * 0.30),
                        float2(0.18 + springOpen * 0.38, 0.10 + springOpen * 0.54 * breathe));
                    float cyanLobe = bell(p, float2(0.52 - driftB * 0.8, 0.02 + springOpen * 0.24),
                        float2(0.14 + springOpen * 0.36, 0.09 + springOpen * 0.42 * breathe));
                    float violetLobe = bell(p, float2(0.75 - driftA, 0.04 + springOpen * 0.26),
                        float2(0.16 + springOpen * 0.38, 0.10 + springOpen * 0.48 * breathe));
                    // Luminous horizon rim right at the dock edge during initial wake.
                    float horizon = bell(p, float2(0.50 + driftA * 0.4, 0.02),
                        float2(0.32 + springOpen * 0.35, 0.07 + springOpen * 0.10)) * (1.0 - smoothstep(0.25, 1.35, time)) * 0.65;

                    float light = primaryLobe + cyanLobe * 0.85 + violetLobe * 0.55;
                    float3 color = (blue.rgb * primaryLobe + cyan.rgb * cyanLobe * 0.85 + violet.rgb * violetLobe * 0.55)
                        / max(light, 0.001);
                    color = mix(color, float3(1.0, 1.0, 1.0), clamp(horizon * 0.55, 0.0, 0.48));
                    float alpha = clamp((min(light * 0.46, 0.62) + horizon * 0.28) * envelope
                        * (1.0 - voiceReveal * 0.38) + dither(coord), 0.0, 0.72);
                    return half4(color * alpha, alpha);
                }

                // Perimeter edge light with symmetric or power-key radial wavefront + luminous spark head.
                float distance = edgeDistance(coord);
                float distAlong;
                float reach;
                if (effect > 1.5) {
                    // Power key on right edge (~36% from top) radiates smoothly around all four corners.
                    float2 origin = float2(1.0, 0.36);
                    distAlong = length((uv - origin) * float2(0.82, 1.15));
                    reach = smoothstep(0.0, 0.62, time) * 1.55;
                } else {
                    // Bottom-center screen invocation sweeps symmetrically up both sides to top center.
                    float2 origin = float2(0.5, 1.0);
                    distAlong = length((uv - origin) * float2(0.95, 1.08));
                    reach = smoothstep(0.0, 0.58, time) * 1.48;
                }
                float sweep = 1.0 - smoothstep(reach - 0.16, reach + 0.05, distAlong);
                // Bright leading spark right at the advancing wavefront.
                float sparkDelta = (distAlong - (reach - 0.06)) / 0.11;
                float spark = exp(-0.5 * sparkDelta * sparkDelta) * (1.0 - smoothstep(0.45, 0.90, time));

                // Subtle organic edge thickness breathing.
                float angle = atan(uv.y - 0.5, uv.x - 0.5);
                float ripple = 1.0 + 0.14 * sin(angle * 3.0 - time * 3.6);

                // Three-tier physical glow: incandescent core, chromatic mid-glow, soft wide bloom.
                float coreD = distance / (3.4 * density * ripple);
                float midD = distance / (11.5 * density * ripple);
                float haloD = distance / (30.0 * density);
                float core = exp(-0.5 * coreD * coreD) * (0.58 + spark * 0.35);
                float mid = exp(-0.5 * midD * midD) * (0.38 + spark * 0.22);
                float halo = exp(-0.5 * haloD * haloD) * 0.22;

                // Flowing prismatic color shift gliding smoothly around the perimeter.
                float flowA = 0.5 + 0.5 * sin(angle * 2.0 - time * 3.0);
                float flowB = 0.5 + 0.5 * cos(angle * 3.0 + time * 2.1);
                float3 color = mix(blue.rgb, cyan.rgb, flowA * 0.72);
                color = mix(color, violet.rgb, flowB * 0.42);
                // White-hot specular tint in the very inner core and leading spark.
                float coreTint = clamp((core * 0.55 + spark * 0.45), 0.0, 0.58);
                color = mix(color, float3(1.0, 1.0, 1.0), coreTint);

                float alpha = (core + mid + halo) * sweep * envelope;
                alpha *= 1.0 - voiceReveal * smoothstep(0.65, 1.0, uv.y) * 0.35;
                alpha = clamp(alpha + dither(coord), 0.0, 0.92);
                return half4(color * alpha, alpha);
            }
        """
    }
}
