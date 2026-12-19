package app.rebanho.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext
import kotlin.math.sqrt

/**
 * The microphone at 16 kHz mono 16-bit, in 20 ms frames. In a call it uses the voice-call source with
 * the echo canceller on, so it doesn't hear the answer coming out of the speaker.
 */
class Mic(private val call: Boolean) {
    /** One frame: little-endian PCM bytes and its loudness (RMS, 0..1). */
    class Frame(val pcm: ByteArray, val rms: Float)

    /** Reads until the coroutine is cancelled or [onFrame] returns false. Throws when the mic fails. */
    suspend fun read(onFrame: (Frame) -> Boolean) {
        val record = open()
        val effects = if (call) enableEffects(record.audioSessionId) else emptyList()
        try {
            start(record)
            pump(record, onFrame)
        } finally {
            runCatching { record.stop() }
            record.release()
            effects.forEach { runCatching { it.release() } }
        }
    }

    @SuppressLint("MissingPermission") // callers ask for RECORD_AUDIO first
    private fun open(): AudioRecord {
        val source = if (call) MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.VOICE_RECOGNITION
        val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        return AudioRecord(source, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, RATE))
    }

    /** Another app holding the mic (or no permission) fails here, not as an endless empty read. */
    private fun start(record: AudioRecord) {
        if (record.state != AudioRecord.STATE_INITIALIZED) throw java.io.IOException("microphone unavailable")
        record.startRecording()
        if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) throw java.io.IOException("microphone busy")
    }

    private suspend fun pump(record: AudioRecord, onFrame: (Frame) -> Boolean) {
        val samples = ShortArray(FRAME)
        var empty = 0
        do {
            coroutineContext.ensureActive()
            val n = record.read(samples, 0, FRAME)
            if (n < 0) throw java.io.IOException("microphone error $n")
            // Some devices return nothing once the audio policy takes the mic away.
            empty = if (n == 0) empty + 1 else 0
            if (empty > MAX_EMPTY_READS) throw java.io.IOException("microphone stopped")
        } while (n == 0 || onFrame(frame(samples, n)))
    }

    /**
     * Echo canceller and noise suppressor on. Gain control stays off: it pulled distant voices and
     * background talk up to the person's own level, and they were heard (and sent) as speech.
     */
    private fun enableEffects(session: Int) = listOfNotNull(
        if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(session) else null,
        if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(session) else null,
    ).onEach { runCatching { it.enabled = true } } + listOfNotNull(
        if (AutomaticGainControl.isAvailable()) AutomaticGainControl.create(session) else null,
    ).onEach { runCatching { it.enabled = false } }

    private fun frame(samples: ShortArray, n: Int): Frame {
        val bytes = ByteArray(2 * n)
        var sum = 0.0
        for (i in 0 until n) {
            val s = samples[i].toInt()
            bytes[2 * i] = (s and 0xff).toByte()
            bytes[2 * i + 1] = (s shr 8).toByte()
            val f = s / 32768.0
            sum += f * f
        }
        return Frame(bytes, sqrt(sum / n).toFloat())
    }

    companion object {
        const val RATE = 16_000
        const val FRAME = RATE / 50
        const val FRAME_MS = 20
        private const val MAX_EMPTY_READS = 50
    }
}
