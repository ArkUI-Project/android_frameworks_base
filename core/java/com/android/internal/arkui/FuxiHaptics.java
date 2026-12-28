/* Copyright (C) 2026 The ArkUI Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.internal.arkui;

import static android.os.VibrationEffect.Composition.PRIMITIVE_CLICK;
import static android.os.VibrationEffect.Composition.PRIMITIVE_LOW_TICK;
import static android.os.VibrationEffect.Composition.PRIMITIVE_QUICK_FALL;
import static android.os.VibrationEffect.Composition.PRIMITIVE_QUICK_RISE;
import static android.os.VibrationEffect.Composition.PRIMITIVE_THUD;
import static android.os.VibrationEffect.Composition.PRIMITIVE_TICK;

import android.content.ContentResolver;
import android.os.Build;
import android.os.VibrationEffect;
import android.os.VibratorInfo;
import android.provider.Settings;
import android.view.HapticFeedbackConstants;

/**
 * Shared fuxi profile for system_server and Settings previews.
 * @hide
 */
public final class FuxiHaptics {
    public static final boolean SUPPORTED = "fuxi".equals(Build.DEVICE);
    public static final String ENABLED = "arkui_fuxi_haptics";
    public static final String APPS = "arkui_fuxi_app_haptics";
    public static final String STYLE = "arkui_fuxi_haptic_style";
    public static final String TOUCH = "arkui_fuxi_touch_strength";
    public static final String KEYBOARD = "arkui_fuxi_keyboard_strength";
    public static final int DEFAULT_TOUCH = 80;
    public static final int DEFAULT_KEYBOARD = 55;

    public final boolean enabled;
    public final boolean apps;
    public final int style;
    public final int touch;
    public final int keyboard;

    public FuxiHaptics(ContentResolver cr, int user) {
        this(Settings.Secure.getIntForUser(cr, ENABLED, 1, user) == 1,
                Settings.Secure.getIntForUser(cr, APPS, 1, user) == 1,
                Settings.Secure.getIntForUser(cr, STYLE, 0, user),
                Settings.Secure.getIntForUser(cr, TOUCH, DEFAULT_TOUCH, user),
                Settings.Secure.getIntForUser(cr, KEYBOARD, DEFAULT_KEYBOARD, user));
    }

    @com.android.internal.annotations.VisibleForTesting
    public FuxiHaptics(boolean enabled, boolean apps, int style, int touch, int keyboard) {
        this.enabled = enabled;
        this.apps = apps;
        this.style = style >= 0 && style <= 2 ? style : 0;
        this.touch = Math.max(10, Math.min(100, touch));
        this.keyboard = Math.max(10, Math.min(100, keyboard));
    }

    // QTI reports floor(samples / 24) + 1 ms. Old images substitute 16 ms CLICK for all.
    public static boolean hasWaveforms(VibratorInfo info) {
        if (info == null || !info.isPrimitiveSupported(PRIMITIVE_CLICK)
                || info.getPrimitiveDuration(PRIMITIVE_CLICK) != 16
                || info.getPrimitiveDuration(PRIMITIVE_THUD) != 11
                || info.getPrimitiveDuration(PRIMITIVE_TICK) != 13) {
            return false;
        }
        int lowTick = info.getPrimitiveDuration(PRIMITIVE_LOW_TICK);
        int rise = info.getPrimitiveDuration(PRIMITIVE_QUICK_RISE);
        int fall = info.getPrimitiveDuration(PRIMITIVE_QUICK_FALL);
        // Stock vendor mapping and optional ODM mapping, respectively.
        return (lowTick == 11 && rise == 29 && fall == 11)
                || (lowTick == 10 && rise == 19 && fall == 8);
    }

    // Map the intended feel, never send Xiaomi IDs 6..9 as Android ringtone effects.
    private VibrationEffect pulse(int primitive, boolean ime, float gain) {
        if (style == 1) {
            primitive = primitive == PRIMITIVE_CLICK || primitive == PRIMITIVE_QUICK_RISE
                    ? PRIMITIVE_THUD : PRIMITIVE_QUICK_FALL;
        } else if (style == 2) {
            primitive = primitive == PRIMITIVE_QUICK_FALL || primitive == PRIMITIVE_LOW_TICK
                    ? PRIMITIVE_TICK : PRIMITIVE_CLICK;
        }
        float scale = (ime ? keyboard : touch) * 0.01f * gain;
        return VibrationEffect.startComposition().addPrimitive(primitive, scale).compose();
    }

    public VibrationEffect feedback(int id, VibrationEffect original) {
        if (!enabled || original == null) return original;
        switch (id) {
            case HapticFeedbackConstants.KEYBOARD_TAP:
                return pulse(PRIMITIVE_LOW_TICK, true, 1f);
            case HapticFeedbackConstants.KEYBOARD_RELEASE:
                return pulse(PRIMITIVE_QUICK_FALL, true, 0.55f);
            case HapticFeedbackConstants.LONG_PRESS:
            case HapticFeedbackConstants.DRAG_START:
                return pulse(PRIMITIVE_CLICK, false, 0.84f);
            case HapticFeedbackConstants.TOGGLE_ON:
            case HapticFeedbackConstants.TOGGLE_OFF:
                return pulse(PRIMITIVE_TICK, false,
                        id == HapticFeedbackConstants.TOGGLE_ON ? 1f : 0.7f);
            case HapticFeedbackConstants.GESTURE_START:
            case HapticFeedbackConstants.VIRTUAL_KEY:
            case HapticFeedbackConstants.CONTEXT_CLICK:
                return pulse(PRIMITIVE_THUD, false, 1f);
            case HapticFeedbackConstants.CONFIRM:
                return pulse(PRIMITIVE_QUICK_RISE, false, 1f);
            case HapticFeedbackConstants.GESTURE_END:
            case HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE:
            case HapticFeedbackConstants.SEGMENT_TICK:
            case HapticFeedbackConstants.CLOCK_TICK:
                return pulse(PRIMITIVE_LOW_TICK, false, 0.8f);
            case HapticFeedbackConstants.SEGMENT_FREQUENT_TICK:
            case HapticFeedbackConstants.TEXT_HANDLE_MOVE:
                return pulse(PRIMITIVE_QUICK_FALL, false, 0.45f);
            default:
                return original;
        }
    }

    public VibrationEffect shortPulse(long ms, float amplitude, boolean ime) {
        int primitive = ms <= 15 ? PRIMITIVE_LOW_TICK : ms <= 25 ? PRIMITIVE_THUD
                : ms <= 35 ? PRIMITIVE_TICK : ms <= 45 ? PRIMITIVE_CLICK : PRIMITIVE_QUICK_RISE;
        float gain = amplitude < 0 ? 1f : 0.375f + 0.625f
                * Math.max(0f, (amplitude * 255f - 1f) / 254f);
        return pulse(primitive, ime, gain);
    }
}
