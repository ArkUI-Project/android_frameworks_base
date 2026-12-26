// Copyright (C) 2026 The ArkUI Project; SPDX-License-Identifier: Apache-2.0
package org.arkui.voice

import android.os.Environment
import com.k2fsa.sherpa.onnx.EndpointConfig
import com.k2fsa.sherpa.onnx.EndpointRule
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import java.io.File

internal object VoiceModels {
    const val SAMPLE_RATE = 16_000
    const val MAX_RECORDING_MS = 30_000L
    private val directory = File(Environment.getProductDirectory(), "etc/arkvoice")
    private val sttDirectory = File(directory, "stt")
    private val ttsDirectory = File(directory, "tts")
    private val phonemizerDirectory = File(directory, "espeak-ng-data")

    private fun file(directory: File, name: String): String =
        File(directory, name).also { check(it.isFile && it.canRead()) { "Missing ${it.name}" } }.path

    private fun stt(name: String) = file(sttDirectory, name)
    private fun tts(name: String) = file(ttsDirectory, name)
    private fun threads(maximum: Int) = Runtime.getRuntime().availableProcessors().coerceIn(1, maximum)

    fun recognizer() = OnlineRecognizer(config = OnlineRecognizerConfig(
        featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
        modelConfig = OnlineModelConfig(
            transducer = OnlineTransducerModelConfig(
                encoder = stt("encoder-epoch-99-avg-1.int8.onnx"),
                decoder = stt("decoder-epoch-99-avg-1.onnx"),
                joiner = stt("joiner-epoch-99-avg-1.int8.onnx"),
            ),
            tokens = stt("tokens.txt"),
            numThreads = threads(4),
            modelType = "zipformer",
        ),
        endpointConfig = EndpointConfig(
            rule3 = EndpointRule(false, 0f, MAX_RECORDING_MS / 1000f),
        ),
        enableEndpoint = true,
    ))

    fun hasSynthesisData(): Boolean =
        listOf("model.onnx", "voices.bin", "tokens.txt", "lexicon-us-en.txt", "lexicon-zh.txt",
            "date-zh.fst", "number-zh.fst", "phone-zh.fst").all {
            File(ttsDirectory, it).let { file -> file.isFile && file.canRead() }
        } && File(phonemizerDirectory, "phondata").let { it.isFile && it.canRead() }

    fun synthesizer(): OfflineTts {
        file(phonemizerDirectory, "phondata")
        return OfflineTts(config = OfflineTtsConfig(
            model = OfflineTtsModelConfig(
                kokoro = OfflineTtsKokoroModelConfig(
                    model = tts("model.onnx"),
                    voices = tts("voices.bin"),
                    tokens = tts("tokens.txt"),
                    dataDir = phonemizerDirectory.path,
                    lexicon = listOf(tts("lexicon-us-en.txt"), tts("lexicon-zh.txt")).joinToString(","),
                ),
                numThreads = threads(3),
            ),
            ruleFsts = listOf(tts("date-zh.fst"), tts("number-zh.fst"), tts("phone-zh.fst")).joinToString(","),
            maxNumSentences = 1,
        ))
    }
}
