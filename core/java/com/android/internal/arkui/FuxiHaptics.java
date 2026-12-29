/* Copyright (C) 2026 The ArkUI Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.internal.arkui;

import android.content.ContentResolver;
import android.os.Build;
import android.os.VibrationEffect;
import android.os.VibratorInfo;
import android.provider.Settings;
import android.view.HapticFeedbackConstants;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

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
                Settings.Secure.getIntForUser(cr, KEYBOARD, DEFAULT_KEYBOARD, user),
                Settings.Secure.getStringForUser(cr, OVERRIDES, user));
    }

    @com.android.internal.annotations.VisibleForTesting
    public FuxiHaptics(boolean enabled, boolean apps, int style, int touch, int keyboard) {
        this(enabled, apps, style, touch, keyboard, null);
    }

    @com.android.internal.annotations.VisibleForTesting
    public FuxiHaptics(boolean enabled, boolean apps, int style, int touch, int keyboard,
            String patterns) {
        readPatterns(patterns);
        this.enabled = enabled;
        this.apps = apps;
        this.style = style >= 0 && style <= 2 ? style : 0;
        this.touch = Math.max(10, Math.min(100, touch));
        this.keyboard = Math.max(10, Math.min(100, keyboard));
    }

    public static final String OVERRIDES = "arkui_fuxi_patterns_v1";
    private static final int[] DURATIONS = {0, 18, 31, 29, 23, 37, 18, 12, 13};
    private static final Action[] ACTIONS = Action.values();
    private final Pattern[] overrides = new Pattern[ACTIONS.length];

    // QTI reports floor(samples / 24) + 1 ms. Reject mixed system/vendor upgrades.
    public static boolean hasWaveforms(VibratorInfo info) {
        if (info == null) return false;
        for (int i = 1; i < DURATIONS.length; i++) {
            if (!info.isPrimitiveSupported(i)
                    || info.getPrimitiveDuration(i) != DURATIONS[i]) return false;
        }
        return true;
    }

    // Names are persistent keys. Keep the Settings labels in the same order.
    public enum Action {
        LONG_PRESS(HapticFeedbackConstants.LONG_PRESS, 1, 92),
        CONTEXT_CLICK(HapticFeedbackConstants.CONTEXT_CLICK, 7, 83),
        TOGGLE_ON(HapticFeedbackConstants.TOGGLE_ON, 1, 100),
        TOGGLE_OFF(HapticFeedbackConstants.TOGGLE_OFF, 6, 84),
        CONFIRM(HapticFeedbackConstants.CONFIRM, 4, 92),
        REJECT(HapticFeedbackConstants.REJECT, 2, 80),
        DRAG_START(HapticFeedbackConstants.DRAG_START, 2, 89),
        DRAG_CROSSING(HapticFeedbackConstants.DRAG_CROSSING, 7, 68),
        TEXT_HANDLE_MOVE(HapticFeedbackConstants.TEXT_HANDLE_MOVE, 8, 46),
        CLOCK_TICK(HapticFeedbackConstants.CLOCK_TICK, 7, 56),
        CALENDAR_DATE(HapticFeedbackConstants.CALENDAR_DATE, 8, 74),
        SEGMENT_TICK(HapticFeedbackConstants.SEGMENT_TICK, 7, 69),
        SEGMENT_FREQUENT_TICK(HapticFeedbackConstants.SEGMENT_FREQUENT_TICK, 8, 38),
        SCROLL_TICK(HapticFeedbackConstants.SCROLL_TICK, 8, 44),
        SCROLL_ITEM_FOCUS(HapticFeedbackConstants.SCROLL_ITEM_FOCUS, 7, 63),
        SCROLL_LIMIT(HapticFeedbackConstants.SCROLL_LIMIT, 1, 79),
        GESTURE_START(HapticFeedbackConstants.GESTURE_START, 1, 78),
        GESTURE_END(HapticFeedbackConstants.GESTURE_END, 6, 72),
        GESTURE_THRESHOLD_ACTIVATE(HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE, 7, 97),
        GESTURE_THRESHOLD_DEACTIVATE(HapticFeedbackConstants.GESTURE_THRESHOLD_DEACTIVATE, 8, 71),
        VIRTUAL_KEY(HapticFeedbackConstants.VIRTUAL_KEY, 7, 89),
        VIRTUAL_KEY_RELEASE(HapticFeedbackConstants.VIRTUAL_KEY_RELEASE, 8, 51),
        ASSISTANT_BUTTON(HapticFeedbackConstants.ASSISTANT_BUTTON, 4, 85),
        LONG_PRESS_POWER_BUTTON(HapticFeedbackConstants.LONG_PRESS_POWER_BUTTON, 2, 94),
        BIOMETRIC_CONFIRM(HapticFeedbackConstants.BIOMETRIC_CONFIRM, 1, 86),
        BIOMETRIC_REJECT(HapticFeedbackConstants.BIOMETRIC_REJECT, 2, 90),
        KEYBOARD_TAP(HapticFeedbackConstants.KEYBOARD_TAP, 7, 100),
        KEYBOARD_RELEASE(HapticFeedbackConstants.KEYBOARD_RELEASE, 8, 47),
        IME(Integer.MIN_VALUE, 7, 92),
        WECHAT("com.tencent.mm", 1, 78),
        QQ("com.tencent.mobileqq", 7, 90),
        DOUYIN("com.ss.android.ugc.aweme", 1, 83),
        ALIPAY("com.eg.android.AlipayGphone", 4, 81),
        PDD("com.xunmeng.pinduoduo", 7, 77),
        AMAP("com.autonavi.minimap", 8, 91),
        BILI("tv.danmaku.bili", 6, 84),
        READER("com.dragon.read", 8, 61);

        final int constant;
        public final String pkg;
        final int wave;
        final int strength;

        Action(int constant, int wave, int strength) {
            this(constant, null, wave, strength);
        }

        Action(String pkg, int wave, int strength) {
            this(Integer.MIN_VALUE, pkg, wave, strength);
        }

        Action(int constant, String pkg, int wave, int strength) {
            this.constant = constant;
            this.pkg = pkg;
            this.wave = wave;
            this.strength = strength;
        }

        public boolean keyboard() {
            return this == KEYBOARD_TAP || this == KEYBOARD_RELEASE || this == IME;
        }
    }

    public static final class Pattern {
        public final int wave;
        public final int strength;
        public final int count;
        public final int gap;
        public final int decay;

        public Pattern(int wave, int strength, int count, int gap, int decay) {
            this.wave = Math.max(1, Math.min(8, wave));
            this.strength = Math.max(5, Math.min(100, strength));
            this.count = Math.max(1, Math.min(4, count));
            this.gap = Math.max(10, Math.min(100, gap));
            this.decay = Math.max(0, Math.min(75, decay));
        }

        JSONArray encode() {
            return new JSONArray().put(wave).put(strength).put(count).put(gap).put(decay);
        }
    }

    private void readPatterns(String data) {
        if (data == null || data.length() > 8192) return;
        // Only accept a flat object of integer arrays. Bound nesting before JSONTokener.
        int depth = 0;
        for (int i = 0; i < data.length(); i++) {
            char c = data.charAt(i);
            if (c == '[' || c == '{') depth++;
            if (c == ']' || c == '}') depth--;
            if (depth < 0 || depth > 2) return;
        }
        if (depth != 0) return;
        try {
            JSONObject obj = new JSONObject(data);
            for (Action action : ACTIONS) {
                JSONArray a = obj.optJSONArray(action.name());
                if (a == null || a.length() != 5) continue;
                if (a.opt(0) instanceof Integer && a.opt(1) instanceof Integer
                        && a.opt(2) instanceof Integer && a.opt(3) instanceof Integer
                        && a.opt(4) instanceof Integer) {
                    overrides[action.ordinal()] = new Pattern(a.getInt(0), a.getInt(1),
                            a.getInt(2), a.getInt(3), a.getInt(4));
                }
            }
        } catch (JSONException ignored) {
            // Missing or malformed settings use the built-in defaults.
        }
    }

    public Pattern defaultPattern(Action action) {
        int wave = action.wave;
        if (style == 1) wave = wave == 2 || wave == 4 ? 1 : 7;
        if (style == 2) wave = wave == 7 || wave == 8 ? 1 : 2;
        boolean doubleTap = action == Action.REJECT || action == Action.BIOMETRIC_REJECT;
        return new Pattern(wave, action.strength, doubleTap ? 2 : 1, 36, 24);
    }

    public Pattern get(Action action) {
        Pattern saved = overrides[action.ordinal()];
        return saved != null ? saved : defaultPattern(action);
    }

    public String withChange(Action target, Pattern value) {
        return serialize(target, value, false);
    }

    public String exportProfile() {
        return serialize(null, null, true);
    }

    private String serialize(Action target, Pattern value, boolean full) {
        try {
            JSONObject patterns = new JSONObject();
            for (Action a : ACTIONS) {
                Pattern p = full ? get(a) : a == target ? value : overrides[a.ordinal()];
                if (p != null) patterns.put(a.name(), p.encode());
            }
            if (!full) return patterns.toString();
            return new JSONObject().put("version", 1).put("device", "fuxi")
                    .put("enabled", enabled).put("apps", apps).put("style", style)
                    .put("touch", touch).put("keyboard", keyboard)
                    .put("patterns", patterns).toString();
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public VibrationEffect compose(Action action, Pattern p, float gain) {
        float scale = (action.keyboard() ? keyboard : touch) * p.strength / 10000f
                * Math.min(1f, Math.max(0f, gain));
        VibrationEffect.Composition result = VibrationEffect.startComposition();
        for (int i = 0; i < p.count; i++) {
            result.addPrimitive(p.wave, scale, i == 0 ? 0 : p.gap);
            scale *= (100 - p.decay) / 100f;
        }
        return result.compose();
    }

    public VibrationEffect feedback(int id, VibrationEffect original) {
        if (!enabled || original == null || id < 0) return original;
        for (Action a : ACTIONS) {
            if (a.constant == id) return compose(a, get(a), 1f);
        }
        return original;
    }

    public VibrationEffect shortPulse(String pkg, float amplitude, boolean ime) {
        if (!enabled || (!ime && (!apps || pkg == null))) return null;
        float gain = amplitude < 0 ? 1f : amplitude;
        if (ime) return compose(Action.IME, get(Action.IME), gain);
        for (Action a : ACTIONS) {
            if (pkg.equals(a.pkg)) return compose(a, get(a), gain);
        }
        return null;
    }
}
