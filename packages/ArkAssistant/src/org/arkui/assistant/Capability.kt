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

/** User-controlled app-data permissions (ArkAI settings -> App data). */
internal data class CapabilitySettings(
    val notesRead: Boolean = true,
    val notesWrite: Boolean = true,
)

internal class CapabilityStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("arkai_capabilities", Context.MODE_PRIVATE)

    fun read(): CapabilitySettings = CapabilitySettings(
        notesRead = prefs.getBoolean("notes_read", true),
        notesWrite = prefs.getBoolean("notes_write", true),
    )

    fun write(settings: CapabilitySettings) {
        prefs.edit().putBoolean("notes_read", settings.notesRead)
            .putBoolean("notes_write", settings.notesWrite).apply()
    }
}

internal sealed class CapabilityResult {
    data class Ok(val json: String) : CapabilityResult()
    data class Error(val message: String) : CapabilityResult()
}

/**
 * Client side of the signature-protected app capability bus. The provider is
 * accepted only when its signing certificate matches this platform app; calls
 * are bounded in size and time and return raw JSON strings that are treated as
 * untrusted data by the model.
 */
internal object CapabilityHub {
    private const val TAG = "ArkAICapability"

    fun notesAvailable(context: Context): Boolean = runCatching {
        val pm = context.packageManager
        val intent = Intent(AppCapabilityProtocol.NOTES_ACTION).setComponent(
            ComponentName(AppCapabilityProtocol.NOTES_PACKAGE, AppCapabilityProtocol.NOTES_SERVICE)
        )
        if (pm.resolveService(intent, 0) == null) return@runCatching false
        val providerUid = pm.getPackageUid(AppCapabilityProtocol.NOTES_PACKAGE, 0)
        pm.checkSignatures(Process.myUid(), providerUid) == PackageManager.SIGNATURE_MATCH
    }.getOrDefault(false)

    fun notesEnabled(settings: CapabilitySettings): Boolean = settings.notesRead || settings.notesWrite

    fun notesUsable(context: Context, settings: CapabilitySettings): Boolean =
        notesEnabled(settings) && notesAvailable(context)
}

/** One bound connection to a provider service; reuse it for a whole task and [close] in `finally`. */
internal class CapabilityClient(private val context: Context) {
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
        if (!CapabilityHub.notesAvailable(appContext)) return false
        if (!bound) {
            val intent = Intent(AppCapabilityProtocol.NOTES_ACTION).setComponent(
                ComponentName(AppCapabilityProtocol.NOTES_PACKAGE, AppCapabilityProtocol.NOTES_SERVICE)
            )
            val latch = CountDownLatch(1)
            bindLatch = latch
            val accepted = runCatching {
                appContext.bindService(intent, connection, Context.BIND_AUTO_CREATE)
            }.getOrDefault(false)
            if (!accepted) {
                bindLatch = null
                Log.w(TAG, "bindService was not accepted")
                return false
            }
            bound = true
        }
        val latch = bindLatch
        if (messenger == null && latch != null) {
            val signaled = runCatching { latch.await(BIND_TIMEOUT_MS, TimeUnit.MILLISECONDS) }.getOrDefault(false)
            bindLatch = null
            if (!signaled) {
                Log.w(TAG, "provider bind timed out")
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
            return CapabilityResult.Error("Ark笔记 is unavailable or does not allow ArkAI access")
        }
        val target = messenger ?: return CapabilityResult.Error("Ark笔记 is unavailable")
        val id = UUID.randomUUID().toString()
        val await = Await()
        pending[id] = await
        try {
            val data = Bundle().apply {
                putString(AppCapabilityProtocol.KEY_ID, id)
                putString(AppCapabilityProtocol.KEY_CAPABILITY, AppCapabilityProtocol.CAPABILITY_NOTES)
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
                Log.w(TAG, "provider call timed out: $method")
                return CapabilityResult.Error("Ark笔记 did not respond in time")
            }
            await.error?.let { return CapabilityResult.Error(it) }
            val result = await.result ?: return CapabilityResult.Error("Ark笔记 returned an empty response")
            if (result.length > AppCapabilityProtocol.MAX_RESULT_CHARS) {
                return CapabilityResult.Error("Ark笔记 returned too much data")
            }
            return CapabilityResult.Ok(result)
        } catch (t: Throwable) {
            Log.w(TAG, "provider send failed: ${t.message?.take(120)}")
            return CapabilityResult.Error(t.message ?: "Notes request failed")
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
            }.getOrNull() ?: "Notes request failed"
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
