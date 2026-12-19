package app.rebanho.voice

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

/**
 * Plays a WAV answer and returns when it has been heard, or [stop] cut it short. In a call it plays as
 * voice communication, which is what the echo canceller listens to.
 */
class VoicePlayer {
    @Volatile private var track: AudioTrack? = null
    @Volatile private var stopped = false

    /** Before a play: a stop that comes after this (barge-in, hang-up) cuts it, even before it starts. */
    fun arm() { stopped = false }

    fun stop() {
        stopped = true
        track?.let { runCatching { it.pause(); it.flush() } }
    }

    suspend fun play(wav: ByteArray, call: Boolean) = withContext(Dispatchers.IO) {
        if (wav.isEmpty() || stopped) return@withContext
        val pcm = Wav.decode(wav)
        if (pcm.data.isEmpty()) return@withContext
        val t = track(pcm, call)
        track = t
        try {
            t.write(pcm.data, 0, pcm.data.size)
            t.play()
            untilPlayed(t, pcm.data.size / (2 * pcm.channels), pcm.rate)
        } finally {
            track = null
            runCatching { t.stop() }
            t.release()
        }
    }

    private fun track(pcm: Wav.Pcm, call: Boolean): AudioTrack {
        val usage = if (call) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_ASSISTANT
        val mask = if (pcm.channels == 2) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO
        return AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(usage).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(pcm.rate).setChannelMask(mask).build())
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(pcm.data.size)
            .build()
    }

    /** Some devices stop a few frames short of the end: the length of the audio is the deadline. */
    private suspend fun untilPlayed(t: AudioTrack, frames: Int, rate: Int) {
        val deadline = System.currentTimeMillis() + frames * 1000L / rate + END_SLACK_MS
        while (coroutineContext.isActive && !stopped && t.playbackHeadPosition < frames && System.currentTimeMillis() < deadline) {
            delay(30)
        }
    }

    private companion object {
        const val END_SLACK_MS = 600L
    }
}
