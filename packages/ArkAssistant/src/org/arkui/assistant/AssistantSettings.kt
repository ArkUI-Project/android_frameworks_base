/* Copyright (C) 2026 The ArkUI Project; SPDX-License-Identifier: Apache-2.0 */
@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package org.arkui.assistant

import android.Manifest
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.IPackageDeleteObserver
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.speech.SpeechRecognizer
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.core.view.WindowCompat
import com.android.settingslib.spa.framework.theme.SettingsTheme
import com.android.settingslib.spa.framework.theme.SettingsSpace
import com.android.settingslib.spa.framework.theme.settingsBackground
import com.android.settingslib.spa.widget.preference.CheckboxPreference
import com.android.settingslib.spa.widget.preference.CheckboxPreferenceModel
import com.android.settingslib.spa.widget.preference.MainSwitchPreference
import com.android.settingslib.spa.widget.preference.Preference
import com.android.settingslib.spa.widget.preference.PreferenceModel
import com.android.settingslib.spa.widget.preference.SwitchPreference
import com.android.settingslib.spa.widget.preference.SwitchPreferenceModel
import com.android.settingslib.spa.widget.ui.Category
import com.android.settingslib.spa.widget.ui.Footer
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import org.json.JSONArray
import org.json.JSONObject
import org.arkui.assistant.protocol.AssistantInvocation

class VoiceInputSettingsActivity : AssistantSettingsActivity() {
    override val speechOnly = true
}

open class AssistantSettingsActivity : ComponentActivity() {
    protected open val speechOnly = false
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !resources.configuration.isNightModeActive
            isAppearanceLightNavigationBars = !resources.configuration.isNightModeActive
        }
        setContent {
            SettingsTheme {
                val type = MaterialTheme.typography
                MaterialExpressiveTheme(colorScheme = MaterialTheme.colorScheme,
                    typography = type.copy(
                        titleLarge = type.titleLarge.copy(letterSpacing = 0.sp, fontWeight = FontWeight.Medium),
                        titleMedium = type.titleMedium.copy(fontSize = 16.sp, lineHeight = 24.sp, letterSpacing = 0.sp, fontWeight = FontWeight.Medium),
                        titleSmall = type.titleSmall.copy(fontSize = 14.sp, lineHeight = 20.sp, letterSpacing = 0.sp),
                        bodyLarge = type.bodyLarge.copy(letterSpacing = 0.sp),
                        bodyMedium = type.bodyMedium.copy(letterSpacing = 0.sp),
                        bodySmall = type.bodySmall.copy(letterSpacing = 0.sp),
                        labelLarge = type.labelLarge.copy(letterSpacing = 0.sp)),
                    motionScheme = MotionScheme.expressive()) {
                    ConfigScreen(this, intent.action == "org.arkui.assistant.REMOVE", speechOnly)
                }
            }
        }
    }

    internal fun removeAssistant() {
        val store = ConfigStore(this)
        val previouslyEnabled = store.enabled
        store.setEnabled(false)
        stopService(Intent(this, AssistantService::class.java))
        val observer = object : IPackageDeleteObserver.Stub() {
            override fun packageDeleted(name: String?, code: Int) {
                if (code != PackageManager.DELETE_SUCCEEDED) runOnUiThread {
                    store.setEnabled(previouslyEnabled)
                    Toast.makeText(this@AssistantSettingsActivity, getString(R.string.remove_failed), Toast.LENGTH_LONG).show()
                }
            }
        }
        runCatching { packageManager.deletePackageAsUser(packageName, observer, PackageManager.DELETE_SYSTEM_APP, Process.myUserHandle().identifier) }
            .onFailure {
                store.setEnabled(previouslyEnabled)
                Toast.makeText(this, getString(R.string.remove_failed), Toast.LENGTH_LONG).show()
            }
    }
}

