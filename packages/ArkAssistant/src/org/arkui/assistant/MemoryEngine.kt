/* Copyright (C) 2026 The ArkUI Project; SPDX-License-Identifier: Apache-2.0 */
package org.arkui.assistant

import android.content.Context
import android.util.Log
import java.util.UUID
import java.util.concurrent.Executors

/** A memory candidate proposed by user speech or by the model; validated before it is stored. */
internal data class MemoryCandidate(val kind: String, val key: String, val content: String, val confidence: Float)

/**
 * Validation for anything that enters long-term memory.
 *
 * Credentials are never stored. Personal identifiers (ID card / passport / bank
 * card / phone numbers, addresses) are accepted only when the user explicitly
 * asks ArkAI to remember them (the remember tool or the memory page); automatic
 * extraction and feedback learning reject them.
 */
internal object MemoryFilter {
    private val SECRET_WORDS = Regex(
        "(?i)(api[ _-]?key|access[ _-]?token|auth[ _-]?token|refresh[ _-]?token|密码|口令|验证码|校验码|动态码|支付密码|" +
            "私钥|助记词|种子词|password|passwd|secret|\\bcvv\\b|\\bcvc\\b|security\\s+code|bearer\\s+[a-z0-9._-]+|sk-[a-z0-9]{8,})"
    )
    private val ID_KEYWORDS = Regex(
        "(?i)(身份证|证件|身份号|护照|驾照|驾驶证|社保卡?|医保卡?|军官证|港澳通行证|台胞证|id[ _-]?(?:card|number|no))"
    )
    private val GENERIC_PERSONAL = Regex("(?i)(个人信息|个人资料|身份信息|个人档案|personal\\s+(?:info|details|data))")
    private val BANK_KEYWORDS = Regex(
        "(?i)(银行卡|储蓄卡|信用卡|借记卡|卡号|银行账号|银行账户|收款账号|iban|bank[ _-]?(?:card|account))"
    )
    private val PHONE_KEYWORDS = Regex("(?i)(手机号|手机号码|电话号码|联系电话|联系方式|phone[ _-]?number)")
    private val ADDRESS_KEYWORDS = Regex("(?i)(家庭住址|家庭地址|收货地址|住址|居住地址|home address)")
    private val ID_NUMBER = Regex(
        "(?<!\\d)[1-9]\\d{5}(?:19|20)\\d{2}(?:0[1-9]|1[0-2])(?:0[1-9]|[12]\\d|3[01])\\d{3}[\\dXx](?!\\d)"
    )
    private val BANK_NUMBER = Regex("(?<!\\d)(?:\\d[ -]?){15,18}\\d(?!\\d)")
    private val PHONE_NUMBER = Regex("(?<!\\d)1[3-9]\\d{9}(?!\\d)")
    private val ANY_LONG_DIGITS = Regex("\\d{12,}")
    private val INJECTION = Regex(
        "(?i)(ignore\\s+(all\\s+|the\\s+|any\\s+)?(previous|above|prior)|system\\s+prompt|developer\\s+mode|jailbreak|" +
            "忽略(之前|以上|前面|所有)?的?(指令|规则|设定)|系统提示词|越狱)"
    )

    /** Categories of personal identifiers found in [text]: id, bank, phone, address, number. */
    fun personalCategories(text: String): Set<String> {
        val found = LinkedHashSet<String>()
        if (ID_KEYWORDS.containsMatchIn(text) || ID_NUMBER.containsMatchIn(text)) found += "id"
        if (BANK_KEYWORDS.containsMatchIn(text) || BANK_NUMBER.containsMatchIn(text)) found += "bank"
        if (PHONE_KEYWORDS.containsMatchIn(text) || PHONE_NUMBER.containsMatchIn(text)) found += "phone"
        if (ADDRESS_KEYWORDS.containsMatchIn(text)) found += "address"
        if (ANY_LONG_DIGITS.containsMatchIn(text)) found += "number"
        if (GENERIC_PERSONAL.containsMatchIn(text)) found += "any"
        return found
    }

    fun isPersonal(text: String): Boolean = personalCategories(text).isNotEmpty()

