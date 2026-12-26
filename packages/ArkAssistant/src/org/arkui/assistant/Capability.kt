/* Copyright (C) 2026 The ArkUI Project; SPDX-License-Identifier: Apache-2.0 */
package org.arkui.assistant

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.util.Log
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.arkui.assistant.protocol.AppCapabilityProtocol
import org.json.JSONObject

/** User-controlled app-data and clock permissions (ArkAI settings -> App data). */
internal data class CapabilitySettings(
    val notesRead: Boolean = true,
    val notesWrite: Boolean = true,
    val clockAlarms: Boolean = true,
    val clockTimers: Boolean = true,
    val clockStopwatch: Boolean = true,
) {
    val notesEnabled: Boolean get() = notesRead || notesWrite
    val clockEnabled: Boolean get() = clockAlarms || clockTimers || clockStopwatch
}

internal class CapabilityStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("arkai_capabilities", Context.MODE_PRIVATE)

    fun read(): CapabilitySettings = CapabilitySettings(
        notesRead = prefs.getBoolean("notes_read", true),
        notesWrite = prefs.getBoolean("notes_write", true),
        clockAlarms = prefs.getBoolean("clock_alarms", true),
        clockTimers = prefs.getBoolean("clock_timers", true),
        clockStopwatch = prefs.getBoolean("clock_stopwatch", true),
    )

    fun write(settings: CapabilitySettings) {
        prefs.edit().putBoolean("notes_read", settings.notesRead)
            .putBoolean("notes_write", settings.notesWrite)
            .putBoolean("clock_alarms", settings.clockAlarms)
            .putBoolean("clock_timers", settings.clockTimers)
            .putBoolean("clock_stopwatch", settings.clockStopwatch).apply()
    }
}

/** One signature-protected local provider (app package + bound service). */
internal data class CapabilityProvider(
    val capability: String,
    val packageName: String,
    val serviceClass: String,
    val action: String,
    val labelEn: String,
    val labelZh: String,
    /** False only for built-in apps signed with the build test key (the Clock app). */
    val requireSameSigner: Boolean = true,
)

internal object CapabilityProviders {
    val NOTES = CapabilityProvider(
        AppCapabilityProtocol.CAPABILITY_NOTES, AppCapabilityProtocol.NOTES_PACKAGE,
        AppCapabilityProtocol.NOTES_SERVICE, AppCapabilityProtocol.NOTES_ACTION, "Ark笔记", "Ark笔记",
    )
    val CLOCK = CapabilityProvider(
        AppCapabilityProtocol.CAPABILITY_CLOCK, AppCapabilityProtocol.CLOCK_PACKAGE,
        AppCapabilityProtocol.CLOCK_SERVICE, AppCapabilityProtocol.CLOCK_ACTION, "Clock", "时钟",
        requireSameSigner = false,
    )
}

internal sealed class CapabilityResult {
    data class Ok(val json: String) : CapabilityResult()
    data class Error(val message: String) : CapabilityResult()
}

/**
 * Client side of the signature-protected capability bus. A provider is accepted
 * only when its signing certificate matches this platform app; calls are bounded
 * in size and time and return raw JSON strings that are treated as untrusted
 * data by the model.
 */
internal object CapabilityHub {
    private const val TAG = "ArkAICapability"

    fun available(context: Context, provider: CapabilityProvider): Boolean = runCatching {
        val pm = context.packageManager
        val intent = Intent(provider.action).setComponent(ComponentName(provider.packageName, provider.serviceClass))
        val resolved = pm.resolveService(intent, 0)
        if (resolved == null) {
            Log.w(TAG, "provider ${provider.capability}: service not resolved")
            return@runCatching false
        }
        val info = resolved.serviceInfo
        if (info == null) {
            Log.w(TAG, "provider ${provider.capability}: serviceInfo is null")
            return@runCatching false
        }
        // The provider must be the expected package and must itself demand our signature permission.
        if (!info.exported || info.packageName != provider.packageName) {
            Log.w(TAG, "provider ${provider.capability}: exported=${info.exported} pkg=${info.packageName}")
            return@runCatching false
        }
        if (info.permission != AppCapabilityProtocol.PERMISSION) {
            Log.w(TAG, "provider ${provider.capability}: permission=${info.permission}")
            return@runCatching false
        }
        if (!provider.requireSameSigner) return@runCatching true
        val providerUid = pm.getPackageUid(provider.packageName, 0)
        val match = pm.checkSignatures(Process.myUid(), providerUid) == PackageManager.SIGNATURE_MATCH
        if (!match) Log.w(TAG, "provider ${provider.capability}: signature mismatch")
        match
    }.onFailure { Log.w(TAG, "provider ${provider.capability}: check failed: ${it.message?.take(120)}") }.getOrDefault(false)

    fun notesAvailable(context: Context): Boolean = available(context, CapabilityProviders.NOTES)

    fun clockAvailable(context: Context): Boolean = available(context, CapabilityProviders.CLOCK)

    fun notesUsable(context: Context, settings: CapabilitySettings): Boolean =
        settings.notesEnabled && notesAvailable(context)

    fun clockUsable(context: Context, settings: CapabilitySettings): Boolean =
        settings.clockEnabled && clockAvailable(context)
}

