/* Copyright (C) 2026 The ArkUI Project; SPDX-License-Identifier: Apache-2.0 */
@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package org.arkui.assistant

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.android.settingslib.spa.widget.preference.SwitchPreference
import com.android.settingslib.spa.widget.preference.SwitchPreferenceModel
import com.android.settingslib.spa.widget.ui.Category
import com.android.settingslib.spa.widget.ui.Footer
import java.time.Instant
import java.time.ZoneId

/** Labels for the memory settings page (bilingual in code, see PersonaText). */
internal object MemoryText {
    fun of(context: Context, en: String, zh: String): String = if (PersonaText.isZh(context)) zh else en

    fun summary(context: Context, data: MemoryData): String {
        if (!data.settings.enabled) return of(context, "Off", "已关闭")
        val count = data.memories.count { it.active() }
        val learn = if (data.settings.autoLearn) of(context, "auto-learn on", "自动学习开")
        else of(context, "auto-learn off", "自动学习关")
        return of(context, "$count saved · $learn", "已保存 $count 条 · $learn")
    }

    fun kindName(context: Context, kind: String): String = when (kind) {
        MemoryKinds.PREFERENCE -> of(context, "Preferences", "偏好")
        MemoryKinds.PROFILE -> of(context, "Profile", "个人信息")
        MemoryKinds.ROUTINE -> of(context, "Routines", "习惯")
        else -> of(context, "Facts", "事实")
    }

    fun sourceName(context: Context, source: String): String = when (source) {
        MemoryKinds.EXPLICIT -> of(context, "you told me", "你告诉我的")
        MemoryKinds.FEEDBACK -> of(context, "from feedback", "反馈学习")
        else -> of(context, "inferred", "自动推断")
    }
}

