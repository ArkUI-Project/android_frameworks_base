/* Copyright (C) 2026 The ArkUI Project; SPDX-License-Identifier: Apache-2.0 */
@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package org.arkui.assistant

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp

/** Material 3 Expressive spring motion helpers shared across the assistant overlay. */
internal object AssistantMotion {
    const val exitCleanupMillis = 220L

    // Exact Material 3 Expressive motion token springs for non-@Composable transition lambdas.
    fun <T> defaultSpatialSpec(): FiniteAnimationSpec<T> = spring(dampingRatio = 0.8f, stiffness = 380f)
    fun <T> fastSpatialSpec(): FiniteAnimationSpec<T> = spring(dampingRatio = 0.65f, stiffness = 800f)
    fun <T> defaultEffectsSpec(): FiniteAnimationSpec<T> = spring(dampingRatio = 1.0f, stiffness = 1600f)
    fun <T> fastEffectsSpec(): FiniteAnimationSpec<T> = spring(dampingRatio = 1.0f, stiffness = 3600f)

    // Choreographed overlay entrance (playful spring rise) and critically-damped crisp exit.
    fun <T> enterOverlaySpatial(): FiniteAnimationSpec<T> = spring(dampingRatio = 0.78f, stiffness = 420f)
    fun <T> exitOverlaySpatial(): FiniteAnimationSpec<T> = spring(dampingRatio = 1.0f, stiffness = 680f)

    @Composable
    fun <T> spatial(): FiniteAnimationSpec<T> = MaterialTheme.motionScheme.defaultSpatialSpec()

    @Composable
    fun <T> fastSpatial(): FiniteAnimationSpec<T> = MaterialTheme.motionScheme.fastSpatialSpec()

    @Composable
    fun <T> effects(): FiniteAnimationSpec<T> = MaterialTheme.motionScheme.defaultEffectsSpec()

    @Composable
    fun <T> fastEffects(): FiniteAnimationSpec<T> = MaterialTheme.motionScheme.fastEffectsSpec()

    fun content(): ContentTransform =
        (fadeIn(defaultEffectsSpec()) + slideInVertically(fastSpatialSpec()) { it / 10 }) togetherWith
            (fadeOut(fastEffectsSpec()) + slideOutVertically(exitOverlaySpatial()) { -it / 16 })

    fun sizeTransform(clip: Boolean = false): SizeTransform =
        SizeTransform(clip = clip) { _, _ -> defaultSpatialSpec<IntSize>() }
}

/** Reveal from the anchored composer edge using Material 3 Expressive spring physics. */
@Composable
internal fun PanelReveal(visible: Boolean, content: @Composable () -> Unit) {
    val sizeSpec = AssistantMotion.spatial<IntSize>()
    val enterFade = AssistantMotion.effects<Float>()
    val exitFade = AssistantMotion.fastEffects<Float>()
    AnimatedVisibility(
        visible = visible,
        enter = expandVertically(sizeSpec, expandFrom = Alignment.Bottom, clip = false) + fadeIn(enterFade),
        exit = shrinkVertically(AssistantMotion.exitOverlaySpatial(), shrinkTowards = Alignment.Bottom, clip = false) + fadeOut(exitFade),
    ) {
        content()
    }
}

@Composable
internal fun AnimatedGlyph(
    icon: ImageVector,
    description: String?,
    modifier: Modifier = Modifier.size(24.dp),
    tint: Color = LocalContentColor.current,
) {
    AnimatedContent(
        targetState = icon,
        modifier = modifier,
        contentKey = { it.name },
        contentAlignment = Alignment.Center,
        transitionSpec = {
            ((fadeIn(AssistantMotion.defaultEffectsSpec()) +
                scaleIn(AssistantMotion.fastSpatialSpec(), initialScale = 0.76f))
                togetherWith (fadeOut(AssistantMotion.fastEffectsSpec()) +
                    scaleOut(AssistantMotion.exitOverlaySpatial(), targetScale = 0.76f)))
                .using(SizeTransform(clip = false))
        },
        label = "action icon",
    ) {
        Icon(it, description, modifier = modifier, tint = tint)
    }
}
