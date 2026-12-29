/* Copyright (C) 2026 The ArkUI Project; SPDX-License-Identifier: Apache-2.0 */
package com.android.server.am;

import android.annotation.UserIdInt;
import android.content.ContentResolver;
import android.content.pm.ApplicationInfo;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.UserHandle;
import android.provider.Settings;
import android.util.ArrayMap;
import android.util.SparseArray;

import com.android.internal.annotations.GuardedBy;
import com.android.internal.arkui.AdSdkGuard;
import com.android.internal.arkui.CompatibilitySettings;
import com.android.internal.os.BackgroundThread;
import com.android.server.LocalServices;
import com.android.server.pm.UserManagerInternal;

import java.util.Map;
import java.util.Set;

/** Decides which apps start with {@link AdSdkGuard}, and remembers what it kept from starting. */
final class AdSdkGuardPolicy {
    private final ContentResolver mResolver;
    private final Handler mHandler = BackgroundThread.getHandler();
    private final Object mLock = new Object();

    /** The excluded packages of each user who turned the guard on. */
    @GuardedBy("mLock")
    private final SparseArray<Set<String>> mExcluded = new SparseArray<>();

    /** Only used on the background thread. */
    private final SparseArray<ArrayMap<String, Integer>> mBlocked = new SparseArray<>();

    /** The settings provider has to be ready: it is never asked while an app starts. */
    AdSdkGuardPolicy(ContentResolver resolver) {
        mResolver = resolver;
        final ContentObserver observer = new ContentObserver(mHandler) {
            @Override public void onChange(boolean selfChange, Uri uri, int userId) {
                if (userId == UserHandle.USER_ALL) {
                    updateAll();
                } else {
                    update(userId);
                }
            }
        };
        for (String key : new String[] {CompatibilitySettings.AD_SDK_GUARD,
                CompatibilitySettings.AD_SDK_GUARD_EXCLUDED}) {
            resolver.registerContentObserver(Settings.Secure.getUriFor(key), false, observer,
                    UserHandle.USER_ALL);
        }
        updateAll();
    }

    private void updateAll() {
        for (int userId : LocalServices.getService(UserManagerInternal.class).getUserIds()) {
            update(userId);
        }
    }

    private void update(@UserIdInt int userId) {
        final boolean enabled = Settings.Secure.getIntForUser(mResolver,
                CompatibilitySettings.AD_SDK_GUARD, 0, userId) == 1;
        final String excluded = enabled ? Settings.Secure.getStringForUser(mResolver,
                CompatibilitySettings.AD_SDK_GUARD_EXCLUDED, userId) : null;
        synchronized (mLock) {
            if (enabled) {
                mExcluded.put(userId, excluded == null || excluded.isEmpty() ? Set.of()
                        : Set.copyOf(java.util.Arrays.asList(excluded.split(":"))));
            } else {
                mExcluded.remove(userId);
            }
        }
    }

    /** Tells an app that is about to start whether to keep its advertising libraries out. */
    Bundle apply(Bundle coreSettings, ApplicationInfo info, @UserIdInt int userId,
            boolean isolated) {
        if (isolated || !UserHandle.isApp(info.uid) || info.isSystemApp()
                || info.isUpdatedSystemApp()) {
            return coreSettings;
        }
        synchronized (mLock) {
            final Set<String> excluded = mExcluded.get(userId);
            if (excluded != null && !excluded.contains(info.packageName)) {
                coreSettings.putInt(CompatibilitySettings.AD_SDK_GUARD_ACTIVE, 1);
            }
        }
        return coreSettings;
    }

    /** The caller has checked that the package belongs to the app that reports. */
    void onBlocked(String packageName, int libraries, @UserIdInt int userId) {
        mHandler.post(() -> {
            ArrayMap<String, Integer> blocked = mBlocked.get(userId);
            if (blocked == null) {
                blocked = CompatibilitySettings.parseBlockedAdSdks(
                        Settings.Secure.getStringForUser(mResolver,
                                CompatibilitySettings.AD_SDK_GUARD_BLOCKED, userId));
                mBlocked.put(userId, blocked);
            }
            final int known = blocked.getOrDefault(packageName, 0);
            if ((known | libraries) == known) {
                return;
            }
            blocked.put(packageName, known | libraries);
            final StringBuilder value = new StringBuilder();
            for (Map.Entry<String, Integer> entry : blocked.entrySet()) {
                value.append(value.isEmpty() ? "" : ":").append(entry.getKey()).append('=')
                        .append(entry.getValue());
            }
            Settings.Secure.putStringForUser(mResolver, CompatibilitySettings.AD_SDK_GUARD_BLOCKED,
                    value.toString(), userId);
        });
    }
}
