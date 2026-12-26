/* Copyright (C) 2026 The ArkUI Project; SPDX-License-Identifier: Apache-2.0 */
package org.arkui.assistant

/**
 * Turns learned memories (kind = preference) into concrete style overrides for the
 * persona block. Pure logic, no Android dependencies, so it can be tested on a JVM.
 *
 * Precedence is decided later by [PersonaPrompt]: explicit persona field > preset >
 * learned override here > baseline. Learned overrides only apply while [Persona.autoTune].
 */
internal object PreferenceEngine {
    fun overrides(data: MemoryData, persona: Persona): StyleOverrides {
        if (!persona.autoTune || !data.settings.enabled) return StyleOverrides()
        val active = data.memories.filter { it.active() && it.kind == MemoryKinds.PREFERENCE && isEffectivePreference(it) }
        if (active.isEmpty()) return StyleOverrides()

        fun pick(key: String): MemoryEntry? = active.filter { it.key == key }
            .sortedWith(compareByDescending<MemoryEntry> { it.pinned }
                .thenByDescending { MemoryKinds.sourcePriority(it.source) }
                .thenByDescending { it.confidence }
                .thenByDescending { it.updatedAt })
            .firstOrNull()

        var addressAs = ""
        var verbosity = ""
        var tone = ""
        var formatting = ""
        val notes = ArrayList<String>()

        pick("address_as")?.let { entry ->
            val value = cleanAddress(entry.content)
            if (value.isNotEmpty()) addressAs = value
            else notes += entry.content
        }
        pick("response_style")?.let { entry ->
            val value = parseVerbosity(entry.content)
            if (value != null) verbosity = value else notes += entry.content
        }
        pick("tone")?.let { entry ->
            val value = parseTone(entry.content)
            if (value != null) tone = value else notes += entry.content
        }
        pick("formatting")?.let { entry ->
            val value = parseFormatting(entry.content)
            if (value != null) formatting = value else notes += entry.content
        }
        pick("language")?.let { entry ->
            val value = entry.content.trim().take(40)
            if (value.isNotEmpty()) notes += "Language preference: reply in $value by default unless the user asks otherwise."
        }
        // Preferences without a dedicated handling above become free-form directives.
        active.filter { it.key !in STANDARD_KEYS && it.key != "tone" }
            .sortedWith(compareByDescending<MemoryEntry> { it.pinned }.thenByDescending { it.updatedAt })
            .forEach { notes += it.content }

        return StyleOverrides(
            addressAs = addressAs,
            verbosity = verbosity,
            tone = tone,
            formatting = formatting,
            notes = notes.map { it.trim().take(120) }.filter { it.isNotEmpty() }.distinct().take(5),
        )
    }

    /** Whether a preference entry is trusted enough to influence the prompt. */
    fun isEffectivePreference(entry: MemoryEntry): Boolean = when {
        !entry.active() -> false
        entry.pinned -> true
        entry.source == MemoryKinds.EXPLICIT -> true
        entry.source == MemoryKinds.FEEDBACK -> entry.confidence >= 0.6f
        else -> entry.confidence >= 0.8f || entry.useCount >= 1
    }

    private val STANDARD_KEYS = setOf("address_as", "response_style", "language", "formatting")
    private val ADDRESS_PREFIX = Regex(
        "^(称呼(我|用户)?(为|做)?|叫我(做)?|称(呼)?(我|用户)?为|address (me )?as|call me)[\\s:：]*",
        RegexOption.IGNORE_CASE,
    )

    fun parseVerbosity(raw: String): String? {
        val text = raw.trim().lowercase()
        if (text in Persona.VERBOSITIES) return text
        return when {
            Regex("concise|brief|short|简洁|简短|精简|少说|三句|不啰嗦", RegexOption.IGNORE_CASE).containsMatchIn(text) -> "concise"
            Regex("detailed|thorough|in.depth|详细|展开|完整解释|多说", RegexOption.IGNORE_CASE).containsMatchIn(text) -> "detailed"
            Regex("balanced|均衡|适中", RegexOption.IGNORE_CASE).containsMatchIn(text) -> "balanced"
            else -> null
        }
    }

    fun parseTone(raw: String): String? {
        val text = raw.trim().lowercase()
        if (text in Persona.TONES) return text
        return when {
            Regex("幽默|俏皮|轻松|活泼|playful|humor|funny", RegexOption.IGNORE_CASE).containsMatchIn(text) -> "playful"
            Regex("温和|耐心|鼓励|温暖|warm|gentle|patient|kind", RegexOption.IGNORE_CASE).containsMatchIn(text) -> "warm"
            Regex("沉稳|冷静|平静|calm|steady", RegexOption.IGNORE_CASE).containsMatchIn(text) -> "calm"
            Regex("中性|直接|neutral|direct", RegexOption.IGNORE_CASE).containsMatchIn(text) -> "neutral"
            else -> null
        }
    }

    fun parseFormatting(raw: String): String? {
        val text = raw.trim().lowercase()
        if (text in Persona.FORMATTINGS) return text
        return when {
            Regex("markdown|列表|加粗|小标题|要点|分点", RegexOption.IGNORE_CASE).containsMatchIn(text) -> "light_markdown"
            Regex("plain|纯文本|不要格式|no markdown|不用 ?markdown", RegexOption.IGNORE_CASE).containsMatchIn(text) -> "plain"
            else -> null
        }
    }

    private fun cleanAddress(raw: String): String = raw.trim()
        .replace(ADDRESS_PREFIX, "")
        .trim('。', '.', '，', ',', ' ', '"', '“', '”')
        .take(20)
        .takeIf { it.isNotEmpty() } ?: ""
}
