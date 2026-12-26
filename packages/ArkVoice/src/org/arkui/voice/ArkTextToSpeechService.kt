// Copyright (C) 2026 The ArkUI Project; SPDX-License-Identifier: Apache-2.0
package org.arkui.voice

import android.app.Activity
import android.content.Intent
import android.media.AudioFormat
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.SynthesisCallback
import android.speech.tts.SynthesisRequest
import android.speech.tts.TextToSpeech
import android.speech.tts.TextToSpeechService
import android.util.Log
import com.k2fsa.sherpa.onnx.OfflineTts
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

class ArkTextToSpeechService : TextToSpeechService() {
    private val generation = AtomicInteger()
    private val modelLock = Any()
    private var engine: OfflineTts? = null
    private val main = Handler(Looper.getMainLooper())
    private val cleanup = Executors.newSingleThreadExecutor()
    private val releaseIdle = Runnable { cleanup.execute(::releaseIdleEngine) }
    @Volatile private var destroyed = false
    @Volatile private var idleSince = Long.MAX_VALUE

    override fun onIsLanguageAvailable(language: String, country: String, variant: String): Int =
        when (language) {
            "zho", "chi", "zh" -> if (country == "CHN") TextToSpeech.LANG_COUNTRY_AVAILABLE
                else TextToSpeech.LANG_AVAILABLE
            "eng", "en" -> if (country == "USA") TextToSpeech.LANG_COUNTRY_AVAILABLE
                else TextToSpeech.LANG_AVAILABLE
            else -> TextToSpeech.LANG_NOT_SUPPORTED
        }

    override fun onLoadLanguage(language: String, country: String, variant: String): Int =
        onIsLanguageAvailable(language, country, variant)

    override fun onGetLanguage() = arrayOf("zho", "CHN", "")

    override fun onStop() {
        generation.incrementAndGet()
    }

    override fun onSynthesizeText(request: SynthesisRequest, callback: SynthesisCallback) {
        val token = generation.get()
        val text = request.charSequenceText.toString().trim()
        if (text.isEmpty()) {
            fail(callback, TextToSpeech.ERROR_INVALID_REQUEST)
            return
        }
        idleSince = Long.MAX_VALUE
        main.removeCallbacks(releaseIdle)
        try {
            synchronized(modelLock) {
                if (destroyed || generation.get() != token) return
                val tts = engine ?: VoiceModels.synthesizer().also { engine = it }
                if (generation.get() != token) return
                if (callback.start(tts.sampleRate(), AudioFormat.ENCODING_PCM_16BIT, 1)
                    != TextToSpeech.SUCCESS) return

                val speaker = if (request.language in listOf("eng", "en")) 0 else 3
                val speed = (request.speechRate / 100f).coerceIn(.5f, 2f)
                val maxBytes = callback.maxBufferSize and -2
                var sentPcm = false
                var failed = maxBytes < 2
                if (!failed) {
                    val pcm = ByteArray(maxBytes)
                    // Sherpa JNI looks up invoke(float[]) directly on the callback class.
                    val onSamples = object : (FloatArray) -> Int {
                        override fun invoke(samples: FloatArray): Int {
                            if (generation.get() != token || failed) return 0
                            failed = !writePcm(samples, pcm, callback, token)
                            sentPcm = sentPcm || samples.isNotEmpty()
                            return if (failed) 0 else 1
                        }
                    }
                    tts.generateWithCallback(text, sid = speaker, speed = speed, callback = onSamples)
                }
                if (generation.get() == token) {
                    if (failed || !sentPcm) fail(callback, TextToSpeech.ERROR_SYNTHESIS)
                    else callback.done()
                }
            }
        } catch (failure: RuntimeException) {
            Log.w("ArkVoice", "Local synthesis failed", failure)
            if (generation.get() == token) fail(callback, TextToSpeech.ERROR_SYNTHESIS)
        } catch (failure: LinkageError) {
            Log.e("ArkVoice", "Native synthesis runtime unavailable", failure)
            if (generation.get() == token) fail(callback, TextToSpeech.ERROR_SERVICE)
        } finally {
            idleSince = SystemClock.uptimeMillis()
            main.post {
                if (!destroyed) {
                    main.removeCallbacks(releaseIdle)
                    main.postDelayed(releaseIdle, IDLE_TIMEOUT_MS)
                }
            }
        }
    }

    private fun fail(callback: SynthesisCallback, errorCode: Int) {
        callback.error(errorCode)
        // The framework does not call done() for failures that occur before start().
        callback.done()
    }

    private fun writePcm(samples: FloatArray, pcm: ByteArray, callback: SynthesisCallback,
        token: Int): Boolean {
        if (samples.isEmpty()) return true
        var offset = 0
        while (offset < samples.size && generation.get() == token) {
            val count = minOf(pcm.size / 2, samples.size - offset)
            repeat(count) { index ->
                val source = samples[offset + index]
                val sample = if (source.isFinite()) (source.coerceIn(-1f, 1f) * 32767f).roundToInt()
                    else 0
                pcm[index * 2] = sample.toByte()
                pcm[index * 2 + 1] = (sample shr 8).toByte()
            }
            if (callback.audioAvailable(pcm, 0, count * 2) != TextToSpeech.SUCCESS) return false
            offset += count
        }
        return offset == samples.size
    }

    private fun releaseIdleEngine() = synchronized(modelLock) {
        // A cleanup task may have been queued just before another utterance began.
        if (SystemClock.uptimeMillis() - idleSince >= IDLE_TIMEOUT_MS) {
            releaseEngineLocked()
        }
    }

    private fun releaseEngineLocked() {
        engine?.release()
        engine = null
    }

    private companion object {
        const val IDLE_TIMEOUT_MS = 20_000L
    }

    override fun onDestroy() {
        destroyed = true
        onStop()
        main.removeCallbacks(releaseIdle)
        cleanup.execute { synchronized(modelLock) { releaseEngineLocked() } }
        cleanup.shutdown()
        super.onDestroy()
    }
}

/** Provides the installed voices and sample text used by Android's TTS settings. */
class ArkVoiceSettingsActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        when (intent.action) {
            TextToSpeech.Engine.ACTION_CHECK_TTS_DATA -> {
                val supported = arrayListOf("zho-CHN", "eng-USA")
                val installed = VoiceModels.hasSynthesisData()
                val result = Intent()
                    .putStringArrayListExtra(TextToSpeech.Engine.EXTRA_AVAILABLE_VOICES,
                        if (installed) supported else arrayListOf())
                    .putStringArrayListExtra(TextToSpeech.Engine.EXTRA_UNAVAILABLE_VOICES,
                        if (installed) arrayListOf() else supported)
                setResult(if (installed) TextToSpeech.Engine.CHECK_VOICE_DATA_PASS
                    else TextToSpeech.Engine.CHECK_VOICE_DATA_FAIL, result)
            }
            TextToSpeech.Engine.ACTION_GET_SAMPLE_TEXT -> {
                val sample = when (intent.getStringExtra("language")) {
                    "zho", "chi", "zh" -> "你好，这是 ArkVoice 的离线语音试听。"
                    else -> "Hello, this is a sample of ArkVoice offline speech."
                }
                setResult(TextToSpeech.LANG_AVAILABLE, Intent().putExtra("sampleText", sample))
            }
        }
        finish()
    }
}
