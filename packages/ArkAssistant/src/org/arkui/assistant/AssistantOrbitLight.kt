/* Copyright (C) 2026 The ArkUI Project; SPDX-License-Identifier: Apache-2.0 */
package org.arkui.assistant

import android.animation.ValueAnimator
import android.graphics.RuntimeShader
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.toArgb
import kotlinx.coroutines.delay

/** The light the assistant wakes with. The user chooses it in the settings, see [ConfigStore.lightStyle]. */
enum class AssistantLightStyle {
    /** A sweep along the edge of the screen in the colours of the theme. */
    THEME,
    /** Four colours that keep circling over the whole screen while the assistant is open. */
    ORBIT,
}

/** Whether badges, the composer and the voice panel use the orbiting colours, too. */
internal val LocalOrbitLight = staticCompositionLocalOf { false }

/** Four living colours that circle each other, for [AssistantLightStyle.ORBIT]. */
internal object AssistantOrbit {
    val Orange = Color(1.000f, 0.471f, 0.200f)
    val Pink = Color(0.980f, 0.263f, 0.408f)
    val Blue = Color(0.294f, 0.678f, 0.976f)
    val Purple = Color(0.851f, 0.588f, 0.992f)

    /** After this time the motion starts over without a visible seam. */
    const val PERIOD_SECONDS = 16f

    /** Shared by all effects; a program adds its own uniforms and main(). */
    private const val FIELD = """
            layout(color) uniform half4 tint0;
            layout(color) uniform half4 tint1;
            layout(color) uniform half4 tint2;
            layout(color) uniform half4 tint3;

            const float TAU = 6.2831853;

            float2 turn(float2 p, float angle) {
                float s = sin(angle);
                float c = cos(angle);
                return float2(c * p.x - s * p.y, s * p.x + c * p.y);
            }

            // A colour that fades out evenly from its center, laid over what is already there.
            float4 disc(float4 below, float4 tint, float2 offset, float radius) {
                float a = clamp(1.0 - length(offset) / radius, 0.0, 1.0);
                return float4(tint.rgb * a, a) + below * (1.0 - a);
            }

            // The four colours a quarter turn apart around one hub.
            float4 gear(float4 below, float2 p, float2 arm, float radius) {
                float2 next = float2(-arm.y, arm.x);
                float4 light = disc(below, float4(tint0), p - arm, radius);
                light = disc(light, float4(tint1), p - next, radius);
                light = disc(light, float4(tint2), p + arm, radius);
                return disc(light, float4(tint3), p + next, radius);
            }

            // Two gears turning against each other every 8 s while both orbit the middle of the box
            // every 16 s. Premultiplied; p is measured from the middle, and the motion repeats
            // without a seam after 16 s.
            float4 orbit(float2 p, float2 box, float time) {
                float radius = (box.x + box.y) * 0.25;
                float2 q = turn(p, -time * TAU / 16.0);
                float2 hub = float2(0.0, box.y * 0.5);
                float spin = time * TAU / 8.0;
                float4 light = gear(float4(0.0), q + hub, turn(float2(0.0, -radius), spin), radius);
                return gear(light, q - hub, turn(float2(0.0, radius), TAU / 8.0 - spin), radius);
            }

            float4 pull(float4 sum, float4 tint, float2 offset, float radius) {
                float w = exp(-dot(offset, offset) / (radius * radius) * 4.0);
                return sum + float4(tint.rgb * w, w);
            }

            float4 pullGear(float4 sum, float2 p, float2 arm, float radius) {
                float2 next = float2(-arm.y, arm.x);
                sum = pull(sum, float4(tint0), p - arm, radius);
                sum = pull(sum, float4(tint1), p - next, radius);
                sum = pull(sum, float4(tint2), p + arm, radius);
                return pull(sum, float4(tint3), p + next, radius);
            }

            // The same colours in the same places at the same time, but each pixel takes its share of
            // every disc. For light that is spread over the screen, where the rims of the discs above
            // would show as seams.
            float3 orbitColor(float2 p, float2 box, float time) {
                float radius = (box.x + box.y) * 0.25;
                float2 q = turn(p, -time * TAU / 16.0);
                float2 hub = float2(0.0, box.y * 0.5);
                float spin = time * TAU / 8.0;
                float4 sum = pullGear(float4(0.0), q + hub, turn(float2(0.0, -radius), spin), radius);
                sum = pullGear(sum, q - hub, turn(float2(0.0, radius), TAU / 8.0 - spin), radius);
                float3 color = sum.rgb / max(sum.a, 0.00001);
                // Mixing dulls the colours a little; give that back.
                float gray = dot(color, float3(0.2126, 0.7152, 0.0722));
                return clamp(mix(float3(gray), color, 1.25), 0.0, 1.0);
            }

            float dither(float2 coord) {
                return (fract(sin(dot(coord, float2(12.9898, 78.233))) * 43758.5453) - 0.5) / 255.0;
            }
        """

