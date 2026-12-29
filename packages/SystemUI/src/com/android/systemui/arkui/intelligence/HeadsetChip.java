/*
 * Copyright (C) 2026 The ArkUI Project
 * SPDX-License-Identifier: Apache-2.0
 *
 * Connection delta tracking adapted from crDroid ConnectivityIslandManager.kt
 * (crdroidandroid/android_frameworks_base, 01f51c01fffa). ArkUI uses a Java
 * callback, filters for headsets and keeps the status chip local to its view.
 * See packages/SystemUI/NOTICE for the upstream source and Apache 2.0 license.
 */
package com.android.systemui.arkui.intelligence;

import android.bluetooth.BluetoothClass;
import android.os.Handler;
import android.util.ArraySet;

import com.android.settingslib.bluetooth.CachedBluetoothDevice;
import com.android.systemui.statusbar.policy.BluetoothController;

import java.util.Set;

/** Short-lived Bluetooth events for the shared lyric/status pill. Main thread only. */
final class HeadsetChip implements BluetoothController.Callback {
    private final BluetoothController mController;
    private final Handler mHandler;
    private final Runnable mRender;
    private final Set<String> mConnected = new ArraySet<>();
    private final Runnable mExpire = this::clear;
    private boolean mListening;
    private String mAddress;
    private String mText = "";

    HeadsetChip(BluetoothController controller, Handler handler, Runnable render) {
        mController = controller;
        mHandler = handler;
        mRender = render;
    }

    String text() {
        return mText;
    }

    void setListening(boolean listen) {
        if (listen == mListening) return;
        mListening = listen;
        if (listen) {
            // Rotation, reinflation and user switches are not new connections.
            update(false);
            mController.addCallback(this);
        } else {
            mController.removeCallback(this);
            mConnected.clear();
            clear();
        }
    }

    private void clear() {
        mHandler.removeCallbacks(mExpire);
        mAddress = null;
        if (!mText.isEmpty()) {
            mText = "";
            mRender.run();
        }
    }

    @Override
    public void onBluetoothStateChange(boolean enabled) {
        if (!enabled) {
            mConnected.clear();
            clear();
        }
    }

    @Override
    public void onBluetoothDevicesChanged() {
        if (mListening) update(true);
    }

    private void update(boolean announce) {
        Set<String> current = new ArraySet<>();
        CachedBluetoothDevice added = null;
        for (CachedBluetoothDevice device : mController.getConnectedDevices()) {
            BluetoothClass type = device.getBtClass();
            if (type == null || !isHeadset(type.getDeviceClass())) continue;
            current.add(device.getAddress());
            if (announce && added == null && !mConnected.contains(device.getAddress())) {
                added = device;
            }
        }
        mConnected.clear();
        mConnected.addAll(current);
        if (added == null) {
            if (mAddress != null && !current.contains(mAddress)) clear();
            return;
        }
        mAddress = added.getAddress();
        String name = added.getName();
        if (name == null || name.isBlank() || name.equals(mAddress)) {
            clear();
            return;
        }
        int battery = added.getBatteryLevel();
        mText = name.substring(0, Math.min(64, name.length()))
                + (battery >= 0 && battery <= 100 ? " · " + battery + "%" : "");
        mHandler.removeCallbacks(mExpire);
        mHandler.postDelayed(mExpire, 3000);
        mRender.run();
    }

    static boolean isHeadset(int deviceClass) {
        return deviceClass == BluetoothClass.Device.AUDIO_VIDEO_HEADPHONES
                || deviceClass == BluetoothClass.Device.AUDIO_VIDEO_WEARABLE_HEADSET;
    }
}