@Composable
private fun ConfigScreen(activity: AssistantSettingsActivity, requestRemove: Boolean, speechOnly: Boolean) {
    val store = remember { ConfigStore(activity) }
    var config by remember { mutableStateOf(store.read()) }
    var enabled by remember { mutableStateOf(store.enabled) }
    val rootPage = if (speechOnly) "speech" else "main"
    var page by remember { mutableStateOf(rootPage) }
    var editing by remember { mutableStateOf("") }
    var value by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var testing by remember { mutableStateOf(false) }
    var remove by remember { mutableStateOf(requestRemove) }
    var blocked by remember { mutableStateOf(store.blockedApps()) }
    var persona by remember { mutableStateOf(PersonaStore(activity).read()) }
    var memory by remember { mutableStateOf(MemoryStore(activity).read()) }
    var capabilities by remember { mutableStateOf(CapabilityStore(activity).read()) }
    val notesAvailable = remember { CapabilityHub.notesAvailable(activity) }
    val clockAvailable = remember { CapabilityHub.clockAvailable(activity) }
    var privacyDialog by remember { mutableStateOf(false) }
    var meetingConsentDialog by remember { mutableStateOf(false) }
    var speechConsentRequest by remember { mutableStateOf<AssistantConfig?>(null) }
    var speechConsentRevision by remember { mutableStateOf(0) }
    val speechCloudAllowed = remember(config, enabled, speechConsentRevision) {
        store.isSpeechCloudAllowed(config)
    }
    var meetingConsentChanged by remember { mutableStateOf(0) }
    val meetingConsent = remember(enabled, config.provider, meetingConsentChanged) {
        store.isMeetingCorrectionAllowed(config.provider)
    }
    var showLicences by remember { mutableStateOf(false) }
    val zh = activity.resources.configuration.locales[0].language == "zh"
    val privacyTexts = remember(zh) { AssistantPrivacyTexts(zh) }
    val shortcutTitles = remember { linkedMapOf(
        AssistantInvocation.POWER to R.string.invoke_power,
        AssistantInvocation.POWER_DOUBLE_TAP to R.string.invoke_power_double_tap,
        AssistantInvocation.DOUBLE_TAP to R.string.invoke_double_tap,
        AssistantInvocation.LONG_PRESS to R.string.invoke_long_press) }
    val shortcutActions = remember { linkedMapOf(
        AssistantInvocation.VOICE to R.string.invoke_voice,
        AssistantInvocation.TEXT to R.string.invoke_text,
        AssistantInvocation.SCREEN to R.string.invoke_screen,
        AssistantInvocation.NONE to R.string.invoke_disabled) }
    var shortcuts by remember { mutableStateOf(shortcutTitles.keys.associateWith {
        AssistantInvocation.action(activity, it, Process.myUserHandle().identifier) }) }
    var shortcutEditing by remember { mutableStateOf<String?>(null) }
    var lightStyle by remember { mutableStateOf(store.lightStyle) }
    var lightEditing by remember { mutableStateOf(false) }
    val executor = remember { Executors.newSingleThreadExecutor() }
    val main = remember { Handler(Looper.getMainLooper()) }
    var testClient by remember { mutableStateOf<AiClient?>(null) }
    DisposableEffect(Unit) { onDispose { testClient?.cancel(); executor.shutdownNow(); main.removeCallbacksAndMessages(null) } }
    DisposableEffect(editing) {
        if (editing == "speech_key") activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }
    BackHandler(page != rootPage) { page = rootPage }

    fun save(next: AssistantConfig) {
        runCatching {
            if (speechOnly) store.saveSpeech(next) else store.save(next, requireValid = false)
            config = next
            if (!speechOnly) {
                testClient?.cancel(); testClient = null; testing = false; message = ""
                if (!next.valid()) { store.setEnabled(false); enabled = false }
                if (TaskState.current.running) activity.stopService(Intent(activity, AssistantService::class.java))
            }
        }.onFailure {
            message = activity.getString(R.string.save_failed)
            Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
        }
    }
    fun enableAssistant() {
        enabled = true
        store.setEnabled(true)
        if (activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            activity.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
    }
    fun edit(field: String, current: String) { value = current; editing = field }
    fun test() {
        if (!config.valid()) { message = activity.getString(R.string.invalid_config); return }
        testing = true; message = activity.getString(R.string.testing)
        val client = AiClient(config); testClient = client
        executor.submit {
            val result = runCatching { testConnection(client); activity.getString(R.string.connection_ok) }
                .getOrElse { it.message?.take(120) ?: activity.getString(R.string.network_error) }
            main.post { if (testClient === client) { testing = false; message = result; testClient = null } }
        }
    }

    Scaffold(containerColor = MaterialTheme.colorScheme.settingsBackground,
        topBar = {
            Row(Modifier.fillMaxWidth().statusBarsPadding().heightIn(min = 72.dp)
                .padding(horizontal = SettingsSpace.small1), verticalAlignment = Alignment.CenterVertically) {
                FilledTonalIconButton(
                    onClick = { if (page == rootPage) activity.finish() else page = rootPage },
                    shapes = IconButtonDefaults.shapes(),
                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    ),
                ) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.close))
                }
                AnimatedContent(
                    targetState = page,
                    transitionSpec = {
                        fadeIn(AssistantMotion.defaultEffectsSpec()) togetherWith fadeOut(AssistantMotion.fastEffectsSpec())
                    },
                    modifier = Modifier.weight(1f).padding(start = SettingsSpace.small1),
                    label = "settings title",
                ) { current ->
                    Text(if (current == "persona") PersonaText.of(activity, "Personality", "人格")
                        else if (current == "memory") MemoryText.of(activity, "Memory", "记忆")
                        else if (current == "capabilities") CapabilityText.of(activity, "Interface management", "接口管理") else
                        stringResource(when (current) { "apps" -> R.string.blocked_apps; "speech" -> R.string.voice_input;
                            "providers" -> R.string.manage_providers; else -> R.string.settings }),
                        style = MaterialTheme.typography.titleLarge)
                }
            }
        }
    ) { padding ->
        AnimatedContent(
            targetState = page,
            transitionSpec = {
                // Deeper pages enter from the right; returning to the root slides back from the left.
                val forward = targetState != rootPage
                val dir = if (forward) 1 else -1
                (slideInHorizontally(AssistantMotion.defaultSpatialSpec()) { w -> dir * w / 3 } +
                    fadeIn(AssistantMotion.defaultEffectsSpec())) togetherWith
                    (slideOutHorizontally(AssistantMotion.fastSpatialSpec()) { w -> -dir * w / 6 } +
                        fadeOut(AssistantMotion.fastEffectsSpec()))
            },
            label = "settings page",
        ) { selected ->
            if (selected == "apps") BlockedAppsScreen(activity, blocked, padding) { apps ->
                blocked = apps; store.setBlockedApps(apps)
                if (TaskState.current.running) activity.stopService(Intent(activity, AssistantService::class.java))
            } else if (selected == "persona") PersonaScreen(padding, persona, PreferenceEngine.overrides(memory, persona)) { next ->
                runCatching { persona = next; PersonaStore(activity).save(next) }
                    .onFailure { Toast.makeText(activity, R.string.save_failed, Toast.LENGTH_LONG).show() }
            } else if (selected == "memory") MemoryScreen(padding, memory) { next ->
                runCatching { memory = MemoryStore(activity).write(next) }
                    .onFailure { Toast.makeText(activity, R.string.save_failed, Toast.LENGTH_LONG).show() }
            } else if (selected == "capabilities") CapabilityScreen(padding, capabilities, notesAvailable, clockAvailable) { next ->
                runCatching { capabilities = next; CapabilityStore(activity).write(next) }
                    .onFailure { Toast.makeText(activity, R.string.save_failed, Toast.LENGTH_LONG).show() }
            } else key(selected) { Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).imePadding()
                .padding(bottom = 32.dp)) {
                if (selected == "providers") ProvidersScreen(config) { save(it) }
                else if (selected == "main") {
                    MainSwitchPreference(object : SwitchPreferenceModel {
                        override val title = activity.getString(R.string.enabled)
                        override val checked = { enabled }
                        override val onCheckedChange: (Boolean) -> Unit = { checked ->
                            if (!checked) {
                                enabled = false; store.setEnabled(false)
                                activity.stopService(Intent(activity, AssistantService::class.java))
                            } else if (!config.valid()) {
                                message = activity.getString(R.string.invalid_config)
                            } else if (!store.privacyAcknowledged()) {
                                // First enable: show the data-use notice; confirm before switching on.
                                privacyDialog = true
                            } else enableAssistant()
                        }
                    })
                    Category(stringResource(R.string.provider)) {
                        SettingsCell(R.string.select_provider, config.provider.name) { editing = "provider_picker" }
                        SettingsCell(R.string.model, config.model.ifBlank { activity.getString(R.string.not_configured) }) {
                            if (config.provider.models.isEmpty()) page = "providers" else editing = "model_picker"
                        }
                        SettingsCell(R.string.manage_providers, activity.getString(R.string.provider_count, config.providers.size)) { page = "providers" }
                        SettingsCell(R.string.test_connection, message, enabled = !testing) { test() }
                    }
                    Category(stringResource(R.string.assistant_behavior)) {
                        SwitchPreference(object : SwitchPreferenceModel {
                            override val title = activity.getString(R.string.control)
                            override val summary = { activity.getString(R.string.control_summary) }
                            override val checked = { config.control }
                            override val onCheckedChange: (Boolean) -> Unit = { save(config.copy(control = it)) }
                        })
                        SettingsCell(R.string.blocked_apps, activity.getString(R.string.blocked_count, blocked.size)) { page = "apps" }
                        SettingsCell(R.string.light_style, stringResource(
                            if (lightStyle == AssistantLightStyle.ORBIT) R.string.light_style_orbit
                            else R.string.light_style_theme)) { lightEditing = true }
                    }
                    Category(PersonaText.of(activity, "Personalization", "个性化")) {
                        LabeledCell(PersonaText.of(activity, "Personality", "人格"), PersonaText.summary(activity, persona)) { page = "persona" }
                    }
                    Category(MemoryText.of(activity, "Memory", "记忆")) {
                        LabeledCell(MemoryText.of(activity, "Long-term memory", "长期记忆"), MemoryText.summary(activity, memory)) { page = "memory" }
                    }
                    Category(CapabilityText.of(activity, "Interface management", "接口管理")) {
                        LabeledCell(CapabilityText.of(activity, "Notes & Clock", "笔记与时钟"),
                            CapabilityText.overview(activity, capabilities, notesAvailable, clockAvailable)) { page = "capabilities" }
                    }
                    Category(stringResource(R.string.invoke_methods)) {
                        shortcutTitles.forEach { (entry, title) ->
                            SettingsCell(title, stringResource(shortcutActions.getValue(shortcuts.getValue(entry)))) {
                                shortcutEditing = entry
                            }
                        }
                    }
                    Category(stringResource(R.string.advanced)) {
                        SettingsCell(R.string.step_limit, if (config.steps == 0) activity.getString(R.string.unlimited_steps) else config.steps.toString()) { editing = "steps" }
                        SettingsCell(R.string.default_assistant, "") {
                            activity.startActivity(Intent(android.provider.Settings.ACTION_VOICE_INPUT_SETTINGS))
                        }
                        SettingsCell(R.string.add_tile, "") {
                            activity.getSystemService(StatusBarManager::class.java).requestAddTileService(ComponentName(activity, AssistantTileService::class.java),
                                activity.getString(R.string.app_name), android.graphics.drawable.Icon.createWithResource(activity, R.drawable.ic_assistant), activity.mainExecutor) { }
                        }
                    }
                    Category(privacyTexts.title) {
                        SwitchPreference(object : SwitchPreferenceModel {
                            override val title = activity.getString(R.string.meeting_cloud_title)
                            override val summary = { activity.getString(R.string.meeting_cloud_summary) }
                            override val checked = { meetingConsent }
                            override val onCheckedChange: (Boolean) -> Unit = { checked ->
                                if (checked) {
                                    if (enabled && config.valid()) meetingConsentDialog = true
                                    else android.widget.Toast.makeText(activity, R.string.meeting_cloud_unavailable,
                                        android.widget.Toast.LENGTH_SHORT).show()
                                } else {
                                    store.setMeetingCorrectionAllowed(false)
                                    meetingConsentChanged++
                                }
                            }
                        })
                        Column(Modifier.fillMaxWidth().padding(horizontal = SettingsSpace.small1, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            privacyTexts.notes.forEach { note ->
                                Text(note, style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    Footer(stringResource(R.string.screen_disclosure))
                    Category(privacyTexts.licencesTitle) {
                        Preference(object : PreferenceModel {
                            override val title = privacyTexts.viewLicences
                            override val summary = { privacyTexts.viewLicencesSummary }
                            override val onClick = { showLicences = true }
                        })
                    }
                } else {
                    Category(stringResource(R.string.voice_system)) {
                        SettingsCell(R.string.microphone_permission, "") {
                            activity.requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), 42)
                        }
                        SettingsCell(R.string.voice_system,
                            activity.getString(if (arkVoiceRecognizer(activity) != null ||
                                SpeechRecognizer.isOnDeviceRecognitionAvailable(activity)) R.string.available
                            else R.string.not_available)) {
                            activity.startActivity(Intent(android.provider.Settings.ACTION_VOICE_INPUT_SETTINGS))
                        }
                    }
                    Category(stringResource(R.string.voice_custom)) {
                        SettingsCell(
                            if (speechCloudAllowed) R.string.voice_cloud_revoke else R.string.voice_cloud_allow,
                            activity.getString(if (speechCloudAllowed) R.string.voice_cloud_on else R.string.voice_cloud_off),
                            enabled = speechCloudAllowed || (enabled && config.speechValid()),
                        ) {
                            if (speechCloudAllowed) {
                                store.setSpeechCloudAllowed(config, false)
                                speechConsentRevision++
                            } else {
                                speechConsentRequest = config
                            }
                        }
                        SettingsCell(R.string.speech_endpoint, config.speechEndpoint.ifBlank { activity.getString(R.string.not_configured) }) { edit("speech_endpoint", config.speechEndpoint) }
                        SettingsCell(R.string.model, config.speechModel) { edit("speech_model", config.speechModel) }
                        SettingsCell(R.string.api_key, activity.getString(if (config.speechKey.isBlank()) R.string.not_configured else R.string.key_saved)) { edit("speech_key", config.speechKey) }
                    }
                    Footer(stringResource(R.string.voice_disclosure))
                }
            } }
        }
    }
    shortcutEditing?.let { entry ->
        AlertDialog(onDismissRequest = { shortcutEditing = null },
            shape = RoundedCornerShape(28.dp),
            title = { Text(stringResource(shortcutTitles.getValue(entry))) },
            text = { Column {
                if (entry == AssistantInvocation.POWER_DOUBLE_TAP) {
                    Text(stringResource(R.string.invoke_power_double_tap_hint),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(bottom = 12.dp))
                }
                shortcutActions.forEach { (action, title) ->
                    androidx.compose.material3.ListItem(
                        modifier = Modifier.fillMaxWidth().selectable(
                            selected = shortcuts[entry] == action,
                            role = androidx.compose.ui.semantics.Role.RadioButton,
                            onClick = {
                                android.provider.Settings.Secure.putInt(activity.contentResolver, entry, action)
                                shortcuts = shortcuts + (entry to action)
                                shortcutEditing = null
                            }),
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                        headlineContent = { Text(stringResource(title)) },
                        leadingContent = { RadioButton(selected = shortcuts[entry] == action, onClick = null) })
                }
            } },
            confirmButton = { TextButton(onClick = { shortcutEditing = null }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.cancel)) } })
    }
    if (lightEditing) {
        AlertDialog(onDismissRequest = { lightEditing = false },
            shape = RoundedCornerShape(28.dp),
            title = { Text(stringResource(R.string.light_style)) },
            text = { Column {
                listOf(
                    Triple(AssistantLightStyle.THEME, R.string.light_style_theme, R.string.light_style_theme_summary),
                    Triple(AssistantLightStyle.ORBIT, R.string.light_style_orbit, R.string.light_style_orbit_summary),
                ).forEach { (style, title, summary) ->
                    androidx.compose.material3.ListItem(
                        modifier = Modifier.fillMaxWidth().selectable(
                            selected = lightStyle == style,
                            role = androidx.compose.ui.semantics.Role.RadioButton,
                            onClick = { store.lightStyle = style; lightStyle = style; lightEditing = false }),
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                        headlineContent = { Text(stringResource(title)) },
                        supportingContent = { Text(stringResource(summary)) },
                        leadingContent = { RadioButton(selected = lightStyle == style, onClick = null) })
                }
            } },
            confirmButton = { TextButton(onClick = { lightEditing = false }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.cancel)) } })
    }
    if (editing == "provider_picker") {
        ProviderPicker(config, { editing = "" }) { id -> save(config.copy(providerId = id)); editing = "" }
    } else if (editing == "model_picker") {
        ModelPicker(config.provider, { editing = "" }) { model ->
            save(config.withProvider(config.provider.copy(model = model))); editing = ""
        }
    } else if (editing == "steps") {
        var unlimited by remember { mutableStateOf(config.steps == 0) }
        var steps by remember { mutableStateOf(if (config.steps == 0) 12f else config.steps.toFloat()) }
        AlertDialog(onDismissRequest = { editing = "" }, shape = RoundedCornerShape(28.dp),
            icon = { Icon(Icons.Rounded.Route, null) }, title = { Text(stringResource(R.string.step_limit)) },
            text = { Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.unlimited_steps), Modifier.weight(1f))
                    Switch(unlimited, { unlimited = it })
                }
                if (!unlimited) {
                    Text(steps.toInt().toString(), style = MaterialTheme.typography.displaySmall, color = MaterialTheme.colorScheme.primary)
                    Slider(steps, { steps = it }, valueRange = 4f..30f, steps = 25)
                }
            } }, confirmButton = { Button(onClick = { save(config.copy(steps = if (unlimited) 0 else steps.toInt())); editing = "" }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.save)) } },
            dismissButton = { TextButton(onClick = { editing = "" }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.cancel)) } })
    } else if (editing.isNotBlank()) {
        val secret = editing == "speech_key"
        var reveal by remember(editing) { mutableStateOf(false) }
        val label = when (editing) { "speech_endpoint" -> R.string.speech_endpoint;
            "speech_model" -> R.string.model; else -> R.string.api_key }
        AlertDialog(onDismissRequest = { editing = "" }, shape = RoundedCornerShape(28.dp),
            icon = { Icon(if (secret) Icons.Rounded.Key else Icons.Rounded.Tune, null) },
            properties = DialogProperties(securePolicy = if (secret) SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit),
            title = { Text(stringResource(label)) }, text = {
                OutlinedTextField(value, { value = it.take(4096) }, Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(16.dp),
                    visualTransformation = if (secret && !reveal) PasswordVisualTransformation() else VisualTransformation.None,
                    keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else if (editing.endsWith("endpoint")) KeyboardType.Uri else KeyboardType.Text),
                    trailingIcon = { if (secret) IconButton(onClick = { reveal = !reveal }, shapes = IconButtonDefaults.shapes()) { Icon(if (reveal) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, stringResource(R.string.show_key)) } })
            }, confirmButton = { Button(onClick = {
                save(when (editing) { "speech_endpoint" -> config.copy(speechEndpoint = value.trim());
                    "speech_model" -> config.copy(speechModel = value.trim()); else -> config.copy(speechKey = value.trim()) })
                editing = ""
            }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.save)) } },
            dismissButton = { TextButton(onClick = { editing = "" }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.cancel)) } })
    }
    if (remove) AlertDialog(onDismissRequest = { remove = false }, shape = RoundedCornerShape(28.dp),
        icon = { Icon(Icons.Rounded.DeleteOutline, null) },
        title = { Text(stringResource(R.string.remove)) }, text = { Text(stringResource(R.string.remove_message)) },
        confirmButton = { Button(onClick = { activity.removeAssistant() }, shapes = ButtonDefaults.shapes(),
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError)) { Text(stringResource(R.string.remove)) } },
        dismissButton = { TextButton(onClick = { remove = false }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.cancel)) } })
    if (privacyDialog) AlertDialog(onDismissRequest = { privacyDialog = false },
        icon = { Icon(Icons.Rounded.Lock, null) }, title = { Text(privacyTexts.title) },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            privacyTexts.notes.forEach { note -> Text(note, style = MaterialTheme.typography.bodySmall) }
        } },
        confirmButton = { TextButton(onClick = {
            privacyDialog = false; store.acknowledgePrivacy(); enableAssistant()
        }) { Text(privacyTexts.agreeEnable) } },
        dismissButton = { TextButton(onClick = { privacyDialog = false }) { Text(stringResource(R.string.cancel)) } })
    speechConsentRequest?.let { request ->
        AlertDialog(
            onDismissRequest = { speechConsentRequest = null },
            title = { Text(stringResource(R.string.voice_cloud_allow)) },
            text = { Text(stringResource(R.string.voice_cloud_notice, request.speechEndpoint.trim())) },
            confirmButton = { TextButton(onClick = {
                if (!store.setSpeechCloudAllowed(request, true)) {
                    Toast.makeText(activity, R.string.save_failed, Toast.LENGTH_SHORT).show()
                }
                speechConsentRevision++
                speechConsentRequest = null
            }) { Text(stringResource(R.string.voice_cloud_allow)) } },
            dismissButton = { TextButton(onClick = { speechConsentRequest = null }) {
                Text(stringResource(R.string.cancel))
            } },
        )
    }
    if (meetingConsentDialog) AlertDialog(
        onDismissRequest = { meetingConsentDialog = false },
        title = { Text(stringResource(R.string.meeting_cloud_title)) },
        text = {
            val provider = config.provider
            val target = "${provider.name} · ${java.net.URI(provider.endpoint.trim()).host}"
            Text(stringResource(R.string.meeting_cloud_notice, target))
        },
        confirmButton = { TextButton(onClick = {
            store.setMeetingCorrectionAllowed(true)
            meetingConsentChanged++
            meetingConsentDialog = false
        }) { Text(stringResource(R.string.meeting_cloud_allow)) } },
        dismissButton = { TextButton(onClick = { meetingConsentDialog = false }) {
            Text(stringResource(R.string.cancel))
        } },
    )
    if (showLicences) AlertDialog(onDismissRequest = { showLicences = false },
        icon = { Icon(Icons.Rounded.Info, null) }, title = { Text(privacyTexts.licencesTitle) },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            privacyTexts.licences.forEach { entry -> Text(entry, style = MaterialTheme.typography.bodySmall) }
        } },
        confirmButton = { TextButton(onClick = { showLicences = false }) { Text(privacyTexts.close) } })
}

