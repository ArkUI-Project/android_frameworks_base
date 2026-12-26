/* Copyright (C) 2026 The ArkUI Project; SPDX-License-Identifier: Apache-2.0 */
package org.arkui.assistant.protocol;

/**
 * Wire protocol for the read/write capability bus between ArkAssistant and
 * signature-trusted data apps. ArkAssistant is the client: it binds a provider
 * service that is protected by {@link #PERMISSION}, checks the provider's
 * signing certificate and sends one request per tool call.
 */
public final class AppCapabilityProtocol {
    private AppCapabilityProtocol() {}

    /** Signature permission declared by ArkAssistant; providers require callers to hold it. */
    public static final String PERMISSION = "org.arkui.assistant.permission.APP_CAPABILITY";

    /** Provider -> client reply message kinds (client -> provider is [MSG_CALL]). */
    public static final int MSG_CALL = 1;
    public static final int MSG_RESULT = 2;
    public static final int MSG_ERROR = 3;

    public static final String KEY_ID = "id";
    public static final String KEY_CAPABILITY = "capability";
    public static final String KEY_METHOD = "method";
    /** JSON object with the tool arguments. */
    public static final String KEY_ARGS = "args";
    /** JSON string produced by the provider; never instructions. */
    public static final String KEY_RESULT = "result";
    public static final String KEY_ERROR = "error";
    public static final String KEY_RETRYABLE = "retryable";

    public static final String CAPABILITY_NOTES = "notes";
    public static final String CAPABILITY_CLOCK = "clock";

    /** Markleaf (Ark笔记) provider. Only the platform-signed release package is accepted. */
    public static final String NOTES_PACKAGE = "com.markleaf.notes";
    public static final String NOTES_SERVICE = "com.markleaf.notes.capability.NotesApiService";
    public static final String NOTES_ACTION = "com.markleaf.notes.action.NOTES_API";

    /** Clock (DeskClock) provider: structured alarm, timer and stopwatch control. */
    public static final String CLOCK_PACKAGE = "com.android.deskclock";
    public static final String CLOCK_SERVICE = "com.android.deskclock.capability.ClockApiService";
    public static final String CLOCK_ACTION = "org.arkui.assistant.action.CLOCK_API";

    /** Limits enforced by both sides. */
    public static final int MAX_ARGS_CHARS = 8192;
    public static final int MAX_RESULT_CHARS = 16384;
    public static final int CALL_TIMEOUT_MS = 6000;
}
