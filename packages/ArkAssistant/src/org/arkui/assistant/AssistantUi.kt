/* Copyright (C) 2026 The ArkUI Project; SPDX-License-Identifier: Apache-2.0 */
@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package org.arkui.assistant

import android.Manifest
import android.app.PendingIntent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.ResultReceiver
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.view.WindowManager
import android.widget.ImageView
import androidx.activity.ComponentActivity
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.delay

class AssistantActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
        overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
    }

    override fun onResume() {
        super.onResume()
        if (isFinishing) return
        try {
            startService(Intent(this, AssistantService::class.java).setAction(
                if (intent.getBooleanExtra("progress", false)) AssistantService.PROGRESS else AssistantService.SHOW))
        } catch (e: android.app.BackgroundServiceStartNotAllowedException) {
            android.util.Log.w("ArkAssistant", "Assistant service launch rejected", e)
        } finally {
            finish()
        }
    }
}

class AssistantShortcutActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
        overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        val powerSession = intent.getParcelableExtra(
            org.arkui.assistant.protocol.AssistantInvocation.EXTRA_POWER_KEY_SESSION,
            ResultReceiver::class.java)
        if (!getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked && ConfigStore(this).enabled) {
            startService(Intent(this, AssistantService::class.java).setAction(AssistantService.INVOKE)
                .putExtra(org.arkui.assistant.protocol.AssistantInvocation.EXTRA_ACTION,
                    intent.getIntExtra(org.arkui.assistant.protocol.AssistantInvocation.EXTRA_ACTION, 0))
                .putExtra(org.arkui.assistant.protocol.AssistantInvocation.EXTRA_ENTRY,
                    intent.getStringExtra(org.arkui.assistant.protocol.AssistantInvocation.EXTRA_ENTRY))
                .putExtra(org.arkui.assistant.protocol.AssistantInvocation.EXTRA_POWER_KEY_SESSION,
                    powerSession))
        } else powerSession?.send(org.arkui.assistant.protocol.AssistantInvocation.POWER_KEY_CANCEL, null)
        finish()
    }
}

class AssistantPermissionActivity : ComponentActivity() {
    private var permission = ""
    private var delivered = false
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
        overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        val voiceRequest = intent.getStringExtra(VOICE_REQUEST)
        if (voiceRequest != null && voiceResult?.first != voiceRequest) {
            finish()
            return
        }
        permission = if (intent.getBooleanExtra("notifications", false)) Manifest.permission.POST_NOTIFICATIONS else Manifest.permission.RECORD_AUDIO
        if (checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) requestPermissions(arrayOf(permission), 1)
        else window.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
    }
    override fun onPostResume() {
        super.onPostResume()
        if (checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) deliver(true)
    }
    override fun onRequestPermissionsResult(code: Int, permissions: Array<String>, grants: IntArray) {
        super.onRequestPermissionsResult(code, permissions, grants)
        window.decorView.post { deliver(grants.firstOrNull() == PackageManager.PERMISSION_GRANTED) }
    }
    private fun deliver(granted: Boolean) {
        if (delivered) return
        delivered = true
        val request = intent.getStringExtra(VOICE_REQUEST)
        if (request != null) {
            val pending = voiceResult?.takeIf { it.first == request }
            if (pending == null) {
                finish()
                return
            }
            voiceResult = null
            pending.second(granted)
        } else {
            val callback = result
            result = null
            callback?.invoke(granted)
        }
        finishAndRemoveTask()
    }

    companion object {
        internal const val VOICE_REQUEST = "voice_permission_request"
        internal var voiceResult: Pair<String, (Boolean) -> Unit>? = null
        internal var result: ((Boolean) -> Unit)? = null
    }
}

@Composable
internal fun ToolIcon(
    icon: ImageVector,
    label: Int,
    tonal: Boolean = false,
    tint: Color = Color.Unspecified,
    action: () -> Unit,
) {
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(),
        tooltip = { PlainTooltip { Text(stringResource(label)) } },
        state = rememberTooltipState(),
    ) {
        if (tonal) {
            val colors = if (tint == Color.Unspecified) {
                IconButtonDefaults.filledTonalIconButtonColors(
                    containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f),
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            } else {
                IconButtonDefaults.filledTonalIconButtonColors(
                    containerColor = tint.copy(alpha = 0.14f),
                    contentColor = tint,
                )
            }
            FilledTonalIconButton(
                onClick = action,
                shapes = IconButtonDefaults.shapes(),
                colors = colors,
            ) {
                AnimatedGlyph(icon, stringResource(label), Modifier.size(20.dp))
            }
        } else {
            val colors = if (tint == Color.Unspecified) {
                IconButtonDefaults.iconButtonColors(contentColor = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                IconButtonDefaults.iconButtonColors(contentColor = tint)
            }
            IconButton(
                onClick = action,
                shapes = IconButtonDefaults.shapes(),
                colors = colors,
            ) {
                AnimatedGlyph(icon, stringResource(label), Modifier.size(22.dp))
            }
        }
    }
}

@Composable
internal fun AssistantBadge(modifier: Modifier = Modifier.size(32.dp), iconSize: Dp = 17.dp) {
    val orbit = LocalOrbitLight.current
    val badgeShape = MaterialShapes.SoftBurst.toShape()
    Surface(
        modifier = modifier,
        shape = badgeShape,
        color = if (orbit) AssistantOrbit.Purple else MaterialTheme.colorScheme.primaryContainer,
        contentColor = if (orbit) Color.White else MaterialTheme.colorScheme.onPrimaryContainer,
    ) {
        Box(modifier = if (orbit) Modifier.orbitFill() else Modifier, contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(iconSize))
        }
    }
}

