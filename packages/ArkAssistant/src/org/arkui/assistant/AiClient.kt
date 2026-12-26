/* Copyright (C) 2026 The ArkUI Project; SPDX-License-Identifier: Apache-2.0 */
package org.arkui.assistant

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.CancellationException
import org.json.JSONArray
import org.json.JSONObject

/** HTTP client for the user's configured OpenAI-compatible chat completions endpoint. */
internal class AiClient(private val config: AssistantConfig) {
    @Volatile private var connection: HttpURLConnection? = null
    @Volatile private var cancelled = false

    fun cancel() { cancelled = true; connection?.disconnect() }

    fun complete(
        messages: JSONArray,
        tools: JSONArray?,
        maxTokens: Int = 1600,
        thinking: String = "disabled",
        readTimeoutMillis: Int = 60_000,
        connectTimeoutMillis: Int = 15_000,
        retries: Int = 2,
    ): JSONObject {
        val body = JSONObject().put("model", config.model).put("messages", messages)
            .put("max_tokens", maxTokens).put("stream", false)
        if (tools != null && tools.length() > 0) body.put("tools", tools).put("tool_choice", "auto")
        if (URI(config.endpoint).host == "api.deepseek.com") {
            // "disabled" = no thinking; DeepSeek hybrid models also accept "enabled".
            body.put("thinking", JSONObject().put("type", thinking))
        }
        var attempt = 0
        while (true) {
            if (cancelled || Thread.currentThread().isInterrupted) throw CancellationException()
            val request = URI(config.completionsUrl()).toURL().openConnection() as HttpURLConnection
            connection = request
            try {
                request.requestMethod = "POST"
                request.instanceFollowRedirects = false
                request.connectTimeout = connectTimeoutMillis
                request.readTimeout = readTimeoutMillis
                request.doOutput = true
                request.setRequestProperty("Content-Type", "application/json")
                request.setRequestProperty("Authorization", "Bearer " + config.key)
                request.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                val status = request.responseCode
                if ((status == 429 || status == 502 || status == 503) && attempt++ < retries) {
                    Thread.sleep(1000L * attempt)
                    continue
                }
                if (status !in 200..299) throw IOException("AI service returned HTTP $status")
                val bytes = request.inputStream.use { it.readNBytes(2 * 1024 * 1024 + 1) }
                if (bytes.size > 2 * 1024 * 1024) throw IOException("AI response is too large")
                if (cancelled) throw CancellationException()
                val message = JSONObject(String(bytes, Charsets.UTF_8)).getJSONArray("choices")
                    .getJSONObject(0).getJSONObject("message")
                if (message.optString("role") != "assistant") throw IOException("Invalid AI response")
                return message
            } finally {
                request.disconnect()
                if (connection === request) connection = null
            }
        }
    }
}
