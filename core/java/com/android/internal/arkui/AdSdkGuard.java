/* Copyright (C) 2026 The ArkUI Project; SPDX-License-Identifier: Apache-2.0 */
package com.android.internal.arkui;

import android.annotation.NonNull;
import android.annotation.Nullable;
import android.app.ActivityManager;
import android.content.pm.ApplicationInfo;
import android.content.pm.ProviderInfo;
import android.os.Handler;
import android.os.Looper;
import android.os.RemoteException;
import android.util.Log;

import dalvik.system.VMRuntime;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Keeps advertising libraries inside an app from starting and from requesting ads.
 *
 * <p>Only entry points that match a rule exactly are replaced, before the app's own code runs. Each
 * one ends the way the library documents for a failure: it returns false, or calls the failure
 * method of the app's listener once on the main thread. Success or rewards are never reported.
 * Libraries in other versions, with renamed classes or loaded in another way stay as they are.
 */
public final class AdSdkGuard {
    private static final String TAG = "ArkAdSdkGuard";

    // Advertising libraries, as bits. Also stored in the settings.
    public static final int PANGLE = 1;
    public static final int TENCENT = 1 << 1;
    public static final int ADMOB = 1 << 2;
    public static final int UNITY = 1 << 3;
    public static final int ALL = PANGLE | TENCENT | ADMOB | UNITY;

    private static final String POLICY = "Advertising is turned off on this device";
    private static final String TT = "com.bytedance.sdk.openadsdk.TTAdSdk";
    private static final String GDT = "com.qq.e.comm.managers.GDTAdSdk";
    private static final String GMA = "com.google.android.gms.ads.";
    private static final String UNITY_ADS = "com.unity3d.ads.UnityAds";
    private static final String CONTEXT = "android.content.Context";
    private static final String STRING = "java.lang.String";
    private static final String AD_REQUEST = GMA + "AdRequest";
    private static final String MANAGER_REQUEST = GMA + "admanager.AdManagerAdRequest";
    private static final int PANGLE_ERROR = 4000;

    /** A library is only looked at if this class of it exists. */
    private static final Map<Integer, String> ANCHORS = Map.of(PANGLE, TT, TENCENT, GDT,
            ADMOB, GMA + "MobileAds", UNITY, UNITY_ADS);

    /** What an app is told in place of the original call. */
    private interface Failure {
        @Nullable Runnable prepare(Object self, Object[] args) throws ReflectiveOperationException;
    }

    /** Finds the failure methods. The rule is not used if one is missing. */
    private interface FailureFinder {
        Failure find(Class<?>[] types, ClassLoader loader) throws ReflectiveOperationException;
    }

    private record Rule(int library, String owner, String name, boolean isStatic, Class<?> result,
            @Nullable FailureFinder failure, String... types) { }

