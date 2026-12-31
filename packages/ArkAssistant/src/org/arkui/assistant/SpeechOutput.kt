// Copyright (C) 2026 The ArkUI Project; SPDX-License-Identifier: Apache-2.0
package org.arkui.assistant

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.text.BreakIterator
import java.util.Locale

internal const val ARK_VOICE_PACKAGE = "org.arkui.voice"

internal class SpeechOutput(private val context: Context) {
    private val main = Handler(Looper.getMainLooper())
    val available = context.packageManager.queryIntentServices(
        Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE).setPackage(ARK_VOICE_PACKAGE), 0,
    ).isNotEmpty()
    var reading by mutableStateOf<Int?>(null)
        private set
    private var engine: TextToSpeech? = null
    private var initialized = false
    private var closed = false
    private var generation = 0
    private var pending: String? = null
    private var segments = emptyList<String>()
    private var submitted = 0
    private var completed = 0

    fun read(index: Int, text: String) {
        if (closed || !available || text.isBlank()) return
        stop()
        reading = index
        pending = text
        if (engine == null) {
            // Disable fallback so replies are only sent to the built-in offline engine.
            engine = TextToSpeech(context, { status ->
                main.post {
                    if (closed) return@post
                    initialized = status == TextToSpeech.SUCCESS
                    if (initialized) {
                        engine?.setOnUtteranceProgressListener(progress)
                        playPending()
                    } else {
                        engine?.shutdown()
                        engine = null
                        if (pending != null) fail()
                    }
                }
            }, ARK_VOICE_PACKAGE, context.packageName, false)
        } else if (initialized) {
            playPending()
        }
    }

    private fun playPending() {
        val text = pending ?: return
        pending = null
        val output = engine ?: return
        val language = if (text.codePoints().anyMatch { Character.UnicodeScript.of(it) ==
                Character.UnicodeScript.HAN }) Locale.SIMPLIFIED_CHINESE else Locale.US
        if (output.setLanguage(language) < TextToSpeech.LANG_AVAILABLE) {
            fail()
            return
        }
        val chunks = sentenceChunks(text, language)
        if (chunks.isEmpty()) {
            stop()
            return
        }
        segments = chunks
        fillPlaybackQueue()
    }

    private fun fillPlaybackQueue() {
        val output = engine ?: return
        while (submitted < segments.size && submitted - completed < 2) {
            val index = submitted
            if (output.speak(segments[index], TextToSpeech.QUEUE_ADD, null, "$generation:$index")
                != TextToSpeech.SUCCESS) {
                fail()
                return
            }
            submitted++
        }
    }

    private val progress = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String) {}
        override fun onDone(utteranceId: String) {
            main.post {
                if (utteranceId != "$generation:$completed" || completed >= submitted) return@post
                completed++
                if (completed == segments.size) {
                    clearPlaybackQueue()
                    reading = null
                } else {
                    // Keep the next segment queued while the current one plays.
                    fillPlaybackQueue()
                }
            }
        }
        override fun onError(utteranceId: String) =
            onError(utteranceId, TextToSpeech.ERROR)

        override fun onError(utteranceId: String, errorCode: Int) {
            main.post {
                if (utteranceId.startsWith("$generation:")) {
                    Log.w("ArkAI", "Offline speech playback failed with TTS code $errorCode")
                    fail()
                }
            }
        }

        override fun onStop(utteranceId: String, interrupted: Boolean) {
            main.post { if (utteranceId.startsWith("$generation:")) stop() }
        }
    }

    fun stop() {
        generation++
        pending = null
        clearPlaybackQueue()
        reading = null
        if (initialized) engine?.stop()
    }

    private fun clearPlaybackQueue() {
        segments = emptyList()
        submitted = 0
        completed = 0
    }

    fun close() {
        closed = true
        stop()
        engine?.shutdown()
        engine = null
    }

    private fun fail() {
        stop()
        if (!closed) Toast.makeText(context, R.string.voice_playback_failed, Toast.LENGTH_SHORT).show()
    }

    private fun sentenceChunks(text: String, language: Locale): List<String> {
        val sentences = BreakIterator.getSentenceInstance(language).apply { setText(text) }
        val chunks = mutableListOf<String>()
        var start = sentences.first()
        var end = sentences.next()
        while (end != BreakIterator.DONE) {
            while (start < end) {
                var boundary = minOf(start + 180, end)
                if (boundary < end) {
                    val space = text.lastIndexOf(' ', boundary)
                    if (space > start) boundary = space + 1
                    else if (Character.isLowSurrogate(text[boundary])) boundary--
                }
                text.substring(start, boundary).trim().takeIf { it.isNotEmpty() }?.let(chunks::add)
                start = boundary
            }
            end = sentences.next()
        }
        if (chunks.size < 3) return chunks
        val merged = mutableListOf(chunks.first(), chunks[1])
        for (chunk in chunks.drop(2)) {
            val last = merged.last()
            if (last.length + 1 + chunk.length <= 140) {
                // The line break lets the engine recognize list and heading marks.
                merged[merged.lastIndex] = "$last\n$chunk"
            } else {
                merged.add(chunk)
            }
        }
        return merged
    }
}