@Composable
internal fun AssistantDrawer(host: AssistantOverlay) {
    val context = LocalContext.current
    val task = TaskState.current
    val configured = host.configured
    val blurEnabled = LocalBlurEnabled.current
    val glowPalette = rememberGlowPalette()
    val orbit = LocalOrbitLight.current
    val voiceShown = host.voice.visible
    val voiceReveal = animateFloatAsState(
        targetValue = if (voiceShown) 1f else 0f,
        animationSpec = AssistantMotion.effects(),
        label = "invocation to voice glow",
    )
    val sheet = host.expanded && configured
    val sheetProgress = animateFloatAsState(
        targetValue = if (sheet) 1f else 0f,
        animationSpec = AssistantMotion.spatial(),
        label = "sheet expansion",
    )
    val backdropColor = animateColorAsState(
        targetValue = if (voiceShown) (if (orbit) AssistantOrbit.Blue else glowPalette.primary) else MaterialTheme.colorScheme.surfaceContainerLow,
        animationSpec = AssistantMotion.effects(),
        label = "backdrop color",
    )
    val showComposer = !task.running || host.supplement
    val targetSheetColor = MaterialTheme.colorScheme.frostedContainerColor(
        FrostedTone.Sheet, blurEnabled, LocalAdvancedMaterialEnabled.current && blurEnabled,
    )
    val panelColor = animateColorAsState(
        targetValue = if (sheet) targetSheetColor else targetSheetColor.copy(alpha = 0f),
        animationSpec = AssistantMotion.effects(),
        label = "sheet surface",
    )
    val sheetRimColor = if (blurEnabled) {
        Color.White.copy(alpha = 0.28f)
    } else {
        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.42f)
    }
    val panelTop = animateDpAsState(
        targetValue = if (sheet) 4.dp else 10.dp,
        animationSpec = AssistantMotion.spatial(),
        label = "sheet top",
    )
    val drag by animateFloatAsState(
        targetValue = host.dragOffset,
        animationSpec = if (host.dragging) snap() else AssistantMotion.fastSpatial(),
        label = "drawer drag",
    )
    val maxDragPx = with(LocalDensity.current) { 96.dp.toPx() }
    val voiceActive = host.voice.active
    LaunchedEffect(showComposer, voiceActive, host.progress, host.textInput) {
        host.setImeInputEnabled(showComposer && host.textInput && !host.progress && !voiceActive)
    }
    val keyboardInset = WindowInsets.ime.getBottom(LocalDensity.current)
    LaunchedEffect(host, backdropColor, voiceShown, keyboardInset, voiceReveal, sheetProgress, glowPalette) {
        snapshotFlow {
            Triple(
                backdropColor.value,
                voiceReveal.value,
                if (voiceShown) voiceReveal.value else (1f - sheetProgress.value).coerceIn(0f, 1f),
            )
        }.collect { (color, reveal, ambient) ->
            host.setBackdrop(color.toArgb(), voiceShown, ambient, keyboardInset, reveal, glowPalette)
        }
    }
    val panelShape = remember { RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp) }
    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
        Column(
            modifier = Modifier.fillMaxWidth().imePadding(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            AnimatedContent(
                targetState = voiceShown,
                modifier = Modifier.widthIn(max = 640.dp).fillMaxWidth()
                    .graphicsLayer {
                        translationY = drag
                        val dragScale = 1f - (abs(drag) / maxDragPx).coerceIn(0f, 1f) * 0.02f
                        scaleX = dragScale
                        scaleY = dragScale
                    },
                contentAlignment = Alignment.BottomCenter,
                transitionSpec = {
                    ((fadeIn(AssistantMotion.defaultEffectsSpec()) +
                        slideInVertically(AssistantMotion.enterOverlaySpatial()) { it / 5 })
                        togetherWith (fadeOut(AssistantMotion.fastEffectsSpec()) +
                            slideOutVertically(AssistantMotion.exitOverlaySpatial()) { it / 8 }))
                        .using(AssistantMotion.sizeTransform(clip = false))
                },
                label = "voice panel",
            ) { listening ->
                if (listening && configured) {
                    VoicePanel(host, glowPalette)
                } else {
                    val bottomInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
                    val bottomPadding = maxOf(22.dp, bottomInset + 10.dp)
                    val panelPadding = remember(panelTop, bottomPadding) {
                        DrawerPadding(16.dp, panelTop, bottomPadding)
                    }
                    val floatingBlurAlpha: () -> Float = remember(sheetProgress) {
                        { (1f - sheetProgress.value).coerceIn(0f, 1f) }
                    }
                    Column(
                        modifier = Modifier.fillMaxWidth()
                            .assistantBlurRegion(
                                topStart = 32.dp,
                                topEnd = 32.dp,
                                bottomEnd = 0.dp,
                                bottomStart = 0.dp,
                                radius = AssistantGlassDefaults.SheetBlurRadius,
                                enabled = configured,
                                alpha = { sheetProgress.value },
                            )
                            .drawWithCache {
                                val outline = panelShape.createOutline(size, layoutDirection, this)
                                val strokePx = 0.5.dp.toPx()
                                onDrawBehind {
                                    val fill = panelColor.value
                                    if (fill.alpha > 0.005f) {
                                        drawOutline(outline, fill)
                                        drawOutline(
                                            outline = outline,
                                            color = sheetRimColor.copy(alpha = (sheetRimColor.alpha * sheetProgress.value).coerceIn(0f, 1f)),
                                            style = Stroke(width = strokePx),
                                        )
                                    }
                                }
                            }
                            .padding(panelPadding),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (!configured) {
                            AssistantSetupPanel(onConfigure = { host.settings() })
                        } else {
                            DrawerHandle(host, sheet)
                            PanelReveal(sheet) {
                                Column(
                                    modifier = Modifier.padding(bottom = 4.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    DrawerHeader(host)
                                    AnimatedContent(
                                        targetState = host.progress,
                                        transitionSpec = {
                                            AssistantMotion.content().using(AssistantMotion.sizeTransform(clip = false))
                                        },
                                        label = "drawer page",
                                    ) { progress ->
                                        if (progress) ProgressPanel(host) else ConversationPanel(host)
                                    }
                                }
                            }
                            PanelReveal(task.running && !sheet && (task.appLaunched || task.confirmation != null)) {
                                AssistantFrostedSurface(
                                    modifier = Modifier.fillMaxWidth(),
                                    topStart = 26.dp,
                                    tone = FrostedTone.Card,
                                    blurEnabledOverride = !sheet,
                                    blurAlpha = floatingBlurAlpha,
                                ) {
                                    Column(
                                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                                        verticalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        ) {
                                            if (task.confirmation == null && !task.paused) {
                                                LoadingIndicator(Modifier.size(22.dp))
                                            } else {
                                                Icon(
                                                    imageVector = if (task.confirmation != null) Icons.Rounded.VerifiedUser else Icons.Rounded.PauseCircle,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(20.dp),
                                                    tint = MaterialTheme.colorScheme.primary,
                                                )
                                            }
                                            AnimatedContent(
                                                targetState = task.detail.ifBlank { context.getString(task.status) },
                                                modifier = Modifier.weight(1f),
                                                transitionSpec = { AssistantMotion.content() },
                                                label = "execution status",
                                            ) { detail ->
                                                Text(
                                                    text = detail,
                                                    maxLines = if (task.confirmation != null) 3 else 2,
                                                    overflow = TextOverflow.Ellipsis,
                                                    style = MaterialTheme.typography.bodyMedium,
                                                )
                                            }
                                        }
                                        TaskConfirmation(host)
                                    }
                                }
                            }
                            PanelReveal(!task.running && !sheet && TaskState.messages.lastOrNull()?.user == false) {
                                AssistantFrostedSurface(
                                    modifier = Modifier.fillMaxWidth(),
                                    topStart = 26.dp,
                                    tone = FrostedTone.Card,
                                    blurEnabledOverride = !sheet,
                                    blurAlpha = floatingBlurAlpha,
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth()
                                            .clickable { host.expanded = true }
                                            .padding(horizontal = 16.dp, vertical = 14.dp),
                                        verticalAlignment = Alignment.Top,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        AssistantBadge(Modifier.size(28.dp), iconSize = 15.dp)
                                        Text(
                                            text = TaskState.messages.lastOrNull()?.text.orEmpty(),
                                            modifier = Modifier.weight(1f),
                                            maxLines = 3,
                                            overflow = TextOverflow.Ellipsis,
                                            style = MaterialTheme.typography.bodyLarge,
                                        )
                                        Icon(
                                            imageVector = Icons.Rounded.KeyboardArrowUp,
                                            contentDescription = stringResource(R.string.expand_messages),
                                            modifier = Modifier.size(20.dp),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                            val footer = when {
                                host.progress -> "none"
                                !showComposer -> "running"
                                task.running -> "supplement"
                                else -> "composer"
                            }
                            AnimatedContent(
                                targetState = footer,
                                contentAlignment = Alignment.BottomCenter,
                                transitionSpec = {
                                    AssistantMotion.content().using(AssistantMotion.sizeTransform(clip = false))
                                },
                                label = "composer execution transition",
                            ) { state ->
                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    if (state == "running" || state == "supplement") {
                                        RunningBar(host, sheet, floatingBlurAlpha)
                                    }
                                    if (state == "composer" || state == "supplement") {
                                        Composer(host, sheet, floatingBlurAlpha, glowPalette)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Read animated padding during measurement, without recomposing the drawer every frame. */
private class DrawerPadding(
    private val horizontal: Dp,
    private val top: State<Dp>,
    private val bottom: Dp,
) : PaddingValues {
    override fun calculateLeftPadding(layoutDirection: LayoutDirection) = horizontal
    override fun calculateTopPadding() = top.value
    override fun calculateRightPadding(layoutDirection: LayoutDirection) = horizontal
    override fun calculateBottomPadding() = bottom
}

@Composable
private fun DrawerHandle(host: AssistantOverlay, sheet: Boolean) {
    val height by animateDpAsState(
        targetValue = if (sheet) 18.dp else 0.dp,
        animationSpec = AssistantMotion.spatial(),
        label = "drawer handle height",
    )
    val pillWidth by animateDpAsState(
        targetValue = if (host.dragging) 48.dp else 36.dp,
        animationSpec = AssistantMotion.fastSpatial(),
        label = "drawer handle width",
    )
    val alpha by animateFloatAsState(
        targetValue = if (sheet) 1f else 0f,
        animationSpec = AssistantMotion.effects(),
        label = "handle opacity",
    )
    if (height > 0.dp) {
        Box(
            modifier = Modifier.fillMaxWidth().height(height).assistantDrag(host),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier.size(pillWidth, 4.dp)
                    .graphicsLayer { this.alpha = alpha.coerceIn(0f, 1f) }
                    .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.36f), CircleShape),
            )
        }
    }
}

private fun Modifier.assistantDrag(host: AssistantOverlay) = pointerInput(host) {
    var distance = 0f
    var velocity = 0f
    var lastTime = 0L
    fun settle() { host.dragging = false; host.dragOffset = 0f }
    detectVerticalDragGestures(
        onDragStart = { distance = 0f; velocity = 0f; lastTime = 0L; host.dragging = true },
        onDragCancel = { settle() },
        onDragEnd = {
            val threshold = 30.dp.toPx()
            val flingSpeed = 0.45f * density // px/ms
            when {
                distance > threshold || (distance > 8.dp.toPx() && velocity > flingSpeed) -> {
                    if (host.expanded) host.collapse() else host.minimize()
                }
                distance < -threshold || (distance < -8.dp.toPx() && velocity < -flingSpeed) -> {
                    if (TaskState.current.running) host.openProgress() else host.expanded = true
                }
            }
            settle()
        },
    ) { change, amount ->
        val now = change.uptimeMillis
        if (lastTime != 0L && now > lastTime) {
            val instant = amount / (now - lastTime).toFloat()
            velocity = velocity * 0.55f + instant * 0.45f
        }
        lastTime = now
        change.consume()
        distance += amount
        host.dragOffset = (distance * 0.32f).coerceIn(-64.dp.toPx(), 96.dp.toPx())
    }
}

@Composable
private fun DrawerHeader(host: AssistantOverlay) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (host.progress) {
            ToolIcon(Icons.AutoMirrored.Rounded.ArrowBack, R.string.expand_messages) {
                host.closeProgress()
            }
        } else {
            AssistantBadge(Modifier.size(34.dp), iconSize = 18.dp)
        }
        AnimatedContent(
            targetState = stringResource(if (host.progress) R.string.task_progress else R.string.assistant_title),
            modifier = Modifier.weight(1f),
            transitionSpec = { AssistantMotion.content() },
            label = "drawer title",
        ) { title ->
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (!TaskState.current.running) {
            ToolIcon(Icons.Rounded.AddComment, R.string.new_task) { host.command(AssistantService.NEW) }
        }
        ToolIcon(Icons.Rounded.PictureInPictureAlt, R.string.minimize) { host.minimize() }
        ToolIcon(Icons.Rounded.KeyboardArrowDown, R.string.collapse_messages) { host.collapse() }
    }
}

@Composable
private fun RunningBar(host: AssistantOverlay, inSheet: Boolean, floatingBlurAlpha: () -> Float) {
    val task = TaskState.current
    val blurEnabled = LocalBlurEnabled.current
    val capsule = task.appLaunched || task.background || !task.operating
    val body: @Composable () -> Unit = {
        AnimatedContent(
            targetState = capsule,
            transitionSpec = { AssistantMotion.content() },
            label = "execution toolbar",
        ) { isCapsule ->
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                if (isCapsule) {
                    Row(
                        modifier = Modifier.weight(1f)
                            .clip(RoundedCornerShape(22.dp))
                            .clickable { host.openProgress() }
                            .padding(horizontal = 6.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        AnimatedContent(
                            targetState = task.appPackage to task.appLabel,
                            transitionSpec = { AssistantMotion.content() },
                            label = "executing app",
                        ) { app ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                if (app.first.isNotBlank()) {
                                    AppIcon(app.first, Modifier.size(26.dp))
                                } else if (!task.paused) {
                                    LoadingIndicator(Modifier.size(26.dp))
                                } else {
                                    AssistantBadge(Modifier.size(28.dp), iconSize = 15.dp)
                                }
                                Column(Modifier.weight(1f, fill = false)) {
                                    Text(
                                        text = app.second.ifBlank { stringResource(R.string.assistant_title) },
                                        style = MaterialTheme.typography.titleSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = stringResource(if (task.background) R.string.background_mode else task.status),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
                ExecutionAction(Icons.Rounded.ChatBubbleOutline, R.string.supplement, isCapsule) { host.edit() }
                if (!isCapsule) Spacer(Modifier.width(4.dp))
                ExecutionAction(
                    icon = if (task.paused) Icons.Rounded.PlayArrow else if (task.operating) Icons.Rounded.TouchApp else Icons.Rounded.Pause,
                    label = if (task.paused) R.string.resume else if (task.operating) R.string.take_over else R.string.pause,
                    stacked = isCapsule,
                    tint = MaterialTheme.colorScheme.primary,
                    enabled = !host.takingOver,
                ) {
                    host.supplement = false
                    host.command(if (task.paused || !task.operating) AssistantService.PAUSE else AssistantService.TAKEOVER)
                }
                if (!isCapsule) Spacer(Modifier.weight(1f))
                ExecutionAction(
                    icon = Icons.Rounded.Stop,
                    label = R.string.stop,
                    stacked = isCapsule,
                    tint = MaterialTheme.colorScheme.error,
                ) {
                    host.command(AssistantService.STOP)
                }
                if (isCapsule) {
                    IconButton(
                        onClick = { host.openProgress() },
                        shapes = IconButtonDefaults.shapes(),
                        modifier = Modifier.size(40.dp),
                    ) {
                        Icon(
                            Icons.Rounded.OpenInFull,
                            stringResource(R.string.task_progress),
                            Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }

    if (!inSheet) {
        AssistantFrostedSurface(
            modifier = Modifier.assistantDrag(host),
            topStart = 30.dp,
            tone = FrostedTone.Pill,
            blurRadius = AssistantGlassDefaults.PillBlurRadius,
            blurAlpha = floatingBlurAlpha,
            content = body,
        )
    } else {
        Surface(
            shape = RoundedCornerShape(26.dp),
            color = MaterialTheme.colorScheme.frostedInnerContainerColor(blurEnabled),
            border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f)),
            content = body,
        )
    }
}

@Composable
private fun ExecutionAction(
    icon: ImageVector,
    label: Int,
    stacked: Boolean,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    enabled: Boolean = true,
    action: () -> Unit,
) {
    val shape = RoundedCornerShape(20.dp)
    val modifier = Modifier.height(48.dp).widthIn(min = 48.dp)
        .clip(shape)
        .clickable(enabled = enabled, role = Role.Button, onClick = action)
    if (stacked) {
        Column(
            modifier = modifier.padding(horizontal = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            AnimatedGlyph(icon, null, Modifier.size(20.dp), tint = tint)
            Spacer(Modifier.height(2.dp))
            AnimatedContent(stringResource(label), transitionSpec = { AssistantMotion.content() }, label = "action label") {
                Text(it, style = MaterialTheme.typography.labelSmall, color = tint, maxLines = 1)
            }
        }
    } else {
        Row(
            modifier = modifier.padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            AnimatedGlyph(icon, null, Modifier.size(18.dp), tint = tint)
            Text(stringResource(label), style = MaterialTheme.typography.labelLarge, color = tint, maxLines = 1)
        }
    }
}

@Composable
internal fun AppIcon(packageName: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val drawable = remember(packageName) { runCatching { context.packageManager.getApplicationIcon(packageName) }.getOrNull() }
    AndroidView(
        factory = { ImageView(it).apply { scaleType = ImageView.ScaleType.FIT_CENTER } },
        modifier = modifier,
        update = { it.setImageDrawable(drawable) },
    )
}

@Composable
private fun Composer(
    host: AssistantOverlay,
    inSheet: Boolean,
    floatingBlurAlpha: () -> Float,
    glowPalette: GlowPalette,
) {
    val orbit = LocalOrbitLight.current
    var more by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val blurEnabled = LocalBlurEnabled.current
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val speakInteraction = remember { MutableInteractionSource() }
    val speakPressed by speakInteraction.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (speakPressed) 0.985f else 1f,
        animationSpec = AssistantMotion.fastSpatial(),
        label = "composer press scale",
    )
    // One-shot luminous rim sweep when the frosted capsule enters, handing off the wake glow.
    val wakeShimmer = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        wakeShimmer.animateTo(1f, tween(durationMillis = 1050, easing = LinearEasing))
    }
    LaunchedEffect(host.textInput) {
        if (host.textInput) { delay(80); focus.requestFocus(); keyboard?.show() }
    }

    val pillShape = remember { RoundedCornerShape(30.dp) }
    val shimmerModifier = Modifier.drawWithCache {
        val outline = pillShape.createOutline(size, layoutDirection, this)
        val strokePx = 1.25.dp.toPx()
        onDrawWithContent {
            drawContent()
            val t = wakeShimmer.value
            if (t in 0.001f..0.999f) {
                val fade = (sin(t * PI).toFloat()).coerceIn(0f, 1f) * 0.85f
                val startX = (t * 2.2f - 0.6f) * size.width
                val brush = Brush.linearGradient(
                    colors = if (orbit) listOf(
                        Color.Transparent,
                        AssistantOrbit.Blue.copy(alpha = fade),
                        AssistantOrbit.Purple.copy(alpha = fade),
                        Color.White.copy(alpha = fade * 0.85f),
                        AssistantOrbit.Pink.copy(alpha = fade),
                        AssistantOrbit.Orange.copy(alpha = fade * 0.8f),
                        Color.Transparent,
                    ) else listOf(
                        Color.Transparent,
                        glowPalette.primary.copy(alpha = fade),
                        glowPalette.secondary.copy(alpha = fade),
                        Color.White.copy(alpha = fade * 0.85f),
                        glowPalette.tertiary.copy(alpha = fade * 0.7f),
                        Color.Transparent,
                    ),
                    start = Offset(startX - size.width * 0.55f, 0f),
                    end = Offset(startX + size.width * 0.55f, size.height),
                )
                drawOutline(outline = outline, brush = brush, style = Stroke(width = strokePx))
            }
        }
    }

    val composerBody: @Composable () -> Unit = {
        Row(
            modifier = Modifier.fillMaxWidth()
                .animateContentSize(animationSpec = AssistantMotion.spatial())
                .padding(horizontal = 6.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            ToolIcon(Icons.Rounded.CenterFocusStrong, R.string.tool_capture) {
                host.draft = context.getString(R.string.summarize_prompt); host.openKeyboard()
            }
            AnimatedContent(
                targetState = host.textInput,
                modifier = Modifier.weight(1f),
                transitionSpec = {
                    fadeIn(AssistantMotion.defaultEffectsSpec()) togetherWith fadeOut(AssistantMotion.fastEffectsSpec())
                },
                label = "input method",
            ) { textInput ->
                if (textInput) {
                    BasicTextField(
                        value = host.draft,
                        onValueChange = { host.draft = it.take(6000) },
                        modifier = Modifier.fillMaxWidth().focusRequester(focus)
                            .padding(horizontal = 8.dp, vertical = 12.dp).heightIn(max = 96.dp),
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        maxLines = 3,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { host.submit() }),
                        decorationBox = { input ->
                            Box {
                                if (host.draft.isEmpty()) {
                                    Text(
                                        text = stringResource(R.string.prompt_hint),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        style = MaterialTheme.typography.bodyLarge,
                                    )
                                }
                                input()
                            }
                        },
                    )
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth().height(48.dp)
                            .clip(CircleShape)
                            .combinedClickable(
                                interactionSource = speakInteraction,
                                indication = ripple(),
                                role = Role.Button,
                                onClick = { host.startVoice() },
                                onLongClick = { host.startHeldVoice() },
                            ),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AutoAwesome,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.speak),
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                        )
                    }
                }
            }
            AnimatedContent(
                targetState = host.textInput,
                modifier = Modifier.size(48.dp),
                contentAlignment = Alignment.Center,
                transitionSpec = {
                    (fadeIn(AssistantMotion.defaultEffectsSpec()) +
                        scaleIn(AssistantMotion.fastSpatialSpec(), initialScale = 0.8f)) togetherWith
                        (fadeOut(AssistantMotion.fastEffectsSpec()) +
                            scaleOut(AssistantMotion.exitOverlaySpatial(), targetScale = 0.8f))
                },
                label = "input action",
            ) { textInput ->
                if (!textInput) {
                    ToolIcon(Icons.Rounded.Keyboard, R.string.keyboard_input) { host.openKeyboard() }
                } else {
                    FilledIconButton(
                        onClick = { if (host.draft.isBlank()) host.startVoice() else host.submit() },
                        shapes = IconButtonDefaults.shapes(),
                        modifier = Modifier.size(44.dp),
                    ) {
                        AnimatedGlyph(
                            icon = if (host.draft.isBlank()) Icons.Rounded.Mic else Icons.Rounded.ArrowUpward,
                            description = stringResource(if (host.draft.isBlank()) R.string.voice_input else R.string.send),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
            Box {
                ToolIcon(Icons.Rounded.Add, R.string.more) { more = true }
                DropdownMenu(
                    expanded = more,
                    onDismissRequest = { more = false },
                    shape = RoundedCornerShape(24.dp),
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                ) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.new_task)) },
                        leadingIcon = { Icon(Icons.Rounded.AddComment, null) },
                        onClick = { more = false; host.command(AssistantService.NEW) },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.expand_messages)) },
                        leadingIcon = { Icon(Icons.Rounded.ChatBubbleOutline, null) },
                        onClick = { more = false; host.closeProgress(); host.expanded = true },
                    )
                    if (TaskState.current.appPackage.isNotBlank()) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.block_current_app)) },
                            leadingIcon = { Icon(Icons.Rounded.Block, null) },
                            onClick = {
                                more = false
                                val store = ConfigStore(context)
                                store.setBlockedApps(store.blockedApps() + TaskState.current.appPackage)
                                host.command(AssistantService.STOP)
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.settings)) },
                        leadingIcon = { Icon(Icons.Rounded.Settings, null) },
                        onClick = { more = false; host.settings() },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.close)) },
                        leadingIcon = { Icon(Icons.Rounded.Close, null) },
                        onClick = { more = false; host.hide() },
                    )
                }
            }
        }
    }

    val motionModifier = Modifier.graphicsLayer {
        scaleX = pressScale
        scaleY = pressScale
    }.assistantDrag(host)

    if (!inSheet) {
        AssistantFrostedSurface(
            modifier = motionModifier.then(shimmerModifier),
            topStart = 30.dp,
            tone = FrostedTone.Pill,
            blurRadius = AssistantGlassDefaults.PillBlurRadius,
            blurAlpha = floatingBlurAlpha,
            emphasizedBorder = host.textInput,
            content = composerBody,
        )
    } else {
        Surface(
            modifier = motionModifier,
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.frostedInnerContainerColor(blurEnabled),
            border = BorderStroke(
                width = 0.5.dp,
                color = if (host.textInput) MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
                else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.28f),
            ),
            content = composerBody,
        )
    }
}

