// Copyright (C) 2026 The ArkUI Project; SPDX-License-Identifier: Apache-2.0
package org.arkui.voice

import android.content.Context
import android.content.ContextParams
import android.content.Intent
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.RemoteException
import android.os.SystemClock
import android.speech.RecognitionService
import android.speech.RecognitionSupport
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.log10

class ArkSpeechRecognitionService : RecognitionService() {
    private class Session(
        val client: Callback,
        val microphoneContext: Context,
        val partialResults: Boolean,
        val hold: Boolean,
    ) {
        @Volatile var stopTime = Long.MAX_VALUE
        @Volatile var canceled = false
    }

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var current: Session? = null
    @Volatile private var idleSince = Long.MAX_VALUE
    // Accessed only by the worker. Each session owns its own decoding stream.
    private var engine: OnlineRecognizer? = null
    private val releaseIdle = Runnable {
        worker.execute {
            if (SystemClock.uptimeMillis() - idleSince >= IDLE_TIMEOUT_MS) releaseEngine()
        }
    }

    override fun onCheckRecognitionSupport(
        recognizerIntent: Intent,
        supportCallback: SupportCallback,
    ) {
        supportCallback.onSupportResult(RecognitionSupport.Builder()
            .setInstalledOnDeviceLanguages(listOf("zh-CN", "en-US")).build())
    }

