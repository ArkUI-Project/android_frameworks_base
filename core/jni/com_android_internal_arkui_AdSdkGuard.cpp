/* Copyright (C) 2026 The ArkUI Project; SPDX-License-Identifier: Apache-2.0 */
#define LOG_TAG "ArkAdSdkGuard"

#include <nativehelper/JNIHelp.h>
#include <nativehelper/ScopedUtfChars.h>

#include "core_jni_helpers.h"
#include "jni.h"

namespace android {

static struct {
    jclass clazz;
    jclass object;
    jmethodID onCalled;
} gGuard;

static jobject asObject(jobject value) {
    return value;
}

// Numbers and switches of an advertising request are of no use to the guard.
static jobject asObject(jint) {
    return nullptr;
}

static jobject asObject(jboolean) {
    return nullptr;
}

// Stands in for the entry point with this number. Returns nothing or false.
template <int kIndex, typename Result, typename... Args>
static Result implementation(JNIEnv* env, jobject self, Args... args) {
    const jobject values[] = {asObject(args)...};
    jobjectArray array = env->NewObjectArray(sizeof...(args), gGuard.object, nullptr);
    if (array != nullptr) {
        for (size_t i = 0; i < sizeof...(args); i++) {
            env->SetObjectArrayElement(array, i, values[i]);
        }
        env->CallStaticVoidMethod(gGuard.clazz, gGuard.onCalled, kIndex, self, array);
    }
    return Result();
}

#define ENTRY(...) reinterpret_cast<void*>(implementation<__VA_ARGS__>)

// In the order of the rules in AdSdkGuard.java.
static void* const gImplementations[] = {
        ENTRY(0, jboolean, jobject, jobject),
        ENTRY(1, void, jobject, jobject, jobject),
        ENTRY(2, void, jobject),
        ENTRY(3, jboolean, jobject, jobject),
        ENTRY(4, jboolean, jobject, jobject),
        ENTRY(5, void, jobject),
        ENTRY(6, void, jobject),
        ENTRY(7, void, jobject, jobject),
        ENTRY(8, void, jobject),
        ENTRY(9, void, jobject),
        ENTRY(10, void, jobject, jobject, jobject, jobject),
        ENTRY(11, void, jobject, jobject, jobject, jobject),
        ENTRY(12, void, jobject, jobject, jobject, jobject),
        ENTRY(13, void, jobject, jobject, jobject, jobject),
        ENTRY(14, void, jobject, jobject, jobject, jint, jobject),
        ENTRY(15, void, jobject, jobject, jobject, jobject),
        ENTRY(16, void, jobject, jobject, jboolean, jobject),
        ENTRY(17, void, jobject, jobject),
        ENTRY(18, void, jobject, jobject, jobject),
};

static void nativeImplement(JNIEnv* env, jclass clazz, jint index, jclass owner, jstring name,
                            jstring signature) {
    if (index < 0 || static_cast<size_t>(index) >= NELEM(gImplementations)) {
        jniThrowException(env, "java/lang/IllegalArgumentException", nullptr);
        return;
    }
    ScopedUtfChars nameChars(env, name);
    ScopedUtfChars signatureChars(env, signature);
    if (nameChars.c_str() == nullptr || signatureChars.c_str() == nullptr) {
        return;
    }
    // Looked up here and not at registration: that would initialize the Java class in the zygote.
    if (gGuard.onCalled == nullptr) {
        gGuard.clazz = MakeGlobalRefOrDie(env, clazz);
        gGuard.object = MakeGlobalRefOrDie(env, FindClassOrDie(env, "java/lang/Object"));
        gGuard.onCalled = GetStaticMethodIDOrDie(env, clazz, "onCalled",
                                                 "(ILjava/lang/Object;[Ljava/lang/Object;)V");
    }
    const JNINativeMethod method = {nameChars.c_str(), signatureChars.c_str(),
                                    gImplementations[index]};
    env->RegisterNatives(owner, &method, 1);
}

static const JNINativeMethod gMethods[] = {
        {"nativeImplement", "(ILjava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V",
         reinterpret_cast<void*>(nativeImplement)},
};

int register_com_android_internal_arkui_AdSdkGuard(JNIEnv* env) {
    return RegisterMethodsOrDie(env, "com/android/internal/arkui/AdSdkGuard", gMethods,
                                NELEM(gMethods));
}

} // namespace android
