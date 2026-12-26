/* Copyright (C) 2026 The ArkUI Project; SPDX-License-Identifier: Apache-2.0 */
@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package org.arkui.assistant

import android.os.SystemClock
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

@Composable
internal fun ProgressPanel(host: AssistantOverlay) {
    val task = TaskState.current
    val context = LocalContext.current
    val blurEnabled = LocalBlurEnabled.current
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(task.running) {
        while (task.running) { now = SystemClock.elapsedRealtime(); delay(1000) }
    }
    val elapsed = ((task.finishedAt.takeIf { it > 0 } ?: now) - task.startedAt).coerceAtLeast(0) / 1000
    val enlarged = host.preview && host.previewExpanded
    Column(
        modifier = Modifier.fillMaxWidth()
            .heightIn(max = (LocalConfiguration.current.screenHeightDp - 112).coerceAtLeast(160).dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        PanelReveal(!enlarged) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(24.dp),
                    color = MaterialTheme.colorScheme.frostedInnerContainerColor(blurEnabled),
                    border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.24f)),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            if (task.appPackage.isNotBlank()) {
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.7f),
                                ) {
                                    AppIcon(task.appPackage, Modifier.padding(6.dp).size(28.dp))
                                }
                            } else {
                                AssistantBadge(Modifier.size(40.dp), iconSize = 20.dp)
                            }
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = task.appLabel.ifBlank { stringResource(R.string.assistant_title) },
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = stringResource(if (task.background) R.string.background_mode else task.status),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            ) {
                                Text(
                                    text = "%d:%02d".format(elapsed / 60, elapsed % 60),
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                    style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                                )
                            }
                        }
                        if (task.running && !task.paused && task.confirmation == null) {
                            LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                    }
                }
                if (task.appPackage.isNotBlank()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                    ) {
                        TonalToggleButton(
                            checked = host.preview,
                            onCheckedChange = { host.preview = true },
                            modifier = Modifier.weight(1f),
                            shapes = ButtonGroupDefaults.connectedLeadingButtonShapes(),
                        ) {
                            Icon(Icons.Rounded.Screenshot, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                            Text(stringResource(R.string.live_screen), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        TonalToggleButton(
                            checked = !host.preview,
                            onCheckedChange = { host.preview = false },
                            modifier = Modifier.weight(1f),
                            shapes = ButtonGroupDefaults.connectedTrailingButtonShapes(),
                        ) {
                            Icon(Icons.Rounded.Timeline, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                            Text(stringResource(R.string.execution_log), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
        AnimatedContent(
            targetState = host.preview && task.appPackage.isNotBlank() && task.running,
            transitionSpec = {
                AssistantMotion.content().using(AssistantMotion.sizeTransform(clip = false))
            },
            label = "progress view",
        ) { preview ->
            if (preview) {
                LiveScreen(host)
            } else {
                val scroll = rememberScrollState()
                LaunchedEffect(task.events.size) { scroll.animateScrollTo(scroll.maxValue) }
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(24.dp),
                    color = MaterialTheme.colorScheme.frostedInnerContainerColor(blurEnabled),
                    border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.24f)),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth()
                            .heightIn(min = 100.dp, max = (LocalConfiguration.current.screenHeightDp * 0.43f).dp)
                            .verticalScroll(scroll)
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Text(
                            text = task.prompt,
                            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                        )
                        if (task.events.isNotEmpty()) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                        }
                        task.events.forEachIndexed { index, event ->
                            Row(verticalAlignment = Alignment.Top) {
                                Icon(
                                    imageVector = if (index == task.events.lastIndex && task.running) Icons.Rounded.MoreHoriz
                                    else Icons.Rounded.CheckCircle,
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp),
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                                Text(
                                    text = event.title,
                                    modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                val time = ((event.time - task.startedAt).coerceAtLeast(0) / 1000)
                                Text(
                                    text = "%d:%02d".format(time / 60, time % 60),
                                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            if (task.running && !task.paused && task.confirmation == null) {
                                ContainedLoadingIndicator(Modifier.size(28.dp))
                            } else {
                                Icon(
                                    imageVector = if (task.paused) Icons.Rounded.PauseCircle else Icons.Rounded.CheckCircle,
                                    contentDescription = null,
                                    modifier = Modifier.size(24.dp),
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            }
                            Text(
                                text = task.detail.ifBlank { context.getString(task.status) },
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }
            }
        }
        PanelReveal(!enlarged) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.72f),
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                ) {
                    Text(
                        text = if (task.limit == 0) stringResource(R.string.step_count_unlimited, task.step)
                        else stringResource(R.string.step_count, task.step, task.limit),
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
        }
        TaskConfirmation(host)
        TaskControls(host)
    }
}

@Composable
private fun LiveScreen(host: AssistantOverlay) {
    val task = TaskState.current
    val blurEnabled = LocalBlurEnabled.current
    var frame by remember { mutableStateOf(PreviewFrame()) }
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(task.startedAt, task.background) {
        // Poll only while this pane is composed. Closing it cancels refreshes; no frame is saved.
        while (isActive) {
            frame = withContext(Dispatchers.IO) { host.previewFrame() }
            now = SystemClock.elapsedRealtime()
            delay(650)
        }
    }
    val bitmap = frame.bitmap
    val previewHeight by animateDpAsState(
        targetValue = (LocalConfiguration.current.screenHeightDp * if (host.previewExpanded) 0.68f else 0.44f).dp,
        animationSpec = AssistantMotion.spatial(),
        label = "preview bounds",
    )
    val imageAlpha by animateFloatAsState(
        targetValue = if (bitmap == null) 0f else 1f,
        animationSpec = AssistantMotion.effects(),
        label = "preview first frame",
    )
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.frostedInnerContainerColor(blurEnabled),
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.24f)),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier.fillMaxWidth().height(previewHeight),
                contentAlignment = Alignment.Center,
            ) {
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = stringResource(R.string.live_screen),
                        modifier = Modifier.fillMaxHeight()
                            .aspectRatio(bitmap.width.toFloat() / bitmap.height)
                            .clip(RoundedCornerShape(16.dp))
                            .graphicsLayer { alpha = imageAlpha.coerceIn(0f, 1f) },
                        contentScale = ContentScale.Fit,
                    )
                } else {
                    Column(
                        modifier = Modifier.padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (frame.error.isBlank()) {
                            ContainedLoadingIndicator(Modifier.size(48.dp))
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.VisibilityOff,
                                contentDescription = null,
                                modifier = Modifier.size(32.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(
                            text = frame.error.ifBlank { stringResource(R.string.preview_connecting) },
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (bitmap != null) {
                    Text(
                        text = stringResource(R.string.preview_updated, ((now - frame.takenAt) / 1000).coerceAtLeast(0)),
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Spacer(Modifier.weight(1f))
                }
                ToolIcon(
                    icon = if (host.previewExpanded) Icons.Rounded.CloseFullscreen else Icons.Rounded.OpenInFull,
                    label = if (host.previewExpanded) R.string.shrink_preview else R.string.enlarge_preview,
                    tonal = true,
                ) { host.previewExpanded = !host.previewExpanded }
            }
        }
    }
}

@Composable
internal fun TaskConfirmation(host: AssistantOverlay) {
    val confirmation = TaskState.current.confirmation
    var question by remember { mutableStateOf(confirmation.orEmpty()) }
    if (confirmation != null) SideEffect { question = confirmation }
    PanelReveal(confirmation != null) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.85f),
            contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
            border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.28f)),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.VerifiedUser,
                        contentDescription = null,
                        modifier = Modifier.padding(top = 2.dp).size(20.dp),
                        tint = MaterialTheme.colorScheme.tertiary,
                    )
                    Text(
                        question,
                        Modifier.heightIn(max = 144.dp).verticalScroll(rememberScrollState()),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                Row(
                    Modifier.align(Alignment.End),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    androidx.compose.material3.TextButton(onClick = { host.command(AssistantService.STOP) }) {
                        Text(stringResource(R.string.cancel))
                    }
                    Button(
                        onClick = { host.command(AssistantService.APPROVE) },
                        shapes = ButtonDefaults.shapes(),
                    ) {
                        Icon(Icons.Rounded.Check, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                        Text(stringResource(R.string.continue_task))
                    }
                }
            }
        }
    }
}

