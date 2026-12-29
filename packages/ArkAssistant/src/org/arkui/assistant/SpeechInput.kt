/* Copyright (C) 2026 The ArkUI Project; SPDX-License-Identifier: Apache-2.0 */
package org.arkui.assistant

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.Executors
import org.json.JSONObject
import kotlin.math.sqrt

internal data class VoiceSnapshot(val active: Boolean = false, val transcribing: Boolean = false,
    val text: String = "", val level: Float = 0f, val error: String = "",
    val preparing: Boolean = false, val cloud: Boolean = false)

/** Audio stays in memory and is discarded on cancellation. Only the configured service sees it. */
internal fun arkVoiceRecognizer(context: Context): ComponentName? {
    val name = ComponentName(ARK_VOICE_PACKAGE, "$ARK_VOICE_PACKAGE.ArkSpeechRecognitionService")
    return name.takeIf {
        context.packageManager.queryIntentServices(
            Intent("android.speech.RecognitionService").setPackage(ARK_VOICE_PACKAGE), 0,
        ).any { service -> service.serviceInfo.name == name.className }
    }
}

internal class SpeechInput(private val context: Context, private val onText: (String) -> Unit,
    private val onInactive: () -> Unit, private val onState: (VoiceSnapshot) -> Unit = {}) {
    private var snapshot by mutableStateOf(VoiceSnapshot())
    val active by derivedStateOf { snapshot.active }
    val visible by derivedStateOf { snapshot.active || snapshot.error.isNotBlank() }
    var state: VoiceSnapshot
        get() = snapshot
        private set(value) {
            if (snapshot == value) return
            snapshot = value
            onState(value)
        }
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var recognizer: SpeechRecognizer? = null
    private val store = ConfigStore(context)
    private var cloudSession: AssistantConfig? = null
    private val cloudConsentListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        cloudSession?.let { if (!store.isSpeechCloudAllowed(it)) cancel() }
    }
    private var screenReceiverRegistered = false
    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) { cancel() }
    }
    @Volatile private var recorder: AudioRecord? = null
    @Volatile private var connection: HttpURLConnection? = null
    @Volatile private var generation = 0
    @Volatile private var ending = false
    @Volatile private var hold = false
    @Volatile private var cueMillis = 0L

    /** [cueMillis]: how long a cue still sounds; the microphone hears it, but nobody is speaking. */
    fun start(hold: Boolean = false, allowCloud: Boolean = false, cueMillis: Long = 0L) {
        cancel()
        this.hold = hold
        this.cueMillis = cueMillis
        val token = generation
        val config = store.read()
        val local = arkVoiceRecognizer(context)
        val localAvailable = local != null
        val useServer = allowCloud && store.isSpeechCloudAllowed(config)
        context.registerReceiver(screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF), Context.RECEIVER_NOT_EXPORTED)
        screenReceiverRegistered = true
        if (useServer) {
            if (!config.speechValid()) { fail(token, context.getString(R.string.voice_configure)); return }
            cloudSession = config
            store.observeSpeechConsent(cloudConsentListener)
            state = VoiceSnapshot(active = true, cloud = true)
            worker.submit { recordAndTranscribe(config, token) }
        } else if (localAvailable || SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) {
            state = VoiceSnapshot(active = true, preparing = localAvailable)
            val session = try {
                if (local != null) SpeechRecognizer.createSpeechRecognizer(context, local)
                else SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            } catch (e: RuntimeException) {
                fail(token, context.getString(R.string.voice_failed))
                return
            }
            recognizer = session
            session.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    if (token == generation && !ending) state = state.copy(preparing = false)
                }
                override fun onBeginningOfSpeech() { }
                override fun onBufferReceived(buffer: ByteArray?) { }
                override fun onEvent(type: Int, params: Bundle?) { }
                override fun onRmsChanged(rms: Float) {
                    if (token != generation || ending || state.transcribing || !rms.isFinite()) return
                    // ArkVoice reports dBFS + 50. System engines may use a different scale.
                    val level = if (localAvailable) rms / 40f else (rms + 2f) / 12f
                    state = state.copy(level = level.coerceIn(0f, 1f))
                }
                override fun onEndOfSpeech() {
                    if (token == generation) {
                        state = state.copy(preparing = false, transcribing = true, level = 0f)
                    }
                }
                override fun onPartialResults(results: Bundle?) {
                    if (token == generation) state = state.copy(text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty())
                }
                override fun onResults(results: Bundle?) {
                    complete(token, results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty())
                }
                override fun onError(code: Int) {
                    val message = when (code) {
                        SpeechRecognizer.ERROR_NO_MATCH,
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> R.string.voice_no_speech
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> R.string.voice_error_permission
                        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> R.string.voice_error_busy
                        SpeechRecognizer.ERROR_AUDIO -> R.string.voice_error_audio
                        SpeechRecognizer.ERROR_SERVER, SpeechRecognizer.ERROR_SERVER_DISCONNECTED ->
                            if (localAvailable) R.string.voice_error_offline_engine else R.string.voice_failed
                        else -> R.string.voice_failed
                    }
                    fail(token, context.getString(message))
                }
            })
            runCatching { session.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE,
                    if (localAvailable && Locale.getDefault().language !in listOf("zh", "en"))
                        "zh-CN" else Locale.getDefault().toLanguageTag())
                .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, if (hold) 30000L else 1400L)
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)) }
                .onFailure { fail(token, context.getString(R.string.voice_failed)) }
        } else fail(token, context.getString(R.string.voice_configure))
        if (token != generation) return
        // ArkVoice already limits recording from the moment the microphone starts.
        if (useServer || !localAvailable) {
            main.postDelayed({ if (token == generation && state.active) finish() }, 30_000)
        }
        main.postDelayed({
            if (token == generation && state.active) {
                cancel()
                state = VoiceSnapshot(error = context.getString(R.string.voice_error_timeout))
            }
        }, 90_000)
    }

    fun finish() {
        if (!state.active || ending || state.transcribing) return
        if (state.preparing) {
            cancel()
            return
        }
        ending = true
        val token = generation
        runCatching { recognizer?.stopListening() }
            .onFailure { fail(token, context.getString(R.string.voice_failed)) }
    }

    private fun recordAndTranscribe(config: AssistantConfig, token: Int) {
        var audio: AudioRecord? = null
        try {
            if (!canTranscribe(token, config)) return
            val minimum = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            check(minimum > 0)
            audio = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minimum, 6400))
            check(audio.state == AudioRecord.STATE_INITIALIZED)
            recorder = audio
            if (!canTranscribe(token, config)) return
            audio.startRecording()
            val pcm = ByteArrayOutputStream()
            val buffer = ByteArray(3200)
            val samples = ByteBuffer.wrap(buffer).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            val began = SystemClock.uptimeMillis()
            var lastSpeech = began
            var heard = false
            while (token == generation && !ending && SystemClock.uptimeMillis() - began < 30_000) {
                val count = audio.read(buffer, 0, buffer.size)
                check(count >= 2)
                pcm.write(buffer, 0, count)
                var sum = 0.0
                samples.position(0)
                samples.limit(count / 2)
                while (samples.hasRemaining()) { val value = samples.get().toDouble() / 32768; sum += value * value }
                val rms = sqrt(sum / (count / 2)).toFloat()
                if (rms > 0.014f && SystemClock.uptimeMillis() - began > cueMillis) {
                    heard = true; lastSpeech = SystemClock.uptimeMillis()
                }
                main.post { if (token == generation) state = state.copy(level = (rms * 12f).coerceIn(0f, 1f)) }
                if (!hold && heard && SystemClock.uptimeMillis() - lastSpeech > 1400) break
                if (!heard && SystemClock.uptimeMillis() - began > 6000) break
            }
            audio.stop(); audio.release(); audio = null; recorder = null
            if (!canTranscribe(token, config)) return
            if (context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) !=
                android.content.pm.PackageManager.PERMISSION_GRANTED ||
                context.getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked) {
                main.post { if (token == generation) cancel() }
                return
            }
            check(heard) { context.getString(R.string.voice_no_speech) }
            main.post { if (token == generation) state = state.copy(transcribing = true, level = 0f) }
            val bytes = pcm.toByteArray()
            val wav = ByteBuffer.allocate(44 + bytes.size).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray()); putInt(36 + bytes.size); put("WAVEfmt ".toByteArray())
                putInt(16); putShort(1); putShort(1); putInt(16000); putInt(32000); putShort(2); putShort(16)
                put("data".toByteArray()); putInt(bytes.size); put(bytes)
            }.array()
            val base = config.speechEndpoint.trim().trimEnd('/')
            val url = if (base.endsWith("/audio/transcriptions")) base else "$base/audio/transcriptions"
            val boundary = "arkai_${java.util.UUID.randomUUID()}"
            val header = ("--$boundary\r\nContent-Disposition: form-data; name=\"model\"\r\n\r\n${config.speechModel}\r\n" +
                "--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"speech.wav\"\r\n" +
                "Content-Type: audio/wav\r\n\r\n").toByteArray()
            val footer = "\r\n--$boundary--\r\n".toByteArray()
            val http = URL(url).openConnection() as HttpURLConnection
            connection = http
            if (!canTranscribe(token, config)) return
            http.apply {
                requestMethod = "POST"; doOutput = true; instanceFollowRedirects = false
                connectTimeout = 15000; readTimeout = 45000
                setFixedLengthStreamingMode(header.size + wav.size + footer.size)
                setRequestProperty("Authorization", "Bearer ${config.speechKey}")
                setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            }
            if (!canTranscribe(token, config)) return
            http.outputStream.use { output ->
                if (!canTranscribe(token, config)) return
                output.write(header)
                var offset = 0
                while (offset < wav.size) {
                    if (!canTranscribe(token, config)) return
                    val count = minOf(16_384, wav.size - offset)
                    output.write(wav, offset, count)
                    offset += count
                }
                if (!canTranscribe(token, config)) return
                output.write(footer)
            }
            if (!canTranscribe(token, config)) return
            check(http.responseCode in 200..299) { context.getString(R.string.voice_failed) }
            val body = http.inputStream.use { it.readNBytes(65537) }
            check(body.size <= 65536)
            val text = JSONObject(String(body, Charsets.UTF_8)).getString("text").trim().take(6000)
            main.post { if (canTranscribe(token, config)) complete(token, text) }
        } catch (e: Exception) {
            main.post { fail(token, if (e.message == context.getString(R.string.voice_no_speech)) e.message!! else context.getString(R.string.voice_failed)) }
        } finally {
            runCatching { audio?.stop() }; audio?.release()
            if (recorder === audio) recorder = null
            connection?.disconnect(); connection = null
        }
    }

    private fun canTranscribe(token: Int, config: AssistantConfig): Boolean {
        if (token != generation) return false
        if (store.isSpeechCloudAllowed(config)) return true
        main.post { if (token == generation) cancel() }
        return false
    }

    private fun stopObservingSession() {
        if (cloudSession != null) {
            store.stopObservingSpeechConsent(cloudConsentListener)
            cloudSession = null
        }
        if (screenReceiverRegistered) {
            context.unregisterReceiver(screenOff)
            screenReceiverRegistered = false
        }
    }

    private fun complete(token: Int, text: String) {
        if (token != generation) return
        if (text.isBlank()) { fail(token, context.getString(R.string.voice_no_speech)); return }
        endSession(VoiceSnapshot(text = text))
        onInactive()
        onText(text)
    }

    private fun fail(token: Int, message: String) {
        if (token != generation) return
        endSession(VoiceSnapshot(error = message))
        onInactive()
    }

    private fun endSession(result: VoiceSnapshot) {
        // Invalidate queued partial results and errors before notifying callers.
        ++generation
        stopObservingSession()
        main.removeCallbacksAndMessages(null)
        recognizer?.destroy()
        recognizer = null
        state = result
    }

    fun cancel() {
        val wasActive = state.active
        ++generation; ending = false
        stopObservingSession()
        main.removeCallbacksAndMessages(null)
        recognizer?.cancel(); recognizer?.destroy(); recognizer = null
        runCatching { recorder?.stop() }
        connection?.disconnect()
        state = VoiceSnapshot()
        if (wasActive) onInactive()
    }

    fun destroy() { cancel(); worker.shutdownNow() }
}