/** Sub-page of ArkAI settings: long-term memory controls and review. */
@Composable
internal fun MemoryScreen(padding: PaddingValues, memory: MemoryData, onSave: (MemoryData) -> Unit) {
    val context = LocalContext.current
    fun t(en: String, zh: String) = MemoryText.of(context, en, zh)
    var editingId by remember { mutableStateOf("") }
    var draft by remember { mutableStateOf("") }
    var editError by remember { mutableStateOf("") }
    var adding by remember { mutableStateOf(false) }
    var newKind by remember { mutableStateOf(MemoryKinds.FACT) }
    var newContent by remember { mutableStateOf("") }
    var addError by remember { mutableStateOf("") }
    var confirmClear by remember { mutableStateOf(false) }
    val active = memory.memories.filter { it.active() }
    val kinds = listOf(MemoryKinds.PREFERENCE, MemoryKinds.PROFILE, MemoryKinds.FACT, MemoryKinds.ROUTINE)

    Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).imePadding().padding(bottom = 32.dp)) {
        Category(t("Memory", "记忆")) {
            val enabledTitle = t("Let ArkAI remember information", "允许 ArkAI 记住信息")
            val enabledSummary = t("Off: nothing is injected, saved or learned. Existing memories stay on this device.",
                "关闭后不注入、不保存、不学习；已有记忆仍保存在本机。")
            SwitchPreference(object : SwitchPreferenceModel {
                override val title = enabledTitle
                override val summary = { enabledSummary }
                override val checked = { memory.settings.enabled }
                override val onCheckedChange: (Boolean) -> Unit = { onSave(memory.copy(settings = memory.settings.copy(enabled = it))) }
            })
            val learnTitle = t("Learn preferences after a conversation", "对话结束后自动学习偏好")
            val learnSummary = t("Uses your provider's Flash model with thinking off. Explicit remember requests always work while memory is on.",
                "使用所选服务商的 Flash 模型且不思考。记忆开启时「记住…」始终可用。")
            SwitchPreference(object : SwitchPreferenceModel {
                override val title = learnTitle
                override val summary = { learnSummary }
                override val checked = { memory.settings.autoLearn }
                override val onCheckedChange: (Boolean) -> Unit = {
                    onSave(memory.copy(settings = memory.settings.copy(autoLearn = it)))
                }
            })
        }
        Category(t("Manage", "管理")) {
            LabeledCell(t("Add memory", "添加记忆"),
                t("Write a fact, preference or personal detail yourself", "手动添加事实、偏好或个人资料（如证件号）")) {
                newContent = ""; newKind = MemoryKinds.FACT; addError = ""; adding = true
            }
        }
        if (active.isEmpty()) {
            Category(t("Saved memories", "已保存的记忆")) {
                Text(t("Nothing saved yet. Say “remember that …” or give a thumbs down on an answer to teach a preference.",
                    "还没有记忆。说“记住……”或对回答点踩即可教会偏好。"),
                    Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            kinds.forEach { kind ->
                val entries = active.filter { it.kind == kind }.sortedWith(
                    compareByDescending<MemoryEntry> { it.pinned }.thenByDescending { it.updatedAt })
                if (entries.isNotEmpty()) Category(MemoryText.kindName(context, kind)) {
                    entries.forEach { entry ->
                        MemoryRow(context, entry,
                            edit = { editingId = entry.id; draft = entry.content; editError = "" },
                            togglePin = {
                                onSave(memory.copy(memories = memory.memories.map {
                                    if (it.id == entry.id) it.copy(pinned = !it.pinned, updatedAt = System.currentTimeMillis()) else it
                                }))
                            },
                            remove = { onSave(memory.copy(memories = memory.memories.filterNot { it.id == entry.id })) })
                    }
                }
            }
        }
        val episodes = memory.episodes.sortedByDescending { it.endedAt }.take(5)
        Category(t("Recent sessions", "最近会话")) {
            if (episodes.isEmpty()) {
                Text(t("Session summaries appear here after conversations.", "对话结束后会在这里生成会话摘要。"),
                    Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else episodes.forEach { episode ->
                val date = Instant.ofEpochMilli(if (episode.endedAt > 0) episode.endedAt else episode.startedAt)
                    .atZone(ZoneId.systemDefault()).toLocalDate().toString()
                Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(date, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(episode.summary, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        Category(t("Storage", "存储")) {
            LabeledCell(t("Clear all memories", "清空全部记忆"),
                t("${active.size} memories · ${memory.episodes.size} session summaries · ${memory.feedback.size} feedback records",
                    "${active.size} 条记忆 · ${memory.episodes.size} 条会话摘要 · ${memory.feedback.size} 条反馈")) { confirmClear = true }
        }
        Footer(t("Memories are stored only on this device (app-private storage, not encrypted) and are never uploaded as a whole. Only the excerpts above are sent, with the prompt, to the AI service you configured. Passwords, verification codes and API keys are never saved. Personal entries such as ID or bank card numbers are masked in this list and included in a prompt only when your request refers to that kind of information. Nothing is stored when memory is off.",
            "记忆仅保存在本机应用私有存储中（未加密），不会整体上传；只有与当前请求相关的片段会随提示词发送给你配置的 AI 服务。密码、验证码、API Key 永不保存。身份证号、银行卡号等个人资料在列表中默认隐藏，且仅当请求涉及该类信息时才会注入提示词。关闭记忆后不再保存或发送。"))
    }

    if (adding) {
        AlertDialog(onDismissRequest = { adding = false },
            title = { Text(t("Add memory", "添加记忆")) }, text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    kinds.forEach { kind ->
                        Row(Modifier.fillMaxWidth().clickable { newKind = kind },
                            verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = newKind == kind, onClick = null)
                            Text(MemoryText.kindName(context, kind), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    OutlinedTextField(newContent, {
                        newContent = it.replace("\n", " ").take(MemoryCodec.MAX_CONTENT_CHARS); addError = ""
                    }, Modifier.fillMaxWidth(), singleLine = false, maxLines = 3, shape = RoundedCornerShape(16.dp),
                        placeholder = { Text(t("e.g. My ID number is …", "例如：我的身份证号是……")) })
                    if (addError.isNotBlank()) Text(addError, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error)
                }
            }, confirmButton = {
                TextButton(enabled = newContent.isNotBlank(), onClick = {
                    val cleaned = MemoryCodec.cleanLine(newContent, MemoryCodec.MAX_CONTENT_CHARS)
                    val rejected = MemoryFilter.rejection(cleaned, allowPersonal = true)
                    if (rejected == null) {
                        val now = System.currentTimeMillis()
                        val entry = MemoryEntry(kind = newKind, content = cleaned, source = MemoryKinds.EXPLICIT,
                            confidence = 1f, sensitive = MemoryFilter.isPersonal(cleaned), createdAt = now, updatedAt = now)
                        onSave(memory.copy(memories = memory.memories + entry))
                        adding = false
                    } else {
                        addError = t("Passwords, verification codes, card security codes and API keys can never be saved.",
                            "密码、验证码、卡安全码和 API Key 不能被保存。")
                    }
                }) { Text(t("Save", "保存")) }
            }, dismissButton = { TextButton(onClick = { adding = false }) { Text(t("Cancel", "取消")) } })
    }
    if (editingId.isNotEmpty()) {
        AlertDialog(onDismissRequest = { editingId = "" }, title = { Text(t("Edit memory", "编辑记忆")) }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(draft, {
                    draft = it.replace("\n", " ").take(MemoryCodec.MAX_CONTENT_CHARS); editError = ""
                }, Modifier.fillMaxWidth(), singleLine = false, maxLines = 3, shape = RoundedCornerShape(16.dp))
                if (editError.isNotBlank()) Text(editError, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error)
            }
        }, confirmButton = {
            TextButton(enabled = draft.isNotBlank(), onClick = {
                val cleaned = MemoryCodec.cleanLine(draft, MemoryCodec.MAX_CONTENT_CHARS)
                val rejected = MemoryFilter.rejection(cleaned, allowPersonal = true)
                if (rejected == null) {
                    onSave(memory.copy(memories = memory.memories.map {
                        if (it.id == editingId) it.copy(content = cleaned,
                            sensitive = it.sensitive || MemoryFilter.isPersonal(cleaned),
                            updatedAt = System.currentTimeMillis()) else it
                    }))
                    editingId = ""
                } else {
                    editError = t("Passwords, verification codes, card security codes and API keys can never be saved.",
                        "密码、验证码、卡安全码和 API Key 不能被保存。")
                }
            }) { Text(t("Save", "保存")) }
        }, dismissButton = { TextButton(onClick = { editingId = "" }) { Text(t("Cancel", "取消")) } })
    }
    if (confirmClear) {
        AlertDialog(onDismissRequest = { confirmClear = false }, title = { Text(t("Clear all memories", "清空全部记忆")) },
            text = { Text(t("Delete every saved memory, session summary and feedback record from this device? This cannot be undone.",
                "要删除本机保存的全部记忆、会话摘要和反馈记录吗？此操作无法撤销。")) },
            confirmButton = {
                TextButton(onClick = {
                    onSave(memory.copy(memories = emptyList(), episodes = emptyList(), feedback = emptyList()))
                    confirmClear = false
                }) { Text(t("Clear all", "清空")) }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text(t("Cancel", "取消")) } })
    }
}

@Composable
private fun MemoryRow(
    context: Context,
    entry: MemoryEntry,
    edit: () -> Unit,
    togglePin: () -> Unit,
    remove: () -> Unit,
) {
    val subtitle = buildString {
        append(MemoryText.sourceName(context, entry.source))
        if (entry.key.isNotBlank()) append(" · ").append(entry.key)
        if (entry.sensitive) append(" · ").append(MemoryText.of(context, "personal", "敏感"))
    }
    Row(Modifier.fillMaxWidth().clickable(onClick = edit).padding(start = 24.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(if (entry.sensitive) maskPersonal(entry.content) else entry.content,
                style = MaterialTheme.typography.bodyLarge, maxLines = 3, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        IconButton(onClick = togglePin) {
            Icon(if (entry.pinned) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                contentDescription = MemoryText.of(context, if (entry.pinned) "Unpin" else "Pin", if (entry.pinned) "取消置顶" else "置顶"),
                tint = if (entry.pinned) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        IconButton(onClick = remove) {
            Icon(Icons.Rounded.DeleteOutline, contentDescription = MemoryText.of(context, "Delete memory", "删除记忆"),
                tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Masks personal identifiers (ID / bank / phone numbers) for the memory list. */
internal fun maskPersonal(content: String, reveal: Boolean = false): String {
    if (reveal) return content
    var masked = false
    val replaced = Regex("\\d{6,}").replace(content) { match ->
        masked = true
        val value = match.value
        value.take(3) + "•".repeat(minOf(8, maxOf(3, value.length - 7))) + value.takeLast(4)
    }
    if (masked) return replaced
    return if (content.length <= 8) "••••••" else content.take(4) + "…" + content.takeLast(2)
}
