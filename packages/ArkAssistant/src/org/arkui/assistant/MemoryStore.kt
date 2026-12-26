/* Copyright (C) 2026 The ArkUI Project; SPDX-License-Identifier: Apache-2.0 */
package org.arkui.assistant

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

internal object MemoryKinds {
    const val PROFILE = "profile"
    const val PREFERENCE = "preference"
    const val FACT = "fact"
    const val ROUTINE = "routine"
    val ALL = listOf(PROFILE, PREFERENCE, FACT, ROUTINE)

    const val EXPLICIT = "user_explicit"
    const val FEEDBACK = "feedback"
    const val INFERRED = "inferred"

    fun sourcePriority(source: String): Int = when (source) {
        EXPLICIT -> 3
        FEEDBACK -> 2
        else -> 1
    }
}

internal data class MemoryEntry(
    val id: String = UUID.randomUUID().toString(),
    val kind: String = MemoryKinds.FACT,
    /** Standard preference keys: response_style, address_as, language, formatting; otherwise a short snake_case key. */
    val key: String = "",
    val content: String,
    val confidence: Float = 1f,
    val source: String = MemoryKinds.EXPLICIT,
    val pinned: Boolean = false,
    /** Personal identifiers (ID/passport/bank numbers, phone, address): hidden in the list and injected only when relevant. */
    val sensitive: Boolean = false,
    /** Non-empty once replaced or forgotten; such rows are never injected or shown. */
    val supersededBy: String = "",
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val lastUsedAt: Long = 0L,
    val useCount: Int = 0,
    val expiresAt: Long = 0L,
) {
    fun active(now: Long = System.currentTimeMillis()): Boolean =
        supersededBy.isEmpty() && (expiresAt == 0L || expiresAt > now)
}

internal data class MemoryEpisode(
    val id: String = UUID.randomUUID().toString(),
    val startedAt: Long = 0L,
    val endedAt: Long = 0L,
    val title: String = "",
    val summary: String = "",
)

internal data class MemoryFeedback(
    val id: String = UUID.randomUUID().toString(),
    val excerpt: String = "",
    val rating: Int = 0,
    val reason: String = "",
    val createdAt: Long = 0L,
)

internal data class MemorySettings(
    /** Master switch: when off nothing is injected, stored or extracted. */
    val enabled: Boolean = true,
    /** When off, only explicit remember/forget calls touch memory. */
    val autoLearn: Boolean = true,
)

internal data class MemoryData(
    val memories: List<MemoryEntry> = emptyList(),
    val episodes: List<MemoryEpisode> = emptyList(),
    val feedback: List<MemoryFeedback> = emptyList(),
    val settings: MemorySettings = MemorySettings(),
    /** Local date (yyyy-MM-dd) of [quotaUsed] extraction calls; caps background LLM cost. */
    val quotaDay: String = "",
    val quotaUsed: Int = 0,
)

/**
 * On-device storage for long-term memory: one JSON file at filesDir/arkai/memory.json.
 * Written atomically (tmp + rename) under a process-wide lock, matching the
 * SpeakerProfileStore pattern. No secrets: callers filter sensitive content first.
 */
internal class MemoryStore(context: Context) {
    private val file = File(File(context.applicationContext.filesDir, DIR), FILE)
    private val lock = LOCK

    fun read(): MemoryData = synchronized(lock) { readLocked() }

    /** Sanitizes, consolidates (limits, expiry, decay) and writes [data]. */
    fun write(data: MemoryData): MemoryData {
        synchronized(lock) {
            val next = MemoryCodec.sanitize(data)
            val final = MemoryEngine.consolidate(next, System.currentTimeMillis())
            writeLocked(final)
            return final
        }
    }

    fun update(transform: (MemoryData) -> MemoryData): MemoryData {
        synchronized(lock) {
            val next = MemoryEngine.consolidate(MemoryCodec.sanitize(transform(readLocked())), System.currentTimeMillis())
            writeLocked(next)
            return next
        }
    }

    private fun readLocked(): MemoryData {
        if (!file.isFile) return MemoryData()
        return runCatching { MemoryCodec.decode(JSONObject(file.readText(Charsets.UTF_8))) }
            .getOrElse { MemoryData() }
    }

    private fun writeLocked(data: MemoryData) {
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "$FILE.tmp")
            tmp.writeText(MemoryCodec.encode(data).toString(), Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
        }
    }

    companion object {
        private const val DIR = "arkai"
        private const val FILE = "memory.json"
        private val LOCK = Any()
    }
}

/** JSON mapping and defensive sanitizing for [MemoryData]. */
internal object MemoryCodec {
    const val MAX_CONTENT_CHARS = 200
    const val MAX_EPISODE_SUMMARY_CHARS = 160
    const val MAX_KEY_CHARS = 40