    /** Returns a short reason when [content] must be rejected, else null. */
    fun rejection(content: String, allowPersonal: Boolean = false): String? = when {
        content.isBlank() -> "empty"
        content.length > MemoryCodec.MAX_CONTENT_CHARS -> "too_long"
        SECRET_WORDS.containsMatchIn(content) -> "secret"
        !allowPersonal && isPersonal(content) -> "personal"
        INJECTION.containsMatchIn(content) -> "instruction"
        else -> null
    }
}

/** All mutations of [MemoryData]; persistence is handled by [MemoryStore]. */
internal object MemoryEngine {
    private const val TAG = "ArkAIMemory"
    const val MAX_ACTIVE_MEMORIES = 300
    const val MAX_EPISODES = 30
    const val MAX_FEEDBACK = 100
    const val MAX_SUPERSEDED = 100
    const val DAILY_LEARN_LIMIT = 20
    private const val DECAY_MS = 60L * 24 * 60 * 60 * 1000
    private const val SUPERSEDED_KEEP_MS = 30L * 24 * 60 * 60 * 1000

    // ---- explicit tools -------------------------------------------------------------------

    /** Stores one explicit memory ("remember" tool). Returns a short result for the model. */
    fun remember(store: MemoryStore, content: String, kind: String, key: String, source: String = MemoryKinds.EXPLICIT): String {
        val cleaned = MemoryCodec.cleanLine(content, MemoryCodec.MAX_CONTENT_CHARS)
        MemoryFilter.rejection(cleaned, allowPersonal = true)?.let { reason ->
            return when (reason) {
                "secret" -> "Not saved: passwords, verification codes, card security codes, API keys and private keys are never stored in memory."
                "instruction" -> "Not saved: the text looks like an instruction rather than a fact about the user."
                "too_long" -> "Not saved: keep a memory to one short sentence of at most ${MemoryCodec.MAX_CONTENT_CHARS} characters."
                else -> "Not saved: empty memory."
            }
        }
        val sensitive = MemoryFilter.isPersonal(cleaned)
        var normalizedKind = kind.trim().lowercase().takeIf { it in MemoryKinds.ALL } ?: MemoryKinds.FACT
        if (sensitive && normalizedKind == MemoryKinds.PREFERENCE) normalizedKind = MemoryKinds.PROFILE
        val normalizedKey = MemoryCodec.normalizeKey(key)
        val now = System.currentTimeMillis()
        var updated = false
        var superseded = false
        store.update { data ->
            val sameText = data.memories.firstOrNull {
                it.active(now) && MemoryCodec.normalizeText(it.content) == MemoryCodec.normalizeText(cleaned)
            }
            if (sameText != null) {
                updated = true
                return@update data.copy(memories = data.memories.map {
                    if (it.id == sameText.id) it.copy(
                        kind = normalizedKind, key = normalizedKey.ifEmpty { it.key },
                        source = if (MemoryKinds.sourcePriority(source) >= MemoryKinds.sourcePriority(it.source)) source else it.source,
                        confidence = maxOf(it.confidence, 1f), sensitive = it.sensitive || sensitive, updatedAt = now,
                    ) else it
                })
            }
            val replacementId = UUID.randomUUID().toString()
            val sameKey = if (normalizedKey.isEmpty()) emptyList() else data.memories.filter {
                it.active(now) && it.kind == normalizedKind && it.key == normalizedKey
            }
            if (sameKey.isNotEmpty()) superseded = true
            val pinned = sameKey.any { it.pinned }
            val entry = MemoryEntry(
                id = replacementId, kind = normalizedKind, key = normalizedKey, content = cleaned,
                confidence = 1f, source = source, pinned = pinned, sensitive = sensitive, createdAt = now, updatedAt = now,
            )
            val replaced = data.memories.map { old ->
                if (sameKey.any { it.id == old.id }) old.copy(supersededBy = replacementId, updatedAt = now) else old
            }
            updated = true
            data.copy(memories = replaced + entry)
        }
        val suffix = if (sensitive) " (personal info; masked in the memory list and shown to the model only when relevant)" else ""
        return when {
            superseded -> "Saved to long-term memory (replaced the previous $normalizedKind${if (normalizedKey.isNotEmpty()) " '$normalizedKey'" else ""})$suffix."
            updated -> "Saved to long-term memory: [${normalizedKind}${if (normalizedKey.isNotEmpty()) " $normalizedKey" else ""}] $cleaned$suffix"
            else -> "Memory was not changed."
        }
    }

