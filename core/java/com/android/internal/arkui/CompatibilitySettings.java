/* Copyright (C) 2026 The ArkUI Project; SPDX-License-Identifier: Apache-2.0 */
package com.android.internal.arkui;

import android.annotation.NonNull;
import android.annotation.Nullable;
import android.util.ArrayMap;

/** Protected settings shared by the native compatibility controls and system services. */
public final class CompatibilitySettings {
    private CompatibilitySettings() {}

    // Secure, per user. Only an application's FLAG_SECURE is overridden.
    public static final String IGNORE_SECURE_FLAG = "arkui_ignore_secure_flag";
    public static final String BLOCK_SCREENSHOT_DETECTION = "arkui_block_screenshot_detection";
    // Global: an APK installation and its signing identity are shared by all users.
    public static final String DISABLE_UPDATE_SIGNATURE_CHECK = "arkui_disable_update_signature_check";
    public static final String DISABLE_APK_SIGNATURE_VERIFICATION =
            "arkui_disable_apk_signature_verification";
    public static final String ALLOW_APP_DOWNGRADE = "arkui_allow_app_downgrade";
    public static final String HIDE_LINEAGE_TRACES = "arkui_hide_lineage_traces";

    // Secure, per user. Keeps the advertising libraries inside apps from starting.
    public static final String AD_SDK_GUARD = "arkui_ad_sdk_guard";
    public static final String AD_SDK_GUARD_EXCLUDED = "arkui_ad_sdk_guard_excluded_packages";
    // Written by the system: "package=libraries" separated by ":", see AdSdkGuard.
    public static final String AD_SDK_GUARD_BLOCKED = "arkui_ad_sdk_guard_blocked";
    // Not a setting: in the core settings of an app that starts with the guard.
    public static final String AD_SDK_GUARD_ACTIVE = "arkui_ad_sdk_guard_active";

    /** Reads {@link #AD_SDK_GUARD_BLOCKED}. */
    @NonNull
    public static ArrayMap<String, Integer> parseBlockedAdSdks(@Nullable String value) {
        final ArrayMap<String, Integer> result = new ArrayMap<>();
        if (value == null) {
            return result;
        }
        for (String entry : value.split(":")) {
            final int separator = entry.indexOf('=');
            if (separator <= 0) {
                continue;
            }
            try {
                result.put(entry.substring(0, separator),
                        Integer.parseInt(entry.substring(separator + 1)));
            } catch (NumberFormatException e) {
                // Skip a damaged entry.
            }
        }
        return result;
    }
}
