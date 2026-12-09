package app.rebanho.protocol

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** Receives one attach stream's frames, on the connection's reader thread. */
interface StreamSink {
    fun onData(bytes: ByteArray)
    fun onControl(kind: Int, payload: ByteArray) {}
    /** The stream is over: `reason` is the core's JSON (exited, killed, ...) or null when the line dropped. */
    fun onClose(reason: JsonObject?)
}

/**
 * One connection to herdr-core, over any byte pipe: `hc connect` on a local process, or the same
 * command over an SSH exec channel. Starts in plain mode (JSON-RPC, one message per line); [connect]
 * with `framed = true` switches to framed mode for attach streams.
 */
class HcConnection(
    rawInput: InputStream,
    private val output: OutputStream,
    private val name: String = "hc",
    private val onClosed: (Throwable?) -> Unit = {},
) : Closeable {
    private val input = BufferedInputStream(rawInput, 64 * 1024)
    private val nextId = AtomicLong(1)
    private val pending = ConcurrentHashMap<Long, CompletableDeferred<JsonElement>>()
    private val sinks = ConcurrentHashMap<Long, StreamSink>()
    private val early = ConcurrentHashMap<Long, MutableList<Frame>>()
    private val _notifications = MutableSharedFlow<Notification>(extraBufferCapacity = 4096)
    private val closedFlag = AtomicBoolean(false)
    private val writeLock = Any()

    @Volatile private var framedOut = false
    @Volatile private var framedIn = false
    @Volatile private var helloId = -1L
    @Volatile private var helloWantsFramed = false

    val notifications: SharedFlow<Notification> = _notifications.asSharedFlow()
    val closed = CompletableDeferred<Throwable?>()
    var hello: HelloResult? = null
        private set
    val isFramed get() = framedOut

    private val reader = Thread({ readLoop() }, "$name-reader").apply { isDaemon = true }

    /** Starts reading and says hello. Must be the first call. */
    suspend fun connect(framed: Boolean): HelloResult {
        reader.start()
        val id = nextId.getAndIncrement()
        helloId = id
        helloWantsFramed = framed
        val params = buildJsonObject {
            put("generation", 1)
            if (framed) put("framed", true)
        }
        val result = callWithId(id, "hello", params)
        val parsed = HcJson.decodeFromJsonElement(HelloResult.serializer(), result)
        if (framed) {
            if (!parsed.framed) throw IllegalStateException("core refused framed mode")
            framedOut = true
        }
        hello = parsed
        return parsed
    }

    suspend fun call(method: String, params: JsonObject = JsonObject(emptyMap())): JsonElement =
        callWithId(nextId.getAndIncrement(), method, params)

    private suspend fun callWithId(id: Long, method: String, params: JsonObject): JsonElement {
        if (closedFlag.get()) throw java.io.IOException("$name: connection closed")
        val deferred = CompletableDeferred<JsonElement>()
        pending[id] = deferred
        val msg = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id)
            put("method", method)
            put("params", params)
        }
        try {
            sendJson(msg)
        } catch (e: Exception) {
            pending.remove(id)
            throw e
        }
        return try {
            deferred.await()
        } finally {
            pending.remove(id)
        }
    }

    private fun sendJson(msg: JsonObject) {
        val bytes = HcJson.encodeToString(JsonObject.serializer(), msg).toByteArray(Charsets.UTF_8)
        synchronized(writeLock) {
            if (framedOut) {
                FrameCodec.write(output, 0, FrameKind.DATA, bytes)
            } else {
                output.write(bytes)
                output.write('\n'.code)
            }
            output.flush()
        }
    }

    /** Sends one frame on a stream channel (framed mode only). */
    fun sendFrame(channel: Long, kind: Int, payload: ByteArray, offset: Int = 0, length: Int = payload.size) {
        check(framedOut) { "not framed" }
        if (closedFlag.get()) return
        synchronized(writeLock) {
            FrameCodec.write(output, channel, kind, payload, offset, length)
            output.flush()
        }
    }

    /** Routes a stream's frames to [sink], including any that arrived before it was registered. */
    fun registerSink(channel: Long, sink: StreamSink) {
        val buffered: List<Frame>?
        synchronized(early) {
            sinks[channel] = sink
            buffered = early.remove(channel)
        }
        buffered?.forEach { dispatchStream(sink, it) }
    }

    fun unregisterSink(channel: Long) {
        sinks.remove(channel)
    }

    // ---- reading ----

    private fun readLoop() {
        var failure: Throwable? = null
        try {
            while (!closedFlag.get()) {
                if (framedIn) {
                    val frame = FrameCodec.read(input) ?: break
                    onFrame(frame)
                } else {
                    val line = readLine() ?: break
                    if (line.isBlank()) continue
                    onJson(line)
                }
            }
        } catch (t: Throwable) {
            if (!closedFlag.get()) failure = t
        } finally {
            shutdown(failure)
        }
    }

    private fun readLine(): String? {
        val buf = ByteArrayOutputStream(256)
        while (true) {
            val b = input.read()
            if (b < 0) return if (buf.size() == 0) null else buf.toString(Charsets.UTF_8.name())
            if (b == '\n'.code) return buf.toString(Charsets.UTF_8.name())
            buf.write(b)
        }
    }

    private fun onFrame(frame: Frame) {
        if (frame.channel == 0L) {
            if (frame.kind == FrameKind.DATA) onJson(String(frame.payload, Charsets.UTF_8))
            return
        }
        val sink: StreamSink?
        synchronized(early) {
            sink = sinks[frame.channel]
            if (sink == null) early.getOrPut(frame.channel) { mutableListOf() } += frame
        }
        if (sink != null) dispatchStream(sink, frame)
    }

    private fun dispatchStream(sink: StreamSink, frame: Frame) {
        when (frame.kind) {
            FrameKind.DATA -> sink.onData(frame.payload)
            FrameKind.CLOSE -> {
                sinks.remove(frame.channel)
                val reason = if (frame.payload.isEmpty()) JsonObject(emptyMap()) else runCatching {
                    HcJson.parseToJsonElement(String(frame.payload, Charsets.UTF_8)).jsonObject
                }.getOrNull()
                sink.onClose(reason)
            }
            else -> sink.onControl(frame.kind, frame.payload)
        }
    }

    private fun onJson(text: String) {
        val msg = runCatching { HcJson.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
        val id = (msg["id"] as? JsonPrimitive)?.longOrNull
        val method = (msg["method"] as? JsonPrimitive)?.contentOrNull
        when {
            id != null && method == null -> {
                if (id == helloId && helloWantsFramed && msg["result"] != null) {
                    // Everything after the hello reply is framed.
                    framedIn = true
                }
                val deferred = pending[id] ?: return
                val error = msg["error"]
                if (error != null && error !is JsonNull) {
                    val e = error.jsonObject
                    val data = e["data"] as? JsonObject
                    deferred.completeExceptionally(
                        HcException(
                            code = e["code"]?.jsonPrimitive?.intOrNull ?: -1,
                            message = e["message"]?.jsonPrimitive?.contentOrNull ?: "error",
                            kind = data?.get("kind")?.jsonPrimitive?.contentOrNull,
                            hint = data?.get("hint")?.jsonPrimitive?.contentOrNull,
                        )
                    )
                } else {
                    deferred.complete(msg["result"] ?: JsonNull)
                }
            }
            method != null && id == null -> {
                val params = msg["params"] as? JsonObject ?: JsonObject(emptyMap())
                _notifications.tryEmit(Notification(method, params))
            }
            method != null && id != null -> {
                // The core calling us (only cores dialing cores do this). Refuse politely.
                runCatching {
                    sendJson(buildJsonObject {
                        put("jsonrpc", "2.0")
                        put("id", id)
                        put("error", buildJsonObject {
                            put("code", -32601)
                            put("message", "method not found")
                        })
                    })
                }
            }
        }
    }

    private fun shutdown(failure: Throwable?) {
        if (!closedFlag.compareAndSet(false, true)) return
        val err = failure ?: java.io.IOException("$name: connection closed")
        pending.values.forEach { it.completeExceptionally(err) }
        pending.clear()
        sinks.values.forEach { runCatching { it.onClose(null) } }
        sinks.clear()
        runCatching { input.close() }
        runCatching { output.close() }
        closed.complete(failure)
        onClosed(failure)
    }

    override fun close() {
        shutdown(null)
    }
}
