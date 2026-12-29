/* Copyright (C) 2026 The ArkUI Project; SPDX-License-Identifier: Apache-2.0 */
package org.arkui.assistant

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.SystemClock
import android.util.Log

/**
 * Short cues of the assistant, synthesised for this project: an ensemble of quiet low voices at
 * one steady level carries each of them and soft notes tell what happened. A third channel of
 * the files holds the low register for the motor, which the audio hardware plays along with the
 * sound. The cues follow the system volume; with the ringer on vibrate only the motor plays,
 * and they stay silent with the ringer.
 */
internal class AssistantSound(private val context: Context) {
    /** [millis]: until the cue has sunk so far that a voice stands out from it. */
    enum class Cue(val resource: Int, val millis: Long) {
        LISTEN(R.raw.assistant_listen, 1000L),
        HEARD(R.raw.assistant_heard, 600L),
        DONE(R.raw.assistant_done, 1300L),
    }

    /** One prepared player for each cue, as only these can play a channel for the motor. */
    private inner class Player(cue: Cue) {
        private val player = MediaPlayer()
        private var ready = false
        private var waiting = false

        init {
            player.setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .setHapticChannelsMuted(false).build())
            player.setOnPreparedListener {
                ready = true
                // The service often starts together with the first call for the assistant.
                if (waiting) { waiting = false; it.start() }
            }
            // Gives the output back until the next time.
            player.setOnCompletionListener { ready = false; it.stop(); it.prepareAsync() }
            player.setOnErrorListener { _, what, extra ->
                Log.w(TAG, "Cannot play $cue: $what, $extra")
                ready = false; waiting = false
                true
            }
            context.resources.openRawResourceFd(cue.resource).use { player.setDataSource(it) }
            player.prepareAsync()
        }

        fun play() {
            when {
                !ready -> waiting = true
                player.isPlaying -> player.seekTo(0)
                else -> player.start()
            }
        }

        fun release() = player.release()
    }

    private val audio = context.getSystemService(AudioManager::class.java)
    private val players = Cue.entries.associateWith { Player(it) }
    private var last: Cue? = null
    private var lastAt = 0L

    /** Returns for how many milliseconds the cue can be heard or felt from now on; 0 for none. */
    fun play(cue: Cue): Long {
        // A call must not be disturbed.
        if (audio.mode != AudioManager.MODE_NORMAL ||
            audio.ringerModeInternal == AudioManager.RINGER_MODE_SILENT) return 0L
        val now = SystemClock.uptimeMillis()
        // Waking and opening the microphone often come together; that is one cue.
        if (cue == last && now - lastAt < REPEAT_MILLIS) return (lastAt + cue.millis - now).coerceAtLeast(0L)
        last = cue; lastAt = now
        players.getValue(cue).play()
        return cue.millis
    }

    fun release() = players.values.forEach { it.release() }

    private companion object {
        const val TAG = "AssistantSound"
        const val REPEAT_MILLIS = 1200L
    }
}
