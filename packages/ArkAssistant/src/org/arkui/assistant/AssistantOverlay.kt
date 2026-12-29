/* Copyright (C) 2026 The ArkUI Project; SPDX-License-Identifier: Apache-2.0 */
package org.arkui.assistant

import android.content.Intent
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.widget.FrameLayout
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner

/** The activity is only an entry point. The service owns a non-modal, current-app overlay. */
internal class AssistantOverlay(private val service: AssistantService) : LifecycleOwner, SavedStateRegistryOwner {
    private val main = Handler(Looper.getMainLooper())
    private val registry = LifecycleRegistry(this)
    private val saved = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry get() = saved.savedStateRegistry
    private val context = ContextThemeWrapper(service.createWindowContext(
        service.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY),
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null), R.style.AssistantTheme)
    private val manager = context.getSystemService(WindowManager::class.java)
    private val blurController = AssistantBlurController()
    private var root: FrameLayout? = null
    private var composition: ComposeView? = null
    private var powerMenuComposition: ComposeView? = null
    private var powerMenuDeadline by mutableLongStateOf(0L)
    private var backdrop: AssistantBackdropView? = null
    private var wakeWindow: AssistantWakeWindow? = null
    private var orbitGlow: AssistantOrbitGlow? = null
    /** Follows [ConfigStore.lightStyle] each time the assistant is shown. */
    var orbitLight by mutableStateOf(false)
        private set
    private var glowPalette: GlowPalette? = null
    private var imeInputEnabled = false
    private var passthrough = false
    private val store = ConfigStore(service)
    var configured by mutableStateOf(store.enabled)
        private set
    private val back = OnBackInvokedCallback {
        if (!visible || passthrough) return@OnBackInvokedCallback
        if (voice.state.active || voice.state.error.isNotBlank()) voice.cancel()
        else if (progress) closeProgress()
        else hide()
    }
    private var visible by mutableStateOf(false)
    var expanded by mutableStateOf(false)
    var progress by mutableStateOf(false)
        private set
    var preview by mutableStateOf(false)
    var previewExpanded by mutableStateOf(false)
    var textInput by mutableStateOf(false)
    var takingOver by mutableStateOf(false)
    var dragging by mutableStateOf(false)
    var dragOffset by mutableStateOf(0f)
    var minimizing by mutableStateOf(false)
        private set
    var voiceHeld by mutableStateOf(false)
        private set
    private var finishHeldVoice = false
    private var transcribing = false
    var supplement by mutableStateOf(false)
    var draft by mutableStateOf("")
    var background by mutableStateOf(false)
    var stopSpeechOutput: (() -> Unit)? = null
    val voice = SpeechInput(service, { text ->
        if (text.isNotBlank()) submit(text)
    }, { voiceHeld = false; service.voiceFinished() }, ::voiceChanged)
    val shown: Boolean get() = root != null
    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
            or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
        PixelFormat.TRANSLUCENT).apply {
        gravity = Gravity.BOTTOM
        title = "ArkAI drawer"
        softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        setFitInsetsTypes(0)
        // Without this the window begins below the camera, and so would the light.
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        setTrustedOverlay()
    }

    init { saved.performRestore(null); registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE) }

    fun show(effect: AssistantInvocationEffect? = null) {
        main.removeCallbacks(remove)
        configured = store.enabled
        minimizing = false; dragging = false; dragOffset = 0f
        if (root == null) {
            val frame = object : FrameLayout(context) {
                private var outsideDown: MotionEvent? = null
                private var backDispatcher: OnBackInvokedDispatcher? = null
                private val touchRegion = ViewTreeObserver.OnComputeInternalInsetsListener { insets ->
                    insets.setTouchableInsets(ViewTreeObserver.InternalInsetsInfo.TOUCHABLE_INSETS_REGION)
                    // Reserve the system's swipe-up area even when the navigation bar is
                    // hidden. Going Home/Recents must remain available during AI execution.
                    val navigation = rootWindowInsets?.getInsetsIgnoringVisibility(
                        android.view.WindowInsets.Type.navigationBars() or
                            android.view.WindowInsets.Type.mandatorySystemGestures())?.bottom ?: 0
                    insets.touchableRegion.set(0, 0, width, (height - navigation).coerceAtLeast(0))
                }
                override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                    if (event.actionMasked == MotionEvent.ACTION_DOWN && event.y < (composition?.top ?: height)) {
                        outsideDown?.recycle()
                        outsideDown = MotionEvent.obtain(event)
                    }
                    outsideDown?.let { down ->
                        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                            val slop = ViewConfiguration.get(context).scaledTouchSlop
                            val tapped = event.actionMasked == MotionEvent.ACTION_UP &&
                                kotlin.math.abs(event.x - down.x) < slop && kotlin.math.abs(event.y - down.y) < slop
                            down.recycle(); outsideDown = null
                            val task = TaskState.current
                            // Pausing or waiting for confirmation does not hand control to
                            // the user. Only a completed takeover unlocks outside dismissal.
                            if (tapped && (!task.running || task.userInControl)) minimize()
                        }
                        return true
                    }
                    if (voiceHeld && event.actionMasked == MotionEvent.ACTION_UP) {
                        voiceHeld = false; finishHeldVoice = true
                        if (voice.state.active) voice.finish()
                    } else if (voiceHeld && event.actionMasked == MotionEvent.ACTION_CANCEL) {
                        // A permission dialog may interrupt the first hold; fall back to auto-send.
                        if (voice.state.active) voice.cancel()
                        voiceHeld = false
                    }
                    return super.dispatchTouchEvent(event)
                }
                override fun onMeasure(widthSpec: Int, heightSpec: Int) {
                    val content = composition
                    content?.measure(widthSpec, MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(heightSpec), MeasureSpec.AT_MOST))
                    // Keep the surface stable while Compose animates the bottom-aligned panel.
                    setMeasuredDimension(MeasureSpec.getSize(widthSpec), MeasureSpec.getSize(heightSpec))
                    backdrop?.measure(
                        MeasureSpec.makeMeasureSpec(measuredWidth, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(measuredHeight, MeasureSpec.EXACTLY),
                    )
                    orbitGlow?.measure(
                        MeasureSpec.makeMeasureSpec(measuredWidth, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(measuredHeight, MeasureSpec.EXACTLY),
                    )
                    powerMenuComposition?.measure(
                        widthSpec,
                        MeasureSpec.makeMeasureSpec(measuredHeight, MeasureSpec.AT_MOST),
                    )
                }
                override fun onAttachedToWindow() {
                    super.onAttachedToWindow()
                    viewTreeObserver.addOnComputeInternalInsetsListener(touchRegion)
                    backDispatcher = findOnBackInvokedDispatcher()
                    backDispatcher?.registerOnBackInvokedCallback(
                        OnBackInvokedDispatcher.PRIORITY_DEFAULT, back)
                }
                override fun onDetachedFromWindow() {
                    outsideDown?.recycle(); outsideDown = null
                    viewTreeObserver.removeOnComputeInternalInsetsListener(touchRegion)
                    backDispatcher?.unregisterOnBackInvokedCallback(back)
                    backDispatcher = null
                    super.onDetachedFromWindow()
                }
            }.apply {
                clipChildren = false; clipToPadding = false
                setViewTreeLifecycleOwner(this@AssistantOverlay)
                setViewTreeSavedStateRegistryOwner(this@AssistantOverlay)
            }
            val blur = AssistantBackdropView(context, blurController)
            backdrop = blur
            frame.addView(blur, FrameLayout.LayoutParams(-1, -1))
            // Draws nothing unless the user chose this light.
            val glow = AssistantOrbitGlow(context)
            orbitGlow = glow
            frame.addView(glow, FrameLayout.LayoutParams(-1, -1))
            val compose = ComposeView(context).apply {
                setContent {
                    AssistantTheme {
                        CompositionLocalProvider(
                            LocalAssistantBlur provides blurController,
                            LocalBlurEnabled provides blurController.blurEnabled,
                            LocalAdvancedMaterialEnabled provides blurController.advancedMaterialEnabled,
                        ) {
                            var attached by remember { mutableStateOf(false) }
                            LaunchedEffect(Unit) { attached = true }
                            val show = attached && visible
                            val strength = animateFloatAsState(
                                targetValue = if (show) 1f else 0f,
                                animationSpec = if (visible) AssistantMotion.effects() else AssistantMotion.fastEffects(),
                                label = "backdrop visibility",
                            )
                            LaunchedEffect(strength) {
                                snapshotFlow { strength.value }.collect { blurController.setOverlayStrength(it) }
                            }
                            AnimatedVisibility(
                                visible = show,
                                enter = slideInVertically(AssistantMotion.enterOverlaySpatial()) { (it * 0.42f).toInt() } +
                                    scaleIn(AssistantMotion.enterOverlaySpatial(), initialScale = 0.90f,
                                        transformOrigin = TransformOrigin(0.5f, 1f)) +
                                    fadeIn(AssistantMotion.effects()),
                                exit = slideOutVertically(AssistantMotion.exitOverlaySpatial()) { (it * 0.36f).toInt() } +
                                    scaleOut(AssistantMotion.exitOverlaySpatial(), targetScale = if (minimizing) 0.84f else 0.92f,
                                        transformOrigin = TransformOrigin(0.5f, 1f)) +
                                    fadeOut(AssistantMotion.fastEffects()),
                            ) {
                                CompositionLocalProvider(LocalOrbitLight provides orbitLight) {
                                    AssistantDrawer(this@AssistantOverlay)
                                }
                            }
                        }
                    }
                }
            }
            frame.addView(compose, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
            val powerMenu = ComposeView(context).apply {
                setContent {
                    AssistantTheme {
                        CompositionLocalProvider(
                            LocalAssistantBlur provides blurController,
                            LocalBlurEnabled provides blurController.blurEnabled,
                            LocalAdvancedMaterialEnabled provides blurController.advancedMaterialEnabled,
                        ) {
                            PowerMenuHoldHint(powerMenuDeadline)
                        }
                    }
                }
            }
            powerMenuComposition = powerMenu
            frame.addView(powerMenu, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
            // Vote only while drawing, including Compose's child views.
            // Let the display policy choose the high rate supported by the current mode.
            frame.propagateRequestedFrameRate(View.REQUESTED_FRAME_RATE_CATEGORY_HIGH, true)
            root = frame; composition = compose
            manager.addView(frame, params)
            registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        visible = true
        orbitLight = store.lightStyle == AssistantLightStyle.ORBIT
        if (orbitLight) {
            wakeWindow?.stop()
            // Without a call of its own the light only has to be on.
            orbitGlow?.let { if (effect != null || !it.lit) it.play(effect ?: AssistantInvocationEffect.EDGE) }
        } else effect?.let {
            stopInvocationGlow()
            try {
                val window = wakeWindow ?: AssistantWakeWindow(service, context).also { created ->
                    wakeWindow = created
                    glowPalette?.let { created.setPalette(it.primary.toArgb(), it.secondary.toArgb(), it.tertiary.toArgb()) }
                }
                window.play(it)
            } catch (failure: RuntimeException) {
                android.util.Log.w("ArkAI", "Wake perimeter unavailable", failure)
                stopInvocationGlow()
            }
        }
    }

    private val remove = Runnable {
        blurController.clear()
        composition?.disposeComposition(); composition = null
        powerMenuComposition?.disposeComposition(); powerMenuComposition = null
        root?.let { manager.removeViewImmediate(it) }; root = null
        backdrop = null
        wakeWindow = null
        orbitGlow = null
        registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        service.overlayHidden()
    }

    fun hide() {
        service.cancelPowerKeyHold()
        wakeWindow?.stop()
        orbitGlow?.fadeOut()
        service.cancelVoicePermission()
        voice.cancel()
        visible = false
        textInput = false
        // Hold window focus while the drawer exits. Removal returns it to the app below.
        setImeInputEnabled(false)
        if (root != null) main.postDelayed(remove, AssistantMotion.exitCleanupMillis) else service.overlayHidden()
    }

    fun minimize() { minimizing = true; hide() }

    fun setPowerMenuHold(deadline: Long) { powerMenuDeadline = deadline }

    fun stopInvocationGlow() {
        wakeWindow?.stop()
        orbitGlow?.stop()
    }

    fun setBackdrop(
        color: Int,
        voice: Boolean,
        ambientStrength: Float,
        bottomInset: Int,
        voiceReveal: Float,
        palette: GlowPalette,
    ) {
        blurController.configureBackdrop(voice, ambientStrength, color, bottomInset)
        glowPalette = palette
        wakeWindow?.setVoiceReveal(voiceReveal)
        orbitGlow?.setPresentation(voiceReveal)
        wakeWindow?.setPalette(palette.primary.toArgb(), palette.secondary.toArgb(), palette.tertiary.toArgb())
    }

    fun setImeInputEnabled(value: Boolean) {
        imeInputEnabled = value && visible
        updateFlags()
    }

    fun setPassthrough(value: Boolean, committed: () -> Unit = {}) {
        main.removeCallbacks(restoreInput)
        passthrough = value; updateFlags()
        val view = root
        if (view == null) committed()
        else view.postOnAnimation { view.postOnAnimation { committed() } }
        if (value) main.postDelayed(restoreInput, 1900)
    }

    private val restoreInput = Runnable { passthrough = false; updateFlags() }

    private fun updateFlags() {
        val previous = params.flags
        params.flags = params.flags and (WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
            or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            or WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM).inv()
        if (passthrough) {
            params.flags = params.flags or (WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
        } else if (!imeInputEnabled) {
            params.flags = params.flags or WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
        }
        if (params.flags != previous) root?.let { manager.updateViewLayout(it, params) }
    }

    fun edit() {
        if (TaskState.current.running && !TaskState.current.paused) service.command(AssistantService.PAUSE)
        background = TaskState.current.background
        closeProgress()
        supplement = true; expanded = true; openKeyboard()
    }

    fun openProgress() {
        if (!TaskState.current.running) { closeProgress(); expanded = true; return }
        voice.cancel(); supplement = false; progress = true; expanded = true
        preview = TaskState.current.background
        setImeInputEnabled(false)
    }

    fun closeProgress() { progress = false; previewExpanded = false }

    fun collapse() { closeProgress(); expanded = false }

    fun openKeyboard() { textInput = true; setImeInputEnabled(true) }

    fun previewFrame() = service.previewFrame()

    fun displayState(state: Bundle) = service.displayState(state)

    fun submit(text: String = draft) {
        if (text.isBlank()) return
        voice.cancel(); setImeInputEnabled(false); supplement = false
        textInput = false
        draft = ""
        service.command(AssistantService.START, text.trim(), TaskState.current.running && background)
    }

    fun startVoice() = startVoice(false)

    fun startHeldVoice() = startVoice(true)

    private fun startVoice(held: Boolean) {
        closeProgress()
        voiceHeld = held; finishHeldVoice = false
        if (TaskState.current.running && !TaskState.current.paused) service.command(AssistantService.PAUSE)
        service.requestVoicePermission { granted ->
            if (granted) {
                if (finishHeldVoice) {
                    voiceHeld = false
                } else {
                    stopSpeechOutput?.invoke()
                    setImeInputEnabled(false)
                    voice.start(voiceHeld, allowCloud = true,
                        cueMillis = service.sound.play(AssistantSound.Cue.LISTEN))
                }
            } else voiceHeld = false
        }
    }

    /** The orbiting light follows the voice; a cue tells that listening has ended. */
    private fun voiceChanged(state: VoiceSnapshot) {
        orbitGlow?.setLoudness(if (state.active && !state.preparing && !state.transcribing) state.level else 0f)
        val ended = state.active && state.transcribing
        if (ended && !transcribing) service.sound.play(AssistantSound.Cue.HEARD)
        transcribing = ended
    }

    fun settings() {
        hide()
        service.startActivity(Intent(service, AssistantSettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun command(action: String) = service.command(action)

    fun feedback(userMessage: String, assistantMessage: String, rating: Int, reason: String = "") =
        service.feedback(userMessage, assistantMessage, rating, reason)

    fun destroy() {
        service.cancelPowerKeyHold()
        main.removeCallbacksAndMessages(null)
        stopInvocationGlow()
        blurController.clear()
        voice.destroy(); visible = false
        composition?.disposeComposition(); composition = null
        powerMenuComposition?.disposeComposition(); powerMenuComposition = null
        root?.let { manager.removeViewImmediate(it) }; root = null
        backdrop = null
        wakeWindow = null
        orbitGlow = null
        registry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
    }
}