    fun sanitize(data: MemoryData): MemoryData {
        val now = System.currentTimeMillis()
        return data.copy(
            memories = data.memories.mapNotNull { entry ->
                val content = cleanLine(entry.content, MAX_CONTENT_CHARS)
                if (content.isEmpty()) return@mapNotNull null
                entry.copy(
                    id = entry.id.ifBlank { UUID.randomUUID().toString() },
                    kind = entry.kind.takeIf { it in MemoryKinds.ALL } ?: MemoryKinds.FACT,
                    key = normalizeKey(entry.key),
                    content = content,
                    confidence = entry.confidence.coerceIn(0f, 1f),
                    source = entry.source.takeIf { it in setOf(MemoryKinds.EXPLICIT, MemoryKinds.FEEDBACK, MemoryKinds.INFERRED) }
                        ?: MemoryKinds.INFERRED,
                    sensitive = entry.sensitive || MemoryFilter.isPersonal(content),
                    createdAt = if (entry.createdAt > 0) entry.createdAt else now,
                    updatedAt = if (entry.updatedAt > 0) entry.updatedAt else now,
                )
            }.take(MAX_STORED_ENTRIES),
            episodes = data.episodes.mapNotNull { episode ->
                val summary = cleanLine(episode.summary, MAX_EPISODE_SUMMARY_CHARS)
                if (summary.isEmpty()) return@mapNotNull null
                episode.copy(title = cleanLine(episode.title, 80), summary = summary)
            }.take(MAX_STORED_EPISODES),
            feedback = data.feedback.map {
                it.copy(excerpt = cleanLine(it.excerpt, 120), reason = cleanLine(it.reason, 200), rating = it.rating.coerceIn(-1, 1))
            }.take(MAX_STORED_FEEDBACK),
            quotaUsed = data.quotaUsed.coerceIn(0, 1000),
        )
    }

    fun cleanLine(text: String, max: Int): String =
        text.replace(Regex("[\\r\\n\\t\\u0000-\\u001f]+"), " ").replace(Regex("\\s{2,}"), " ").trim().take(max)

    fun normalizeKey(raw: String): String =
        raw.trim().lowercase().replace(Regex("[^a-z0-9_]+"), "_").trim('_').take(MAX_KEY_CHARS)

    fun normalizeText(text: String): String =
        cleanLine(text, 400).lowercase().trimEnd('.', '。', '!', '！', '?', '？', '；', ';')

    fun encode(data: MemoryData): JSONObject {
        val memories = JSONArray()
        data.memories.forEach { e ->
            memories.put(JSONObject().put("id", e.id).put("kind", e.kind).put("key", e.key)
                .put("content", e.content).put("confidence", e.confidence.toDouble()).put("source", e.source)
                .put("pinned", e.pinned).put("sensitive", e.sensitive).put("superseded_by", e.supersededBy).put("created_at", e.createdAt)
                .put("updated_at", e.updatedAt).put("last_used_at", e.lastUsedAt).put("use_count", e.useCount)
                .put("expires_at", e.expiresAt))
        }
        val episodes = JSONArray()
        data.episodes.forEach { e ->
            episodes.put(JSONObject().put("id", e.id).put("started_at", e.startedAt).put("ended_at", e.endedAt)
                .put("title", e.title).put("summary", e.summary))
        }
        val feedback = JSONArray()
        data.feedback.forEach { f ->
            feedback.put(JSONObject().put("id", f.id).put("excerpt", f.excerpt).put("rating", f.rating)
                .put("reason", f.reason).put("created_at", f.createdAt))
        }
        return JSONObject()
            .put("version", 1)
            .put("memories", memories)
            .put("episodes", episodes)
            .put("feedback", feedback)
            .put("settings", JSONObject().put("enabled", data.settings.enabled).put("auto_learn", data.settings.autoLearn))
            .put("quota_day", data.quotaDay)
            .put("quota_used", data.quotaUsed)
    }

    fun decode(root: JSONObject): MemoryData {
        val memories = ArrayList<MemoryEntry>()
        root.optJSONArray("memories")?.let { array ->
            for (i in 0 until array.length()) {
                val o = array.optJSONObject(i) ?: continue
                memories += MemoryEntry(
                    id = o.optString("id"), kind = o.optString("kind"), key = o.optString("key"),
                    content = o.optString("content"), confidence = o.optDouble("confidence", 1.0).toFloat(),
                    source = o.optString("source", MemoryKinds.INFERRED), pinned = o.optBoolean("pinned", false),
                    sensitive = o.optBoolean("sensitive", false),
                    supersededBy = o.optString("superseded_by"), createdAt = o.optLong("created_at"),
                    updatedAt = o.optLong("updated_at"), lastUsedAt = o.optLong("last_used_at"),
                    useCount = o.optInt("use_count"), expiresAt = o.optLong("expires_at"),
                )
            }
        }
        val episodes = ArrayList<MemoryEpisode>()
        root.optJSONArray("episodes")?.let { array ->
            for (i in 0 until array.length()) {
                val o = array.optJSONObject(i) ?: continue
                episodes += MemoryEpisode(o.optString("id"), o.optLong("started_at"), o.optLong("ended_at"),
                    o.optString("title"), o.optString("summary"))
            }
        }
        val feedback = ArrayList<MemoryFeedback>()
        root.optJSONArray("feedback")?.let { array ->
            for (i in 0 until array.length()) {
                val o = array.optJSONObject(i) ?: continue
                feedback += MemoryFeedback(o.optString("id"), o.optString("excerpt"), o.optInt("rating"),
                    o.optString("reason"), o.optLong("created_at"))
            }
        }
        val settings = root.optJSONObject("settings")
        return MemoryData(
            memories = memories, episodes = episodes, feedback = feedback,
            settings = MemorySettings(
                enabled = settings?.optBoolean("enabled", true) ?: true,
                autoLearn = settings?.optBoolean("auto_learn", true) ?: true,
            ),
            quotaDay = root.optString("quota_day"),
            quotaUsed = root.optInt("quota_used"),
        )
    }

    const val MAX_STORED_ENTRIES = 420
    const val MAX_STORED_EPISODES = 60
    const val MAX_STORED_FEEDBACK = 100
}
