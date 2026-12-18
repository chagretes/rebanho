package app.rebanho.voice

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Just enough WAV for 16-bit PCM: what the phone records and what Kokoro answers with. */
object Wav {
    class Pcm(val rate: Int, val channels: Int, val data: ByteArray)

    fun encode(pcm: ByteArray, rate: Int): ByteArray {
        val b = ByteBuffer.allocate(44 + pcm.size).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + pcm.size).put("WAVE".toByteArray())
        b.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
        b.put("data".toByteArray()).putInt(pcm.size).put(pcm)
        return b.array()
    }

    /** Walks the chunks (a writer may add some before `data`). Only mono or stereo 16-bit PCM. */
    fun decode(wav: ByteArray): Pcm {
        val b = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        require(wav.size >= 12 && String(wav, 0, 4) == "RIFF" && String(wav, 8, 4) == "WAVE") { "not a WAV" }
        var pos = 12
        var rate = 0
        var channels = 0
        while (pos + 8 <= wav.size) {
            val id = String(wav, pos, 4)
            val size = b.getInt(pos + 4).toLong() and 0xffffffffL // unsigned; 0xFFFFFFFF means "to the end"
            val body = pos + 8
            when (id) {
                "fmt " -> {
                    require(size >= 16 && body + 16 <= wav.size) { "short fmt chunk" }
                    require(b.getShort(body).toInt() == 1 && b.getShort(body + 14).toInt() == 16) { "not 16-bit PCM" }
                    channels = b.getShort(body + 2).toInt()
                    rate = b.getInt(body + 4)
                    require(channels in 1..2 && rate > 0) { "unsupported format" }
                }
                "data" -> {
                    require(rate > 0) { "no fmt chunk" }
                    val available = minOf(wav.size.toLong(), body + size).toInt() - body
                    val whole = available - available % (2 * channels) // a cut last frame would upset AudioTrack
                    return Pcm(rate, channels, wav.copyOfRange(body, body + whole))
                }
            }
            val next = body + size + (size and 1)
            require(next > pos && next <= Int.MAX_VALUE) { "bad chunk size" }
            pos = next.toInt()
        }
        throw IllegalArgumentException("no data chunk")
    }
}
