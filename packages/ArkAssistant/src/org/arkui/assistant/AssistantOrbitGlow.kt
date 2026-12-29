/* Copyright (C) 2026 The ArkUI Project; SPDX-License-Identifier: Apache-2.0 */
package org.arkui.assistant

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.SystemClock
import android.view.RoundedCorner
import android.view.View
import android.view.WindowInsets
import kotlin.math.exp
import kotlin.math.max

/**
 * [AssistantLightStyle.ORBIT] over the whole screen while the assistant is open. A wave of colour crosses the
 * screen on waking; the light along the edge and a thin veil inside it then keep moving until
 * [fadeOut]. It lives in the assistant's own window, which the assistant's screenshots leave out.
 */
internal class AssistantOrbitGlow(context: Context) : View(context) {
    private val shader = AssistantOrbit.program(SHADER)
    private val paint = Paint().apply { this.shader = this@AssistantOrbitGlow.shader }
    private val density = resources.displayMetrics.density
    private var drawing = false
    /** Times of the first drawn frame and of the last call; 0 until that frame is drawn. */
    private var litAt = 0L
    private var wakeAt = 0L
    private var alreadyLit = false
    private var leavingAt = 0L
    private var lastFrame = 0L
    private var voiceReveal = 0f
    private var loudness = 0f
    private var level = 0f

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        isClickable = false
        isFocusable = false
        shader.setFloatUniform("density", density)
        shader.setFloatUniform("corners", 0f, 0f, 0f, 0f)
        shader.setFloatUniform("voiceReveal", 0f)
    }

    val lit: Boolean get() = drawing && leavingAt == 0L

    /** Lights up, or sends another wave when the light is already on. */
    fun play(effect: AssistantInvocationEffect) {
        // With animations turned off there is no light at all.
        if (!ValueAnimator.areAnimatorsEnabled()) return
        alreadyLit = lit
        if (!alreadyLit) litAt = 0L
        wakeAt = 0L
        leavingAt = 0L
        drawing = true
        if (effect == AssistantInvocationEffect.POWER) shader.setFloatUniform("origin", 1f, 0.36f)
        else shader.setFloatUniform("origin", 0.5f, 1f)
        invalidate()
    }

    fun fadeOut() {
        if (!drawing || leavingAt != 0L) return
        leavingAt = SystemClock.uptimeMillis()
        invalidate()
    }

    fun stop() {
        drawing = false
        leavingAt = 0L
        level = 0f
        invalidate()
    }

    fun setPresentation(voiceReveal: Float) {
        if (this.voiceReveal == voiceReveal) return
        this.voiceReveal = voiceReveal
        shader.setFloatUniform("voiceReveal", voiceReveal)
        if (drawing) invalidate()
    }

    /** Loudness of the microphone, 0 to 1; the light swells with it. */
    fun setLoudness(value: Float) {
        loudness = value.coerceIn(0f, 1f)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        shader.setFloatUniform("resolution", w.toFloat(), h.toFloat())
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        requestApplyInsets()
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        val topLeft = (insets.getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT)?.radius ?: 0).toFloat()
        val topRight = (insets.getRoundedCorner(RoundedCorner.POSITION_TOP_RIGHT)?.radius ?: 0).toFloat()
        val bottomRight = (insets.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_RIGHT)?.radius ?: 0).toFloat()
        val bottomLeft = (insets.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_LEFT)?.radius ?: 0).toFloat()
        shader.setFloatUniform("corners", topLeft, topRight, bottomRight, bottomLeft)
        if (drawing) invalidate()
        return super.onApplyWindowInsets(insets)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!drawing || !canvas.isHardwareAccelerated || width == 0 || height == 0) return
        val now = SystemClock.uptimeMillis()
        if (litAt == 0L) litAt = now
        if (wakeAt == 0L) wakeAt = now
        val wake = (now - wakeAt) / 1000f
        val strength = if (leavingAt == 0L) 1f else 1f - (now - leavingAt) / FADE_MILLIS.toFloat()
        if (strength <= 0f) {
            drawing = false
            return
        }
        // Follow a rising voice quickly and let it sink slowly.
        val step = (now - lastFrame).coerceIn(0L, 100L) / 1000f
        lastFrame = now
        level += (loudness - level) * (1f - exp(-step * if (loudness > level) 16f else 5f))

        shader.setFloatUniform("time", (now - litAt) / 1000f + START_SECONDS)
        shader.setFloatUniform("wake", wake)
        shader.setFloatUniform("lit", if (alreadyLit) 1f else 0f)
        shader.setFloatUniform("strength", strength)
        shader.setFloatUniform("level", level)

        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        // Full rate while something changes quickly, a calm rate for the slow orbit.
        val quick = wake < WASH_SECONDS || leavingAt != 0L || max(level, loudness) > 0.02f
        if (quick) invalidate() else postInvalidateDelayed(CALM_FRAME_MILLIS)
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }

    companion object {
        private const val FADE_MILLIS = 200L
        private const val WASH_SECONDS = 1.55f
        private const val CALM_FRAME_MILLIS = 33L
        /** Where in the orbit the light starts: all four colours lie on the edge. */
        private const val START_SECONDS = 0.6f

        // Premultiplied, so the live screen stays visible through the light.
        private const val SHADER = """
            uniform float2 resolution;
            uniform float density;
            uniform float4 corners;
            uniform float2 origin;
            uniform float time;
            uniform float wake;
            uniform float lit;
            uniform float strength;
            uniform float level;
            uniform float voiceReveal;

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
                float away = length((uv - origin) * float2(0.92, 1.10));

                // On waking, one wave of colour crosses the whole screen from the place of the call.
                float front = wake * 1.55;
                float wash = (1.0 - smoothstep(front - 0.42, front + 0.10, away))
                    * (1.0 - smoothstep(0.45, 1.50, wake));
                float crest = (away - front + 0.10) / 0.13;
                wash = wash * 0.40 + exp(-0.5 * crest * crest) * 0.26 * (1.0 - smoothstep(0.50, 1.10, wake));
                // Behind it a thin veil of moving colour stays on the whole screen.
                float open = max(lit, smoothstep(0.10, 1.10, wake));
                float2 side = abs(uv - 0.5) * 2.0;
                float veil = (0.11 + 0.09 * max(side.x * side.x, side.y * side.y) + 0.07 * level) * open;
                wash = max(wash, veil);

                // The light along the edge opens with the wave and then stays.
                float reach = max(lit, smoothstep(0.0, 0.62, wake)) * 1.70;
                float sweep = 1.0 - smoothstep(reach - 0.16, reach + 0.05, away);
                float angle = atan(uv.y - 0.5, uv.x - 0.5);
                float ripple = 1.0 + 0.16 * sin(angle * 3.0 - time * 1.9) + 0.09 * sin(angle * 5.0 + time * 1.3);
                float swell = ripple * (1.0 + 0.55 * level) * (1.0 + 0.05 * sin(time * 1.57));
                float distance = edgeDistance(coord);
                float coreD = distance / (3.4 * density * ripple);
                float midD = distance / (13.0 * density * swell);
                float haloD = distance / (36.0 * density * swell);
                float core = exp(-0.5 * coreD * coreD) * 0.56;
                float mid = exp(-0.5 * midD * midD) * (0.44 + 0.12 * level);
                float halo = exp(-0.5 * haloD * haloD) * (0.32 + 0.14 * level)
                    * (1.0 - smoothstep(84.0 * density, 120.0 * density, distance));
                float edge = (core + mid + halo) * sweep;
                // The panel with the text stands at the bottom.
                edge *= 1.0 - voiceReveal * smoothstep(0.65, 1.0, uv.y) * 0.35;

                float alpha = (edge + wash * (1.0 - edge)) * strength;
                if (alpha < 0.004) return half4(0.0);
                // The screen is one square to the orbit, so colours run around it at an even pace.
                float3 color = orbitColor(uv - 0.5, float2(1.0), time);
                color = mix(color, float3(1.0), clamp(core * 0.42 * sweep, 0.0, 0.50));
                alpha = clamp(alpha + dither(coord), 0.0, 0.94);
                return half4(half3(color * alpha), half(alpha));
            }
        """
    }
}