/** One bound connection to a provider service; reuse it for a whole task and [close] in `finally`. */
internal class CapabilityClient(private val context: Context, private val provider: CapabilityProvider) {
    private val appContext = context.applicationContext
    private val replyThread = HandlerThread("arkai-capability-reply").apply { start() }
    private val pending = ConcurrentHashMap<String, Await>()

    private class Await {
        val latch = CountDownLatch(1)
        @Volatile var result: String? = null
        @Volatile var error: String? = null
    }

    private val replyMessenger = Messenger(Handler(replyThread.looper) { message ->
        onReply(message)
        true
    })

    @Volatile private var messenger: Messenger? = null
    @Volatile private var bound = false
    private var bindLatch: CountDownLatch? = null

    private fun label(): String = CapabilityText.of(appContext, provider.labelEn, provider.labelZh)

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            messenger = service?.let { Messenger(it) }
            bindLatch?.countDown()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            messenger = null
        }

        override fun onBindingDied(name: ComponentName?) {
            messenger = null
        }

        override fun onNullBinding(name: ComponentName?) {
            messenger = null
            bindLatch?.countDown()
        }
    }

    private fun ensureBound(): Boolean {
        messenger?.let { return true }
        if (!CapabilityHub.available(appContext, provider)) return false
        if (!bound) {
            val intent = Intent(provider.action).setComponent(ComponentName(provider.packageName, provider.serviceClass))
            val latch = CountDownLatch(1)
            bindLatch = latch
            val accepted = runCatching {
                appContext.bindService(intent, connection, Context.BIND_AUTO_CREATE)
            }.getOrDefault(false)
            if (!accepted) {
                bindLatch = null
                Log.w(TAG, "bindService was not accepted for ${provider.capability}")
                return false
            }
            bound = true
        }
        val latch = bindLatch
        if (messenger == null && latch != null) {
            val signaled = runCatching { latch.await(BIND_TIMEOUT_MS, TimeUnit.MILLISECONDS) }.getOrDefault(false)
            bindLatch = null
            if (!signaled) {
                Log.w(TAG, "provider bind timed out for ${provider.capability}")
                return false
            }
        }
        return messenger != null
    }

    fun call(method: String, args: JSONObject): CapabilityResult {
        val argsText = args.toString()
        if (argsText.length > AppCapabilityProtocol.MAX_ARGS_CHARS) {
            return CapabilityResult.Error("Request is too large")
        }
        if (!ensureBound()) {
            return CapabilityResult.Error("${label()} is unavailable or does not allow ArkAI access")
        }
        val target = messenger ?: return CapabilityResult.Error("${label()} is unavailable")
        val id = UUID.randomUUID().toString()
        val await = Await()
        pending[id] = await
        try {
            val data = Bundle().apply {
                putString(AppCapabilityProtocol.KEY_ID, id)
                putString(AppCapabilityProtocol.KEY_CAPABILITY, provider.capability)
                putString(AppCapabilityProtocol.KEY_METHOD, method)
                putString(AppCapabilityProtocol.KEY_ARGS, argsText)
            }
            target.send(Message.obtain(null, AppCapabilityProtocol.MSG_CALL).apply {
                this.data = data
                replyTo = replyMessenger
            })
            val done = runCatching {
                await.latch.await(AppCapabilityProtocol.CALL_TIMEOUT_MS.toLong() + 500L, TimeUnit.MILLISECONDS)
            }.getOrDefault(false)
            if (!done) {
                Log.w(TAG, "provider call timed out: ${provider.capability}/$method")
                return CapabilityResult.Error("${label()} did not respond in time")
            }
            await.error?.let { return CapabilityResult.Error(it) }
            val result = await.result ?: return CapabilityResult.Error("${label()} returned an empty response")
            if (result.length > AppCapabilityProtocol.MAX_RESULT_CHARS) {
                return CapabilityResult.Error("${label()} returned too much data")
            }
            return CapabilityResult.Ok(result)
        } catch (t: Throwable) {
            Log.w(TAG, "provider send failed: ${t.message?.take(120)}")
            return CapabilityResult.Error(t.message ?: "Provider request failed")
        } finally {
            pending.remove(id)
        }
    }

    private fun onReply(message: Message) {
        val data = message.data ?: return
        val id = runCatching { data.getString(AppCapabilityProtocol.KEY_ID) }.getOrNull() ?: return
        val await = pending[id] ?: return
        when (message.what) {
            AppCapabilityProtocol.MSG_RESULT -> await.result = runCatching {
                data.getString(AppCapabilityProtocol.KEY_RESULT)
            }.getOrNull()
            AppCapabilityProtocol.MSG_ERROR -> await.error = runCatching {
                data.getString(AppCapabilityProtocol.KEY_ERROR)
            }.getOrNull() ?: "${label()} request failed"
            else -> return
        }
        await.latch.countDown()
    }

    fun close() {
        pending.values.forEach { it.latch.countDown() }
        pending.clear()
        if (bound) runCatching { appContext.unbindService(connection) }
        bound = false
        messenger = null
        bindLatch = null
        replyThread.quitSafely()
    }

    companion object {
        private const val TAG = "ArkAICapability"
        private const val BIND_TIMEOUT_MS = 3500L
    }
}
