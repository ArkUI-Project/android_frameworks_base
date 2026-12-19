/* Copyright (C) 2026 The ArkUI Project; SPDX-License-Identifier: Apache-2.0 */
@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package org.arkui.assistant

import android.os.SystemClock
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.arkui.assistant.protocol.AssistantInvocation

@Composable
internal fun PowerMenuHoldHint(deadline: Long) {
    var progress by remember { mutableFloatStateOf(0f) }
    val visible = deadline != 0L
    val blurAlpha by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = if (visible) AssistantMotion.effects() else AssistantMotion.fastEffects(),
        label = "power menu hint blur alpha",
    )
    LaunchedEffect(deadline) {
        if (deadline == 0L) return@LaunchedEffect
        val duration = AssistantInvocation.POWER_MENU_HOLD_DURATION_MILLIS
        // Follow actual held time, even when animations are disabled or their speed is changed.
        do {
            val remaining = (deadline - SystemClock.uptimeMillis()).coerceIn(0L, duration)
            progress = 1f - remaining.toFloat() / duration
            if (remaining == 0L) break
            withFrameNanos { }
        } while (true)
    }
    Box(
        modifier = Modifier.fillMaxWidth()
            .windowInsetsPadding(WindowInsets.statusBars.union(WindowInsets.displayCutout))
            .padding(horizontal = 20.dp, vertical = 12.dp),
        contentAlignment = Alignment.TopCenter,
    ) {
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(AssistantMotion.effects()) +
                slideInVertically(AssistantMotion.enterOverlaySpatial()) { -it / 3 } +
                scaleIn(AssistantMotion.enterOverlaySpatial(), initialScale = 0.92f,
                    transformOrigin = TransformOrigin(0.5f, 0f)),
            exit = fadeOut(AssistantMotion.fastEffects()) +
                slideOutVertically(AssistantMotion.exitOverlaySpatial()) { -it / 3 } +
                scaleOut(AssistantMotion.exitOverlaySpatial(), targetScale = 0.94f,
                    transformOrigin = TransformOrigin(0.5f, 0f)),
        ) {
            AssistantFrostedSurface(
                modifier = Modifier.widthIn(max = 380.dp).fillMaxWidth(),
                topStart = 32.dp,
                tone = FrostedTone.Pill,
                blurRadius = AssistantGlassDefaults.PillBlurRadius,
                useOverlayStrength = false,
                blurAlpha = { blurAlpha },
                emphasizedBorder = true,
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PowerSettingsNew,
                            contentDescription = null,
                            modifier = Modifier.size(22.dp),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = stringResource(R.string.power_menu_hold_hint),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                    LinearWavyProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}