@Composable
private fun ConversationPanel(host: AssistantOverlay) {
    val context = LocalContext.current
    val speech = remember(context) { SpeechOutput(context.applicationContext) }
    DisposableEffect(host, speech) {
        host.stopSpeechOutput = speech::stop
        onDispose {
            host.stopSpeechOutput = null
            speech.close()
        }
    }
    val blurEnabled = LocalBlurEnabled.current
    val messages = TaskState.messages
    val task = TaskState.current
    val initialCount = remember { messages.size }
    val scroll = rememberScrollState()
    LaunchedEffect(messages.size, task.step) { delay(50); scroll.animateScrollTo(scroll.maxValue) }
    Column(Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.fillMaxWidth()
                .heightIn(min = 96.dp, max = (LocalConfiguration.current.screenHeightDp * 0.50f).dp)
                .verticalScroll(scroll)
                .padding(horizontal = 2.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            messages.forEachIndexed { index, message ->
                key(index, message) {
                    val appeared = remember { MutableTransitionState(index < initialCount).apply { targetState = true } }
                    AnimatedVisibility(
                        visibleState = appeared,
                        enter = fadeIn(AssistantMotion.effects()) +
                            slideInVertically(AssistantMotion.spatial()) { it.coerceAtMost(44) },
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = if (message.user) Alignment.End else Alignment.Start,
                        ) {
                            if (message.user) {
                                Surface(
                                    shape = RoundedCornerShape(24.dp, 24.dp, 8.dp, 24.dp),
                                    color = MaterialTheme.colorScheme.primary,
                                    contentColor = MaterialTheme.colorScheme.onPrimary,
                                ) {
                                    Text(
                                        text = message.text,
                                        modifier = Modifier.widthIn(max = 300.dp)
                                            .padding(horizontal = 16.dp, vertical = 12.dp),
                                        style = MaterialTheme.typography.bodyLarge,
                                    )
                                }
                            } else {
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(24.dp, 24.dp, 24.dp, 8.dp),
                                    color = MaterialTheme.colorScheme.frostedInnerContainerColor(blurEnabled),
                                    border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.24f)),
                                ) {
                                    Column(Modifier.padding(start = 16.dp, end = 12.dp, top = 14.dp, bottom = 6.dp)) {
                                        Text(message.text, style = MaterialTheme.typography.bodyLarge)
                                        val zh = PersonaText.isZh(context)
                                        fun t(en: String, zhText: String) = if (zh) zhText else en
                                        val userPrompt = remember(messages, index) {
                                            messages.subList(0, index).lastOrNull { it.user }?.text.orEmpty()
                                        }
                                        var rated by remember(message) { mutableStateOf(0) }
                                        var complain by remember(message) { mutableStateOf(false) }
                                        Row(
                                            modifier = Modifier.padding(top = 6.dp),
                                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                                        ) {
                                            if (speech.available) {
                                                val reading = speech.reading == index
                                                ToolIcon(
                                                    if (reading) Icons.Rounded.Stop else Icons.Rounded.VolumeUp,
                                                    if (reading) R.string.stop else R.string.voice_read_aloud,
                                                ) {
                                                    if (reading) speech.stop()
                                                    else {
                                                        host.voice.cancel()
                                                        speech.read(index, message.text)
                                                    }
                                                }
                                            }
                                            ToolIcon(Icons.Rounded.ContentCopy, R.string.copy) {
                                                context.getSystemService(ClipboardManager::class.java)
                                                    .setPrimaryClip(ClipData.newPlainText("ArkAI", message.text))
                                            }
                                            ToolIcon(Icons.Rounded.Share, R.string.share) {
                                                host.hide()
                                                context.startActivity(Intent.createChooser(
                                                    Intent(Intent.ACTION_SEND).setType("text/plain")
                                                        .putExtra(Intent.EXTRA_TEXT, message.text), null,
                                                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                            }
                                            IconButton(onClick = {
                                                if (rated == 0) {
                                                    host.feedback(userPrompt, message.text, 1)
                                                    rated = 1
                                                }
                                            }) {
                                                AnimatedGlyph(Icons.Rounded.ThumbUp,
                                                    t(if (rated > 0) "Marked helpful" else "Helpful", if (rated > 0) "已标记有帮助" else "回答有帮助"),
                                                    tint = if (rated > 0) MaterialTheme.colorScheme.primary else LocalContentColor.current)
                                            }
                                            IconButton(onClick = { complain = true }) {
                                                AnimatedGlyph(Icons.Rounded.ThumbDown,
                                                    t(if (rated < 0) "Marked not helpful" else "Not helpful", if (rated < 0) "已反馈需改进" else "回答需改进"),
                                                    tint = if (rated < 0) MaterialTheme.colorScheme.primary else LocalContentColor.current)
                                            }
                                        }
                                        if (complain) {
                                            var reason by remember(message) { mutableStateOf("") }
                                            AlertDialog(onDismissRequest = { complain = false },
                                                title = { Text(t("What should be better?", "哪里需要改进？")) },
                                                text = {
                                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                                        Text(t("Optional. ArkAI learns a reply-style preference from this and applies it next time.",
                                                            "选填。ArkAI 会据此学习答复方式偏好，下次回答生效。"),
                                                            style = MaterialTheme.typography.bodySmall,
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                                                        OutlinedTextField(reason, { reason = it.replace("\n", " ").take(200) },
                                                            Modifier.fillMaxWidth(), placeholder = {
                                                                Text(t("e.g. too long, too much detail", "例如：太长、太啰嗦"))
                                                            }, shape = RoundedCornerShape(16.dp), maxLines = 3)
                                                    }
                                                },
                                                confirmButton = {
                                                    TextButton(onClick = {
                                                        host.feedback(userPrompt, message.text, -1, reason.trim())
                                                        rated = -1; complain = false
                                                    }) { Text(t("Send feedback", "提交反馈")) }
                                                },
                                                dismissButton = { TextButton(onClick = { complain = false }) { Text(stringResource(R.string.cancel)) } })
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            PanelReveal(task.running) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(24.dp),
                    color = MaterialTheme.colorScheme.frostedInnerContainerColor(blurEnabled),
                    border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.24f)),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            ContainedLoadingIndicator(Modifier.size(36.dp))
                            AnimatedContent(
                                targetState = stringResource(task.status),
                                modifier = Modifier.weight(1f),
                                transitionSpec = { AssistantMotion.content() },
                                label = "conversation status",
                            ) { status ->
                                Text(status, style = MaterialTheme.typography.titleMedium)
                            }
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            ) {
                                Text(
                                    text = if (task.limit == 0) stringResource(R.string.step_count_unlimited, task.step)
                                    else stringResource(R.string.step_count, task.step, task.limit),
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            }
                        }
                        if (task.detail.isNotBlank()) {
                            Text(
                                text = task.detail,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }
            }
            TaskConfirmation(host)
        }
    }
}

@Composable
private fun VoicePanel(host: AssistantOverlay, palette: GlowPalette) {
    var lastState by remember { mutableStateOf(host.voice.state) }
    val current = host.voice.state
    if (current.active || current.error.isNotBlank()) SideEffect { lastState = current }
    val state = if (current.active || current.error.isNotBlank()) current else lastState
    val onAura = Color.White
    val context = LocalContext.current
    val level by animateFloatAsState(state.level, spring(0.65f, 450f), label = "microphone level")
    val height by animateDpAsState(
        targetValue = if (state.error.isNotBlank()) 256.dp else 228.dp,
        animationSpec = AssistantMotion.spatial(),
        label = "speech state height",
    )
    val auraTransition = rememberInfiniteTransition(label = "voice aura drift")
    val phase by auraTransition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(tween(4200, easing = LinearEasing), RepeatMode.Restart),
        label = "voice aura phase",
    )
    val orbit = LocalOrbitLight.current
    val orbitSeconds = if (orbit) auraTransition.animateFloat(
        initialValue = 0f,
        targetValue = AssistantOrbit.PERIOD_SECONDS,
        animationSpec = infiniteRepeatable(
            tween((AssistantOrbit.PERIOD_SECONDS * 1000).toInt(), easing = LinearEasing), RepeatMode.Restart),
        label = "voice orbit",
    ) else null
    var samples by remember { mutableStateOf(List(32) { 0f }) }
    val listening = current.active && !current.preparing && !current.transcribing
    LaunchedEffect(listening) {
        if (!listening) return@LaunchedEffect
        samples = List(samples.size) { 0f }
        while (true) {
            samples = samples.drop(1) + host.voice.state.level
            delay(100)
        }
    }
    Box(
        modifier = Modifier.fillMaxWidth().height(height)
            .then(if (orbitSeconds != null) Modifier.voiceLight(seconds = { orbitSeconds.value }, level = { level })
                else Modifier.drawWithCache {
                    onDrawBehind {
                        val pulse = 1f + level * 0.16f + 0.03f * sin(phase)
                        val radius = maxOf(size.width * 0.82f, size.height * 1.48f) * pulse
                        val driftX = cos(phase) * size.width * 0.06f
                        val core = palette.secondary
                        val mid = palette.primary
                        val outer = palette.tertiary
                        val primaryGlow = Brush.radialGradient(
                            0f to core.copy(alpha = 0.86f),
                            0.32f to mid.copy(alpha = 0.80f),
                            0.60f to outer.copy(alpha = 0.64f),
                            0.82f to mid.copy(alpha = 0.30f),
                            0.95f to mid.copy(alpha = 0.08f),
                            1f to mid.copy(alpha = 0f),
                            center = Offset(size.width * 0.5f + driftX, radius * 0.94f),
                            radius = radius,
                        )
                        val accentRadius = maxOf(size.width * 0.45f, size.height * 0.9f) * (1f + level * 0.22f)
                        val accentGlow = Brush.radialGradient(
                            0f to Color.White.copy(alpha = (0.28f + level * 0.22f).coerceIn(0f, 0.52f)),
                            0.45f to core.copy(alpha = 0.26f),
                            1f to Color.Transparent,
                            center = Offset(size.width * 0.5f - driftX * 1.2f, size.height * 0.98f),
                            radius = accentRadius,
                        )
                        drawRect(primaryGlow)
                        drawRect(accentGlow)
                    }
                })
            .semantics {
                customActions = listOf(
                    CustomAccessibilityAction(context.getString(R.string.cancel)) { host.voice.cancel(); true },
                    CustomAccessibilityAction(context.getString(R.string.voice_done)) { host.voice.finish(); true },
                    CustomAccessibilityAction(context.getString(R.string.keyboard_input)) {
                        host.voice.cancel(); host.openKeyboard(); true
                    },
                )
            },
    ) {
        Column(
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding()
                .padding(horizontal = 28.dp).padding(bottom = if (state.error.isNotBlank()) 18.dp else 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            AnimatedContent(
                targetState = state.text.ifBlank {
                    state.error.ifBlank {
                        stringResource(when {
                            state.preparing -> R.string.voice_preparing
                            state.transcribing -> R.string.voice_transcribing
                            state.cloud && host.voiceHeld -> R.string.voice_cloud_release
                            state.cloud -> R.string.voice_cloud_listening
                            host.voiceHeld -> R.string.voice_release
                            else -> R.string.voice_listening
                        })
                    }
                },
                transitionSpec = {
                    fadeIn(AssistantMotion.defaultEffectsSpec()) togetherWith fadeOut(AssistantMotion.fastEffectsSpec())
                },
                label = "speech transcription",
            ) { text ->
                Text(
                    text = text,
                    color = onAura,
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (state.preparing || state.transcribing) {
                ContainedLoadingIndicator(
                    modifier = Modifier.size(40.dp),
                    containerColor = Color.White.copy(alpha = 0.22f),
                    indicatorColor = Color.White,
                )
            } else if (state.error.isBlank()) {
                Canvas(
                    modifier = Modifier.fillMaxWidth(0.72f).height(30.dp)
                        .clickable(role = Role.Button, onClickLabel = stringResource(R.string.voice_done)) {
                            host.voice.finish()
                        },
                ) {
                    val count = samples.size
                    val gap = size.width / count
                    val centerIndex = (count - 1) / 2f
                    val strokeWidth = 3.dp.toPx()
                    val haloWidth = 7.dp.toPx()
                    samples.forEachIndexed { index, value ->
                        val distance = abs(index - centerIndex) / centerIndex
                        val envelope = 1f - distance * distance * 0.68f
                        val idleRipple = 0.12f * (0.5f + 0.5f * sin(phase * 2f + index * 0.45f))
                        val energy = (value + idleRipple * 0.35f).coerceIn(0f, 1f)
                        val barHeight = (4.5.dp.toPx() + (energy * size.height * 0.82f + level * 4.dp.toPx()) * envelope)
                            .coerceAtMost(size.height)
                        val barAlpha = (0.40f + 0.60f * envelope).coerceIn(0f, 1f)
                        val x = index * gap + gap / 2f
                        val y0 = (size.height - barHeight) / 2f
                        val y1 = (size.height + barHeight) / 2f
                        drawLine(
                            color = onAura.copy(alpha = barAlpha * 0.18f),
                            start = Offset(x, y0),
                            end = Offset(x, y1),
                            strokeWidth = haloWidth,
                            cap = StrokeCap.Round,
                        )
                        drawLine(
                            color = onAura.copy(alpha = barAlpha),
                            start = Offset(x, y0),
                            end = Offset(x, y1),
                            strokeWidth = strokeWidth,
                            cap = StrokeCap.Round,
                        )
                    }
                }
            }
            if (state.error.isNotBlank()) {
                CompositionLocalProvider(LocalContentColor provides onAura) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        FilledTonalIconButton(
                            onClick = {
                                if (state.text.isNotBlank()) host.draft = state.text
                                host.voice.cancel(); host.openKeyboard()
                            },
                            shapes = IconButtonDefaults.shapes(),
                            colors = IconButtonDefaults.filledTonalIconButtonColors(
                                containerColor = Color.White.copy(alpha = 0.2f),
                                contentColor = Color.White,
                            ),
                        ) {
                            Icon(Icons.Rounded.Keyboard, stringResource(R.string.keyboard_input))
                        }
                        FilledTonalIconButton(
                            onClick = { host.voice.cancel() },
                            shapes = IconButtonDefaults.shapes(),
                            colors = IconButtonDefaults.filledTonalIconButtonColors(
                                containerColor = Color.White.copy(alpha = 0.2f),
                                contentColor = Color.White,
                            ),
                        ) {
                            Icon(Icons.Rounded.Close, stringResource(R.string.cancel))
                        }
                        FilledTonalButton(
                            onClick = { host.voice.cancel(); host.settings() },
                            shapes = ButtonDefaults.shapes(),
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = Color.White.copy(alpha = 0.22f),
                                contentColor = Color.White,
                            ),
                        ) {
                            Text(stringResource(R.string.settings))
                        }
                    }
                }
            }
        }
    }
}

class AssistantTileService : TileService() {
    override fun onStartListening() { qsTile?.apply { state = Tile.STATE_ACTIVE; updateTile() } }
    override fun onClick() {
        unlockAndRun {
            startActivityAndCollapse(PendingIntent.getActivity(this, 741, Intent(this, AssistantActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        }
    }
}
