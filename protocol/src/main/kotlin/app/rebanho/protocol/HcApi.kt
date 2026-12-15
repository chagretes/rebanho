package app.rebanho.protocol

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.put
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.util.Base64

/** Typed calls on top of [HcConnection]. */
class HcApi(val conn: HcConnection) {

    suspend fun list(all: Boolean = false): List<Terminal> {
        val r = conn.call("terminal.list", buildJsonObject { if (all) put("all", true) })
        return HcJson.decodeFromJsonElement<ListResult>(r).terminals
    }

    /** The other computers this core reaches (`machine add`). */
    suspend fun machines(): List<MachineView> {
        val r = conn.call("machine.list", JsonObject(emptyMap()))
        return HcJson.decodeFromJsonElement<MachineListResult>(r).machines
    }

    suspend fun get(terminal: String): Terminal {
        val r = conn.call("terminal.get", buildJsonObject { put("terminal", terminal) })
        return HcJson.decodeFromJsonElement(Terminal.serializer(), r)
    }

    /** On a plain connection the connection then carries only notifications. */
    suspend fun subscribe(): SubscribeResult {
        val r = conn.call("events.subscribe", JsonObject(emptyMap()))
        return HcJson.decodeFromJsonElement(r)
    }

    suspend fun keys(terminal: String, keys: List<String>) {
        conn.call("terminal.keys", buildJsonObject {
            put("terminal", terminal)
            put("keys", buildJsonArray { keys.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } })
        })
    }

    /** Pastes text and presses Enter (after the person's draft or ~3 s of quiet). */
    suspend fun send(terminal: String, text: String) {
        conn.call("terminal.send", buildJsonObject {
            put("terminal", terminal)
            put("text", text)
        })
    }

    suspend fun interrupt(terminal: String) {
        conn.call("terminal.interrupt", buildJsonObject { put("terminal", terminal) })
    }

    suspend fun read(terminal: String, lines: Int = 200): String {
        val r = conn.call("terminal.read", buildJsonObject {
            put("terminal", terminal)
            put("lines", lines)
        })
        return (r as JsonObject)["text"]?.let { HcJson.decodeFromJsonElement<String>(it) } ?: ""
    }

    /** Writes a file beside the terminal (a pasted image) and returns where it landed. Types nothing. */
    suspend fun put(terminal: String, name: String, bytes: ByteArray): PutResult {
        require(bytes.size <= 8 * 1024 * 1024) { "at most 8 MB" }
        val r = conn.call("terminal.put", buildJsonObject {
            put("terminal", terminal)
            put("name", name)
            put("data", Base64.getEncoder().encodeToString(bytes))
        })
        return HcJson.decodeFromJsonElement(r)
    }

    /** Starts a terminal: [argv] as given, else [line] in the machine's shell, else just the shell. */
    suspend fun run(argv: List<String>, cwd: String? = null, name: String? = null, labels: Map<String, String> = emptyMap(), line: String? = null): Terminal {
        val r = conn.call("terminal.run", buildJsonObject {
            if (argv.isNotEmpty()) put("argv", buildJsonArray { argv.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } })
            line?.let { put("line", it) }
            cwd?.let { put("cwd", it) }
            name?.let { put("name", it) }
            if (labels.isNotEmpty()) put("labels", buildJsonObject { labels.forEach { (k, v) -> put(k, v) } })
        })
        val obj = r as JsonObject
        val record = obj["terminal"] ?: r
        return HcJson.decodeFromJsonElement(Terminal.serializer(), record)
    }

    /** Runs a program on the core's machine without a terminal; a nonzero exit is a result, not an error. */
    suspend fun exec(argv: List<String>, timeoutSeconds: Int = 30): ExecOutput {
        val r = conn.call("machine.exec", buildJsonObject {
            put("argv", buildJsonArray { argv.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } })
            put("timeout", timeoutSeconds)
        }) as JsonObject
        fun text(key: String) = r[key]?.jsonPrimitive?.contentOrNull?.let { String(Base64.getDecoder().decode(it)) } ?: ""
        return ExecOutput(r["code"]?.jsonPrimitive?.intOrNull, text("stdout"), text("stderr"))
    }

    suspend fun kill(terminal: String) {
        conn.call("terminal.kill", buildJsonObject { put("terminal", terminal) })
    }

    suspend fun rm(terminal: String) {
        conn.call("terminal.rm", buildJsonObject { put("terminal", terminal) })
    }

    suspend fun herdrAppLayout(): HerdrAppDoc? {
        val r = conn.call("doc.get", buildJsonObject { put("name", "herdr-app") })
        val doc = HcJson.decodeFromJsonElement<DocGetResult>(r)
        val value = doc.value ?: return null
        return runCatching { HcJson.decodeFromJsonElement(HerdrAppDoc.serializer(), value) }.getOrNull()
    }

    /** Opens a raw stream to a live terminal; needs a framed connection. */
    suspend fun attach(
        terminal: String,
        cols: Int,
        rows: Int,
        history: Int = 1000,
        display: Display? = null,
        sink: StreamSink,
    ): HcStream {
        check(conn.isFramed) { "attach needs a framed connection" }
        val r = conn.call("terminal.attach", buildJsonObject {
            put("terminal", terminal)
            put("cols", cols)
            put("rows", rows)
            put("history", history)
            if (display != null) put("display", HcJson.encodeToJsonElement(Display.serializer(), display))
        })
        val result = HcJson.decodeFromJsonElement<AttachResult>(r)
        val automatic = result.automaticInput && (conn.hello?.features?.contains("automatic_input") == true)
        val stream = HcStream(conn, result.channel, result.terminal, automatic)
        conn.registerSink(result.channel, stream.wrap(sink))
        return stream
    }
}

