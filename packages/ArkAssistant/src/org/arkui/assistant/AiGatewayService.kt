/* Copyright (C) 2026 The ArkUI Project; SPDX-License-Identifier: Apache-2.0 */
package org.arkui.assistant

import android.app.Service
import android.content.Intent
import android.content.SharedPreferences
import android.database.ContentObserver
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.arkui.assistant.protocol.AiGatewayProtocol as P
import org.json.JSONArray
import org.json.JSONObject

/**
 * Signature-protected gateway that lets a platform-signed system app (Markleaf notes)
 * use the user's configured ArkAI provider for a fixed background task: correcting a
 * batch of on-device transcript segments. The API key never leaves ArkAssistant; the
 * client cannot choose arbitrary prompts; the model is always the provider's Flash
 * model with thinking disabled ("无思考").
 *
 * The component requires the signature permission. Only the approved app UID may submit
 * requests, and the selected provider must have explicit meeting-transcript consent.
 */
class AiGatewayService : Service() {
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "arkai-gateway").apply { isDaemon = true }
    }
    private val pending = AtomicInteger(0)
    private val store by lazy { ConfigStore(this) }
    private val active = AtomicReference<AiClient?>()
    private val settingsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (store.affectsMeetingConsent(key)) active.get()?.cancel()
    }
    private val enabledObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            if (!store.enabled) active.get()?.cancel()
        }
    }
    private val incoming = Messenger(Handler(Looper.getMainLooper()) { message ->
        handle(message)
        true
    })

    override fun onCreate() {
        super.onCreate()
        store.observeMeetingSettings(settingsListener)
        contentResolver.registerContentObserver(
            Settings.Secure.getUriFor(org.arkui.assistant.protocol.AssistantProtocol.ENABLED),
            false, enabledObserver,
        )
    }

    override fun onBind(intent: Intent?): IBinder? =
        if (intent?.action == P.ACTION) incoming.binder else null

    override fun onDestroy() {
        store.stopObservingMeetingSettings(settingsListener)
        contentResolver.unregisterContentObserver(enabledObserver)
        active.getAndSet(null)?.cancel()
        executor.shutdownNow()
        super.onDestroy()
    }

    private fun handle(message: Message) {
        val reply = message.replyTo ?: return
        if (message.what != P.MSG_REQUEST || !AiGatewayTrust.allowed(this, message.sendingUid)) return
        val data = message.data ?: return
        val id = data.getString(P.KEY_ID) ?: ""
        val task = data.getString(P.KEY_TASK) ?: ""
        val payload = data.getString(P.KEY_PAYLOAD) ?: ""
        if (task != P.TASK_TRANSCRIPT_CORRECT) {
            replyError(reply, id, "unsupported task", retryable = false)
            return
        }
        if (payload.length > P.MAX_PAYLOAD_CHARS) {
            replyError(reply, id, "payload too large", retryable = false)
            return
        }
        if (!store.isMeetingCorrectionAllowed()) {
            replyError(reply, id, getString(R.string.meeting_cloud_not_allowed), retryable = false)
            return
        }
        if (pending.get() >= MAX_PENDING) {
            replyError(reply, id, "gateway busy", retryable = true)
            return
        }
        val config = store.read()
        val deadline = SystemClock.elapsedRealtime() + REQUEST_BUDGET_MILLIS
        pending.incrementAndGet()
        executor.execute {
            try {
                val content = correctTranscript(payload, config, deadline)
                replyResult(reply, id, content)
            } catch (e: CancellationException) {
                replyError(reply, id, "cancelled", retryable = true)
            } catch (e: GatewayException) {
                replyError(reply, id, e.message ?: "correction failed", e.retryable)
            } catch (e: Exception) {
                Log.w(TAG, "transcript correction failed: ${e.javaClass.simpleName}")
                replyError(reply, id, getString(R.string.meeting_cloud_failure), retryable = true)
            } finally {
                pending.decrementAndGet()
            }
        }
    }

    private fun correctTranscript(payload: String, config: AssistantConfig, deadline: Long): String {
        if (!config.valid()) throw GatewayException("ArkAI 尚未配置可用的服务商", retryable = false)
        val provider = config.provider
        // Always the provider's Flash model for this background task, whatever the assistant uses.
        val model = provider.models.firstOrNull { it.contains("flash", ignoreCase = true) } ?: provider.model
        val request = runCatching { JSONObject(payload) }
            .getOrElse { throw GatewayException("payload 不是有效 JSON", retryable = false) }
        if (request.optString("mode", "") == "merge") {
            // Final pass after the recording stops: correct and merge fragmented utterances
            // into coherent paragraphs by context. Output: {"paragraphs":["...","..."]}.
            val text = request.optString("text", "").trim()
            if (text.isEmpty()) throw GatewayException("没有可合并的文本", retryable = false)
            if (text.length > MAX_MERGE_CHARS) throw GatewayException("文本超过上限", retryable = false)
            val messages = JSONArray()
                .put(JSONObject().put("role", "system").put("content", MERGE_SYSTEM_PROMPT))
                .put(JSONObject().put("role", "user").put("content", "转写片段：\n$text"))
            val maxTokens = ((text.length * 1.8f).toInt() + 256).coerceIn(512, 8192)
            val body = complete(config, provider.copy(model = model), messages, maxTokens, deadline)
            val paragraphs = body.optJSONArray("paragraphs") ?: throw invalidOutput()
            if (paragraphs.length() !in 1..P.MAX_SEGMENTS) throw invalidOutput()
            val result = JSONArray()
            var size = 0
            for (index in 0 until paragraphs.length()) {
                val paragraph = (paragraphs.opt(index) as? String)?.trim() ?: throw invalidOutput()
                if (paragraph.isEmpty()) throw invalidOutput()
                size += paragraph.length
                if (size > MAX_MERGE_CHARS * 2) throw invalidOutput()
                result.put(paragraph)
            }
            Log.i(TAG, "merged ${text.length} chars model=$model tokens<=$maxTokens")
            return JSONObject().put("paragraphs", result).toString()
        }
        val segments = request.optJSONArray("segments")
            ?: throw GatewayException("payload 缺少 segments", retryable = false)
        if (segments.length() == 0) throw GatewayException("没有需要纠错的文本", retryable = false)
        if (segments.length() > P.MAX_SEGMENTS) throw GatewayException("segments 超过上限", retryable = false)
        val context = request.optString("context", "").trim().take(MAX_CONTEXT_CHARS)

        val lines = StringBuilder()
        val expectedIds = LinkedHashSet<String>()
        var totalChars = 0
        for (i in 0 until segments.length()) {
            val item = segments.optJSONObject(i)
                ?: throw GatewayException("segments 格式无效", retryable = false)
            val text = item.optString("text", "").trim()
            if (text.isEmpty() || text.length > MAX_SEGMENT_CHARS) {
                throw GatewayException("segment 文本长度无效", retryable = false)
            }
            val segmentId = item.optString("id")
            if (segmentId.isBlank() || segmentId.length > 120 || !expectedIds.add(segmentId)) {
                throw GatewayException("segment ID 无效或重复", retryable = false)
            }
            totalChars += text.length
            lines.append(
                JSONObject()
                    .put("id", segmentId)
                    .put("speaker", item.optString("speaker", ""))
                    .put("text", text)
                    .toString()
            ).append('\n')
        }
        val userMessage = buildString {
            append("前文（仅供理解指代，不要纠错，也不要输出）：\n")
            append(if (context.isEmpty()) "（无）" else context)
            append("\n\n待纠错片段（每行一个 JSON）：\n")
            append(lines)
        }
        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", SYSTEM_PROMPT))
            .put(JSONObject().put("role", "user").put("content", userMessage))
        val maxTokens = ((totalChars * 2.4f).toInt() + 160).coerceIn(256, 4096)
        val body = complete(config, provider.copy(model = model), messages, maxTokens, deadline)
        val output = body.optJSONArray("segments") ?: throw invalidOutput()
        if (output.length() != expectedIds.size) throw invalidOutput()
        val result = JSONArray()
        expectedIds.forEachIndexed { index, expected ->
            val item = output.optJSONObject(index) ?: throw invalidOutput()
            val corrected = (item.opt("text") as? String)?.trim() ?: throw invalidOutput()
            if (item.opt("id") != expected || corrected.isEmpty() ||
                corrected.length > MAX_SEGMENT_CHARS * 2) throw invalidOutput()
            result.put(JSONObject().put("id", expected).put("text", corrected))
        }
        Log.i(TAG, "corrected ${segments.length()} segment(s) model=$model tokens<=$maxTokens")
        return JSONObject().put("segments", result).toString()
    }

    private fun complete(config: AssistantConfig, provider: AiProvider, messages: JSONArray,
        maxTokens: Int, deadline: Long): JSONObject {
        val client = AiClient(config.withProvider(provider))
        active.set(client)
        val handler = Handler(Looper.getMainLooper())
        val stop = Runnable { client.cancel() }
        try {
            val remaining = deadline - SystemClock.elapsedRealtime()
            if (remaining <= 0) throw GatewayException("gateway timeout", retryable = true)
            handler.postDelayed(stop, remaining)
            val current = store.read().provider
            if (current != config.provider || !store.isMeetingCorrectionAllowed(current))
                throw GatewayException(getString(R.string.meeting_cloud_not_allowed), retryable = false)
            val response = client.complete(messages, null, maxTokens, "disabled",
                readTimeoutMillis = remaining.coerceAtMost(30_000L).toInt(),
                connectTimeoutMillis = remaining.coerceAtMost(7_000L).toInt(), retries = 0)
            if (SystemClock.elapsedRealtime() >= deadline)
                throw GatewayException("gateway timeout", retryable = true)
            if (!store.isMeetingCorrectionAllowed() || store.read().provider != config.provider)
                throw GatewayException(getString(R.string.meeting_cloud_not_allowed), retryable = false)
            val text = response.optString("content", "").trim()
            if (text.length > P.MAX_PAYLOAD_CHARS * 2) throw invalidOutput()
            val payload = if (text.startsWith("```json") && text.endsWith("```"))
                text.removePrefix("```json").removeSuffix("```").trim()
            else text
            return runCatching { JSONObject(payload) }.getOrElse { throw invalidOutput() }
        } finally {
            handler.removeCallbacks(stop)
            active.compareAndSet(client, null)
        }
    }

    private fun invalidOutput() = GatewayException(getString(R.string.meeting_cloud_failure), retryable = true)

    private fun replyResult(reply: Messenger, id: String, content: String) {
        val data = Bundle().apply {
            putString(P.KEY_ID, id)
            putString(P.KEY_CONTENT, content)
        }
        runCatching { reply.send(Message.obtain(null, P.MSG_RESULT).apply { this.data = data }) }
    }

    private fun replyError(reply: Messenger, id: String, error: String, retryable: Boolean) {
        val data = Bundle().apply {
            putString(P.KEY_ID, id)
            putString(P.KEY_ERROR, error)
            putBoolean(P.KEY_RETRYABLE, retryable)
        }
        runCatching { reply.send(Message.obtain(null, P.MSG_ERROR).apply { this.data = data }) }
    }

    private class GatewayException(message: String, val retryable: Boolean) : Exception(message)

    companion object {
        private const val TAG = "ArkAIGateway"
        private const val MAX_PENDING = 4
        private const val REQUEST_BUDGET_MILLIS = 45_000L
        private const val MAX_CONTEXT_CHARS = 600
        private const val MAX_SEGMENT_CHARS = 2000
        private const val MAX_MERGE_CHARS = 8000

        private const val SYSTEM_PROMPT =
            "你是中文会议转写的校对助手。输入是语音转写文本（每行一个 JSON，含 id、speaker、text），" +
                "文中可能有同音字、近音字、口语赘词、断句与标点错误、数字/英文格式错误。\n" +
                "请做最小幅度的纠错：\n" +
                "1. 修正明显错误：同音/近音错字、结合前文能确认的专有名词、标点断句、数字格式、英文大小写。\n" +
                "2. 特别注意流行英文词与品牌名的正确拼写和大小写：例如 App、AI、iPhone、iPad、Wi-Fi、Bluetooth、" +
                "GitHub、DeepSeek、ChatGPT、PPT、PDF、CEO、OK、Emoji、Vlog 等，以及时下常见的产品名、网络用语和缩写；" +
                "转写把英文词写成同音汉字、拆开、拼错或大小写不对时，改成正确英文写法。\n" +
                "3. 特别注意语境字错误：同音/近音字（在/再、以/已、即/既、做/作、象/像、须/需、份/分、那/哪等）、" +
                "的/地/得、其他/其它、权利/权力这类必须根据上下文语义选择正确用字，不能只看读音。\n" +
                "4. 保持原意、语气和说话人的用词习惯；不要总结、不要扩写、不要改写句式、不要合并或拆分条目、不要翻译、不要补充原文没有的信息。\n" +
                "5. 把握不准的地方保持原样，宁可不改也不要乱改；不要改动数字、单位、型号；纠错后的长度应与原文接近。\n" +
                "6. 只输出 JSON，形如 {\"segments\":[{\"id\":\"原id\",\"text\":\"纠错后的文本\"}]}，顺序与输入完全一致；" +
                "不要输出解释、不要用 markdown 代码块包裹。\n" +
                "7. 若某条无需修改，也要原样返回该条。"

        private const val MERGE_SYSTEM_PROMPT =
            "你是中文会议转写的校对与整理助手。输入是按停顿切分的口语转写片段（每行一段，顺序连续，可能有同音字/近音字/英文拼写/语境字错误，也常把一句话切断成多段）。\n" +
                "请完成两件事：\n" +
                "1. 纠错：按语境修正同音字、近音字、的/地/得、在/再、做/作等语境字，以及流行英文词与品牌名的正确拼写和大小写（App、AI、iPhone、Wi-Fi、Bluetooth、GitHub、DeepSeek、ChatGPT、PPT、PDF 等）；改正明显的标点与断句错误。\n" +
                "2. 按语境合并：把被停顿切碎的句子和段落重新接成通顺、连贯的段落；同一话题或语义连续的片段合并到同一段，话题明显转换时才另起一段；去掉被切断造成的重复字词和多余口头停顿（如孤立重复的“呃、然后、那个”可适度精简），但不要删掉实质内容。\n" +
                "3. 保持原意和原有信息：不要总结、不要扩写、不要添加原文没有的信息、不要遗漏人名/数字/单位/结论；数字（含金额、百分比、日期）必须原样保留。\n" +
                "4. 只输出 JSON，形如 {\"paragraphs\":[\"第一段\",\"第二段\"]}，段落用自然段划分，不要插入“讲述人：”前缀，不要输出解释，不要用 markdown 代码块包裹。"
    }
}