/** Data-use notice and open-source credits, kept in code so the rebuilt APK needs no new resources. */
internal class AssistantPrivacyTexts(zh: Boolean) {
    val title = if (zh) "数据与隐私" else "Data & privacy"
    val notes: List<String> = if (zh) listOf(
        "屏幕与输入：执行任务时，屏幕截图、你的输入和工具调用结果会发送给你选择的 AI 服务商。",
        "笔记与转写：开启 ArkAI 后，Ark笔记 的会议转写文本会发送到该服务商做纠错与整理；点击星标会把笔记全文发送过去生成总结。",
        "语音：转写 API 留空时使用系统语音识别；配置独立转写服务后，录音会发送给该服务。",
        "密钥与直连：API Key 用 AndroidKeyStore 加密后仅保存在本机；请求直接发往你配置的 HTTPS 服务商，不经过 ArkUI 服务器；服务商对数据的处理适用其隐私政策。",
        "应用数据：开启后，ArkAI 可按“应用数据”里的开关读取 Ark笔记 的标题、摘要和正文来回答你的问题；新建、追加或重命名笔记前会先请求你确认，且永远不能删除笔记。Ark笔记 文本会随请求发送给你配置的 AI 服务商。",
        "长期记忆：记忆保存在本机应用私有存储中；与你请求相关的片段（含你明确要求记住的身份证号等个人资料）会随提示词发送给该服务商，可在“记忆”页查看、编辑、删除或清空。密码与验证码不会被保存。",
        "我们不收集遥测或账户信息；日志只记录条数、字数和模型名，不记录正文与 Key。",
        "关闭开关会停止全部语音与在线 AI 功能；可在“移除 ArkAI”中删除配置；请勿提交无权分享的敏感内容。"
    ) else listOf(
        "Screen and input: when a task runs, screen captures, your input and tool-call results are sent to the AI provider you chose.",
        "Notes and transcripts: with ArkAI enabled, Ark笔记 meeting transcripts are sent to that provider for correction and merging; tapping the ArkAI star sends the whole note for summarising.",
        "Voice: with the transcription API empty, system speech recognition is used; with a separate transcription service configured, recordings are sent to that service.",
        "Keys and direct connection: API keys are encrypted with AndroidKeyStore and stay on this device; requests go directly to your HTTPS provider, not through an ArkUI server; the provider's own privacy policy applies to its processing.",
        "App data: with these switches on, ArkAI can read Ark笔记 titles, excerpts and bodies to answer your questions; creating, appending to or renaming a note always asks for your confirmation first, and ArkAI can never delete notes. Note text is sent to your configured AI provider with the request.",
        "Long-term memory: memories stay in app-private storage on this device; relevant excerpts (including personal details you explicitly asked ArkAI to remember, such as an ID card number) are sent with the prompt to that provider and can be viewed, edited, deleted or cleared on the Memory page. Passwords and verification codes are never saved.",
        "We collect no telemetry and no account data; logs only record counts, character counts and model names, never text or keys.",
        "Switching the main switch off stops all voice and online AI features; provider settings can be removed via Remove ArkAI; do not submit sensitive content you are not allowed to share."
    )
    val licencesTitle = if (zh) "开源许可" else "Open-source licences"
    val viewLicences = if (zh) "第三方组件与模型署名" else "Third-party components and model credits"
    val viewLicencesSummary = if (zh) "查看 ArkAI 使用的许可与署名" else "Licences and credits used by ArkAI"
    val agreeEnable = if (zh) "同意并开启" else "Agree and enable"
    val close = if (zh) "关闭" else "Close"
    val licences: List<String> = if (zh) listOf(
        "sherpa-onnx（JNI 运行时与 Kotlin 绑定）— Apache-2.0",
        "ONNX Runtime（静态链接进 sherpa-onnx）— MIT，附第三方声明",
        "eSpeak NG（静态包含于 sherpa-onnx JNI）— GPL-3.0；完整许可文本、对应源码与构建信息随 ROM 的 /product/etc/arkvoice 与系统“开源许可”页面提供",
        "Streaming Zipformer bilingual zh-en 2023-02-20 — Apache-2.0（ArkVoice STT 模型）",
        "Kokoro v1.1-zh — Apache-2.0；eSpeak NG 音素数据 — GPL-3.0（ArkVoice TTS 模型）",
        "AndroidX / Jetpack Compose / Material3 / Kotlin / kotlinx.coroutines — Apache-2.0",
        "ArkUI Project（ArkAssistant、ArkVoice 及 Ark笔记 修改部分）— Apache-2.0",
        "详细第三方许可文本与模型署名：Ark笔记 设置 → 关于 → 开源 → 第三方许可；或系统设置 → 关于手机 → 法律信息 → 开源许可。"
    ) else listOf(
        "sherpa-onnx (JNI runtime and Kotlin bindings) — Apache-2.0",
        "ONNX Runtime (statically linked into sherpa-onnx) — MIT, with third-party notices",
        "eSpeak NG (statically included in the sherpa-onnx JNI library) — GPL-3.0; full licence text, corresponding source and build information ship in /product/etc/arkvoice and the system Open-source licences page",
        "Streaming Zipformer bilingual zh-en 2023-02-20 — Apache-2.0 (ArkVoice STT model)",
        "Kokoro v1.1-zh — Apache-2.0; eSpeak NG phonemizer data — GPL-3.0 (ArkVoice TTS model)",
        "AndroidX / Jetpack Compose / Material3 / Kotlin / kotlinx.coroutines — Apache-2.0",
        "ArkUI Project (ArkAssistant, ArkVoice and the Ark笔记 modifications) — Apache-2.0",
        "Full third-party licences and model credits: Ark笔记 Settings → About → Open source → Third-party licenses, or system Settings → About phone → Legal information → Open-source licences."
    )
}

