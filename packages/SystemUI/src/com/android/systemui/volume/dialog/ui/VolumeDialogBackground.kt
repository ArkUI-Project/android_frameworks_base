/* Copyright (C) 2026 The ArkUI Project; SPDX-License-Identifier: Apache-2.0 */

package com.android.systemui.volume.dialog.ui

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import androidx.core.view.doOnDetach
import com.android.internal.graphics.drawable.BackgroundBlurDrawable
import com.android.systemui.res.R
import com.android.systemui.shade.ui.GlassTint
import java.util.function.Consumer
import kotlin.math.roundToInt

/** Binds the XML surface and its window-local blur for one attachment of a volume dialog view. */
internal class VolumeDialogBackground(view: View) {
    private val surface = view.background.mutate() as GradientDrawable
    private val blur: BackgroundBlurDrawable?

    init {
        val wm = view.context.getSystemService(WindowManager::class.java)
        blur = if (wm != null) view.viewRootImpl?.createBackgroundBlurDrawable() else null
        if (wm != null && blur != null) {
            blur.setColor(Color.TRANSPARENT)
            blur.setCornerRadius(surface.cornerRadius)
            blur.setBlurRadius(
                view.resources.getDimensionPixelSize(R.dimen.volume_dialog_background_blur_radius)
            )
            // Release the View's drawable callback before the layer takes ownership of the shape.
            view.background = null
            val layers = LayerDrawable(arrayOf(blur, surface))
            view.background = layers

            val glassAlpha =
                GlassTint.cardAlpha(
                    view.resources.getInteger(R.integer.volume_dialog_glass_alpha)
                )
            var enabled = false
            var lastAlpha = -1
            fun updateBlur() {
                // SurfaceFlinger blur regions don't inherit the compact panel's animated alpha.
                val alpha = if (enabled) view.effectiveAlpha() else 0
                if (lastAlpha != alpha) {
                    lastAlpha = alpha
                    blur.setVisible(alpha > 0, false)
                    blur.setAlpha(alpha)
                }
            }
            val listener = Consumer<Boolean> {
                if (view.background === layers) {
                    enabled = it
                    surface.alpha = if (enabled) glassAlpha else 255
                    updateBlur()
                }
            }
            val preDraw = ViewTreeObserver.OnPreDrawListener {
                updateBlur()
                true
            }
            val observer = view.viewTreeObserver
            listener.accept(wm.isCrossWindowBlurEnabled)
            wm.addCrossWindowBlurEnabledListener(listener)
            observer.addOnPreDrawListener(preDraw)
            view.doOnDetach {
                wm.removeCrossWindowBlurEnabledListener(listener)
                if (observer.isAlive) observer.removeOnPreDrawListener(preDraw)
                blur.setVisible(false, false)
                blur.setAlpha(0)
                surface.alpha = 255
                view.background = surface
            }
        }
    }

    fun setCorners(top: Float, bottom: Float = top) {
        if (top == bottom) {
            surface.cornerRadius = top
        } else {
            surface.cornerRadii = floatArrayOf(top, top, top, top, bottom, bottom, bottom, bottom)
        }
        blur?.setCornerRadius(top, top, bottom, bottom)
    }

    private fun View.effectiveAlpha(): Int {
        var result = 1f
        var current: View? = this
        while (current != null) {
            if (current.visibility != View.VISIBLE) return 0
            result *= current.alpha
            current = current.parent as? View
        }
        return (result.coerceIn(0f, 1f) * 255).roundToInt()
    }
}