    // The position is the number of the implementation in com_android_internal_arkui_AdSdkGuard.cpp.
    // Classes are also listed in art/compiler/optimizing/ad_sdk_entry_points.h.
    private static final Rule[] RULES = {
        new Rule(PANGLE, TT, "init", true, boolean.class, null,
                CONTEXT, "com.bytedance.sdk.openadsdk.TTAdConfig"),
        new Rule(PANGLE, TT, "init", true, void.class,
                listener(2, "fail", new Class<?>[] {int.class, String.class}, PANGLE_ERROR, POLICY),
                CONTEXT, "com.bytedance.sdk.openadsdk.TTAdConfig", TT + "$InitCallback"),
        new Rule(PANGLE, TT, "start", true, void.class,
                listener(0, "fail", new Class<?>[] {int.class, String.class}, PANGLE_ERROR, POLICY),
                TT + "$Callback"),
        new Rule(TENCENT, GDT, "initWith", true, boolean.class, null, CONTEXT, STRING),
        new Rule(TENCENT, GDT, "initWithoutStart", true, boolean.class, null, CONTEXT, STRING),
        new Rule(TENCENT, GDT, "start", true, void.class,
                listener(0, "onStartFailed", new Class<?>[] {Exception.class},
                        new IllegalStateException(POLICY)),
                GDT + "$OnStartListener"),
        new Rule(ADMOB, GMA + "MobileAds", "initialize", true, void.class, null, CONTEXT),
        new Rule(ADMOB, GMA + "MobileAds", "initialize", true, void.class,
                AdSdkGuard::adMobNotReady,
                CONTEXT, GMA + "initialization.OnInitializationCompleteListener"),
        new Rule(ADMOB, GMA + "BaseAdView", "loadAd", false, void.class,
                AdSdkGuard::adMobViewFailure, AD_REQUEST),
        new Rule(ADMOB, GMA + "admanager.AdManagerAdView", "loadAd", false, void.class,
                AdSdkGuard::adMobViewFailure, MANAGER_REQUEST),
        new Rule(ADMOB, GMA + "interstitial.InterstitialAd", "load", true, void.class,
                AdSdkGuard::adMobLoadFailure, CONTEXT, STRING, AD_REQUEST,
                GMA + "interstitial.InterstitialAdLoadCallback"),
        new Rule(ADMOB, GMA + "rewarded.RewardedAd", "load", true, void.class,
                AdSdkGuard::adMobLoadFailure, CONTEXT, STRING, AD_REQUEST,
                GMA + "rewarded.RewardedAdLoadCallback"),
        new Rule(ADMOB, GMA + "rewardedinterstitial.RewardedInterstitialAd", "load", true,
                void.class, AdSdkGuard::adMobLoadFailure, CONTEXT, STRING, AD_REQUEST,
                GMA + "rewardedinterstitial.RewardedInterstitialAdLoadCallback"),
        new Rule(ADMOB, GMA + "appopen.AppOpenAd", "load", true, void.class,
                AdSdkGuard::adMobLoadFailure, CONTEXT, STRING, AD_REQUEST,
                GMA + "appopen.AppOpenAd$AppOpenAdLoadCallback"),
        new Rule(ADMOB, GMA + "appopen.AppOpenAd", "load", true, void.class,
                AdSdkGuard::adMobLoadFailure, CONTEXT, STRING, AD_REQUEST, "int",
                GMA + "appopen.AppOpenAd$AppOpenAdLoadCallback"),
        new Rule(ADMOB, GMA + "admanager.AdManagerInterstitialAd", "load", true, void.class,
                AdSdkGuard::adMobLoadFailure, CONTEXT, STRING, MANAGER_REQUEST,
                GMA + "admanager.AdManagerInterstitialAdLoadCallback"),
        new Rule(UNITY, UNITY_ADS, "initialize", true, void.class,
                AdSdkGuard::unityInitializeFailure,
                CONTEXT, STRING, "boolean", "com.unity3d.ads.IUnityAdsInitializationListener"),
        new Rule(UNITY, UNITY_ADS, "load", true, void.class, AdSdkGuard::unityLoadFailure,
                STRING, "com.unity3d.ads.IUnityAdsLoadListener"),
        new Rule(UNITY, UNITY_ADS, "load", true, void.class, AdSdkGuard::unityLoadFailure,
                STRING, "com.unity3d.ads.UnityAdsLoadOptions",
                "com.unity3d.ads.IUnityAdsLoadListener"),
    };

    private static final Failure[] sFailures = new Failure[RULES.length];
    private static final boolean[] sInstalled = new boolean[RULES.length];
    private static final Handler sMain = new Handler(Looper.getMainLooper());
    private static String sPackageName;
    private static int sReported;

    private AdSdkGuard() { }

    /**
     * Replaces the entry points that this class loader has. Called before the app's first own code,
     * and once more afterwards for apps that load their real code themselves.
     */
    public static synchronized void install(@NonNull ApplicationInfo info,
            @Nullable ClassLoader loader) {
        if (loader == null) {
            return;
        }
        sPackageName = info.packageName;
        int libraries = 0;
        for (Map.Entry<Integer, String> anchor : ANCHORS.entrySet()) {
            if (find(anchor.getValue(), loader) != null) {
                libraries |= anchor.getKey();
            }
        }
        if (libraries == 0) {
            return;
        }
        final Method[] methods = new Method[RULES.length];
        final Failure[] failures = new Failure[RULES.length];
        for (int i = 0; i < RULES.length; i++) {
            final Rule rule = RULES[i];
            if (sInstalled[i] || (rule.library & libraries) == 0) {
                continue;
            }
            final Class<?> owner = find(rule.owner, loader);
            if (owner == null) {
                continue;
            }
            try {
                final Class<?>[] types = new Class<?>[rule.types.length];
                for (int t = 0; t < types.length; t++) {
                    types[t] = type(rule.types[t], owner.getClassLoader());
                }
                final Method method = owner.getDeclaredMethod(rule.name, types);
                if (method.getReturnType() != rule.result
                        || Modifier.isStatic(method.getModifiers()) != rule.isStatic) {
                    continue;
                }
                if (rule.failure != null) {
                    failures[i] = rule.failure.find(types, owner.getClassLoader());
                }
                methods[i] = method;
            } catch (ReflectiveOperationException | LinkageError e) {
                // Another version of the library, which keeps working as usual.
            }
        }
        final long replaced = VMRuntime.replaceWithNative(methods);
        for (int i = 0; i < RULES.length; i++) {
            if ((replaced & (1L << i)) == 0) {
                continue;
            }
            sFailures[i] = failures[i];
            sInstalled[i] = true;
            nativeImplement(i, methods[i].getDeclaringClass(), methods[i].getName(),
                    signature(methods[i]));
        }
        if (replaced != 0) {
            Log.i(TAG, "Guarding " + Long.bitCount(replaced) + " entry points");
        }
    }

