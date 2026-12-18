package app.rebanho.voice

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class WavTest {
    @Test
    fun roundTrip() {
        val pcm = ByteArray(320) { it.toByte() }
        val back = Wav.decode(Wav.encode(pcm, 16_000))
        assertEquals(16_000, back.rate)
        assertEquals(1, back.channels)
        assertContentEquals(pcm, back.data)
    }

    @Test
    fun skipsExtraChunksBeforeData() {
        val plain = Wav.encode(ByteArray(8) { 7 }, 24_000)
        // RIFF/WAVE + fmt (36 bytes), then a LIST chunk, then data: what some writers produce.
        val list = "LIST".toByteArray() + byteArrayOf(4, 0, 0, 0) + "INFO".toByteArray()
        val withList = plain.copyOfRange(0, 36) + list + plain.copyOfRange(36, plain.size)
        val back = Wav.decode(withList)
        assertEquals(24_000, back.rate)
        assertContentEquals(ByteArray(8) { 7 }, back.data)
    }

    @Test
    fun streamingDataSizeMeansToTheEnd() {
        val wav = Wav.encode(ByteArray(10) { 3 }, 16_000)
        java.nio.ByteBuffer.wrap(wav).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(40, -1) // 0xFFFFFFFF
        assertContentEquals(ByteArray(10) { 3 }, Wav.decode(wav).data)
    }

    @Test
    fun badChunkSizesAndFormatsFailInsteadOfLooping() {
        val wav = Wav.encode(ByteArray(10), 16_000)
        val zeroChannels = wav.copyOf().also { java.nio.ByteBuffer.wrap(it).order(java.nio.ByteOrder.LITTLE_ENDIAN).putShort(22, 0) }
        assertFailsWith<IllegalArgumentException> { Wav.decode(zeroChannels) }
        val list = "LIST".toByteArray() + byteArrayOf(-8, -1, -1, -1) // a size that points back
        assertFailsWith<IllegalArgumentException> { Wav.decode(wav.copyOfRange(0, 36) + list + wav.copyOfRange(36, wav.size)) }
    }

    @Test
    fun rejectsWhatIsNotAWav() {
        assertFailsWith<IllegalArgumentException> { Wav.decode("hello world, not audio".toByteArray()) }
    }
}
