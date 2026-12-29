/*
 * Copyright (C) 2025 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.systemui.shade.ui

import android.content.Context
import android.database.ContentObserver
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.android.internal.graphics.ColorUtils
import com.android.systemui.res.R
import java.util.concurrent.CopyOnWriteArrayList

/**
 * How strongly the glass of the panels is coloured, for the glass style of the display settings.
 * The compositor gives the same style its blur, see BlurFilter.
 */
object GlassTint {
    private const val STYLE_SETTING = "arkui_advanced_material_style"

    /** Factors of the transparency that is left at the standard look: below 1 is more solid. */
    private enum class Style(val panel: Float, val card: Float) {
        CLEAR(panel = 1.32f, card = 2.3f),
        STANDARD(panel = 1f, card = 1f),
        FROSTED(panel = 0.68f, card = 0.55f),
    }

    private var style by mutableStateOf(Style.STANDARD)
    private val listeners = CopyOnWriteArrayList<Runnable>()

    /**
     * For views, which don't follow the state by themselves. The window of the panels has its own
     * configuration controller, so a theme change of the main one doesn't reach them.
     */
    @JvmStatic fun addListener(listener: Runnable) = listeners.addIfAbsent(listener)

    @JvmStatic fun removeListener(listener: Runnable) = listeners.remove(listener)

    /** Follows the setting for as long as the process lives. [onChanged] runs on the main thread. */
    @JvmStatic
    fun observe(context: Context, onChanged: Runnable) {
        val resolver = context.contentResolver
        fun read() =
            Style.entries.getOrElse(
                Settings.Global.getInt(resolver, STYLE_SETTING, Style.STANDARD.ordinal)
            ) {
                Style.STANDARD
            }
        style = read()
        resolver.registerContentObserver(
            Settings.Global.getUriFor(STYLE_SETTING),
            /* notifyForDescendants= */ false,
            object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    val new = read()
                    if (new != style) {
                        style = new
                        onChanged.run()
                        listeners.forEach { it.run() }
                    }
                }
            },
        )
    }

    /** The colour of a whole panel, whose alpha is meant for the standard look. */
    fun panel(color: Int): Int =
        ColorUtils.setAlphaComponent(color, scaled(Color.alpha(color), style.panel))

    /** The alpha, up to 255, of a card on a panel. */
    @JvmStatic fun cardAlpha(alpha: Int): Int = scaled(alpha, style.card)

    /** The alpha, up to 1, of a card on a panel. */
    fun cardAlpha(alpha: Float): Float =
        // These cards are not blurred once more, so they keep more of their colour.
        1f - (1f - alpha) * (1f + (style.card - 1f) * 0.4f)

    private fun scaled(alpha: Int, transparency: Float): Int =
        (255 - (255 - alpha) * transparency).toInt().coerceIn(0, 255)
}

object ShadeColors {
    /**
     * Calculate notification shade panel color.
     *
     * @param context Context to resolve colors.
     * @param blurSupported Whether blur is enabled (can be off due to battery saver)
     * @param withScrim Whether to composite a scrim when blur is enabled (used by legacy shade).
     * @return color for the shade panel.
     */
    @JvmStatic
    fun shadePanel(context: Context, blurSupported: Boolean, withScrim: Boolean): Int {
        return if (blurSupported) {
            GlassTint.panel(
                if (withScrim) {
                    ColorUtils.compositeColors(
                        shadePanelStandard(context),
                        shadePanelScrimBehind(context),
                    )
                } else {
                    shadePanelStandard(context)
                }
            )
        } else {
            shadePanelFallback(context)
        }
    }

    @JvmStatic
    fun notificationScrim(context: Context, blurSupported: Boolean): Int {
        return if (blurSupported) {
            notificationScrimStandard(context)
        } else {
            notificationScrimFallback(context)
        }
    }

    @JvmStatic
    fun shadePanelScrimBehind(context: Context): Int {
        return context.resources.getColor(
            com.android.internal.R.color.shade_panel_scrim,
            context.theme,
        )
    }

    @JvmStatic
    private fun shadePanelStandard(context: Context): Int {
        val layerAbove =
            context.resources.getColor(com.android.internal.R.color.shade_panel_fg, context.theme)
        val layerBelow =
            context.resources.getColor(com.android.internal.R.color.shade_panel_bg, context.theme)
        return ColorUtils.compositeColors(layerAbove, layerBelow)
    }

    @JvmStatic
    private fun shadePanelFallback(context: Context): Int {
        return context.getColor(R.color.shade_panel_fallback)
    }

    @JvmStatic
    private fun notificationScrimStandard(context: Context): Int {
        return ColorUtils.setAlphaComponent(
            context.getColor(R.color.notification_scrim_base),
            (0.5f * 255).toInt(),
        )
    }

    @JvmStatic
    private fun notificationScrimFallback(context: Context): Int {
        return context.getColor(R.color.notification_scrim_fallback)
    }
}
