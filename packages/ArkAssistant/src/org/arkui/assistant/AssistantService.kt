/* Copyright (C) 2026 The ArkUI Project; SPDX-License-Identifier: Apache-2.0 */
package org.arkui.assistant

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ResultReceiver
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import android.view.ScreenContent
import org.arkui.assistant.protocol.AssistantInvocation
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject
import org.arkui.assistant.protocol.AssistantProtocol.*

internal data class TaskSnapshot(
    val prompt: String = "",
    val status: Int = R.string.ready,
    val detail: String = "",
    val result: String = "",
    val step: Int = 0,
    val limit: Int = 0,
    val running: Boolean = false,
    val paused: Boolean = false,
    val userInControl: Boolean = false,
    val confirmation: String? = null,
    val events: List<TaskEvent> = emptyList(),
    val background: Boolean = false,
    val operating: Boolean = false,
    val appPackage: String = "",
    val appLabel: String = "",
    val appLaunched: Boolean = false,
    val startedAt: Long = 0,
    val finishedAt: Long = 0,
)

internal data class TaskEvent(val title: String, val time: Long, val step: Int)
internal data class PreviewFrame(val bitmap: Bitmap? = null, val packageName: String = "",
    val takenAt: Long = 0, val error: String = "")
internal data class ChatMessage(val text: String, val user: Boolean)

internal object TaskState {
    var current by mutableStateOf(TaskSnapshot())
        private set
    var messages by mutableStateOf<List<ChatMessage>>(emptyList())
        private set
    fun update(snapshot: TaskSnapshot) { current = snapshot }
    fun append(text: String, user: Boolean) { messages = (messages + ChatMessage(text, user)).takeLast(40) }
    fun clear() { if (!current.running) { current = TaskSnapshot(); messages = emptyList() } }
}