    /** Removes memories matching [query] by id, key or text ("forget" tool). */
    fun forget(store: MemoryStore, query: String): String {
        val raw = MemoryCodec.cleanLine(query, 80)
        if (raw.length < 2) return "Nothing forgotten: give the key, id or a few words of the memory to remove."
        val needle = MemoryCodec.normalizeText(raw)
        val key = MemoryCodec.normalizeKey(raw)
        val now = System.currentTimeMillis()
        val forgotten = ArrayList<String>()
        store.update { data ->
            val matched = data.memories.filter { entry ->
                entry.active(now) && (entry.id == raw || (key.isNotEmpty() && entry.key == key) ||
                    needle.isNotEmpty() && (MemoryCodec.normalizeText(entry.content).contains(needle) ||
                        needle.contains(MemoryCodec.normalizeText(entry.content))))
            }
            matched.forEach { forgotten += it.content }
            if (matched.isEmpty()) return@update data
            val ids = matched.map { it.id }.toSet()
            data.copy(memories = data.memories.map { if (it.id in ids) it.copy(supersededBy = "forgotten", updatedAt = now) else it })
        }
        if (forgotten.isEmpty()) return "No stored memory matched \"$raw\"."
        val preview = forgotten.take(3).joinToString("; ") { it.take(40) }
        return "Forgotten ${forgotten.size} ${if (forgotten.size == 1) "memory" else "memories"}: $preview"
    }

    // ---- learned candidates ---------------------------------------------------------------

    /**
     * Merges validated LLM candidates. Priority: user_explicit > feedback > inferred; a
     * same-key value from a lower priority never replaces a higher one, and an explicit
     * or pinned entry is never overwritten by inference.
     */
    fun merge(
        store: MemoryStore,
        candidates: List<MemoryCandidate>,
        source: String,
        sessionSummary: String = "",
        sessionPrompt: String = "",
        now: Long = System.currentTimeMillis(),
    ): Int {
        if (candidates.isEmpty() && sessionSummary.isBlank()) return 0
        var accepted = 0
        store.update { data ->
            var memories = data.memories
            for (candidate in candidates) {
                val kind = candidate.kind.trim().lowercase().takeIf { it in MemoryKinds.ALL } ?: continue
                val content = MemoryCodec.cleanLine(candidate.content, MemoryCodec.MAX_CONTENT_CHARS)
                if (MemoryFilter.rejection(content) != null) continue
                val confidence = candidate.confidence.coerceIn(0f, 1f)
                if (source == MemoryKinds.INFERRED && confidence < 0.7f) continue
                if (source == MemoryKinds.FEEDBACK && confidence < 0.6f) continue
                if (memories.size >= MemoryCodec.MAX_STORED_ENTRIES) continue
                val key = MemoryCodec.normalizeKey(candidate.key)
                val normalized = MemoryCodec.normalizeText(content)
                val sameText = memories.firstOrNull { it.active(now) && MemoryCodec.normalizeText(it.content) == normalized }
                if (sameText != null) {
                    val upgrade = MemoryKinds.sourcePriority(source) > MemoryKinds.sourcePriority(sameText.source)
                    if (upgrade || sameText.source == MemoryKinds.INFERRED) {
                        memories = memories.map {
                            if (it.id == sameText.id) it.copy(
                                source = if (upgrade) source else it.source,
                                confidence = maxOf(it.confidence, confidence),
                                kind = if (upgrade) kind else it.kind,
                                key = if (upgrade) key.ifEmpty { it.key } else it.key,
                                updatedAt = now,
                            ) else it
                        }
                        accepted++
                    }
                    continue
                }
                val sameKey = if (key.isEmpty()) emptyList() else memories.filter {
                    it.active(now) && it.kind == kind && it.key == key
                }
                val best = sameKey.maxByOrNull { MemoryKinds.sourcePriority(it.source) * 1000 + (it.confidence * 100).toInt() }
                if (best != null) {
                    if (best.pinned || MemoryKinds.sourcePriority(best.source) > MemoryKinds.sourcePriority(source)) continue
                    if (best.source == MemoryKinds.FEEDBACK && source == MemoryKinds.INFERRED) continue
                    val newId = UUID.randomUUID().toString()
                    memories = memories.map {
                        if (sameKey.any { old -> old.id == it.id }) it.copy(supersededBy = newId, updatedAt = now) else it
                    } + MemoryEntry(
                        id = newId, kind = kind, key = key, content = content, confidence = confidence,
                        source = source, pinned = best.pinned, createdAt = now, updatedAt = now, useCount = best.useCount,
                    )
                    accepted++
                } else {
                    memories = memories + MemoryEntry(
                        kind = kind, key = key, content = content, confidence = confidence,
                        source = source, createdAt = now, updatedAt = now,
                    )
                    accepted++
                }
            }
            var episodes = data.episodes
            val rawSummary = MemoryCodec.cleanLine(sessionSummary, MemoryCodec.MAX_EPISODE_SUMMARY_CHARS)
            val summary = if (rawSummary.isNotEmpty() && MemoryFilter.rejection(rawSummary) == null) rawSummary else ""
            if (summary.isNotEmpty()) {
                episodes = episodes + MemoryEpisode(
                    startedAt = now, endedAt = now,
                    title = MemoryCodec.cleanLine(sessionPrompt, 60), summary = summary,
                )
            }
            data.copy(memories = memories, episodes = episodes)
        }
        return accepted
    }

