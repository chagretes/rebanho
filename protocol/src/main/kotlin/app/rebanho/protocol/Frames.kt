package app.rebanho.protocol

import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Frame kinds of herdr-core's framed mode: `[channel u32 LE][kind u8][len u32 LE][payload]`. */
object FrameKind {
    const val DATA = 0
    const val CREDIT = 1
    const val CLOSE = 2
    const val RESIZE = 3
    const val FOCUS = 4
    const val FACTS = 5
    const val AUTOMATIC_INPUT = 6
    const val SIZE_CONTROL = 7
}

class Frame(val channel: Long, val kind: Int, val payload: ByteArray) {
    override fun toString() = "Frame(ch=$channel, kind=$kind, len=${payload.size})"
}

object FrameCodec {
    const val HEADER = 9
    const val MAX_PAYLOAD = 16 * 1024 * 1024

    fun encode(channel: Long, kind: Int, payload: ByteArray, offset: Int = 0, length: Int = payload.size): ByteArray {
        require(length <= MAX_PAYLOAD) { "payload too big: $length" }
        val buf = ByteBuffer.allocate(HEADER + length).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(channel.toInt())
        buf.put(kind.toByte())
        buf.putInt(length)
        buf.put(payload, offset, length)
        return buf.array()
    }

    fun write(out: OutputStream, channel: Long, kind: Int, payload: ByteArray, offset: Int = 0, length: Int = payload.size) {
        out.write(encode(channel, kind, payload, offset, length))
    }

    /** Reads one frame, or null at a clean end of stream. */
    fun read(input: InputStream): Frame? {
        val header = ByteArray(HEADER)
        if (!readFully(input, header, allowCleanEof = true)) return null
        val bb = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        val channel = bb.getInt().toLong() and 0xFFFFFFFFL
        val kind = bb.get().toInt() and 0xFF
        val len = bb.getInt()
        if (len < 0 || len > MAX_PAYLOAD) throw IllegalStateException("bad frame length $len")
        val payload = ByteArray(len)
        readFully(input, payload, allowCleanEof = false)
        return Frame(channel, kind, payload)
    }

    private fun readFully(input: InputStream, buf: ByteArray, allowCleanEof: Boolean): Boolean {
        var off = 0
        while (off < buf.size) {
            val n = input.read(buf, off, buf.size - off)
            if (n < 0) {
                if (off == 0 && allowCleanEof) return false
                throw EOFException("stream ended inside a frame")
            }
            off += n
        }
        return true
    }

    fun u32(value: Long): ByteArray =
        ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value.toInt()).array()

    fun size(cols: Int, rows: Int): ByteArray =
        ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putShort(cols.toShort()).putShort(rows.toShort()).array()

    fun readSize(payload: ByteArray): Pair<Int, Int> {
        val bb = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        val cols = bb.getShort().toInt() and 0xFFFF
        val rows = bb.getShort().toInt() and 0xFFFF
        return cols to rows
    }
}