@Composable
internal fun TaskControls(host: AssistantOverlay) {
    val task = TaskState.current
    val blurEnabled = LocalBlurEnabled.current
    if (!task.running) return
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.frostedInnerContainerColor(blurEnabled),
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.24f)),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilledTonalIconButton(
                onClick = { host.supplement = false; host.command(AssistantService.PAUSE) },
                shapes = IconButtonDefaults.shapes(),
                enabled = task.confirmation == null && !host.takingOver,
            ) {
                AnimatedGlyph(
                    icon = if (task.paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                    description = stringResource(if (task.paused) R.string.resume else R.string.pause),
                )
            }
            ToolIcon(Icons.Rounded.ChatBubbleOutline, R.string.supplement, tonal = true) { host.edit() }
            if (task.operating) {
                FilledTonalIconButton(
                    onClick = { host.command(AssistantService.TAKEOVER) },
                    shapes = IconButtonDefaults.shapes(),
                    enabled = !host.takingOver,
                ) {
                    if (host.takingOver) LoadingIndicator(Modifier.size(24.dp))
                    else Icon(Icons.Rounded.TouchApp, stringResource(R.string.take_over))
                }
            }
            FilledIconButton(
                onClick = { host.command(AssistantService.STOP) },
                shapes = IconButtonDefaults.shapes(),
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                ),
            ) {
                Icon(Icons.Rounded.Stop, stringResource(R.string.stop))
            }
        }
    }
}
