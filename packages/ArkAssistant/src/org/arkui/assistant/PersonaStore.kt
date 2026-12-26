/* Copyright (C) 2026 The ArkUI Project; SPDX-License-Identifier: Apache-2.0 */
package org.arkui.assistant

import android.content.Context
import org.json.JSONObject

/** Persists [Persona] in its own private SharedPreferences file; no secrets are stored here. */
class PersonaStore(context: Context) {
    private val prefs = context.getSharedPreferences("arkai_persona", Context.MODE_PRIVATE)

    fun read(): Persona {
        val raw = prefs.getString(KEY, null) ?: return Persona()
        val parsed = runCatching {
            val value = JSONObject(raw)
            Persona(
                preset = value.optString("preset", Persona.DEFAULT),
                assistantName = value.optString("assistant_name", ""),
                addressAs = value.optString("address_as", ""),
                verbosity = value.optString("verbosity", ""),
                tone = value.optString("tone", ""),
                formatting = value.optString("formatting", ""),
                customInstructions = value.optString("custom_instructions", ""),
                autoTune = value.optBoolean("auto_tune", true),
            )
        }.getOrDefault(Persona())
        return Persona.sanitize(parsed)
    }

    fun save(value: Persona) {
        val persona = Persona.sanitize(value)
        val json = JSONObject()
            .put("preset", persona.preset)
            .put("assistant_name", persona.assistantName)
            .put("address_as", persona.addressAs)
            .put("verbosity", persona.verbosity)
            .put("tone", persona.tone)
            .put("formatting", persona.formatting)
            .put("custom_instructions", persona.customInstructions)
            .put("auto_tune", persona.autoTune)
        check(prefs.edit().putString(KEY, json.toString()).commit())
    }

    companion object {
        private const val KEY = "persona"
    }
}

/**
 * Labels for the persona settings page. Kept in code (not R.string) so the
 * local single-APK build can ship new pages without rebuilding resources.arsc;
 * English and Simplified Chinese follow the device locale like values-zh-rCN.
 */
internal object PersonaText {
    fun isZh(context: Context): Boolean =
        context.resources.configuration.locales[0].language.startsWith("zh")

    fun of(context: Context, en: String, zh: String): String = if (isZh(context)) zh else en

    fun presetName(context: Context, preset: String): String = when (preset) {
        Persona.CONCISE -> of(context, "Concise", "简洁高效")
        Persona.WARM -> of(context, "Warm and patient", "温和耐心")
        Persona.PLAYFUL -> of(context, "Lighthearted", "轻松幽默")
        Persona.CUSTOM -> of(context, "Custom", "自定义")
        else -> of(context, "Default", "默认")
    }

    fun verbosityName(context: Context, value: String): String = when (value) {
        "concise" -> of(context, "Concise", "简洁")
        "detailed" -> of(context, "Detailed", "详细")
        else -> of(context, "Balanced", "均衡")
    }

    fun toneName(context: Context, value: String): String = when (value) {
        "warm" -> of(context, "Warm", "温和")
        "playful" -> of(context, "Playful", "活泼")
        "calm" -> of(context, "Calm", "沉稳")
        else -> of(context, "Neutral", "中性")
    }

    fun formattingName(context: Context, value: String): String = when (value) {
        "light_markdown" -> of(context, "Light Markdown", "轻量 Markdown")
        else -> of(context, "Plain text", "纯文本")
    }

    fun summary(context: Context, persona: Persona): String {
        val base = presetName(context, persona.preset)
        val tuned = of(context, "auto-tune on", "自动微调开")
        return if (persona.autoTune) "$base · $tuned" else base
    }
}