    /** Leaves out components that do nothing but start an advertising library with the app. */
    @Nullable
    public static List<ProviderInfo> filterProviders(@Nullable List<ProviderInfo> providers) {
        if (providers == null) {
            return null;
        }
        final List<ProviderInfo> result = new ArrayList<>(providers.size());
        for (ProviderInfo provider : providers) {
            if ((GMA + "MobileAdsInitProvider").equals(provider.name)) {
                report(ADMOB);
            } else {
                result.add(provider);
            }
        }
        return result;
    }

    /** Runs in place of an entry point, on the app's thread. Called by the native code. */
    @SuppressWarnings("unused")
    private static void onCalled(int index, Object self, Object[] args) {
        try {
            final Failure failure = sFailures[index];
            final Runnable callback = failure == null ? null : failure.prepare(self, args);
            if (callback != null) {
                sMain.post(callback);
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            Log.w(TAG, "Can't tell the app about " + RULES[index].owner, e);
        }
        report(RULES[index].library);
    }

    private static void report(int library) {
        synchronized (sFailures) {
            if ((sReported & library) != 0) {
                return;
            }
            sReported |= library;
        }
        try {
            ActivityManager.getService().reportAdSdkBlocked(sPackageName, library);
        } catch (RemoteException e) {
            throw e.rethrowFromSystemServer();
        }
    }

    @Nullable
    private static Class<?> find(String name, ClassLoader loader) {
        try {
            final Class<?> result = Class.forName(name, false, loader);
            return result.getClassLoader() instanceof dalvik.system.BaseDexClassLoader
                    ? result : null;
        } catch (ClassNotFoundException | LinkageError e) {
            return null;
        }
    }

    private static Class<?> type(String name, ClassLoader loader) throws ClassNotFoundException {
        return switch (name) {
            case "int" -> int.class;
            case "boolean" -> boolean.class;
            default -> Class.forName(name, false, loader);
        };
    }

    private static String signature(Method method) {
        final StringBuilder result = new StringBuilder("(");
        for (Class<?> parameter : method.getParameterTypes()) {
            result.append(parameter.descriptorString());
        }
        return result.append(')').append(method.getReturnType().descriptorString()).toString();
    }

    private static Runnable call(@Nullable Object listener, Method method, Object... args) {
        return listener == null ? null : () -> {
            try {
                method.invoke(listener, args);
            } catch (java.lang.reflect.InvocationTargetException e) {
                // The same as if the library had called the app.
                if (e.getCause() instanceof RuntimeException cause) throw cause;
                if (e.getCause() instanceof Error cause) throw cause;
                throw new IllegalStateException(e.getCause());
            } catch (IllegalAccessException e) {
                Log.w(TAG, "Can't call " + method, e);
            }
        };
    }

    private static Method publicMethod(Class<?> type, String name, Class<?>... types)
            throws NoSuchMethodException {
        final Method result = type.getMethod(name, types);
        result.setAccessible(true);
        return result;
    }

    private static FailureFinder listener(int position, String name, Class<?>[] types,
            Object... values) {
        return (parameters, loader) -> {
            final Method method = publicMethod(parameters[position], name, types);
            return (self, args) -> call(args[position], method, values);
        };
    }

    /** Builds the error for a request that never left the phone. */
    private interface AdMobError {
        Object create() throws ReflectiveOperationException;
    }

    private static AdMobError adMobError(ClassLoader loader) throws ReflectiveOperationException {
        final Constructor<?> error = Class.forName(GMA + "LoadAdError", false, loader)
                .getConstructor(int.class, String.class, String.class,
                        Class.forName(GMA + "AdError", false, loader),
                        Class.forName(GMA + "ResponseInfo", false, loader));
        return () -> error.newInstance(0 /* ERROR_CODE_INTERNAL_ERROR */, POLICY, "android", null,
                null);
    }

    private static Failure adMobLoadFailure(Class<?>[] types, ClassLoader loader)
            throws ReflectiveOperationException {
        final AdMobError error = adMobError(loader);
        final int last = types.length - 1;
        final Method method = publicMethod(types[last], "onAdFailedToLoad",
                Class.forName(GMA + "LoadAdError", false, loader));
        return (self, args) -> call(args[last], method, error.create());
    }

    private static Failure adMobViewFailure(Class<?>[] types, ClassLoader loader)
            throws ReflectiveOperationException {
        final AdMobError error = adMobError(loader);
        final Method getter = publicMethod(Class.forName(GMA + "BaseAdView", false, loader),
                "getAdListener");
        final Method method = publicMethod(Class.forName(GMA + "AdListener", false, loader),
                "onAdFailedToLoad", Class.forName(GMA + "LoadAdError", false, loader));
        return (self, args) -> call(getter.invoke(self), method, error.create());
    }

    /** The only end of an initialization that this library knows: complete, with nothing ready. */
    private static Failure adMobNotReady(Class<?>[] types, ClassLoader loader)
            throws ReflectiveOperationException {
        final Class<?> status = Class.forName(GMA + "initialization.InitializationStatus", false,
                loader);
        final Class<?> adapter = Class.forName(GMA + "initialization.AdapterStatus", false, loader);
        final Class<?> state = Class.forName(GMA + "initialization.AdapterStatus$State", false,
                loader);
        state.getField("NOT_READY");
        final Method method = publicMethod(types[1], "onInitializationComplete", status);
        return (self, args) -> {
            final Object notReady = state.getField("NOT_READY").get(null);
            final Object adapterStatus = Proxy.newProxyInstance(loader, new Class<?>[] {adapter},
                    (proxy, called, values) -> switch (called.getName()) {
                        case "getInitializationState" -> notReady;
                        case "getDescription" -> POLICY;
                        case "getLatency" -> 0;
                        default -> objectMethod(proxy, called, values);
                    });
            final Map<String, Object> adapters =
                    Collections.singletonMap(GMA + "MobileAds", adapterStatus);
            return call(args[1], method, Proxy.newProxyInstance(loader, new Class<?>[] {status},
                    (proxy, called, values) -> called.getName().equals("getAdapterStatusMap")
                            ? adapters : objectMethod(proxy, called, values)));
        };
    }

    private static Object objectMethod(Object proxy, Method called, Object[] values) {
        return switch (called.getName()) {
            case "toString" -> POLICY;
            case "hashCode" -> System.identityHashCode(proxy);
            case "equals" -> proxy == values[0];
            default -> throw new UnsupportedOperationException(called.getName());
        };
    }

    private static Failure unityInitializeFailure(Class<?>[] types, ClassLoader loader)
            throws ReflectiveOperationException {
        final Class<?> error = Class.forName(UNITY_ADS + "$UnityAdsInitializationError", false,
                loader);
        final Method method = publicMethod(types[3], "onInitializationFailed", error, String.class);
        return (self, args) -> call(args[3], method, constant(error, "INTERNAL_ERROR"), POLICY);
    }

    private static Failure unityLoadFailure(Class<?>[] types, ClassLoader loader)
            throws ReflectiveOperationException {
        final Class<?> error = Class.forName(UNITY_ADS + "$UnityAdsLoadError", false, loader);
        final int last = types.length - 1;
        final Method method = publicMethod(types[last], "onUnityAdsFailedToLoad", String.class,
                error, String.class);
        return (self, args) -> call(args[last], method, args[0],
                constant(error, "INITIALIZE_FAILED"), POLICY);
    }

    private static Object constant(Class<?> type, String name) {
        return Arrays.stream(type.getEnumConstants())
                .filter(value -> ((Enum<?>) value).name().equals(name)).findFirst()
                .orElseThrow(() -> new IllegalStateException(type + "." + name));
    }

    private static native void nativeImplement(int index, Class<?> owner, String name,
            String signature);
}
