/* Copyright (C) 2026 The ArkUI Project; SPDX-License-Identifier: Apache-2.0 */
package org.arkui.assistant.protocol;

/**
 * Wire protocol between ArkAssistant's {@code AiGatewayService} and signature-trusted
 * system apps (Markleaf notes) that need a background LLM task performed with the
 * user's configured ArkAI provider. The gateway never reveals the API key and only
 * runs fixed, prompt-controlled tasks such as transcript correction.
 */
public final class AiGatewayProtocol {
    private AiGatewayProtocol() {}

    public static final String PACKAGE = "org.arkui.assistant";
    public static final String SERVICE = PACKAGE + ".AiGatewayService";
    public static final String ACTION = PACKAGE + ".action.AI_GATEWAY";
    public static final String PERMISSION = PACKAGE + ".permission.AI_GATEWAY";

    /** Client -> gateway request. Message.data carries [KEY_ID], [KEY_TASK], [KEY_PAYLOAD]. */
    public static final int MSG_REQUEST = 1;
    /** Gateway -> client success. Message.data carries [KEY_ID], [KEY_CONTENT]. */
    public static final int MSG_RESULT = 2;
    /** Gateway -> client failure. Message.data carries [KEY_ID], [KEY_ERROR], [KEY_RETRYABLE]. */
    public static final int MSG_ERROR = 3;

    /** Correct a batch of transcript segments of one speaker turn. */
    public static final String TASK_TRANSCRIPT_CORRECT = "transcript_correct";

    public static final String KEY_ID = "id";
    public static final String KEY_TASK = "task";
    /** JSON string: {"context": "...", "segments": [{"id": "0", "speaker": "女声 1", "text": "..."}]} */
    public static final String KEY_PAYLOAD = "payload";
    /** JSON string exactly as returned by the model, e.g. {"segments":[{"id":"0","text":"..."}]}. */
    public static final String KEY_CONTENT = "content";
    public static final String KEY_ERROR = "error";
    public static final String KEY_RETRYABLE = "retryable";

    /** Input limits enforced by the gateway. */
    public static final int MAX_PAYLOAD_CHARS = 12000;
    public static final int MAX_SEGMENTS = 80;
}
