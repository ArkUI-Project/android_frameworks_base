// Copyright (C) 2026 The ArkUI Project; SPDX-License-Identifier: Apache-2.0
package org.arkui.voice

import android.app.Activity
import android.content.Intent
import android.icu.text.MessageFormat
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
import java.util.Locale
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
        val written = request.charSequenceText.toString()
        if (written.isBlank()) {
            fail(callback, TextToSpeech.ERROR_INVALID_REQUEST)
            return
        }
        val english = request.language in listOf("eng", "en")
        val text = SpeechText.clean(written, english)
        if (text.isEmpty()) {
            // Only emoji or formatting marks: complete the request without any sound.
            if (callback.start(EMPTY_SAMPLE_RATE, AudioFormat.ENCODING_PCM_16BIT, 1)
                == TextToSpeech.SUCCESS) callback.done()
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

                val speaker = if (english) 0 else 3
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
        const val EMPTY_SAMPLE_RATE = 24_000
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

/**
 * Turns written text into text that can be read aloud: drops formatting marks, emoji and link
 * targets, and writes out the symbols and numbers that the synthesis model does not know.
 * The model's own number rules are Chinese, so numbers in English text are spelled out here.
 */
internal object SpeechText {
    private const val NUMBER = """\d+(?:\.\d+)?"""
    private const val GROUPED = """\d{1,3}(?:,\d{3})+(?:\.\d+)?"""
    private const val SENTENCE_MARKS = ".!?;:,…。！？；：，、"
    private const val DIGITS = "零一二三四五六七八九"
    private val months = listOf("January", "February", "March", "April", "May", "June", "July",
        "August", "September", "October", "November", "December")
    // Used only by the synthesis thread.
    private val spellout = HashMap<String, MessageFormat>()

    private val codeFence = Regex("""(?m)^\s*```.*$""")
    private val link = Regex("""!?\[([^\]\n]*)\]\([^)\n]*\)""")
    private val address = Regex("""(?:https?://|www\.)[\x21-\x7E]+""")
    private val ruler = Regex("""(?m)^[\s|:*_-]*[-*_]{3,}[\s|:*_-]*$""")
    private val lineMark = Regex("""(?m)^[ \t]*(?:(?:#{1,6}|>+|[-*+•·])[ \t]+)+""")
    private val tableEdge = Regex("""(?m)^[ \t]*\||\|[ \t]*$""")
    private val emphasis = Regex("""\*+|`+|~~+|__+""")
    private val thousands = Regex("""(?<=\d),(?=\d{3}(?!\d))""")
    private val times = Regex("""(?<=\d)\s*[*×]\s*(?=\d)""")
    private val arrow = Regex("""\s*(?:->|=>|[→⇒])\s*""")
    private val lineBreak = Regex("""\s*\n\s*""")
    private val fraction = Regex("""(?<![\d/])(\d{1,3})/(\d{1,3})(?![\d/])""")
    private val spaces = Regex("""[ \t]{2,}|[ \t]+(?=[,.，。])""")

    private val chineseDate =
        Regex("""(?<!\d)(\d{4})[-/.](0?[1-9]|1[0-2])[-/.](0?[1-9]|[12]\d|3[01])(?!\d)""")
    private val chineseClock =
        Regex("""(?<![\d:])([01]?\d|2[0-4]):([0-5]\d)(?::([0-5]\d))?(?![\d:])""")
    private val ratio = Regex("""(?<=\d)\s*[:：]\s*(?=\d)""")
    private val amount = Regex("""([¥￥$€£])\s*($GROUPED|$NUMBER)\s*([百千万亿]*)元?""")
    private val chinesePercent = Regex("""($GROUPED|$NUMBER)\s*[%％]""")
    private val percent = Regex("""($NUMBER)\s*[%％]""")
    // The model's rules read four digits like a year and lose their place in longer numbers.
    private val quantity = Regex("""(?<![\d.,])(?:$GROUPED|\d{5,8}(?:\.\d+)?|""" +
        """\d{4}(?:\.\d+)?(?=\s*[个人元块名次条张件台辆米公斤克度分秒天倍字步卡户家只本页篇种层吨升多余]))(?![\d,])""")
    private val percentRange = Regex("""(百分之$NUMBER)\s*[-~～–—]\s*(?=百分之)""")
    private val range = Regex("""(?<=[\d℃°])\s*[~～–]\s*(?=[-−]?\d)""")
    private val unitRange = Regex("""(?<=[年月日点分秒℃°])\s*[-−~～–—]\s*(?=\d)""")
    private val countRange =
        Regex("""(?<![\d.-])($NUMBER)-(?=$NUMBER\s*[个年月天日人分秒小元岁名次公米克倍章页℃°])""")
    private val minus = Regex("""(?<![\dA-Za-z)])[-−](?=\d)""")
    private val mobile = Regex("""(?<!\d)(?:\+?86[- ]?)?(1[3-9]\d)[- ]?(\d{4})[- ]?(\d{4})(?!\d)""")
    private val landline = Regex("""(?<![\d-])([48]00|0\d{2,3})-(\d{3,8})(?:-(\d{3,4}))?(?![\d-])""")
    private val called =
        Regex("""(?<=(?:拨打|电话|热线|客服|号码|验证码|尾号|短号|代码|编号|邮编)[^\d\n]{0,4})\d{3,}(?![\d.])""")
    private val longDigits = Regex("""(?<![\d.])\d{9,}(?![\d.])""")
    private val chineseUnits = listOf(
        Regex("""(?<=\d)\s*km/h(?![A-Za-z])""") to "公里每小时",
        Regex("""(?<=\d)\s*m/s(?![A-Za-z])""") to "米每秒",
        Regex("""(?<=\d)\s*km(?![A-Za-z])""") to "公里",
        Regex("""(?<=\d)\s*kg(?![A-Za-z])""") to "公斤",
        Regex("""(?<=\d)\s*cm(?![A-Za-z])""") to "厘米",
        Regex("""(?<=\d)\s*mm(?![A-Za-z])""") to "毫米",
        Regex("""\s*(?:℃|°\s*C(?![A-Za-z]))""") to "摄氏度",
        Regex("""\s*(?:℉|°\s*F(?![A-Za-z]))""") to "华氏度",
        Regex("""\s*°""") to "度",
    )

    private val chineseSpaces = Regex("""(?<![\x21-\x7E])[ \t]+|[ \t]+(?![\x21-\x7E])""")

    private val englishAmount =
        Regex("""([¥￥$€£])\s*($NUMBER)(\s*(?:thousand|million|billion|trillion)\b)?""")
    private val englishUnits = listOf(
        Regex("""\s*(?:℃|°\s*C\b)""") to " degrees Celsius",
        Regex("""\s*(?:℉|°\s*F\b)""") to " degrees Fahrenheit",
        Regex("""\s*°""") to " degrees",
        Regex("""(?<=\d)\s*km/h\b""") to " kilometers per hour",
        Regex("""(?<=\d)\s*km\b""") to " kilometers",
        Regex("""(?<=\d)\s*kg\b""") to " kilograms",
    )
    private val isoDate = Regex("""\b(\d{4})-(0[1-9]|1[0-2])-(0[1-9]|[12]\d|3[01])\b""")
    private val slashDate =
        Regex("""\b(0?[1-9]|1[0-2])/(0?[1-9]|[12]\d|3[01])/(\d{4})\b""")
    private val clock = Regex("""\b([01]?\d|2[0-3]):([0-5]\d)\b(?!:)(?=(\s*[ap]\.?m\b)?)""",
        RegexOption.IGNORE_CASE)
    private val ordinal = Regex("""\b(\d{1,9})(?:st|nd|rd|th)\b""")
    private val version = Regex("""\d+(?:\.\d+){2,}""")
    private val year = Regex("""(?<![\d.$])(?:1[1-9]\d\d|20\d\d)(?![\d.])""")
    private val number = Regex(NUMBER)

    /** Returns an empty string when nothing in [source] can be spoken, for example only emoji. */
    fun clean(source: String, english: Boolean): String {
        var text = source.replace("\r", "")
            .replace(codeFence, "")
            .replace(link, "$1")
            .replace(address, if (english) "link " else "链接")
            .replace(ruler, "")
            .replace(lineMark, "")
            .replace(times, if (english) " times " else "乘以")
            .replace(emphasis, "")
            .replace(tableEdge, "")
            .replace("|", if (english) ", " else "，")
            .replace(arrow, if (english) ", " else "，")
        text = if (english) english(text) else chinese(text)
        text = withoutPictures(text.replace('_', ' ').replace('\\', ' '))
        if (text.codePoints().noneMatch(Character::isLetterOrDigit)) return ""
        text = text.trim().replace(lineBreak) { match ->
            if (text.trim()[match.range.first - 1] in SENTENCE_MARKS) " "
            else if (english) ". " else "。"
        }
        if (!english) return text.replace(chineseSpaces, "").trim()
        return text.replace(spaces) { if (it.range.last + 1 < text.length &&
            text[it.range.last + 1] in ",.，。") "" else " " }.trim()
    }

    private fun chinese(source: String): String {
        var text = source
            .replace(chineseDate) { match ->
                val (y, m, d) = match.destructured
                "${y}年${m.toInt()}月${d.toInt()}日"
            }
            .replace(chineseClock) { match ->
                val (hour, minute, second) = match.destructured
                val past = when {
                    minute == "00" -> ""
                    minute[0] == '0' -> "零${minute[1]}分"
                    else -> "${minute}分"
                }
                "${hour}点" + past + if (second.isEmpty()) "" else "${second.toInt()}秒"
            }
            .replace(ratio, "比")
            .replace(amount) { match ->
                val (sign, value, scale) = match.destructured
                quantity(value) + scale + when (sign) { "$" -> "美元"; "€" -> "欧元"; "£" -> "英镑"; else -> "元" }
            }
            .replace(chinesePercent) { "百分之" + quantity(it.groupValues[1]) }
            .replace(percentRange, "$1到")
            .replace(range, "到")
            .replace(unitRange, "到")
            .replace(countRange, "$1到")
            .replace(minus, "负")
            .replace(mobile, ::phone)
            .replace(landline, ::phone)
            .replace(called) { digits(it.value, "幺") }
            .replace(longDigits) { digits(it.value, "一") }
            .replace(quantity) { quantity(it.value) }
        for ((unit, spoken) in chineseUnits) text = text.replace(unit, spoken)
        return text.replace("&", "和").replace("=", "等于").replace("@", "艾特")
            .replace(fraction) { match ->
                val (above, below) = match.destructured
                if (above.toInt() < below.toInt() && below.toInt() <= 10) "${below}分之$above"
                else "$above，$below"
            }
            .replace(Regex("""(?<=[A-Z])#"""), " sharp").replace(Regex("[#~～^]"), "")
            .replace(Regex("""(?<=[A-Za-z0-9])/(?=[A-Za-z0-9])"""), " ").replace("/", "，")
            .replace(Regex("[:：]"), "，")
    }

    /** Writes numbers with four or more digits before the point in Chinese characters. */
    private fun quantity(value: String): String {
        val parts = value.replace(",", "").split('.')
        if (parts[0].length < 4) return value
        val whole = if (parts[0][0] == '0') digits(parts[0], "一")
            else spell(parts[0].toLong(), CARDINAL, Locale.CHINA)
        return if (parts.size == 1) whole else whole + "点" + digits(parts[1], "一")
    }

    private fun english(source: String): String {
        var text = source.replace(thousands, "")
            .replace(englishAmount) { match ->
                val (sign, value, scale) = match.destructured
                val one = value == "1" && scale.isEmpty()
                value + scale + when (sign) {
                    "$" -> if (one) " dollar" else " dollars"
                    "€" -> if (one) " euro" else " euros"
                    "£" -> if (one) " pound" else " pounds"
                    else -> " yuan"
                }
            }
            .replace(percent, "$1 percent")
            .replace(range, " to ")
            .replace(minus, "minus ")
        for ((unit, spoken) in englishUnits) text = text.replace(unit, spoken)
        return text.replace("&", " and ").replace("=", " equals ")
            .replace(isoDate) { match ->
                val (y, m, d) = match.destructured
                "${months[m.toInt() - 1]} ${spell(d.toLong())}, ${spell(y.toLong(), YEAR)}"
            }
            .replace(slashDate) { match ->
                val (m, d, y) = match.destructured
                "${months[m.toInt() - 1]} ${spell(d.toLong())}, ${spell(y.toLong(), YEAR)}"
            }
            .replace(fraction) { match ->
                val (above, below) = match.destructured
                if (above == below) "$above $below" else "$above over $below"
            }
            .replace("/", " ").replace("@", " at ").replace(Regex("""#(?=\d)"""), "number ")
            .replace(Regex("""(?<=[A-Z])#"""), " sharp").replace(Regex("""~(?=\d)"""), "about ")
            .replace(Regex("[#~^]"), "")
            .replace(clock) { match ->
                val minutes = match.groupValues[2].toLong()
                spell(match.groupValues[1].toLong()) + when {
                    minutes == 0L -> if (match.groupValues[3].isEmpty()) " o'clock" else ""
                    minutes < 10 -> " oh " + spell(minutes)
                    else -> " " + spell(minutes)
                }
            }
            .replace(ordinal) { spell(it.groupValues[1].toLong(), ORDINAL) }
            .replace(version) { match ->
                spaced(match, match.value.split('.').joinToString(" point ") { spellOrDigits(it) })
            }
            .replace(year) { spaced(it, spell(it.value.toLong(), YEAR)) }
            .replace(number) { match ->
                val parts = match.value.split('.')
                spaced(match, spellOrDigits(parts[0]) +
                    if (parts.size > 1) " point " + eachDigit(parts[1]) else "")
            }
    }

    /** Keeps a spelled number apart from letters that touch it, as in "5G". */
    private fun spaced(match: MatchResult, words: String): String = " $words "

    private fun spellOrDigits(value: String) =
        if (value.length > 6 || (value.length > 1 && value[0] == '0')) eachDigit(value)
        else spell(value.toLong())

    private fun eachDigit(value: String) = value.map { spell((it - '0').toLong()) }.joinToString(" ")

    private fun spell(value: Long, rules: String = CARDINAL, locale: Locale = Locale.US): String =
        spellout.getOrPut("$locale$rules") { MessageFormat("{0,spellout,$rules}", locale) }
            .format(arrayOf<Any>(value)).replace('-', ' ')

    private fun phone(match: MatchResult) = match.groupValues.drop(1).filter { it.isNotEmpty() }
        .joinToString("，") { digits(it, "幺") }

    private fun digits(value: String, one: String) =
        value.map { if (it == '1') one else DIGITS[it - '0'].toString() }.joinToString("")

    /** Drops emoji and other pictures together with the characters that only modify them. */
    private fun withoutPictures(source: String): String = buildString {
        source.codePoints().forEach { point ->
            val drop = when (Character.getType(point).toByte()) {
                Character.OTHER_SYMBOL, Character.MODIFIER_SYMBOL, Character.ENCLOSING_MARK,
                Character.UNASSIGNED, Character.PRIVATE_USE -> true
                else -> point == 0x200D || point in 0xFE00..0xFE0F || point in 0xE0020..0xE007F
            }
            if (!drop) appendCodePoint(point)
        }
    }

    private const val CARDINAL = "%spellout-cardinal"
    private const val ORDINAL = "%spellout-ordinal"
    private const val YEAR = "%spellout-numbering-year"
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
