/* Copyright (C) 2026 The ArkUI Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.server.vibrator;

import static com.google.common.truth.Truth.assertThat;

import android.os.CombinedVibration;
import android.os.VibrationAttributes;
import android.os.VibrationEffect;
import android.os.vibrator.PrimitiveSegment;
import android.view.HapticFeedbackConstants;

import com.android.internal.arkui.FuxiHaptics;

import org.junit.Test;

public class FuxiHapticsTest {
    private static final FuxiHaptics PROFILE = new FuxiHaptics(true, true, 0, 80, 55);
    private static final String APP = "com.tencent.mm";
    private static final int TOUCH = VibrationAttributes.USAGE_TOUCH;

    private static CombinedVibration adapt(FuxiHaptics profile, String pkg, int usage,
            CombinedVibration effect) {
        return VibratorManagerService.adaptShortPulse(profile, pkg, effect,
                VibrationAttributes.createForUsage(usage));
    }

    @Test
    public void customPulseAndMapping_roundTrip() throws Exception {
        FuxiHaptics.Action action = FuxiHaptics.Action.WECHAT;
        FuxiHaptics.Pattern pattern = new FuxiHaptics.Pattern(1, 80, 3, 12, 0, 2, 8, 20, 25,
                new int[]{5, 100, 9, 70, 12, 35, 10, 10});
        FuxiHaptics tuned = new FuxiHaptics(true, true, 0, 80, 55,
                PROFILE.withChange(action, pattern));
        String pkg = "org.example.app";
        FuxiHaptics mapped = new FuxiHaptics(true, true, 0, 80, 55, tuned.mapApp(pkg, action));
        FuxiHaptics restored = FuxiHaptics.importProfile(mapped.exportProfile());
        assertThat(restored.shortPulse(pkg, 1f, false).getDuration()).isEqualTo(52L);
        assertThat(restored.get(action).level(2)).isEqualTo(35);
        assertThat(restored.get(action).totalMs()).isEqualTo(52);
        assertThat(restored.mapApp(pkg, null)).isEqualTo(tuned.settingsData());
    }

    @Test
    public void backTick_matchesSystemAndSurvivesImport() throws Exception {
        int key = HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE;
        VibrationEffect tick = VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK);
        assertThat(PROFILE.feedback(key, tick)).isEqualTo(tick);
        FuxiHaptics restored = FuxiHaptics.importProfile(PROFILE.exportProfile());
        assertThat(restored.feedback(key, tick)).isEqualTo(tick);
        assertThat(restored.feedback(key, null)).isNull();
        for (int i = 9; i <= 11; i++) {
            FuxiHaptics.Action action = FuxiHaptics.Action.TOGGLE_ON;
            FuxiHaptics.Pattern p = new FuxiHaptics.Pattern(i, 100, 1, 36, 0);
            FuxiHaptics saved = new FuxiHaptics(true, true, 0, 80, 55,
                    PROFILE.withChange(action, p));
            assertThat(saved.feedback(HapticFeedbackConstants.TOGGLE_ON, tick))
                    .isEqualTo(PROFILE.compose(action, p, 1f));
        }
    }

    @Test
    public void nativeRepeat_preservesGapAndDelay() {
        for (int wave = 9; wave <= 11; wave++) {
            FuxiHaptics.Pattern p = new FuxiHaptics.Pattern(wave, 100, 3, 42, 0, 5, 0, 0, 0);
            VibrationEffect.Composed effect = (VibrationEffect.Composed) PROFILE.compose(
                    FuxiHaptics.Action.OVERVIEW, p, 1f);
            assertThat(effect.getSegments()).hasSize(6);
            assertThat(effect.getSegments().get(0).getDuration()).isEqualTo(5L);
            assertThat(effect.getSegments().get(2).getDuration()).isEqualTo(42L);
            assertThat(effect.getSegments().get(4).getDuration()).isEqualTo(42L);
        }
    }

    private static CombinedVibration tap(int ms) {
        return CombinedVibration.createParallel(VibrationEffect.createOneShot(ms, 255));
    }

    private static PrimitiveSegment primitive(VibrationEffect effect) {
        return (PrimitiveSegment) ((VibrationEffect.Composed) effect).getSegments().get(0);
    }

    @Test
    public void appPulse_usesOwnPatternAndHonorsCutoff() {
        for (int duration : new int[] {1, 20, 50}) {
            CombinedVibration.Mono result = (CombinedVibration.Mono)
                    adapt(PROFILE, APP, TOUCH, tap(duration));
            assertThat(primitive(result.getEffect()).getPrimitiveId()).isEqualTo(1);
        }
        CombinedVibration longer = tap(51);
        assertThat(adapt(PROFILE, APP, TOUCH, longer)).isSameInstanceAs(longer);
    }

    @Test
    public void override_roundTripsAndMatchesPreview() throws Exception {
        FuxiHaptics.Action action = FuxiHaptics.Action.WECHAT;
        FuxiHaptics.Pattern p = new FuxiHaptics.Pattern(3, 75, 2, 43, 50);
        FuxiHaptics saved = new FuxiHaptics(true, true, 0, 80, 55,
                PROFILE.withChange(action, p));
        CombinedVibration.Mono result = (CombinedVibration.Mono)
                adapt(saved, APP, TOUCH, tap(15));
        assertThat(result.getEffect()).isEqualTo(PROFILE.compose(action, p, 1f));
        VibrationEffect.Composed effect = (VibrationEffect.Composed) result.getEffect();
        assertThat(effect.getSegments()).hasSize(2);
        PrimitiveSegment second = (PrimitiveSegment) effect.getSegments().get(1);
        assertThat(second.getDelay()).isEqualTo(43);
        assertThat(second.getScale()).isWithin(0.001f).of(0.30f);
        assertThat(saved.withChange(action, null)).isEqualTo("{}");
        assertThat(new org.json.JSONObject(saved.exportProfile()).getJSONObject("patterns")
                .length()).isEqualTo(FuxiHaptics.Action.values().length);
    }

    @Test
    public void invalidSettings_fallBackOrClamp() {
        FuxiHaptics.Action action = FuxiHaptics.Action.KEYBOARD_TAP;
        for (String invalid : new String[] {"[", "{}", "[]", "[[[]]]", "x".repeat(8193)}) {
            FuxiHaptics saved = new FuxiHaptics(true, true, 0, 80, 55, invalid);
            assertThat(saved.get(action).wave).isEqualTo(PROFILE.get(action).wave);
        }
        FuxiHaptics.Pattern bounded = new FuxiHaptics(true, true, 0, 80, 55,
                "{\"KEYBOARD_TAP\":[9,101,500,-1,90]}").get(action);
        assertThat(bounded.wave).isEqualTo(8);
        assertThat(bounded.strength).isEqualTo(100);
        assertThat(bounded.count).isEqualTo(4);
        assertThat(bounded.gap).isEqualTo(10);
        assertThat(bounded.decay).isEqualTo(75);
    }

    @Test
    public void timedPattern_preservesDurationAndExportsNamedFields() throws Exception {
        FuxiHaptics.Pattern p = new FuxiHaptics.Pattern(7, 85, 3, 20, 15, 4, 13, 25, 40);
        FuxiHaptics.Action a = FuxiHaptics.Action.KEYBOARD_TAP;
        FuxiHaptics profile = new FuxiHaptics(true, true, 0, 80, 55,
                PROFILE.withChange(a, p));
        VibrationEffect effect = profile.compose(a, profile.get(a), 1f);
        assertThat(effect.getDuration()).isEqualTo(83L);
        assertThat(p.totalMs()).isEqualTo(83);
        org.json.JSONObject data = new org.json.JSONObject(profile.exportProfile());
        assertThat(data.getInt("version")).isEqualTo(2);
        assertThat(data.getJSONObject("patterns").getJSONObject(a.name())
                .getInt("pulseMs")).isEqualTo(13);
        CombinedVibration request = CombinedVibration.createParallel(effect);
        assertThat(adapt(profile, APP, VibrationAttributes.USAGE_IME_FEEDBACK, request))
                .isSameInstanceAs(request);
    }

    @Test
    public void singleTimedTap_isNotConvertedBackToAnImePrimitive() {
        FuxiHaptics.Pattern p = new FuxiHaptics.Pattern(1, 90, 1, 50, 0, 0, 6, 0, 0);
        CombinedVibration request = CombinedVibration.createParallel(
                PROFILE.compose(FuxiHaptics.Action.IME, p, 1f));
        assertThat(adapt(PROFILE, APP, VibrationAttributes.USAGE_IME_FEEDBACK, request))
                .isSameInstanceAs(request);
    }

    @Test
    public void ignoredRequests_preserveOriginalEffect() {
        CombinedVibration effect = tap(20);
        for (int usage : new int[] {VibrationAttributes.USAGE_ALARM,
                VibrationAttributes.USAGE_NOTIFICATION, VibrationAttributes.USAGE_RINGTONE}) {
            assertThat(adapt(PROFILE, APP, usage, effect)).isSameInstanceAs(effect);
        }
        assertThat(adapt(PROFILE, "other", TOUCH, effect)).isSameInstanceAs(effect);
        assertThat(adapt(null, APP, TOUCH, effect)).isSameInstanceAs(effect);
        assertThat(adapt(new FuxiHaptics(true, false, 0, 80, 55), APP, TOUCH, effect))
                .isSameInstanceAs(effect);
        CombinedVibration longTap = tap(56);
        assertThat(adapt(PROFILE, APP, TOUCH, longTap)).isSameInstanceAs(longTap);
        CombinedVibration loop = CombinedVibration.createParallel(
                VibrationEffect.createWaveform(new long[] {10, 20}, 0));
        assertThat(adapt(PROFILE, APP, TOUCH, loop)).isSameInstanceAs(loop);
    }

    @Test
    public void keyboard_isIndependentAndCannotRestoreDisabledFeedback() {
        VibrationEffect fallback = VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK);
        int key = HapticFeedbackConstants.KEYBOARD_TAP;
        assertThat(PROFILE.feedback(key, null)).isNull();
        assertThat(primitive(PROFILE.feedback(key, fallback)).getScale())
                .isWithin(0.001f).of(0.55f);
        assertThat(primitive(PROFILE.feedback(HapticFeedbackConstants.TOGGLE_ON, fallback))
                .getScale()).isWithin(0.001f).of(0.80f);
        assertThat(new FuxiHaptics(false, true, 0, 80, 55).feedback(key, fallback))
                .isSameInstanceAs(fallback);
    }
}
