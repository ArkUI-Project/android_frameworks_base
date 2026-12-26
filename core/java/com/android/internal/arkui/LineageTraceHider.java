/* Copyright (C) 2026 The ArkUI Project; SPDX-License-Identifier: Apache-2.0 */
package com.android.internal.arkui;

import android.annotation.NonNull;
import android.annotation.Nullable;
import android.content.pm.ApplicationInfo;
import android.os.Build;
import android.os.Process;
import android.os.UserHandle;
import android.ravenwood.annotation.RavenwoodKeepWholeClass;

import java.lang.reflect.Field;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Coordinates hiding LineageOS-specific runtime traces from ordinary third-party apps when
 * {@link CompatibilitySettings#HIDE_LINEAGE_TRACES} is enabled.
 */
@RavenwoodKeepWholeClass
public final class LineageTraceHider {
    private static final String[] BUILD_FIELDS = {
            "PRODUCT", "DISPLAY", "FINGERPRINT", "DEVICE", "USER", "HOST"
    };
    private static final Pattern LINEAGE_PREFIX =
            Pattern.compile("lineage_", Pattern.CASE_INSENSITIVE);
    private static final Pattern LINEAGE_OS_WORD =
            Pattern.compile("lineageos", Pattern.CASE_INSENSITIVE);
    private static final Pattern LINEAGE_HYPHEN =
            Pattern.compile("lineage-", Pattern.CASE_INSENSITIVE);

    private static volatile boolean sHideInCurrentProcess;
    private static boolean sOriginalsCaptured;
    private static String[] sOriginalBuildValues;

    private LineageTraceHider() {}

    /** Fast check used on hot paths in app processes. */
    public static boolean isActiveForCurrentProcess() {
        return sHideInCurrentProcess;
    }

    /** Updates the current app process state and sanitizes or restores {@link Build} fields. */
    public static synchronized void updateForProcess(
            @Nullable ApplicationInfo appInfo, boolean enabled) {
        final boolean shouldHide = enabled && isOrdinaryThirdPartyApp(appInfo);
        if (shouldHide == sHideInCurrentProcess) {
            return;
        }
        sHideInCurrentProcess = shouldHide;
        applyBuildFields(shouldHide);
    }

    private static boolean isOrdinaryThirdPartyApp(@Nullable ApplicationInfo appInfo) {
        if (appInfo == null) {
            return false;
        }
        if (UserHandle.getAppId(Process.myUid()) < Process.FIRST_APPLICATION_UID) {
            return false;
        }
        if ((appInfo.flags & (ApplicationInfo.FLAG_SYSTEM
                | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0) {
            return false;
        }
        return !appInfo.isPrivilegedApp() && !appInfo.isSignedWithPlatformKey();
    }

    private static void applyBuildFields(boolean hide) {
        if (!sOriginalsCaptured) {
            sOriginalBuildValues = new String[BUILD_FIELDS.length];
            for (int i = 0; i < BUILD_FIELDS.length; i++) {
                sOriginalBuildValues[i] = readBuildField(BUILD_FIELDS[i]);
            }
            sOriginalsCaptured = true;
        }
        for (int i = 0; i < BUILD_FIELDS.length; i++) {
            final String fieldName = BUILD_FIELDS[i];
            final String original = sOriginalBuildValues[i];
            if (original == null) {
                continue;
            }
            final String target = hide ? sanitizeBuildField(fieldName, original) : original;
            if (!target.equals(readBuildField(fieldName))) {
                writeBuildField(fieldName, target);
            }
        }
    }

    @Nullable
    private static String readBuildField(String name) {
        try {
            final Field f = Build.class.getDeclaredField(name);
            f.setAccessible(true);
            final Object value = f.get(null);
            return value instanceof String ? (String) value : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void writeBuildField(String name, String value) {
        try {
            final Field f = Build.class.getDeclaredField(name);
            f.setAccessible(true);
            f.set(null, value);
        } catch (Throwable ignored) {
            // Best-effort process-local sanitization.
        }
    }

    private static String sanitizeBuildField(String fieldName, String value) {
        if (!containsLineageIgnoreCase(value)) {
            return value;
        }
        if ("USER".equals(fieldName)) {
            return "android-build";
        }
        if ("HOST".equals(fieldName)) {
            return "build-host";
        }
        return sanitizeValue(value);
    }

    /** Returns true if this system property should appear unset to third-party apps. */
    public static boolean isHiddenProperty(@Nullable String key) {
        if (key == null || key.isEmpty()) {
            return false;
        }
        return key.startsWith("ro.lineage.")
                || key.startsWith("ro.lineagelegal.")
                || key.equals("ro.modversion")
                || key.startsWith("ro.cm.")
                || key.startsWith("persist.lineage.")
                || key.startsWith("lineage.")
                || key.startsWith("init.svc.lineage")
                || key.startsWith("sys.lineage");
    }

    /** Returns true if this standard Android property value should have Lineage markers scrubbed. */
    public static boolean isSanitizedProperty(@Nullable String key) {
        if (key == null || key.isEmpty()) {
            return false;
        }
        switch (key) {
            case "ro.build.flavor":
            case "ro.build.display.id":
            case "ro.build.description":
            case "ro.build.fingerprint":
            case "ro.system.build.fingerprint":
            case "ro.product.build.fingerprint":
            case "ro.system_ext.build.fingerprint":
            case "ro.build.product":
            case "ro.product.name":
            case "ro.product.system.name":
            case "ro.product.product.name":
            case "ro.product.system_ext.name":
            case "ro.build.user":
            case "ro.build.host":
                return true;
            default:
                return false;
        }
    }

    /** Scrubs LineageOS markers from a standard Android property value. */
    @NonNull
    public static String sanitizePropertyValue(@Nullable String key, @Nullable String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        if (!containsLineageIgnoreCase(value)) {
            return value;
        }
        if ("ro.build.user".equals(key)) {
            return "android-build";
        }
        if ("ro.build.host".equals(key)) {
            return "build-host";
        }
        return sanitizeValue(value);
    }

    private static String sanitizeValue(String value) {
        String out = LINEAGE_PREFIX.matcher(value).replaceAll("");
        out = LINEAGE_OS_WORD.matcher(out).replaceAll("Android");
        out = LINEAGE_HYPHEN.matcher(out).replaceAll("");
        return out;
    }

    private static boolean containsLineageIgnoreCase(String value) {
        return value.toLowerCase(Locale.ROOT).contains("lineage");
    }

    /** Returns true for LineageOS-specific PackageManager system features. */
    public static boolean isHiddenFeature(@Nullable String featureName) {
        if (featureName == null || featureName.isEmpty()) {
            return false;
        }
        return featureName.startsWith("org.lineageos.")
                || featureName.startsWith("lineageos.")
                || featureName.startsWith("com.cyanogenmod.");
    }

    /** Returns true for LineageOS-specific system shared libraries. */
    public static boolean isHiddenSharedLibrary(@Nullable String libName) {
        if (libName == null || libName.isEmpty()) {
            return false;
        }
        return libName.startsWith("org.lineageos.")
                || libName.startsWith("lineageos.")
                || libName.startsWith("com.cyanogenmod.");
    }

    /** Returns true for LineageOS-specific Binder services registered with ServiceManager. */
    public static boolean isHiddenBinderService(@Nullable String serviceName) {
        if (serviceName == null || serviceName.isEmpty()) {
            return false;
        }
        return serviceName.startsWith("lineage")
                || serviceName.startsWith("org.lineageos.")
                || "profile".equals(serviceName);
    }

    /**
     * Returns true for internal LineageOS framework, settings, overlay, and platform packages.
     * User-facing utility apps (such as Etar, Twelve, Aperture, Glimpse, Recorder, AudioFX,
     * Jelly, Camelot) remain visible so intents and share sheets continue working normally.
     */
    public static boolean isHiddenPackage(@Nullable String packageName) {
        if (packageName == null || packageName.isEmpty()) {
            return false;
        }
        if (packageName.startsWith("lineageos.")
                || packageName.startsWith("com.cyanogenmod.")
                || packageName.startsWith("org.lineageos.overlay.")
                || packageName.startsWith("org.lineageos.settings.")
                || packageName.startsWith("org.lineageos.platform")
                || (packageName.startsWith("org.lineageos.")
                        && (packageName.contains(".overlay.")
                                || packageName.endsWith(".frameworksbaseoverlay")))) {
            return true;
        }
        switch (packageName) {
            case "org.lineageos.lineageparts":
            case "org.lineageos.lineagesettings":
            case "org.lineageos.setupwizard":
            case "org.lineageos.updater":
            case "org.lineageos.profiles":
            case "org.lineageos.trust":
            case "org.lineageos.backgrounds":
            case "org.lineageos.flipflap":
            case "org.lineageos.euicc":
            case "org.lineageos.tvcustomizer":
            case "android.overlay.lineage":
            case "org.lineageos.settingsconfig":
            case "org.lineageos.qtitelephony.compat":
                return true;
            default:
                return false;
        }
    }
}