    private const val BADGE = """
            uniform float2 resolution;
            uniform float time;

            half4 main(float2 coord) {
                float4 light = orbit(coord - resolution * 0.5, resolution, time);
                float3 base = float3(tint0.rgb + tint1.rgb + tint2.rgb + tint3.rgb) * 0.25;
                return half4(half3(light.rgb + base * (1.0 - light.a)), 1.0);
            }
        """

    private const val VOICE = """
            uniform float2 resolution;
            uniform float time;
            uniform float level;

            half4 main(float2 coord) {
                float2 uv = coord / resolution;
                // A dome that stands on the bottom edge and swells with the voice.
                float pulse = 1.0 + level * 0.16 + 0.03 * sin(time * TAU / 4.0);
                float radius = max(resolution.x * 0.82, resolution.y * 1.48) * pulse;
                float reach = length(coord - float2(resolution.x * 0.5, radius * 0.94)) / radius;
                float alpha = 0.88 * (1.0 - smoothstep(0.50, 1.0, reach));

                float3 color = orbitColor(coord - resolution * 0.5, resolution, time);
                float2 lift = (uv - float2(0.5, 1.0)) / float2(0.42, 0.62);
                color = mix(color, float3(1.0), exp(-dot(lift, lift) * 2.0) * level * 0.30);
                // The transcript is white and stands in the lower part.
                color *= 1.0 - 0.24 * smoothstep(0.20, 0.75, uv.y);

                alpha = clamp(alpha + dither(coord), 0.0, 1.0);
                return half4(half3(color * alpha), half(alpha));
            }
        """

    fun program(main: String) = RuntimeShader(FIELD + main).apply {
        setColorUniform("tint0", Orange.toArgb())
        setColorUniform("tint1", Pink.toArgb())
        setColorUniform("tint2", Blue.toArgb())
        setColorUniform("tint3", Purple.toArgb())
    }

    fun badge() = program(BADGE)

    fun voice() = program(VOICE)
}

/** Seconds within the period, for small and slow surfaces: about 25 steps a second are enough. */
@Composable
private fun orbitSeconds(): State<Float> = produceState(0f) {
    if (!ValueAnimator.areAnimatorsEnabled()) return@produceState
    val start = withFrameNanos { it }
    while (true) {
        value = (withFrameNanos { it } - start) / 1_000_000_000f % AssistantOrbit.PERIOD_SECONDS
        delay(32)
    }
}

/** Fills the surface with the orbiting colours. */
internal fun Modifier.orbitFill(): Modifier = composed {
    val shader = remember { AssistantOrbit.badge() }
    val brush = remember(shader) { ShaderBrush(shader) }
    val seconds = orbitSeconds()
    drawBehind {
        shader.setFloatUniform("resolution", size.width, size.height)
        shader.setFloatUniform("time", seconds.value)
        drawRect(brush)
    }
}

/** The light behind the voice panel. [level] is the loudness of the microphone, 0 to 1. */
internal fun Modifier.voiceLight(seconds: () -> Float, level: () -> Float): Modifier = composed {
    val shader = remember { AssistantOrbit.voice() }
    val brush = remember(shader) { ShaderBrush(shader) }
    drawBehind {
        shader.setFloatUniform("resolution", size.width, size.height)
        shader.setFloatUniform("time", seconds())
        shader.setFloatUniform("level", level().coerceIn(0f, 1f))
        drawRect(brush)
    }
}