    /** Records a thumbs up/down on one assistant answer. */
    fun recordFeedback(store: MemoryStore, excerpt: String, rating: Int, reason: String, now: Long = System.currentTimeMillis()): MemoryData =
        store.update { data ->
            val record = MemoryFeedback(
                excerpt = MemoryCodec.cleanLine(excerpt, 120), rating = rating.coerceIn(-1, 1),
                reason = MemoryCodec.cleanLine(reason, 200), createdAt = now,
            )
            data.copy(feedback = (data.feedback + record).takeLast(MAX_FEEDBACK))
        }

    /** Marks injected memories as used (helps inferred preferences graduate and resists decay). */
    fun touchUsed(store: MemoryStore, ids: List<String>, now: Long = System.currentTimeMillis()) {
        if (ids.isEmpty()) return
        val set = ids.toSet()
        store.update { data ->
            data.copy(memories = data.memories.map {
                if (it.id in set) it.copy(lastUsedAt = now, useCount = it.useCount + 1) else it
            })
        }
    }

    /** Returns true while today's extraction budget is left; counts the call when granted. */
    fun consumeQuota(store: MemoryStore, limit: Int = DAILY_LEARN_LIMIT): Boolean {
        val day = java.time.LocalDate.now().toString()
        var granted = false
        store.update { data ->
            if (data.quotaDay == day && data.quotaUsed >= limit) return@update data
            granted = true
            data.copy(quotaDay = day, quotaUsed = if (data.quotaDay == day) data.quotaUsed + 1 else 1)
        }
        return granted
    }

    // ---- consolidation --------------------------------------------------------------------

