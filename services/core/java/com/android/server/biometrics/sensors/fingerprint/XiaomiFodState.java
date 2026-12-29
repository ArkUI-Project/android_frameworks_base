/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.server.biometrics.sensors.fingerprint;

import android.hardware.biometrics.BiometricRequestConstants;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import android.os.ServiceManager;
import android.util.Slog;

/**
 * Tells the fingerprint daemon of recent Xiaomi devices what the framework is doing.
 *
 * The daemon arms the touch controller for the sensor area on its own, but only while it knows that
 * the sensor icon is on screen and that an enrollment or an authentication is running. Without
 * these two states a finger on the sensor is never reported and every operation waits forever.
 * Devices whose vendor image does not declare the service are not affected.
 */
public final class XiaomiFodState {

    private static final String TAG = "XiaomiFodState";

    private static final String DESCRIPTOR =
            "vendor.xiaomi.hardware.fingerprintextension.IXiaomiFingerprint";
    private static final String INSTANCE = DESCRIPTOR + "/default";
    private static final int TRANSACTION_EXT_CMD = IBinder.FIRST_CALL_TRANSACTION;

    private static final int CMD_ICON_SHOWN = 1;
    private static final int CMD_OPERATION = 4;

    private static final int OPERATION_ENROLL_START = 1;
    private static final int OPERATION_ENROLL_STOP = 2;
    private static final int OPERATION_AUTH_START = 3;
    private static final int OPERATION_AUTH_STOP = 4;

    private static final boolean SUPPORTED = ServiceManager.isDeclared(INSTANCE);

    private XiaomiFodState() {}

    /** The sensor icon was requested for an operation. */
    public static void onOverlayShown(@BiometricRequestConstants.RequestReason int reason) {
        if (SUPPORTED) {
            send(CMD_OPERATION, isEnroll(reason) ? OPERATION_ENROLL_START : OPERATION_AUTH_START);
            send(CMD_ICON_SHOWN, 1);
        }
    }

    /** The operation ended and its sensor icon goes away. */
    public static void onOverlayHidden(@BiometricRequestConstants.RequestReason int reason) {
        if (SUPPORTED) {
            send(CMD_OPERATION, isEnroll(reason) ? OPERATION_ENROLL_STOP : OPERATION_AUTH_STOP);
            send(CMD_ICON_SHOWN, 0);
        }
    }

    private static boolean isEnroll(@BiometricRequestConstants.RequestReason int reason) {
        return reason == BiometricRequestConstants.REASON_ENROLL_FIND_SENSOR
                || reason == BiometricRequestConstants.REASON_ENROLL_ENROLLING;
    }

    private static void send(int cmd, int param) {
        final IBinder service = ServiceManager.checkService(INSTANCE);
        if (service == null) {
            Slog.w(TAG, "Service is not running, dropped command " + cmd + "=" + param);
            return;
        }
        final Parcel data = Parcel.obtain();
        final Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeInt(cmd);
            data.writeInt(param);
            service.transact(TRANSACTION_EXT_CMD, data, reply, 0 /* flags */);
            reply.readException();
        } catch (RemoteException | RuntimeException e) {
            Slog.e(TAG, "Command " + cmd + "=" + param + " failed", e);
        } finally {
            reply.recycle();
            data.recycle();
        }
    }
}