/** A live attach stream: keys out, output in (to the sink given to [HcApi.attach]). */
class HcStream internal constructor(
    private val conn: HcConnection,
    val channel: Long,
    val terminal: Terminal,
    private val automaticInput: Boolean,
) {
    @Volatile var isOpen = true
        private set

    internal fun wrap(sink: StreamSink) = object : StreamSink {
        override fun onData(bytes: ByteArray) {
            sink.onData(bytes)
            // We hand bytes straight to the emulator's queue: count them as consumed.
            if (isOpen) runCatching { conn.sendFrame(channel, FrameKind.CREDIT, FrameCodec.u32(bytes.size.toLong())) }
        }

        override fun onControl(kind: Int, payload: ByteArray) = sink.onControl(kind, payload)

        override fun onClose(reason: JsonObject?) {
            isOpen = false
            sink.onClose(reason)
        }
    }

    fun write(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size) {
        if (isOpen && length > 0) conn.sendFrame(channel, FrameKind.DATA, bytes, offset, length)
    }

    fun writeAutomatic(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size) {
        if (!isOpen || length <= 0) return
        conn.sendFrame(channel, if (automaticInput) FrameKind.AUTOMATIC_INPUT else FrameKind.DATA, bytes, offset, length)
    }

    fun resize(cols: Int, rows: Int) {
        if (isOpen) conn.sendFrame(channel, FrameKind.RESIZE, FrameCodec.size(cols, rows))
    }

    fun focus(gained: Boolean) {
        if (isOpen) conn.sendFrame(channel, FrameKind.FOCUS, byteArrayOf(if (gained) 1 else 0))
    }

    fun close() {
        if (!isOpen) return
        isOpen = false
        // The core answers with an empty CLOSE, which reaches the sink's onClose.
        runCatching { conn.sendFrame(channel, FrameKind.CLOSE, ByteArray(0)) }
    }
}

data class ExecOutput(val code: Int?, val stdout: String, val stderr: String) {
    val ok get() = code == 0
}