@Composable
internal fun SettingsCell(title: Int, subtitle: String, enabled: Boolean = true, action: () -> Unit) {
    val label = stringResource(title)
    Preference(object : PreferenceModel {
        override val title = label
        override val summary = { subtitle }
        override val enabled = { enabled }
        override val onClick = action
    })
}

@Composable
private fun BlockedAppsScreen(activity: AssistantSettingsActivity, blocked: Set<String>, padding: PaddingValues, change: (Set<String>) -> Unit) {
    var query by remember { mutableStateOf("") }
    val apps = remember {
        val launchable = activity.packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.activityInfo.packageName }.toSet() + blocked
        launchable.filter { it != activity.packageName }.map { name -> name to runCatching {
            activity.packageManager.getApplicationLabel(activity.packageManager.getApplicationInfo(name, 0)).toString()
        }.getOrDefault(name) }.sortedBy { it.second }
    }
    Column(Modifier.fillMaxSize().padding(padding)) {
        TextField(query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = SettingsSpace.small1, vertical = SettingsSpace.extraSmall4), placeholder = { Text(stringResource(R.string.search_apps)) },
            leadingIcon = { Icon(Icons.Rounded.Search, null) }, shape = RoundedCornerShape(28.dp), singleLine = true,
            colors = TextFieldDefaults.colors(focusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent, unfocusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent))
        Text(stringResource(R.string.blocked_summary), Modifier.padding(horizontal = SettingsSpace.small4, vertical = SettingsSpace.extraSmall4),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) { Category {
            val filtered = apps.filter { it.second.contains(query, true) || it.first.contains(query, true) }
            filtered.forEach { (name, label) ->
                CheckboxPreference(object : CheckboxPreferenceModel {
                    override val title = label
                    override val summary = { name }
                    override val icon: @Composable () -> Unit = { AppIcon(name, Modifier.size(32.dp)) }
                    override val checked = { name in blocked }
                    override val onCheckedChange: (Boolean) -> Unit = { checked -> change(if (checked) blocked + name else blocked - name) }
                })
            }
        } }
    }
}

