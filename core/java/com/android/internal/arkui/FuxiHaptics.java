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

    private String imePackage;

    public boolean isKeyboard(String pkg) {
        return pkg != null && pkg.equals(imePackage);
    }

    public FuxiHaptics(ContentResolver cr, int user) {
        this(Settings.Secure.getIntForUser(cr, ENABLED, 1, user) == 1,
                Settings.Secure.getIntForUser(cr, APPS, 1, user) == 1,
                Settings.Secure.getIntForUser(cr, STYLE, 0, user),
                Settings.Secure.getIntForUser(cr, TOUCH, DEFAULT_TOUCH, user),
                Settings.Secure.getIntForUser(cr, KEYBOARD, DEFAULT_KEYBOARD, user),
                Settings.Secure.getStringForUser(cr, OVERRIDES, user));
        String ime = Settings.Secure.getStringForUser(cr, Settings.Secure.DEFAULT_INPUT_METHOD, user);
        if (ime != null && ime.indexOf('/') > 0) imePackage = ime.substring(0, ime.indexOf('/'));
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
        OVERVIEW(-101, 1, 85),
        SMALL_WINDOW(-102, 7, 75),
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

        public final int constant;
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
        public final int delayMs;
        public final int durationMs; // Zero keeps the original actuator primitive.
        public final int attackPercent;
        public final int releasePercent;

        public Pattern(int wave, int strength, int count, int gap, int decay) {
            this(wave, strength, count, gap, decay, 0, 0, 0, 0);
        }

        public Pattern(int wave, int strength, int count, int gap, int decay, int delayMs,
                int durationMs, int attackPercent, int releasePercent) {
            this(wave, strength, count, gap, decay, delayMs, durationMs, attackPercent,
                    releasePercent, null);
        }

        private final int[] points;
        public boolean custom() { return points != null; }
        public int time(int i) { return custom() ? points[i * 2] : durationMs; }
        public int level(int i) { return custom() ? points[i * 2 + 1] : 100; }

        public Pattern(int wave, int strength, int count, int gap, int decay, int delayMs,
                int durationMs, int attackPercent, int releasePercent, int[] curve) {
            points = durationMs > 0 && curve != null && curve.length == 8 ? curve.clone() : null;
            if (custom()) {
                for (int i = 0; i < 8; i++) {
                    points[i] = Math.max(1, Math.min(i % 2 == 0 ? 80 : 100, points[i]));
                }
            }
            this.wave = wave >= 9 && wave <= 11 && durationMs == 0
                    ? wave : Math.max(1, Math.min(8, wave));
            this.strength = Math.max(5, Math.min(100, strength));
            this.count = Math.max(1, Math.min(4, count));
            this.gap = Math.max(10, Math.min(100, gap));
            this.decay = Math.max(0, Math.min(75, decay));
            this.delayMs = Math.max(0, Math.min(50, delayMs));
            this.durationMs = Math.max(0, Math.min(80, durationMs));
            this.attackPercent = Math.max(0, Math.min(45, attackPercent));
            this.releasePercent = Math.max(0, Math.min(45, releasePercent));
        }

        public int pulseMs() {
            if (wave >= 9) return -1;
            return durationMs == 0 ? DURATIONS[wave] : durationMs;
        }

        public int totalMs() {
            if (wave >= 9) return -1;
            int total = delayMs + (count - 1) * gap;
            for (int i = 0; i < count; i++) total += custom() ? time(i) : pulseMs();
            return total;
        }

        JSONObject describe() throws JSONException {
            return new JSONObject().put("curve", custom() ? new JSONArray(points) : null)
                    .put("mode", durationMs == 0 ? "primitive" : "timed")
                    .put("primitiveId", durationMs == 0 ? wave : 0)
                    .put("strengthPercent", strength).put("count", count)
                    .put("gapMs", gap).put("decayPercent", decay).put("delayMs", delayMs)
                    .put("pulseMs", pulseMs()).put("totalMs", totalMs())
                    .put("attackPercent", durationMs == 0 ? 0 : attackPercent)
                    .put("releasePercent", durationMs == 0 ? 0 : releasePercent);
        }

        JSONArray encode() {
            JSONArray out = new JSONArray().put(wave).put(strength).put(count).put(gap).put(decay)
                    .put(delayMs).put(durationMs).put(attackPercent).put(releasePercent);
            if (custom()) for (int value : points) out.put(value);
            return out;
        }
    }

    private final java.util.TreeMap<String, Action> mappings = new java.util.TreeMap<>();

    public java.util.Map<String, Action> mappings() {
        return java.util.Collections.unmodifiableMap(mappings);
    }

    public String mapApp(String pkg, Action action) throws JSONException {
        JSONObject data = new JSONObject(serialize(null, null, false));
        if (action == null) data.remove("@" + pkg);
        else {
            if (action.keyboard() || !validPackage(pkg)
                    || (mappings.size() >= 32 && !mappings.containsKey(pkg))) throw new JSONException("App");
            data.put("@" + pkg, action.name());
        }
        return data.toString();
    }

    private static boolean validPackage(String pkg) {
        return pkg.length() <= 150 && pkg.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+");
    }

    private void readPatterns(String data) {
        if (data == null || data.length() > 16384) return;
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
            for (java.util.Iterator<String> it = obj.keys(); it.hasNext() && mappings.size() < 32;) {
                String key = it.next();
                if (!key.startsWith("@") || !validPackage(key.substring(1))) continue;
                for (Action action : ACTIONS) {
                    if (!action.keyboard() && action.name().equals(obj.optString(key))) {
                        mappings.put(key.substring(1), action);
                    }
                }
            }
            for (Action action : ACTIONS) {
                JSONArray a = obj.optJSONArray(action.name());
                if (a == null || (a.length() != 5 && a.length() != 9 && a.length() != 17)) continue;
                boolean valid = true;
                for (int i = 0; i < a.length(); i++) valid &= a.opt(i) instanceof Integer;
                if (!valid) continue;
                overrides[action.ordinal()] = new Pattern(a.getInt(0), a.getInt(1),
                        a.getInt(2), a.getInt(3), a.getInt(4), a.optInt(5), a.optInt(6),
                        a.optInt(7), a.optInt(8), a.length() == 17 ? new int[] {
                            a.getInt(9), a.getInt(10), a.getInt(11), a.getInt(12),
                            a.getInt(13), a.getInt(14), a.getInt(15), a.getInt(16)} : null);
            }
        } catch (JSONException ignored) {
            // Missing or malformed settings use the built-in defaults.
        }
    }

    public Pattern defaultPattern(Action action) {
        int wave = action.wave;
        if (action == Action.GESTURE_THRESHOLD_ACTIVATE && style == 0) wave = 9;
        if (style == 1) wave = wave == 2 || wave == 4 ? 10 : 9;
        if (wave >= 9) return new Pattern(wave, 100, 1, 36, 0);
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

    public static FuxiHaptics importProfile(String json) throws JSONException {
        if (json.length() > 65536) throw new JSONException("Size");
        int depth = 0;
        for (int i = 0; i < json.length(); i++) {
            char c = json.charAt(i);
            if (c == '[' || c == '{') depth++;
            if (c == ']' || c == '}') depth--;
            if (depth < 0 || depth > 5 || c == '\\') throw new JSONException("Structure");
        }
        JSONObject root = new JSONObject(json);
        if (depth != 0 || root.getInt("version") != 2 || !"fuxi".equals(root.getString("device"))) {
            throw new JSONException("Profile");
        }
        JSONObject rows = root.getJSONObject("patterns");
        JSONObject raw = new JSONObject();
        JSONObject saved = root.optJSONObject("overrides");
        JSONObject map = root.optJSONObject("appMap");
        FuxiHaptics base = new FuxiHaptics(root.getBoolean("enabled"), root.getBoolean("apps"),
                root.getInt("style"), root.getInt("touch"), root.getInt("keyboard"));
        if (base.style != root.getInt("style") || base.touch != root.getInt("touch")
                || base.keyboard != root.getInt("keyboard")) throw new JSONException("Range");
        for (Action a : ACTIONS) {
            if ((a == Action.OVERVIEW || a == Action.SMALL_WINDOW) && !rows.has(a.name())) continue;
            JSONObject row = rows.getJSONObject(a.name());
            boolean timed = "timed".equals(row.getString("mode"));
            JSONArray curve = row.optJSONArray("curve");
            int[] points = null;
            if (curve != null) {
                if (!timed || curve.length() != 8) throw new JSONException("Curve");
                points = new int[8];
                for (int i = 0; i < 8; i++) points[i] = curve.getInt(i);
            }
            Pattern p = new Pattern(timed ? 1 : row.getInt("primitiveId"),
                    row.getInt("strengthPercent"), row.getInt("count"), row.getInt("gapMs"),
                    row.getInt("decayPercent"), row.getInt("delayMs"),
                    timed ? row.getInt("pulseMs") : 0, row.getInt("attackPercent"),
                    row.getInt("releasePercent"), points);
            JSONObject normalized = p.describe();
            for (java.util.Iterator<String> keys = normalized.keys(); keys.hasNext();) {
                String k = keys.next();
                if (!normalized.get(k).toString().equals(row.get(k).toString())) {
                    throw new JSONException(k);
                }
            }
            if (saved == null || saved.has(a.name())
                    || !p.encode().toString().equals(base.defaultPattern(a).encode().toString())) {
                raw.put(a.name(), p.encode());
            }
        }
        if (map != null) {
            if (map.length() > 32) throw new JSONException("Mapping limit");
            for (java.util.Iterator<String> keys = map.keys(); keys.hasNext();) {
                String pkg = keys.next();
                if (!validPackage(pkg)) throw new JSONException("Package");
                raw.put("@" + pkg, map.getString(pkg));
            }
        }
        FuxiHaptics result = new FuxiHaptics(base.enabled, base.apps, base.style,
                base.touch, base.keyboard, raw.toString());
        if (map != null && result.mappings.size() != map.length()) throw new JSONException("App");
        return result;
    }

    public String settingsData() {
        return serialize(null, null, false);
    }

    public String exportProfile() {
        return serialize(null, null, true);
    }

    private String serialize(Action target, Pattern value, boolean full) {
        try {
            JSONObject patterns = new JSONObject();
            for (Action a : ACTIONS) {
                Pattern p = full ? get(a) : a == target ? value : overrides[a.ordinal()];
                if (p != null) patterns.put(a.name(), full ? p.describe() : p.encode());
            }
            JSONObject appsMap = new JSONObject();
            for (java.util.Map.Entry<String, Action> e : mappings.entrySet()) {
                if (full) appsMap.put(e.getKey(), e.getValue().name());
                else patterns.put("@" + e.getKey(), e.getValue().name());
            }
            if (!full) return patterns.toString();
            return new JSONObject().put("version", 2).put("device", "fuxi")
                    .put("enabled", enabled).put("apps", apps).put("style", style)
                    .put("touch", touch).put("keyboard", keyboard)
                    .put("appMap", appsMap).put("overrides", new JSONObject(serialize(null, null, false)))
                    .put("patterns", patterns).toString();
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public VibrationEffect compose(Action action, Pattern p, float gain) {
        float scale = (action.keyboard() ? keyboard : touch) * p.strength / 10000f
                * Math.min(1f, Math.max(0f, gain));
        if (p.wave >= 9) {
            int effect = p.wave == 9 ? VibrationEffect.EFFECT_TICK
                    : p.wave == 10 ? VibrationEffect.EFFECT_CLICK : VibrationEffect.EFFECT_DOUBLE_CLICK;
            VibrationEffect click = VibrationEffect.createPredefined(effect);
            if (p.count == 1 && p.delayMs == 0) return click;
            VibrationEffect.Composition seq = VibrationEffect.startComposition();
            for (int i = 0; i < p.count; i++) {
                seq.addOffDuration(java.time.Duration.ofMillis(i == 0 ? p.delayMs : p.gap));
                seq.addEffect(click);
            }
            return seq.compose();
        }
        if (p.durationMs > 0) return timedPulse(p, scale);
        VibrationEffect.Composition result = VibrationEffect.startComposition();
        for (int i = 0; i < p.count; i++) {
            result.addPrimitive(p.wave, scale, i == 0 ? p.delayMs : p.gap);
            scale *= (100 - p.decay) / 100f;
        }
        return result.compose();
    }

    // Keep the entire envelope in one non-repeating request, so cancellation and
    // system intensity policy apply to all taps. No timers or vendor commands.
    private static VibrationEffect timedPulse(Pattern p, float scale) {
        long[] times = new long[p.count * 10];
        int[] levels = new int[times.length];
        int index = 0;
        for (int tap = 0; tap < p.count; tap++) {
            int duration = p.time(tap);
            int rise = duration * p.attackPercent / 100;
            int fall = duration * p.releasePercent / 100;
            int riseSteps = Math.min(4, rise);
            int fallSteps = Math.min(4, fall);
            // Keep even a zero initial delay as a separate segment: this is a
            // complete pattern, not another unprocessed single-step IME request.
            times[index++] = tap == 0 ? p.delayMs : p.gap;
            int peak = Math.max(1, Math.round(scale * p.level(tap) * 2.55f));
            for (int i = 0; i < riseSteps; i++) {
                times[index] = (i + 1) * rise / riseSteps - i * rise / riseSteps;
                levels[index++] = Math.max(1, peak * (i + 1) / (riseSteps + 1));
            }
            times[index] = duration - rise - fall;
            levels[index++] = peak;
            for (int i = 0; i < fallSteps; i++) {
                times[index] = (i + 1) * fall / fallSteps - i * fall / fallSteps;
                levels[index++] = Math.max(1, peak * (fallSteps - i) / (fallSteps + 1));
            }
            if (!p.custom()) scale *= (100 - p.decay) / 100f;
        }
        return VibrationEffect.createWaveform(java.util.Arrays.copyOf(times, index),
                java.util.Arrays.copyOf(levels, index), -1);
    }

    public static boolean playLauncher(android.content.Context context, Action action) {
        if (!SUPPORTED) return false;
        android.os.Vibrator vibrator = context.getSystemService(android.os.Vibrator.class);
        if (vibrator == null || !hasWaveforms(vibrator.getInfo())) return false;
        FuxiHaptics profile = new FuxiHaptics(context.getContentResolver(),
                android.os.UserHandle.myUserId());
        if (!profile.enabled) return false;
        vibrator.vibrate(profile.compose(action, profile.get(action), 1f),
                android.os.VibrationAttributes.createForUsage(android.os.VibrationAttributes.USAGE_TOUCH));
        return true;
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
        if (!ime && mappings.containsKey(pkg)) {
            Action mapped = mappings.get(pkg);
            return compose(mapped, get(mapped), gain);
        }
        if (ime) return compose(Action.IME, get(Action.IME), gain);
        for (Action a : ACTIONS) {
            if (pkg.equals(a.pkg)) return compose(a, get(a), gain);
        }
        return null;
    }
}
