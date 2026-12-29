/* Copyright (C) 2026 The ArkUI Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.arkui.intelligence;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.bluetooth.BluetoothClass.Device;

import org.junit.Test;

public class HeadsetChipTest {
    @Test
    public void onlyExplicitHeadsetClassesShowChip() {
        assertTrue(HeadsetChip.isHeadset(Device.AUDIO_VIDEO_HEADPHONES));
        assertTrue(HeadsetChip.isHeadset(Device.AUDIO_VIDEO_WEARABLE_HEADSET));
        assertFalse(HeadsetChip.isHeadset(Device.AUDIO_VIDEO_CAR_AUDIO));
        assertFalse(HeadsetChip.isHeadset(Device.AUDIO_VIDEO_LOUDSPEAKER));
        assertFalse(HeadsetChip.isHeadset(Device.WEARABLE_WRIST_WATCH));
        assertFalse(HeadsetChip.isHeadset(0));
    }
}