class AssistantService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val executor: ExecutorService = Executors.newSingleThreadExecutor()
    private val controls: ExecutorService = Executors.newSingleThreadExecutor()
    private var job: Future<*>? = null
    @Volatile private var bridge: SystemBridge? = null
    @Volatile private var client: AiClient? = null
    @Volatile private var cancelled = false
    @Volatile private var paused = false
    @Volatile private var changingDisplay = false
    @Volatile private var operating = false
    @Volatile private var observationVersion = 0
    @Volatile private var resumeAfter = 0L
    @Volatile private var confirmation: CompletableFuture<Boolean>? = null
    private var generation = 0
    private var snapshot = TaskSnapshot()
    private lateinit var overlay: AssistantOverlay
    internal lateinit var sound: AssistantSound
        private set
    /** Bound per task on first notes tool call; closed in runTask's finally. */
    @Volatile private var notesClient: CapabilityClient? = null
    /** Bound per task on first clock tool call; closed in runTask's finally. */
    @Volatile private var clockClient: CapabilityClient? = null
    /** True after request_confirmation was approved; consumed by the next note write. */
    @Volatile private var notesWriteApproved = false
    /** True after request_confirmation was approved; consumed by the next alarm deletion. */
    @Volatile private var alarmDeleteApproved = false
    private var voicePermissionRequest: String? = null
    private val cancelVoiceOnScreenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            cancelVoicePermission()
            overlay.stopInvocationGlow()
        }
    }
    private val supplements = ConcurrentLinkedQueue<String>()
    private var voiceForeground = false
    private var destroyed = false
    private var powerKeySession: ResultReceiver? = null

    override fun onBind(intent: Intent): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        snapshot = TaskState.current.copy(running = false, paused = false, confirmation = null)
        sound = AssistantSound(this)
        overlay = AssistantOverlay(this)
        registerReceiver(cancelVoiceOnScreenOff, IntentFilter(Intent.ACTION_SCREEN_OFF), RECEIVER_NOT_EXPORTED)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.task_channel), NotificationManager.IMPORTANCE_LOW)
                .apply { setShowBadge(false) })
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            INVOKE -> {
                val powerSession = intent.getParcelableExtra(
                    AssistantInvocation.EXTRA_POWER_KEY_SESSION, ResultReceiver::class.java)
                if (!ConfigStore(this).enabled) {
                    powerSession?.send(AssistantInvocation.POWER_KEY_CANCEL, null)
                    return START_NOT_STICKY
                }
                cancelPowerKeyHold()
                val action = intent.getIntExtra(AssistantInvocation.EXTRA_ACTION, 0)
                val entry = intent.getStringExtra(AssistantInvocation.EXTRA_ENTRY)
                val effect = when {
                    entry == AssistantInvocation.POWER || entry == AssistantInvocation.POWER_DOUBLE_TAP ->
                        AssistantInvocationEffect.POWER
                    action == AssistantInvocation.SCREEN -> AssistantInvocationEffect.SCREEN
                    else -> AssistantInvocationEffect.EDGE
                }
                overlay.show(effect)
                if (action != AssistantInvocation.TEXT) sound.play(AssistantSound.Cue.LISTEN)
                overlay.voice.cancel(); overlay.closeProgress()
                when (action) {
                    AssistantInvocation.VOICE -> { overlay.textInput = false; overlay.startVoice() }
                    AssistantInvocation.TEXT -> if (snapshot.running) overlay.edit() else overlay.openKeyboard()
                    AssistantInvocation.SCREEN -> overlay.submit(getString(R.string.summarize_prompt))
                }
                if (entry == AssistantInvocation.POWER) attachPowerKeySession(powerSession)
            }
            SHOW -> overlay.show(AssistantInvocationEffect.EDGE)
            PROGRESS -> { overlay.show(); overlay.openProgress() }
            HIDE -> overlay.hide()
            STOP -> stopTask()
            TAKEOVER -> takeOver()
            REPLY -> {
                val text = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(REPLY_TEXT)?.toString().orEmpty()
                if (text.isNotBlank()) command(START, text, snapshot.running && snapshot.background)
            }
            NEW -> {
                stopTask(); TaskState.clear(); snapshot = TaskSnapshot(); overlay.draft = ""
                overlay.closeProgress(); overlay.expanded = false
            }
            PAUSE -> if (snapshot.running && confirmation == null) {
                paused = !paused
                bridge?.setExecutionActive(operating && !paused)
                ++observationVersion
                if (!paused) resumeAfter = SystemClock.uptimeMillis() + 650
                publish(snapshot.copy(paused = paused, userInControl = paused && snapshot.userInControl,
                    status = if (paused) R.string.paused else R.string.thinking))
            }
            APPROVE -> confirmation?.complete(true)
            START -> {
                // 16000 so a whole note plus its instruction fits (trusted-app send entry).
                val prompt = intent.getStringExtra("prompt")?.trim().orEmpty().take(MAX_PROMPT_CHARS)
                val store = ConfigStore(this)
                val selected = store.read()
                val noteProvider = intent.getStringExtra(AssistantSendActivity.EXTRA_NOTE_PROVIDER_ID)
                val noteSummary = noteProvider != null
                if (noteSummary && (snapshot.running || !store.privacyAcknowledged() ||
                    noteProvider != selected.provider.id || intent.getStringExtra(
                        AssistantSendActivity.EXTRA_NOTE_PROVIDER_ENDPOINT) != selected.provider.endpoint)
                ) {
                    android.widget.Toast.makeText(this, R.string.note_send_unavailable,
                        android.widget.Toast.LENGTH_SHORT).show()
                    if (!overlay.shown && !snapshot.running) stopSelf()
                    return START_NOT_STICKY
                }
                val config = if (noteSummary) selected.copy(control = false, steps = 4) else selected
                if (prompt.isEmpty() || !store.enabled || !config.valid()) {
                    if (!overlay.shown) stopSelf(); return START_NOT_STICKY
                }
                if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                    val pending = Intent(intent)
                    overlay.draft = prompt
                    AssistantPermissionActivity.result = { granted -> if (granted) onStartCommand(pending, 0, 0) }
                    overlay.show()
                    startActivity(Intent(this, AssistantPermissionActivity::class.java).putExtra("notifications", true)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    return START_NOT_STICKY
                }
                if (snapshot.running) {
                    TaskState.append(prompt, true)
                    supplements.add(prompt)
                    confirmation?.complete(false)
                    ++observationVersion
                    paused = false; resumeAfter = SystemClock.uptimeMillis() + 400
                    bridge?.setExecutionActive(operating)
                    overlay.supplement = false; overlay.setImeInputEnabled(false)
                    publish(snapshot.copy(prompt = (snapshot.prompt + "\n" + prompt).takeLast(6000),
                        paused = false, userInControl = false, status = R.string.thinking))
                    return START_NOT_STICKY
                }
                supplements.clear()
                cancelled = false; paused = false; changingDisplay = false; operating = false
                notesWriteApproved = false
                alarmDeleteApproved = false
                val token = ++generation
                val background = !noteSummary && intent.getBooleanExtra("background", false)
                overlay.background = background
                TaskState.append(prompt, true)
                val history = if (noteSummary) listOf(ChatMessage(prompt, true)) else TaskState.messages.takeLast(20)
                val persona = PersonaStore(this).read()
                snapshot = TaskSnapshot(prompt = if (noteSummary) getString(R.string.note_send_title) else prompt,
                    status = R.string.thinking,
                    limit = config.steps, running = true, background = background,
                    startedAt = SystemClock.elapsedRealtime())
                TaskState.update(snapshot)
                overlay.show()
                startForeground(NOTIFICATION, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
                job = executor.submit { runTask(config, token, background, history, persona, prompt, noteSummary) }
            }
        }
        if (!snapshot.running && !overlay.shown) stopSelf()
        return START_NOT_STICKY
    }

    private fun attachPowerKeySession(session: ResultReceiver?) {
        if (session == null) return
        powerKeySession = session
        val callback = object : ResultReceiver(main) {
            override fun onReceiveResult(resultCode: Int, resultData: Bundle?) {
                if (powerKeySession !== session) return
                when (resultCode) {
                    AssistantInvocation.POWER_KEY_HELD -> overlay.setPowerMenuHold(
                        resultData?.getLong(AssistantInvocation.EXTRA_POWER_KEY_DEADLINE) ?: 0L)
                    AssistantInvocation.POWER_KEY_RELEASED, AssistantInvocation.POWER_KEY_MENU -> {
                        powerKeySession = null
                        overlay.setPowerMenuHold(0L)
                        if (resultCode == AssistantInvocation.POWER_KEY_MENU) {
                            overlay.hide()
                        }
                    }
                }
            }
        }
        session.send(AssistantInvocation.POWER_KEY_REGISTER, Bundle().apply {
            putParcelable(AssistantInvocation.EXTRA_POWER_KEY_CALLBACK,
                AssistantInvocation.prepareReceiverForIpc(callback))
        })
    }

    internal fun cancelPowerKeyHold() {
        val session = powerKeySession
        powerKeySession = null
        overlay.setPowerMenuHold(0L)
        session?.send(AssistantInvocation.POWER_KEY_CANCEL, null)
    }

    private fun publish(value: TaskSnapshot) {
        // Taking control is scoped to this pause, not to later AI execution or another task.
        snapshot = if (value.running && paused) value.copy(status = R.string.paused, paused = true)
            else value.copy(userInControl = false)
        TaskState.update(snapshot)
        if (snapshot.running) getSystemService(NotificationManager::class.java).notify(NOTIFICATION, notification())
    }

    private fun update(token: Int, transform: (TaskSnapshot) -> TaskSnapshot) {
        main.post { if (token == generation && !cancelled) publish(transform(snapshot)) }
    }

    private fun checkActive() {
        if (cancelled || Thread.currentThread().isInterrupted) throw CancellationException()
        check(bridge?.unavailable != true) { getString(R.string.host_unavailable) }
        while (paused || changingDisplay) {
            Thread.sleep(150)
            if (cancelled || Thread.currentThread().isInterrupted) throw CancellationException()
            check(bridge?.unavailable != true) { getString(R.string.host_unavailable) }
        }
        while (SystemClock.uptimeMillis() < resumeAfter) {
            Thread.sleep(50)
            if (cancelled || Thread.currentThread().isInterrupted) throw CancellationException()
        }
        if (!ConfigStore(this).enabled) throw CancellationException()
    }

    private fun runTask(config: AssistantConfig, token: Int, background: Boolean, history: List<ChatMessage>,
        persona: Persona, prompt: String, noteSummary: Boolean) {
        val system = SystemBridge(this, overlay)
        val ai = AiClient(config)
        bridge = system; client = ai
        val memoryStore = if (noteSummary) null else MemoryStore(this)
        var memoryTouched = false
        try {
            // Allow the keyboard to leave; the overlay itself stays visible and is excluded by WM.
            Thread.sleep(400)
            checkActive()
            val localeTag = Locale.getDefault().toLanguageTag()
            val messages = JSONArray().put(JSONObject().put("role", "system").put("content",
                PromptComposer.compose(localeTag, config.control, config.steps, background, persona)))
            history.forEach { messages.put(JSONObject().put("role", if (it.user) "user" else "assistant").put("content", it.text)) }
            var observing = false
            var connected = false
            var step = 0
            while (config.steps == 0 || step < config.steps) {
                step++
                checkActive()
                while (true) {
                    val text = supplements.poll() ?: break
                    messages.put(JSONObject().put("role", "user").put("content", text))
                }
                val observed = observationVersion
                // Capture after every resume, including a pause between two model turns.
                if (observing) {
                    if (!connected) {
                        system.setExecutionActive(operating && !paused)
                        system.connect(background, true)
                        connected = true
                        Thread.sleep(if (background) 700 else 100)
                    }
                    try { addScreen(messages, system, token) }
                    catch (error: IllegalStateException) {
                        if (observed != observationVersion) continue else throw error
                    }
                }
                // Memory and capabilities can change during a task (remember/forget/notes tools), so rebuild every turn.
                val memoryData = memoryStore?.read()
                val capabilitySettings = if (noteSummary) CapabilitySettings() else CapabilityStore(this).read()
                val notesUsable = !noteSummary && CapabilityHub.notesUsable(this, capabilitySettings)
                val clockUsable = !noteSummary && CapabilityHub.clockUsable(this, capabilitySettings)
                val composed: String
                val tools: JSONArray?
                if (noteSummary || memoryData == null) {
                    composed = PromptComposer.compose(localeTag, config.control, config.steps, system.background, persona)
                    tools = null
                } else {
                    val style = PreferenceEngine.overrides(memoryData, persona)
                    val rendered = MemoryBlock.render(memoryData, prompt)
                    if (!memoryTouched && rendered.usedIds.isNotEmpty()) {
                        memoryTouched = true
                        val usedIds = rendered.usedIds
                        val appContext = applicationContext
                        MemoryWorker.submit { MemoryEngine.touchUsed(MemoryStore(appContext), usedIds) }
                    }
                    val toolsBlock = ToolRegistry.promptBlock(memoryData.settings.enabled, capabilitySettings, notesUsable, clockUsable)
                    composed = PromptComposer.compose(localeTag, config.control, config.steps, system.background, persona,
                        rendered.text, toolsBlock, style)
                    tools = ToolRegistry.tools(config.control, memoryData.settings.enabled, capabilitySettings, notesUsable, clockUsable)
                }
                if (Log.isLoggable(PROMPT_TAG, Log.DEBUG)) Log.d(PROMPT_TAG, composed)
                messages.getJSONObject(0).put("content", composed)
                update(token) { it.copy(status = R.string.thinking, step = step, detail = "") }
                val answer = ai.complete(messages, tools)
                checkActive()
                if (observed != observationVersion) {
                    continue
                }
                messages.put(answer)
                val calls = answer.optJSONArray("tool_calls")
                if (calls == null || calls.length() == 0) {
                    val result = if (answer.isNull("content")) "" else answer.getString("content").take(16000)
                    require(result.isNotBlank()) { "The AI service returned an empty answer" }
                    if (finishTask(token, R.string.complete, result)) {
                        if (!noteSummary) MemoryLearner.afterTask(applicationContext, prompt, history, result)
                        return
                    }
                    continue
                }
                require(!noteSummary) { "Device tools are unavailable to note summaries" }
                require(calls.length() <= 8) { "Too many tools in one response" }
                for (index in 0 until calls.length()) {
                    checkActive()
                    val call = calls.getJSONObject(index)
                    val function = call.getJSONObject("function")
                    val name = function.getString("name")
                    val arguments = function.optString("arguments", "{}")
                    require(arguments.length <= 12000)
                    val launching = name == "open_app" || name == "open_url"
                    if (index == 0 && launching && !connected) {
                        system.connect(background, true)
                        connected = true
                    }
                    val result = when {
                        index > 0 -> "Skipped. Call one tool at a time using a fresh screenshot."
                        !observing && !launching && name !in ToolRegistry.NO_SCREEN_TOOLS -> {
                            observing = true
                            "Read the fresh screenshot that follows before choosing a phone operation."
                        }
                        else -> {
                            if (name == "capture") observing = true
                            runTool(name, JSONObject(arguments), config, system, token, observed)
                        }
                    }
                    if (index == 0 && launching) observing = true
                    messages.put(JSONObject().put("role", "tool").put("tool_call_id", call.getString("id"))
                        .put("content", result))
                }
                checkActive()
                Thread.sleep(500)
                update(token) { it.copy(status = if (observing) R.string.capturing else R.string.thinking) }
            }
            finishTask(token, R.string.stopped, getString(R.string.limit_reached))
        } catch (e: Exception) {
            if (!cancelled && e !is CancellationException && e !is InterruptedException) {
                val detail = when {
                    e.message?.startsWith("AI service returned HTTP") == true -> e.message!!
                    e is SystemOperationException && e.code == APP_BLOCKED -> getString(R.string.blocked_screen)
                    e is SystemOperationException && e.code == POLICY_UNAVAILABLE -> getString(R.string.blocklist_unavailable)
                    e.message?.contains("Background mode unavailable") == true -> getString(R.string.background_unavailable)
                    e.message?.contains("protected") == true || e.message?.contains("capture") == true -> getString(R.string.screen_unavailable)
                    e is java.io.IOException -> getString(R.string.network_error)
                    else -> e.message?.take(240) ?: getString(R.string.task_interrupted)
                }
                finishTask(token, R.string.failed, detail)
            }
        } finally {
            notesClient?.close(); notesClient = null
            clockClient?.close(); clockClient = null
            notesWriteApproved = false; alarmDeleteApproved = false
            system.close()
            if (bridge === system) bridge = null
            if (client === ai) client = null
        }
    }

    private fun runTool(name: String, args: JSONObject, config: AssistantConfig, system: SystemBridge, token: Int, observed: Int): String {
        var title = resources.getIdentifier("tool_$name", "string", packageName)
            .takeIf { it != 0 }?.let { getString(it) } ?: "Unknown tool"
        if (name == "open_app") {
            val target = args.optString("package")
            val label = runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(target, 0)).toString() }.getOrDefault(target)
            title = getString(R.string.opening_app, label)
        }
        if (name == "remember" || name == "forget") {
            title = if (name == "remember") PersonaText.of(this, "Saving to memory", "记住信息")
            else PersonaText.of(this, "Forgetting memory", "忘记信息")
        } else {
            CapabilityText.toolTitle(this, name)?.let { title = it }
        }
        update(token) { it.copy(status = R.string.acting, detail = title,
            events = (it.events + TaskEvent(title, SystemClock.elapsedRealtime(), it.step)).takeLast(50)) }
        when (name) {
            "capture" -> return "A fresh screenshot will follow."
            "wait" -> { Thread.sleep(args.getInt("milliseconds").coerceIn(100, 3000).toLong()); return "Waited." }
            "list_apps" -> {
                val blocked = ConfigStore(this).blockedApps() + packageName
                val apps = packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                    .filter { it.activityInfo.packageName !in blocked }
                    .distinctBy { it.activityInfo.packageName }.sortedBy { it.loadLabel(packageManager).toString() }
                return JSONArray(apps.take(160).map { JSONObject().put("package", it.activityInfo.packageName)
                    .put("label", it.loadLabel(packageManager).toString()) }).toString()
            }
            "request_confirmation" -> {
                val question = args.getString("message").take(800)
                require(question.isNotBlank())
                if (!requestUserApproval(question, system, token)) {
                    denyAction(token)
                }
                notesWriteApproved = true
                alarmDeleteApproved = true
                return "The user approved the stated task. Capture the current screen before acting."
            }
            "remember" -> {
                val store = MemoryStore(this)
                if (!store.read().settings.enabled) return "Long-term memory is turned off in ArkAI settings. Nothing was saved."
                return MemoryEngine.remember(store, args.optString("content", ""), args.optString("kind", "fact"), args.optString("key", ""))
            }
            "forget" -> {
                val store = MemoryStore(this)
                if (!store.read().settings.enabled) return "Long-term memory is turned off in ArkAI settings. Nothing was forgotten."
                return MemoryEngine.forget(store, args.optString("query", ""))
            }
            "notes_search", "notes_recent", "notes_read", "notes_create", "notes_append", "notes_rename" ->
                return runNotesTool(name, args)
            "alarm_set", "alarm_list", "alarm_delete", "timer_set", "timer_list", "timer_cancel", "stopwatch" ->
                return runClockTool(name, args)
        }
        require(config.control) { "Phone operations are disabled" }
        require(name in setOf("tap", "long_press", "swipe", "type_text", "key", "open_app", "open_url")) { "Unsupported tool" }
        val data = Bundle().apply {
            putString("action", name)
            for (key in args.keys()) {
                when (val value = args.get(key)) {
                    is Int -> putInt(key, value)
                    is Long -> { require(value in Int.MIN_VALUE..Int.MAX_VALUE); putInt(key, value.toInt()) }
                    is String -> putString(key, value)
                    else -> throw IllegalArgumentException("Invalid tool argument")
                }
            }
        }
        checkActive()
        if (observed != observationVersion) return "Task was paused. Read the fresh screenshot before acting."
        // A model-provided description is not authorization to inject an input event. Ask
        // for the actual next action here, with the parameters already fixed for execution.
        val detail = when (name) {
            "tap", "long_press" -> "(${data.getInt("x")}, ${data.getInt("y")})"
            "swipe" -> "(${data.getInt("x")}, ${data.getInt("y")}) → " +
                "(${data.getInt("end_x")}, ${data.getInt("end_y")})"
            "type_text" -> data.getString("text").orEmpty()
            "key" -> data.getString("key").orEmpty()
            "open_url" -> data.getString("url").orEmpty()
            else -> null
        }
        if (detail != null) {
            if (!requestUserApproval(getString(R.string.confirm_local_action, title, detail),
                    system, token)) denyAction(token)
            if (observed != observationVersion)
                return "The screen changed. Capture it again and ask for a new approval."
        }
        if (!operating) {
            operating = true
            system.setExecutionActive(!paused)
            update(token) { overlay.collapse(); it.copy(operating = true) }
        }
        return try {
            system.request(ACTION, data)
            if (name == "open_app") {
                val target = args.getString("package")
                val label = runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(target, 0)).toString() }.getOrDefault(target)
                update(token) { it.copy(appPackage = target, appLabel = label, appLaunched = true) }
            } else if (name == "open_url") update(token) { it.copy(appLaunched = true) }
            "Operation sent. Verify the next screenshot before proceeding."
        } catch (e: IllegalStateException) {
            if (name == "open_app" || name == "open_url") throw e
            "Operation did not complete: " + (e.message ?: "system unavailable")
        }
    }

    /** Runs one Ark笔记 capability tool through the signature-protected local provider. */
    private fun runNotesTool(name: String, args: JSONObject): String {
        val settings = CapabilityStore(this).read()
        val writeTool = name in ToolRegistry.NOTES_WRITE_TOOLS
        val readTool = name in ToolRegistry.NOTES_READ_TOOLS
        if (readTool && !settings.notesRead) return "Reading notes is turned off in ArkAI settings."
        if (writeTool && !settings.notesWrite) return "Writing notes is turned off in ArkAI settings."
        if (!CapabilityHub.notesAvailable(this)) {
            return "Ark笔记 is unavailable or its installed version does not support ArkAI access."
        }
        if (writeTool && !notesWriteApproved) {
            return "Not changed: call request_confirmation with the exact note change and wait for the user's approval first."
        }
        // One approval authorises one write attempt; a retry needs a new confirmation.
        if (writeTool) notesWriteApproved = false
        val client = notesClient ?: CapabilityClient(this, CapabilityProviders.NOTES).also { notesClient = it }
        return when (val result = client.call(name, args)) {
            is CapabilityResult.Ok -> result.json
            is CapabilityResult.Error -> {
                if (result.message.contains("unavailable", ignoreCase = true)) {
                    client.close()
                    if (notesClient === client) notesClient = null
                }
                "Ark笔记 error: " + result.message
            }
        }
    }

    /** Runs one alarm/timer/stopwatch tool through the signature-protected Clock provider. */
    private fun runClockTool(name: String, args: JSONObject): String {
        val settings = CapabilityStore(this).read()
        val enabled = when {
            name in ToolRegistry.ALARM_TOOLS -> settings.clockAlarms
            name in ToolRegistry.TIMER_TOOLS -> settings.clockTimers
            name in ToolRegistry.STOPWATCH_TOOLS -> settings.clockStopwatch
            else -> false
        }
        if (!enabled) return "That Clock capability is turned off in ArkAI settings."
        if (!CapabilityHub.clockAvailable(this)) {
            return "The Clock app is unavailable or its installed version does not support ArkAI control."
        }
        if (name == "alarm_delete") {
            if (!alarmDeleteApproved) {
                return "Not deleted: call request_confirmation with the exact alarm (time and label) and wait for the user's approval first."
            }
            // One approval authorises one deletion; a retry needs a new confirmation.
            alarmDeleteApproved = false
        }
        val client = clockClient ?: CapabilityClient(this, CapabilityProviders.CLOCK).also { clockClient = it }
        return when (val result = client.call(name, args)) {
            is CapabilityResult.Ok -> result.json
            is CapabilityResult.Error -> {
                if (result.message.contains("unavailable", ignoreCase = true)) {
                    client.close()
                    if (clockClient === client) clockClient = null
                }
                "Clock error: " + result.message
            }
        }
    }

    private fun requestUserApproval(question: String, system: SystemBridge, token: Int): Boolean {
        val pending = CompletableFuture<Boolean>()
        confirmation = pending
        system.setExecutionActive(false)
        update(token) { it.copy(status = R.string.waiting, confirmation = question) }
        val approved = try {
            pending.get(2, TimeUnit.MINUTES)
        } catch (_: java.util.concurrent.TimeoutException) {
            false
        } finally {
            confirmation = null
        }
        update(token) { it.copy(status = R.string.thinking, confirmation = null) }
        if (approved) Thread.sleep(650)
        checkActive()
        if (approved) system.setExecutionActive(operating && !paused)
        return approved
    }

    private fun denyAction(token: Int): Nothing {
        finishTask(token, R.string.stopped, getString(R.string.confirmation_denied))
        throw CancellationException()
    }

    private fun addScreen(messages: JSONArray, system: SystemBridge, token: Int) {
        checkActive()
        val response = system.request(CAPTURE)
        val screen = response.getParcelable(CONTENT, ScreenContent::class.java)
            ?: throw IllegalStateException(getString(R.string.screen_unavailable))
        val target = response.getString("package").orEmpty()
        val label = runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(target, 0)).toString() }.getOrDefault(target)
        update(token) { it.copy(appPackage = target, appLabel = label) }
        try {
            val bitmap = screen.screenshot ?: throw IllegalStateException(getString(R.string.screen_unavailable))
            val scale = minOf(1f, 1280f / maxOf(bitmap.width, bitmap.height))
            val resized = if (scale < 1) Bitmap.createScaledBitmap(bitmap,
                (bitmap.width * scale).toInt(), (bitmap.height * scale).toInt(), true) else bitmap
            val imageWidth = resized.width
            val imageHeight = resized.height
            val encoded = try {
                ByteArrayOutputStream().use { out ->
                    resized.compress(Bitmap.CompressFormat.JPEG, 82, out)
                    Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                }
            } finally { if (resized !== bitmap) resized.recycle() }
            // Retain tool history and task text, but keep just the latest screenshot in memory/context.
            for (index in 0 until messages.length()) {
                val message = messages.getJSONObject(index)
                if (message.opt("content") is JSONArray) message.put("content", "Previous screen observation.")
            }
            val description = "Current screen: " + response.getString("package") +
                ". Image size ${imageWidth}x${imageHeight}. Coordinates use 0..1000 across the entire image."
            messages.put(JSONObject().put("role", "user").put("content", JSONArray()
                .put(JSONObject().put("type", "text").put("text", description))
                .put(JSONObject().put("type", "image_url").put("image_url", JSONObject()
                    .put("url", "data:image/jpeg;base64,$encoded")))))
        } finally { screen.close() }
    }

    private fun finishTask(token: Int, status: Int, result: String): Boolean {
        val finished = CompletableFuture<Boolean>()
        main.post {
            if (token != generation || cancelled) { finished.complete(true); return@post }
            if (status == R.string.complete && supplements.isNotEmpty()) { finished.complete(false); return@post }
            publish(snapshot.copy(status = status, result = result, running = false, paused = false, confirmation = null,
                finishedAt = SystemClock.elapsedRealtime()))
            TaskState.append(result, false)
            overlay.closeProgress()
            if (overlay.shown) {
                overlay.expanded = true
                if (status == R.string.complete) sound.play(AssistantSound.Cue.DONE)
            }
            if (!voiceForeground) stopForeground(STOP_FOREGROUND_REMOVE)
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION, notification())
            finished.complete(true)
            if (!overlay.shown) stopSelf()
        }
        return finished.get(3, TimeUnit.SECONDS)
    }

    private fun cancelWork() {
        cancelled = true; paused = false; changingDisplay = false; operating = false; ++generation
        confirmation?.complete(false); confirmation = null
        client?.cancel(); bridge?.close(); job?.cancel(true)
        supplements.clear()
        overlay.setPassthrough(false)
    }

    private fun stopTask() {
        cancelWork()
        overlay.voice.cancel()
        publish(snapshot.copy(status = R.string.stopped, running = false, paused = false, confirmation = null,
            finishedAt = SystemClock.elapsedRealtime()))
        stopForeground(STOP_FOREGROUND_REMOVE)
        getSystemService(NotificationManager::class.java).cancel(NOTIFICATION)
        if (!overlay.shown) stopSelf()
    }

    internal fun command(action: String, prompt: String? = null, background: Boolean = false) {
        onStartCommand(Intent(this, AssistantService::class.java).setAction(action)
            .putExtra("prompt", prompt).putExtra("background", background), 0, 0)
    }

    /** Records a thumbs up/down from the conversation overlay; negative feedback may teach a preference. */
    internal fun feedback(userMessage: String, assistantMessage: String, rating: Int, reason: String = "") {
        MemoryLearner.feedback(applicationContext, userMessage, assistantMessage, rating, reason)
    }

    internal fun overlayHidden() { if (!snapshot.running) stopSelf() }

    internal fun displayState(state: Bundle) {
        if (!snapshot.running || cancelled) return
        ++observationVersion
        changingDisplay = state.getBoolean("moving")
        val background = state.getBoolean("background")
        val failed = state.containsKey(ERROR)
        if (failed) { paused = true; bridge?.setExecutionActive(false) }
        resumeAfter = SystemClock.uptimeMillis() + 400
        publish(snapshot.copy(background = background, paused = paused,
            status = if (changingDisplay) R.string.moving_background else R.string.capturing,
            detail = if (failed) getString(R.string.background_transfer_failed) else ""))
        overlay.background = background
        if (!changingDisplay && background) overlay.minimize()
        if (failed) overlay.show()
    }

    internal fun previewFrame(): PreviewFrame {
        val system = bridge ?: return PreviewFrame()
        if (system.unavailable) return PreviewFrame(error = getString(R.string.host_unavailable))
        return try {
            val response = system.request(PREVIEW)
            val screen = response.getParcelable(CONTENT, ScreenContent::class.java)
                ?: return PreviewFrame(error = getString(R.string.screen_unavailable))
            try {
                // A private, local-only copy. Preview refreshes never enter AI history or disk.
                PreviewFrame(screen.screenshot?.copy(Bitmap.Config.ARGB_8888, false),
                    response.getString("package").orEmpty(), SystemClock.elapsedRealtime())
            } finally { screen.close() }
        } catch (e: Exception) {
            PreviewFrame(error = getString(when ((e as? SystemOperationException)?.code) {
                APP_BLOCKED -> R.string.blocked_screen
                POLICY_UNAVAILABLE -> R.string.blocklist_unavailable
                else -> R.string.preview_unavailable
            }))
        }
    }

    private fun takeOver() {
        if (!snapshot.running || !snapshot.operating || overlay.takingOver) return
        val system = bridge ?: return
        val token = generation
        paused = true; ++observationVersion
        system.setExecutionActive(false)
        overlay.takingOver = true
        publish(snapshot.copy(paused = true, userInControl = false, status = R.string.paused))
        controls.submit {
            val result = runCatching { system.takeOver() }
            main.post {
                overlay.takingOver = false
                if (token != generation || cancelled || destroyed || !snapshot.running) return@post
                if (result.isSuccess) {
                    publish(snapshot.copy(background = false, userInControl = true,
                        detail = getString(R.string.user_in_control)))
                    overlay.background = false
                    overlay.closeProgress(); overlay.expanded = false; overlay.setImeInputEnabled(false)
                } else publish(snapshot.copy(detail = getString(R.string.takeover_failed)))
            }
        }
    }

    internal fun requestVoicePermission(callback: (Boolean) -> Unit) {
        cancelVoicePermission()
        val request = java.util.UUID.randomUUID().toString()
        voicePermissionRequest = request
        // The activity supplies while-in-use eligibility for the service-owned overlay.
        AssistantPermissionActivity.voiceResult = request to reply@{ granted ->
            if (voicePermissionRequest != request || destroyed) return@reply
            voicePermissionRequest = null
            val unlocked = !getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked
            val allowed = granted && unlocked && ConfigStore(this).enabled
            if (allowed && !voiceForeground) {
                voiceForeground = true
                startForeground(NOTIFICATION, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                    or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            }
            callback(allowed)
            if (voiceForeground && !overlay.voice.state.active) voiceFinished()
        }
        startActivity(Intent(this, AssistantPermissionActivity::class.java)
            .putExtra(AssistantPermissionActivity.VOICE_REQUEST, request)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    internal fun cancelVoicePermission() {
        val request = voicePermissionRequest ?: return
        voicePermissionRequest = null
        if (AssistantPermissionActivity.voiceResult?.first == request) {
            AssistantPermissionActivity.voiceResult = null
        }
    }

    internal fun voiceFinished() {
        if (!voiceForeground || destroyed) return
        voiceForeground = false
        if (snapshot.running) startForeground(NOTIFICATION, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else stopForeground(STOP_FOREGROUND_REMOVE)
    }

    private fun action(action: String): PendingIntent = PendingIntent.getService(this, action.hashCode(),
        Intent(this, AssistantService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, AssistantActivity::class.java).putExtra("progress", true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val builder = Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_assistant)
            .setContentTitle(getString(snapshot.status)).setContentText(
                if (snapshot.confirmation != null) getString(R.string.waiting)
                else snapshot.detail.ifBlank { snapshot.prompt })
            .setContentIntent(open).setOnlyAlertOnce(true).setOngoing(snapshot.running).setAutoCancel(!snapshot.running)
            .setVisibility(Notification.VISIBILITY_PRIVATE).setCategory(Notification.CATEGORY_PROGRESS)
            .setColor(Color.rgb(33, 107, 234)).setShowWhen(false)
            .setPublicVersion(Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_assistant)
                .setContentTitle(getString(R.string.assistant_title) + " · " + getString(snapshot.status))
                .setContentText(if (snapshot.limit == 0) getString(R.string.step_count_unlimited, snapshot.step)
                    else getString(R.string.step_count, snapshot.step, snapshot.limit))
                .setContentIntent(open).setShowWhen(false).build())
        if (voiceForeground) builder.setContentTitle(getString(R.string.voice_input)).setContentText(getString(R.string.voice_listening)).setOngoing(true)
        if (snapshot.running) {
            builder.setRequestPromotedOngoing(true).setShortCriticalText(getString(R.string.notification_short, snapshot.step))
                .setStyle(Notification.ProgressStyle().setProgressIndeterminate(true))
            if (snapshot.confirmation != null) {
                builder.addAction(Notification.Action.Builder(null, getString(R.string.continue_task), action(APPROVE)).build())
            } else {
                builder.addAction(Notification.Action.Builder(null, getString(if (paused) R.string.resume else R.string.pause), action(PAUSE)).build())
            }
            builder.addAction(Notification.Action.Builder(null, getString(R.string.stop), action(STOP)).build())
        } else builder.setStyle(Notification.BigTextStyle().bigText(snapshot.result))
        val reply = PendingIntent.getService(this, REPLY.hashCode(), Intent(this, AssistantService::class.java).setAction(REPLY),
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        builder.addAction(Notification.Action.Builder(null, getString(R.string.reply), reply)
            .addRemoteInput(RemoteInput.Builder(REPLY_TEXT).setLabel(getString(R.string.supplement)).build())
            .setSemanticAction(Notification.Action.SEMANTIC_ACTION_REPLY).setAuthenticationRequired(true).build())
        return builder.build()
    }

    override fun onDestroy() {
        destroyed = true
        cancelled = true; confirmation?.complete(false); client?.cancel(); bridge?.close(); job?.cancel(true)
        executor.shutdownNow()
        controls.shutdownNow()
        cancelVoicePermission()
        unregisterReceiver(cancelVoiceOnScreenOff)
        AssistantPermissionActivity.result = null
        overlay.destroy()
        sound.release()
        if (TaskState.current.running) TaskState.update(TaskState.current.copy(status = R.string.stopped, running = false,
            paused = false, confirmation = null))
        super.onDestroy()
    }

    companion object {
        const val START = "org.arkui.assistant.START"
        private const val MAX_PROMPT_CHARS = 16000
        const val STOP = "org.arkui.assistant.STOP"
        const val PAUSE = "org.arkui.assistant.PAUSE"
        const val APPROVE = "org.arkui.assistant.APPROVE"
        const val SHOW = "org.arkui.assistant.SHOW"
        const val INVOKE = "org.arkui.assistant.INVOKE"
        const val PROGRESS = "org.arkui.assistant.PROGRESS"
        private const val REPLY = "org.arkui.assistant.REPLY"
        private const val REPLY_TEXT = "reply"
        const val HIDE = "org.arkui.assistant.HIDE"
        const val TAKEOVER = "org.arkui.assistant.TAKEOVER"
        const val NEW = "org.arkui.assistant.NEW"
        private const val CHANNEL = "assistant_tasks"
        private const val NOTIFICATION = 741
        /** Log tag for the composed system prompt; only logged when log.tag.ArkAIPrompt=DEBUG. */
        private const val PROMPT_TAG = "ArkAIPrompt"
    }
}
