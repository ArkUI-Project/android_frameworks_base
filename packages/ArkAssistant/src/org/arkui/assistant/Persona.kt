/* Copyright (C) 2026 The ArkUI Project; SPDX-License-Identifier: Apache-2.0 */
package org.arkui.assistant

/**
 * User-controlled persona and reply-style settings. Pure data (no Android
 * dependencies) so [PromptComposer] can be exercised on a plain JVM.
 * Blank per-dimension fields mean "follow the preset" (see [PersonaPrompt]).
 */
data class Persona(
    val preset: String = DEFAULT,
    val assistantName: String = "",
    val addressAs: String = "",
    val verbosity: String = "",
    val tone: String = "",
    val formatting: String = "",
    val customInstructions: String = "",
    /** Lets preferences learned from feedback tune the style; explicit fields always win. */
    val autoTune: Boolean = true,
) {
    companion object {
        const val DEFAULT = "default"
        const val CONCISE = "concise"
        const val WARM = "warm"
        const val PLAYFUL = "playful"
        const val CUSTOM = "custom"
        val PRESETS = listOf(DEFAULT, CONCISE, WARM, PLAYFUL, CUSTOM)

        val VERBOSITIES = listOf("concise", "balanced", "detailed")
        val TONES = listOf("neutral", "warm", "playful", "calm")
        val FORMATTINGS = listOf("plain", "light_markdown")

        fun sanitize(value: Persona): Persona = value.copy(
            preset = value.preset.takeIf { it in PRESETS } ?: DEFAULT,
            assistantName = clean(value.assistantName, 40),
            addressAs = clean(value.addressAs, 40),
            verbosity = value.verbosity.takeIf { it in VERBOSITIES } ?: "",
            tone = value.tone.takeIf { it in TONES } ?: "",
            formatting = value.formatting.takeIf { it in FORMATTINGS } ?: "",
            customInstructions = clean(value.customInstructions, 300),
        )

        /** Collapses whitespace so a value can never inject extra prompt lines. */
        private fun clean(text: String, max: Int): String =
            text.replace(Regex("[\\r\\n\\t]+"), " ").trim().take(max)
    }
}

/**
 * Style dimensions learned from preferences (see PreferenceEngine). They only
 * apply where the user has not set the persona explicitly and [Persona.autoTune] is on.
 */
data class StyleOverrides(
    val addressAs: String = "",
    val verbosity: String = "",
    val tone: String = "",
    val formatting: String = "",
    /** Free-form directives that have no dedicated persona field (e.g. language). */
    val notes: List<String> = emptyList(),
) {
    val isEmpty: Boolean get() = addressAs.isBlank() && verbosity.isBlank() && tone.isBlank() && formatting.isBlank() && notes.isEmpty()
}