    override fun onStartListening(intent: Intent, listener: Callback) {
        if (intent.hasExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE)) {
            listener.error(SpeechRecognizer.ERROR_CLIENT)
            return
        }
        val language = intent.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE)
        if (!language.isNullOrEmpty() && Locale.forLanguageTag(language).language !in listOf("zh", "en")) {
            listener.error(SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED)
            return
        }
        idleSince = Long.MAX_VALUE
        main.removeCallbacks(releaseIdle)
        val context = createContext(ContextParams.Builder()
            .setNextAttributionSource(listener.callingAttributionSource).build())
        val session = Session(
            listener, context, intent.getBooleanExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false),
            intent.getLongExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 0L)
                >= 30_000L,
        )
        current = session
        // Let RecognitionService finish the client's permission preflight before opening the mic.
        main.post { if (current === session) worker.execute { recognize(session) } }
    }

    override fun onStopListening(listener: Callback) {
        current?.takeIf { it.client === listener }?.stopTime = SystemClock.elapsedRealtime()
    }

    override fun onCancel(listener: Callback) {
        if (current?.client !== listener) return
        current?.canceled = true
        current = null
        scheduleIdleRelease()
    }

    private fun recognize(session: Session) {
        var audio: AudioRecord? = null
        try {
            if (session.canceled) return
            val recognizer = engine ?: try {
                VoiceModels.recognizer().also { engine = it }
            } catch (failure: RuntimeException) {
                Log.w("ArkVoice", "Could not initialize local recognition model", failure)
                finish(session) { error(SpeechRecognizer.ERROR_SERVER) }
                return
            }
            if (session.canceled) return
            if (session.stopTime != Long.MAX_VALUE) {
                finish(session) { error(SpeechRecognizer.ERROR_NO_MATCH) }
                return
            }
            val rate = VoiceModels.SAMPLE_RATE
            val format = AudioFormat.Builder().setSampleRate(rate)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()
            val buffer = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT)
            check(buffer > 0)
            val recorder = AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                .setAudioFormat(format).setBufferSizeInBytes(maxOf(buffer, rate * 2 * 4))
                .setContext(session.microphoneContext).build()
            audio = recorder
            if (session.canceled) return
            if (session.stopTime != Long.MAX_VALUE) {
                finish(session) { error(SpeechRecognizer.ERROR_NO_MATCH) }
                return
            }
            recorder.startRecording()
            check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING)
            val started = SystemClock.elapsedRealtime()
            deliver(session) { readyForSpeech(Bundle.EMPTY) }
            val stream = recognizer.createStream()
            try {
                val pcm = ShortArray(rate / 10)
                val fullFrame = FloatArray(pcm.size)
                var lastText = ""
                var lastPartialTime = 0L
                var began = false
                var resultChanged = false
                var samplesRead = 0L
                while (!session.canceled) {
                    val now = SystemClock.elapsedRealtime()
                    val stopAt = minOf(session.stopTime, started + VoiceModels.MAX_RECORDING_MS)
                    val ending = now >= stopAt
                    val remaining = (stopAt - started) * rate / 1000 - samplesRead
                    if (remaining <= 0) break
                    val count = recorder.read(pcm, 0, minOf(pcm.size.toLong(), remaining).toInt(),
                        AudioRecord.READ_NON_BLOCKING)
                    check(count >= 0)
                    if (count == 0) {
                        if (ending) break
                        SystemClock.sleep(12)
                        continue
                    }
                    samplesRead += count
                    // The JNI API consumes the entire array, including on a short read.
                    val samples = if (count == fullFrame.size) fullFrame else FloatArray(count)
                    for (i in 0 until count) samples[i] = pcm[i] / 32768f
                    stream.acceptWaveform(samples, rate)
                    while (!session.canceled && recognizer.isReady(stream)) {
                        recognizer.decode(stream)
                        resultChanged = true
                    }
                    if (session.canceled) break
                    val updateTime = SystemClock.elapsedRealtime()
                    val reportIntervalElapsed = updateTime - lastPartialTime >= 100
                    if (reportIntervalElapsed) {
                        lastPartialTime = updateTime
                        val power = samples.fold(0.0) { sum, sample -> sum + sample * sample } / count
                        val rms = (10 * log10(power.coerceAtLeast(1e-8)) + 50).toFloat()
                        deliver(session) { rmsChanged(rms) }
                    }
                    if (resultChanged && (!began || (session.partialResults && reportIntervalElapsed))) {
                        resultChanged = false
                        val text = recognizer.getResult(stream).text.trim()
                        if (!began && text.isNotEmpty()) {
                            began = true
                            deliver(session) { beginningOfSpeech() }
                        }
                        if (session.partialResults && text.isNotEmpty() && text != lastText) {
                            lastText = text
                            deliver(session) { partialResults(resultsBundle(text)) }
                        }
                    }
                    if (!ending && !session.hold && recognizer.isEndpoint(stream)) break
                }
                if (session.canceled) return
                if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) recorder.stop()
                deliver(session) { endOfSpeech() }
                stream.acceptWaveform(FloatArray(rate / 4), rate)
                stream.inputFinished()
                while (!session.canceled && recognizer.isReady(stream)) recognizer.decode(stream)
                if (session.canceled) return
                val text = recognizer.getResult(stream).text.trim()
                finish(session) {
                    if (text.isEmpty()) error(SpeechRecognizer.ERROR_NO_MATCH)
                    else results(resultsBundle(text))
                }
            } finally {
                stream.release()
            }
        } catch (_: SecurityException) {
            finish(session) { error(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) }
        } catch (failure: RuntimeException) {
            Log.w("ArkVoice", "Local recognition failed", failure)
            finish(session) { error(SpeechRecognizer.ERROR_AUDIO) }
        } catch (failure: LinkageError) {
            Log.e("ArkVoice", "Native recognition runtime unavailable", failure)
            finish(session) { error(SpeechRecognizer.ERROR_SERVER) }
        } finally {
            audio?.release()
        }
    }

    private fun resultsBundle(text: String) = Bundle().apply {
        putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(text))
    }

    private fun deliver(session: Session, action: Callback.() -> Unit) {
        if (session.canceled) return
        main.post {
            if (current === session && !session.canceled) {
                try { session.client.action() } catch (_: RemoteException) {}
            }
        }
    }

    private fun finish(session: Session, action: Callback.() -> Unit) = deliver(session) {
        current = null
        try { action() } finally { scheduleIdleRelease() }
    }

    private fun scheduleIdleRelease() {
        idleSince = SystemClock.uptimeMillis()
        main.removeCallbacks(releaseIdle)
        main.postDelayed(releaseIdle, IDLE_TIMEOUT_MS)
    }

    private companion object {
        const val IDLE_TIMEOUT_MS = 20_000L
    }

    private fun releaseEngine() {
        engine?.release()
        engine = null
    }

    override fun onDestroy() {
        current?.canceled = true
        current = null
        main.removeCallbacks(releaseIdle)
        worker.execute(::releaseEngine)
        worker.shutdown()
        super.onDestroy()
    }
}
