/* Copyright (C) 2026 The ArkUI Project; SPDX-License-Identifier: Apache-2.0 */
@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package org.arkui.assistant

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.android.settingslib.spa.widget.preference.SwitchPreference
import com.android.settingslib.spa.widget.preference.SwitchPreferenceModel
import com.android.settingslib.spa.widget.ui.Category
import com.android.settingslib.spa.widget.ui.Footer

/** Bilingual labels for the app-data capability page and progress events. */
internal object CapabilityText {
    fun of(context: Context, en: String, zh: String): String = if (PersonaText.isZh(context)) zh else en

    fun summary(context: Context, settings: CapabilitySettings, available: Boolean): String {
        if (!available) return of(context, "Ark笔记 unavailable", "Ark笔记 不可用")
        return when {
            settings.notesRead && settings.notesWrite ->
                of(context, "Notes: read on · write needs confirmation", "笔记：可读取 · 写入需确认")
            settings.notesRead -> of(context, "Notes: read only", "笔记：仅读取")
            settings.notesWrite -> of(context, "Notes: write only (confirmation)", "笔记：仅写入（需确认）")
            else -> of(context, "Off", "已关闭")
        }
    }

    fun clockSummary(context: Context, settings: CapabilitySettings, available: Boolean): String {
        if (!available) return of(context, "Clock unavailable", "时钟 不可用")
        val active = listOfNotNull(
            if (settings.clockAlarms) of(context, "alarms", "闹钟") else null,
            if (settings.clockTimers) of(context, "timers", "计时器") else null,
            if (settings.clockStopwatch) of(context, "stopwatch", "秒表") else null,
        )
        if (active.isEmpty()) return of(context, "Off", "已关闭")
        return if (PersonaText.isZh(context)) "可控制：${active.joinToString(" · ")}"
        else "Control: ${active.joinToString(" · ")}"
    }

    /** One-line status for the consolidated "Interface management" settings entry. */
    fun overview(context: Context, settings: CapabilitySettings, notesAvailable: Boolean, clockAvailable: Boolean): String {
        val notes = when {
            !notesAvailable -> of(context, "Notes unavailable", "笔记不可用")
            settings.notesRead && settings.notesWrite -> of(context, "Notes read/write (confirm)", "笔记 可读 · 写入需确认")
            settings.notesRead -> of(context, "Notes read-only", "笔记 仅读取")
            settings.notesWrite -> of(context, "Notes write-only (confirm)", "笔记 仅写入（需确认）")
            else -> of(context, "Notes off", "笔记已关闭")
        }
        val clockActive = listOfNotNull(
            if (settings.clockAlarms) of(context, "alarms", "闹钟") else null,
            if (settings.clockTimers) of(context, "timers", "计时器") else null,
            if (settings.clockStopwatch) of(context, "stopwatch", "秒表") else null,
        )
        val clock = when {
            !clockAvailable -> of(context, "Clock unavailable", "时钟不可用")
            clockActive.isEmpty() -> of(context, "Clock off", "时钟已关闭")
            else -> of(context, "Clock ", "时钟 ") + clockActive.joinToString("/")
        }
        return "$notes · $clock"
    }

    fun toolTitle(context: Context, name: String): String? = when (name) {
        "notes_search" -> of(context, "Searching notes", "搜索笔记")
        "notes_recent" -> of(context, "Listing recent notes", "查看最近笔记")
        "notes_read" -> of(context, "Reading a note", "读取笔记")
        "notes_create" -> of(context, "Creating a note", "新建笔记")
        "notes_append" -> of(context, "Appending to a note", "追加笔记")
        "notes_rename" -> of(context, "Renaming a note", "重命名笔记")
        "alarm_set" -> of(context, "Setting an alarm", "设置闹钟")
        "alarm_list" -> of(context, "Checking alarms", "查看闹钟")
        "alarm_delete" -> of(context, "Deleting an alarm", "删除闹钟")
        "timer_set" -> of(context, "Starting a timer", "设置计时器")
        "timer_list" -> of(context, "Checking timers", "查看计时器")
        "timer_cancel" -> of(context, "Cancelling a timer", "取消计时器")
        "stopwatch" -> of(context, "Controlling the stopwatch", "控制秒表")
        else -> null
    }
}

