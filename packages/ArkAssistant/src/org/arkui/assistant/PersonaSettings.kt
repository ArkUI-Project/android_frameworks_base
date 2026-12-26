/* Copyright (C) 2026 The ArkUI Project; SPDX-License-Identifier: Apache-2.0 */
@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package org.arkui.assistant

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.android.settingslib.spa.widget.preference.Preference
import com.android.settingslib.spa.widget.preference.PreferenceModel
import com.android.settingslib.spa.widget.preference.SwitchPreference
import com.android.settingslib.spa.widget.preference.SwitchPreferenceModel
import com.android.settingslib.spa.widget.ui.Category
import com.android.settingslib.spa.widget.ui.Footer

/** Settings cell with a plain string title (the shared SettingsCell only takes a string resource). */
@Composable
internal fun LabeledCell(title: String, subtitle: String, enabled: Boolean = true, action: () -> Unit) {
    Preference(object : PreferenceModel {
        override val title = title
        override val summary = { subtitle }
        override val enabled = { enabled }
        override val onClick = action
    })
}

/** Sub-page of ArkAI settings: user-controlled persona and reply style. */
@Composable
internal fun PersonaScreen(
    padding: PaddingValues,
    persona: Persona,
    learned: StyleOverrides = StyleOverrides(),
    save: (Persona) -> Unit,
) {
    val context = LocalContext.current
    fun t(en: String, zh: String) = PersonaText.of(context, en, zh)
    var editing by remember { mutableStateOf("") }
    var draft by remember { mutableStateOf("") }
    var choosing by remember { mutableStateOf("") }
    val effective = PersonaPrompt.effective(persona)
    val preview = PersonaPrompt.block(persona, learned)

    Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).imePadding().padding(bottom = 32.dp)) {
        Category(t("Preset", "预设")) {
            Persona.PRESETS.forEach { preset ->
                ChoiceRow(PersonaText.presetName(context, preset), persona.preset == preset, {
                    save(Persona.sanitize(persona.copy(preset = preset, verbosity = "", tone = "", formatting = "")))
                })
            }
        }
        Category(t("Style", "风格")) {
            LabeledCell(t("Call me", "对你的称呼"), persona.addressAs.ifBlank { t("Default", "默认") }) {
                draft = persona.addressAs; editing = "address"
            }
            LabeledCell(t("Reply length", "回答篇幅"), PersonaText.verbosityName(context, effective.first)) {
                choosing = "verbosity"
            }
            LabeledCell(t("Tone", "语气"), PersonaText.toneName(context, effective.second)) {
                choosing = "tone"
            }
            LabeledCell(t("Formatting", "格式"), PersonaText.formattingName(context, effective.third)) {
                choosing = "formatting"
            }
            LabeledCell(t("Assistant name", "助手名称"), persona.assistantName.ifBlank { "ArkAI" }) {
                draft = persona.assistantName; editing = "name"
            }
            LabeledCell(t("Custom instructions", "自定义指令"),
                persona.customInstructions.ifBlank { t("Not set", "未设置") }) {
                draft = persona.customInstructions; editing = "custom"
            }
        }
        Category(t("Adaptation", "偏好适配")) {
            val title = t("Adapt style from my preferences", "按我的偏好自动微调风格")
            val summary = t("Lets learned preferences adjust the style below; explicit settings always win.",
                "允许学习到的偏好微调回答风格；上面的显式设置优先。")
            SwitchPreference(object : SwitchPreferenceModel {
                override val title = title
                override val summary = { summary }
                override val checked = { persona.autoTune }
                override val onCheckedChange: (Boolean) -> Unit = { save(Persona.sanitize(persona.copy(autoTune = it))) }
            })
        }
        Category(t("Prompt preview", "提示词预览")) {
            Text(preview.ifBlank { t("Default style: no persona section is added to the prompt.", "默认风格：提示词不附加人格段。") },
                Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp),
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Footer(t("Saved only on this device. Persona changes tone and length; it never overrides safety rules, confirmations or blocked actions.",
            "仅保存在本机。人格只影响语气与篇幅，不会覆盖安全规则、确认流程或屏蔽限制。"))
    }

    if (editing.isNotEmpty()) {
        val multiline = editing == "custom"
        val limit = if (multiline) 300 else 40
        val title = when (editing) {
            "name" -> t("Assistant name", "助手名称")
            "address" -> t("Call me", "对你的称呼")
            else -> t("Custom instructions", "自定义指令")
        }
        AlertDialog(onDismissRequest = { editing = "" }, title = { Text(title) }, text = {
            OutlinedTextField(draft, { draft = it.replace("\n", " ").take(limit) }, Modifier.fillMaxWidth(),
                singleLine = !multiline, minLines = if (multiline) 3 else 1, shape = RoundedCornerShape(16.dp))
        }, confirmButton = {
            TextButton(onClick = {
                val next = when (editing) {
                    "name" -> persona.copy(assistantName = draft.trim())
                    "address" -> persona.copy(addressAs = draft.trim())
                    else -> persona.copy(customInstructions = draft.trim())
                }
                save(Persona.sanitize(next)); editing = ""
            }) { Text(t("Save", "保存")) }
        }, dismissButton = { TextButton(onClick = { editing = "" }) { Text(t("Cancel", "取消")) } })
    }

    if (choosing.isNotEmpty()) {
        val options: List<Pair<String, String>> = when (choosing) {
            "verbosity" -> listOf("" to t("Follow preset", "跟随预设")) +
                Persona.VERBOSITIES.map { it to PersonaText.verbosityName(context, it) }
            "tone" -> listOf("" to t("Follow preset", "跟随预设")) +
                Persona.TONES.map { it to PersonaText.toneName(context, it) }
            else -> listOf("" to t("Follow preset", "跟随预设")) +
                Persona.FORMATTINGS.map { it to PersonaText.formattingName(context, it) }
        }
        val current = when (choosing) {
            "verbosity" -> persona.verbosity
            "tone" -> persona.tone
            else -> persona.formatting
        }
        val title = when (choosing) {
            "verbosity" -> t("Reply length", "回答篇幅")
            "tone" -> t("Tone", "语气")
            else -> t("Formatting", "格式")
        }
        AlertDialog(onDismissRequest = { choosing = "" }, title = { Text(title) }, text = {
            Column {
                options.forEach { (value, label) ->
                    ListItem(
                        modifier = Modifier.fillMaxWidth().selectable(selected = current == value, role = Role.RadioButton, onClick = {
                            val next = when (choosing) {
                                "verbosity" -> persona.copy(verbosity = value)
                                "tone" -> persona.copy(tone = value)
                                else -> persona.copy(formatting = value)
                            }
                            save(Persona.sanitize(next)); choosing = ""
                        }),
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                        headlineContent = { Text(label) },
                        leadingContent = { RadioButton(selected = current == value, onClick = null) })
                }
            }
        }, confirmButton = { TextButton(onClick = { choosing = "" }) { Text(t("Cancel", "取消")) } })
    }
}