private fun testConnection(client: AiClient) {
    val bitmap = Bitmap.createBitmap(220, 100, Bitmap.Config.ARGB_8888)
    val encoded = try {
        Canvas(bitmap).apply {
            drawColor(android.graphics.Color.WHITE)
            drawText("ARKAI", 18f, 68f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.BLACK; textSize = 52f })
        }
        ByteArrayOutputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP)
        }
    } finally { bitmap.recycle() }
    val messages = JSONArray().put(JSONObject().put("role", "user").put("content", JSONArray()
        .put(JSONObject().put("type", "text").put("text", "Read the word in the image. Call connection_check with that word as text. Do not answer with plain text."))
        .put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", "data:image/png;base64,$encoded")))))
    val tools = JSONArray().put(JSONObject().put("type", "function").put("function", JSONObject()
        .put("name", "connection_check").put("description", "Return the word read from the image")
        .put("parameters", JSONObject().put("type", "object").put("properties", JSONObject()
            .put("text", JSONObject().put("type", "string"))).put("required", JSONArray(listOf("text"))))))
    val result = client.complete(messages, tools).getJSONArray("tool_calls").getJSONObject(0).getJSONObject("function")
    check(result.getString("name") == "connection_check" && JSONObject(result.getString("arguments")).getString("text").trim().uppercase() == "ARKAI") {
        "The model did not pass the image and tool check"
    }
}