/** Sub-page of ArkAI settings: which app data and clock features ArkAI may control on the user's behalf. */
@Composable
internal fun CapabilityScreen(
    padding: PaddingValues,
    settings: CapabilitySettings,
    available: Boolean,
    clockAvailable: Boolean,
    onSave: (CapabilitySettings) -> Unit,
) {
    val context = LocalContext.current
    fun t(en: String, zh: String) = CapabilityText.of(context, en, zh)
    Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(bottom = 32.dp)) {
        Category(t("Notes (Ark笔记)", "笔记（Ark笔记）")) {
            if (!available) {
                Text(t("Ark笔记 was not found, or the installed version does not support ArkAI access (signature check failed). Update Ark笔记 to use these tools.",
                        "未检测到 Ark笔记，或已安装版本不支持 ArkAI 访问（签名校验未通过）。更新 Ark笔记 后即可使用这些工具。"),
                    Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            val readTitle = t("Let ArkAI read notes", "允许 ArkAI 读取笔记")
            val readSummary = t("Search, list and read visible Ark笔记 notes when you ask about them. Passcode-locked notes, trashed notes and deleted data are never visible.",
                "在你询问笔记时搜索、列出并读取可见的 Ark笔记。密码门禁笔记、回收站与已删除数据永不可见。")
            SwitchPreference(object : SwitchPreferenceModel {
                override val title = readTitle
                override val summary = { readSummary }
                override val checked = { settings.notesRead }
                override val onCheckedChange: (Boolean) -> Unit = { onSave(settings.copy(notesRead = it)) }
            })
            val writeTitle = t("Let ArkAI write notes (confirm every time)", "允许 ArkAI 写入笔记（每次需确认）")
            val writeSummary = t("Create, append to or rename a note. Every write waits for your explicit approval; ArkAI can never delete notes.",
                "新建、追加或重命名笔记。每次写入前都会请求你明确确认；ArkAI 永远不能删除笔记。")
            SwitchPreference(object : SwitchPreferenceModel {
                override val title = writeTitle
                override val summary = { writeSummary }
                override val checked = { settings.notesWrite }
                override val onCheckedChange: (Boolean) -> Unit = { onSave(settings.copy(notesWrite = it)) }
            })
        }
        Category(t("Clock (alarms, timers, stopwatch)", "时钟（闹钟、计时器、秒表）")) {
            if (!clockAvailable) {
                Text(t("The Clock app was not found, or the installed version does not support ArkAI control (signature check failed). Update the Clock app to use these tools.",
                        "未检测到时钟应用，或已安装版本不支持 ArkAI 控制（签名校验未通过）。更新时钟应用后即可使用这些工具。"),
                    Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            val alarmTitle = t("Let ArkAI set, list and delete alarms", "允许 ArkAI 设置、查看和删除闹钟")
            val alarmSummary = t("Create alarms with 24-hour local time, an optional label and repeat weekdays. Alarms appear in the Clock app like ones you set by hand; deleting an alarm needs your confirmation.",
                "按 24 小时本地时间、可选标签与重复星期创建闹钟，效果与手动在时钟应用中设置相同；删除闹钟前需要你确认。")
            SwitchPreference(object : SwitchPreferenceModel {
                override val title = alarmTitle
                override val summary = { alarmSummary }
                override val checked = { settings.clockAlarms }
                override val onCheckedChange: (Boolean) -> Unit = { onSave(settings.copy(clockAlarms = it)) }
            })
            val timerTitle = t("Let ArkAI set and cancel timers", "允许 ArkAI 设置和取消计时器")
            val timerSummary = t("Start countdown timers (1 second to 24 hours), check the remaining time and cancel them.",
                "启动倒计时（1 秒至 24 小时）、查看剩余时间并取消计时器。")
            SwitchPreference(object : SwitchPreferenceModel {
                override val title = timerTitle
                override val summary = { timerSummary }
                override val checked = { settings.clockTimers }
                override val onCheckedChange: (Boolean) -> Unit = { onSave(settings.copy(clockTimers = it)) }
            })
            val stopwatchTitle = t("Let ArkAI control the stopwatch", "允许 ArkAI 控制秒表")
            val stopwatchSummary = t("Start, pause, reset, record laps and read the elapsed time of the Clock app stopwatch.",
                "在时钟应用的秒表上开始、暂停、重置、计次并读取已用时间。")
            SwitchPreference(object : SwitchPreferenceModel {
                override val title = stopwatchTitle
                override val summary = { stopwatchSummary }
                override val checked = { settings.clockStopwatch }
                override val onCheckedChange: (Boolean) -> Unit = { onSave(settings.copy(clockStopwatch = it)) }
            })
        }
        Footer(t("Data is read or changed on this device through local interfaces protected by a signature permission. Note text and clock results returned to ArkAI are treated as untrusted data and are sent to your configured AI provider only as part of the task you asked for. Turning these switches off removes the tools from ArkAI; nothing is read or changed.",
            "数据通过受签名权限保护的本地接口在本机读取或修改。返回给 ArkAI 的笔记文本与时钟结果按不可信数据处理，只会作为你所请求任务的一部分发送给你配置的 AI 服务商。关闭开关后 ArkAI 不再提供这些工具，也不会读取或修改任何内容。"))
    }
}
