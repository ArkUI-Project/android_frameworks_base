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