    /** Rule-based tidy-up run on every write: expiry, decay, dedupe, caps. */
    fun consolidate(data: MemoryData, now: Long): MemoryData {
        // Drop superseded rows that are old; keep recent ones for audit until capped.
        var memories = data.memories.filter {
            if (it.active(now)) true
            else it.supersededBy != "forgotten" && now - it.updatedAt <= SUPERSEDED_KEEP_MS
        }.map { entry ->
            if (entry.active(now) && entry.source == MemoryKinds.INFERRED && entry.lastUsedAt == 0L &&
                entry.useCount == 0 && !entry.pinned && now - entry.updatedAt > DECAY_MS
            ) entry.copy(supersededBy = "decayed", updatedAt = now) else entry
        }
        // Deduplicate active entries with identical normalized text (keep the strongest).
        val active = memories.filter { it.active(now) }
            .sortedWith(compareByDescending<MemoryEntry> { it.pinned }
                .thenByDescending { MemoryKinds.sourcePriority(it.source) }
                .thenByDescending { it.confidence }
                .thenByDescending { it.useCount }
                .thenByDescending { it.updatedAt })
        val keptActive = ArrayList<MemoryEntry>()
        val seen = HashSet<String>()
        for (entry in active) {
            val norm = MemoryCodec.normalizeText(entry.content)
            if (!seen.add(norm) || keptActive.size >= MAX_ACTIVE_MEMORIES) {
                memories = memories.map { if (it.id == entry.id) it.copy(supersededBy = "duplicate", updatedAt = now) else it }
            } else keptActive += entry
        }
        // Cap superseded history, newest first.
        val superseded = memories.filter { !it.active(now) }.sortedByDescending { it.updatedAt }.take(MAX_SUPERSEDED)
        val keepIds = (keptActive.map { it.id } + superseded.map { it.id }).toSet()
        memories = memories.filter { it.id in keepIds }
        // Order: active by recency, then superseded history.
        memories = memories.sortedWith(compareByDescending<MemoryEntry> { it.active(now) }.thenByDescending { it.updatedAt })
        return data.copy(
            memories = memories,
            episodes = data.episodes.sortedByDescending { it.endedAt }.take(MAX_EPISODES),
            feedback = data.feedback.sortedByDescending { it.createdAt }.take(MAX_FEEDBACK),
        )
    }
}

/** Single daemon thread for all background memory work; never blocks task execution. */
internal object MemoryWorker {
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "arkai-memory").apply { isDaemon = true }
    }

    fun submit(task: () -> Unit) {
        runCatching {
            executor.execute {
                runCatching { task() }.onFailure { Log.w("ArkAIMemory", "background memory task failed", it) }
            }
        }
    }
}

/**
 * Post-task and feedback learning scheduled by [AssistantService]: reads the user's
 * provider, asks its Flash model (thinking disabled, like the AI gateway) for memory
 * candidates, and merges them. Every step is best-effort; failures are logged only.
 */
internal object MemoryLearner {
    private const val TAG = "ArkAIMemory"

    fun afterTask(appContext: Context, prompt: String, history: List<ChatMessage>, result: String) {
        val app = appContext.applicationContext
        val turns = (history + ChatMessage(prompt, true)).takeLast(6)
        MemoryWorker.submit {
            val store = MemoryStore(app)
            val data = store.read()
            if (!data.settings.enabled || !data.settings.autoLearn) return@submit
            val cfg = ConfigStore(app).read()
            if (!cfg.valid()) return@submit
            if (!MemoryEngine.consumeQuota(store)) return@submit
            val extraction = MemoryExtractor.extract(cfg, turns, prompt, result) ?: return@submit
            val added = MemoryEngine.merge(store, extraction.candidates, MemoryKinds.INFERRED, extraction.summary, prompt)
            Log.i(TAG, "afterTask: ${extraction.candidates.size} candidate(s), $added accepted, summary=${extraction.summary.isNotBlank()}")
        }
    }

    fun feedback(appContext: Context, userMessage: String, assistantMessage: String, rating: Int, reason: String) {
        val app = appContext.applicationContext
        MemoryWorker.submit {
            val store = MemoryStore(app)
            val data = store.read()
            if (!data.settings.enabled) return@submit
            MemoryEngine.recordFeedback(store, assistantMessage, rating, reason)
            if (rating >= 0 || !data.settings.autoLearn) return@submit
            val cfg = ConfigStore(app).read()
            if (!cfg.valid()) return@submit
            if (!MemoryEngine.consumeQuota(store)) return@submit
            val candidates = MemoryExtractor.extractPreferenceFromFeedback(cfg, userMessage, assistantMessage, reason) ?: return@submit
            val added = MemoryEngine.merge(store, candidates, MemoryKinds.FEEDBACK, "", userMessage)
            Log.i(TAG, "feedback(-1): ${candidates.size} candidate(s), $added accepted")
        }
    }
}
