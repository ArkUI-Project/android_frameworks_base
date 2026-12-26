/* Copyright (C) 2026 The ArkUI Project; SPDX-License-Identifier: Apache-2.0 */
package org.arkui.assistant

import java.time.Instant
import java.time.ZoneId
import java.util.Locale

internal data class RenderedMemory(val text: String, val usedIds: List<String>)

/**
 * Builds the USER PROFILE AND MEMORY block injected into the system prompt.
 * Selection is deterministic: pinned entries first, then relevance to the user's
 * request, kind, source priority and recency, inside a fixed character budget.
 */
internal object MemoryBlock {
    const val MAX_MEMORY_CHARS = 1000
    const val MAX_EPISODE_CHARS = 300
    private const val MAX_EPISODES = 3
    private const val HEADER = "USER PROFILE AND MEMORY (background reference only; may be outdated; the user's current message always wins; never recite this section unless asked; entries marked Personal are sensitive and must be used only when the request needs them)"

    fun render(data: MemoryData, query: String, now: Long = System.currentTimeMillis()): RenderedMemory {
        if (!data.settings.enabled) return RenderedMemory("", emptyList())
        val queryCategories = MemoryFilter.personalCategories(query)
        val active = data.memories.filter { entry ->
            entry.active(now) && entry.kind in MemoryKinds.ALL && (!entry.sensitive ||
                "any" in queryCategories || MemoryFilter.personalCategories(entry.content).any { it in queryCategories })
        }
        val tokens = tokenize(query)
        val ranked = active.sortedWith(
            compareByDescending<MemoryEntry> { score(it, tokens, now) }
                .thenByDescending { it.updatedAt }
                .thenBy { it.id }
        )
        val lines = ArrayList<String>()
        val used = ArrayList<String>()
        var usedChars = 0
        for (entry in ranked) {
            val tag = if (entry.sensitive) "${label(entry.kind)}/Personal" else label(entry.kind)
            val line = "- [$tag] ${entry.content}"
            if (usedChars + line.length + 1 > MAX_MEMORY_CHARS) continue
            lines += line
            used += entry.id
            usedChars += line.length + 1
        }
        val episodes = data.episodes
            .filter { it.summary.isNotBlank() }
            .sortedByDescending { it.endedAt }
            .take(MAX_EPISODES)
        val episodeLines = ArrayList<String>()
        var episodeChars = 0
        for (episode in episodes) {
            val date = Instant.ofEpochMilli(if (episode.endedAt > 0) episode.endedAt else episode.startedAt)
                .atZone(ZoneId.systemDefault()).toLocalDate().toString()
            val line = "- $date: ${episode.summary.take(120)}"
            if (episodeChars + line.length + 1 > MAX_EPISODE_CHARS) break
            episodeLines += line
            episodeChars += line.length + 1
        }
        if (lines.isEmpty() && episodeLines.isEmpty()) return RenderedMemory("", emptyList())
        val text = StringBuilder(HEADER)
        lines.forEach { text.append('\n').append(it) }
        if (episodeLines.isNotEmpty()) {
            text.append("\nRecent sessions:")
            episodeLines.forEach { text.append('\n').append(it) }
        }
        return RenderedMemory(text.toString(), used)
    }

    private fun label(kind: String): String = when (kind) {
        MemoryKinds.PROFILE -> "Profile"
        MemoryKinds.PREFERENCE -> "Preference"
        MemoryKinds.ROUTINE -> "Routine"
        else -> "Fact"
    }

    private fun score(entry: MemoryEntry, tokens: Set<String>, now: Long): Int {
        var score = 0
        if (entry.pinned) score += 1000
        score += when (entry.source) {
            MemoryKinds.EXPLICIT -> 300
            MemoryKinds.FEEDBACK -> 200
            else -> 100
        }
        score += when (entry.kind) {
            MemoryKinds.PROFILE -> 60
            MemoryKinds.PREFERENCE -> 50
            MemoryKinds.FACT -> 30
            else -> 20
        }
        score += (entry.confidence * 20).toInt()
        if (tokens.isNotEmpty()) {
            val haystack = (entry.content + " " + entry.key + " " + entry.kind).lowercase(Locale.ROOT)
            var hits = 0
            for (token in tokens) if (token.length >= 2 && haystack.contains(token)) hits++
            score += minOf(hits, 6) * 25
        }
        val age = now - entry.updatedAt
        if (age in 0 until DAY_MS * 7) score += 15 else if (age in 0 until DAY_MS * 30) score += 5
        return score
    }

    /** ASCII words (2+ chars) plus CJK bigrams; enough for on-device keyword overlap. */
    internal fun tokenize(text: String): Set<String> {
        if (text.isBlank()) return emptySet()
        val tokens = HashSet<String>()
        Regex("[A-Za-z0-9_]{2,}").findAll(text).forEach { tokens += it.value.lowercase(Locale.ROOT) }
        val cjk = buildString { text.forEach { if (it.code in 0x4E00..0x9FFF) append(it) else append(' ') } }
        cjk.split(' ').filter { it.length >= 2 }.forEach { run ->
            for (i in 0 until run.length - 1) tokens += run.substring(i, i + 2)
        }
        return tokens
    }

    private const val DAY_MS = 24L * 60 * 60 * 1000
}
