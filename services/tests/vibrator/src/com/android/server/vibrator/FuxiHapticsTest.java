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
    public void balancedProfile_mapsBothEndsOfEveryBucket() {
        int[] durations = {1, 15, 16, 25, 26, 35, 36, 45, 46, 55};
        int[] ids = {8, 8, 2, 2, 7, 7, 1, 1, 4, 4};
        for (int i = 0; i < durations.length; i++) {
            CombinedVibration.Mono result = (CombinedVibration.Mono)
                    adapt(PROFILE, APP, TOUCH, tap(durations[i]));
            assertThat(primitive(result.getEffect()).getPrimitiveId()).isEqualTo(ids[i]);
        }
    }

    @Test
    public void ignoredRequests_preserveOriginalEffect() {
        CombinedVibration effect = tap(20);
        for (int usage : new int[] {VibrationAttributes.USAGE_ALARM,
                VibrationAttributes.USAGE_NOTIFICATION, VibrationAttributes.USAGE_RINGTONE}) {
            assertThat(adapt(PROFILE, APP, usage, effect)).isSameInstanceAs(effect);
        }
        assertThat(adapt(PROFILE, "other", TOUCH, effect)).isSameInstanceAs(effect);
        assertThat(adapt(PROFILE, "com.dragon.read", TOUCH, effect)).isSameInstanceAs(effect);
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
