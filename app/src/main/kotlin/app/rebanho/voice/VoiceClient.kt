package app.rebanho.voice

import app.rebanho.mods.ModHost
import app.rebanho.mods.ModInfo
import app.rebanho.mods.obj
import app.rebanho.mods.str
import app.rebanho.ssh.SshLink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.util.Base64

/** One answer from the Mac: what it heard, the spoken short part (and its audio), the full text. */
class VoiceReply(
    val transcript: String,
    val status: String,
    val short: String,
    val full: String,
    val audio: ByteArray,
) {
    companion object {
        /** The voice mod's reply: `{"voice": {...}}`, or `{"error": "..."}`. */
        fun from(reply: JsonObject): VoiceReply {
            reply.str("error")?.let { throw java.io.IOException(it) }
            val v = reply.obj("voice") ?: throw java.io.IOException("no voice in the reply")
            return VoiceReply(
                transcript = v.str("transcript").orEmpty(),
                status = v.str("status").orEmpty(),
                short = v.str("short").orEmpty(),
                full = v.str("full").orEmpty(),
                audio = v.str("audio")?.takeIf { it.isNotEmpty() }?.let { Base64.getMimeDecoder().decode(it) } ?: ByteArray(0),
            )
        }
    }
}

/** What the voice engine needs for a terminal: the Mac's mod for its own terminals, [RelayVoice] for others. */
interface VoiceTurns {
    suspend fun turn(terminal: String, wav: ByteArray, lang: String): VoiceReply
    suspend fun watch(terminal: String, cursor: Long?, lang: String): VoiceClient.Watch
    suspend fun warm(terminal: String): Any?
}

/** The two halves of a turn a voice mod does for an agent on another computer ([RelayVoice]). */
interface VoiceHalves {
    /** A [VoiceClient.Heard] to send the agent, or the [VoiceReply] that ends the turn here. */
    suspend fun hear(wav: ByteArray, lang: String): Any
    suspend fun answer(heard: VoiceClient.Heard, status: String, screen: String, message: String?, lang: String): VoiceReply
    suspend fun warm(terminal: String): Any?
}

/**
 * A voice turn is a call to the Mac's voice mod (`"voice": true` in mod.json) on the SSH link the app
 * already has: the audio goes in the mod's JSON request, the answer comes back in its reply.
 */
class VoiceClient(private val ssh: SshLink, private val mod: ModInfo) : VoiceTurns, VoiceHalves {
    /** [lang] is what the person speaks, `pt` or `en`: the Mac doesn't guess it. */
    override suspend fun turn(terminal: String, wav: ByteArray, lang: String): VoiceReply {
        // Interruptible: hanging up interrupts the blocking SSH read, which closes the channel, and the Mac
        // ends the turn's process (SIGHUP). Nobody waits for it.
        val reply = runInterruptible(Dispatchers.IO) {
            ModHost.call(ssh, mod, request("voice.turn", terminal, wav, lang), timeoutMs = TURN_TIMEOUT_MS)
        }
        return VoiceReply.from(reply)
    }

    /** What [watch] found: news to speak (or none) and where to look from next time. */
    class Watch(val cursor: Long?, val news: VoiceReply?)

    /**
     * Waits (on the Mac, up to ~25 s) for news the agent sends on its own during a call. [cursor] null:
     * from now on. Interruptible like a turn: hanging up ends it at once.
     */
    override suspend fun watch(terminal: String, cursor: Long?, lang: String): Watch {
        val reply = runInterruptible(Dispatchers.IO) {
            ModHost.call(ssh, mod, request("voice.watch", terminal, null, lang, cursor), timeoutMs = WATCH_TIMEOUT_MS)
        }
        reply.str("error")?.let { throw java.io.IOException(it) }
        val next = (reply["cursor"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toLongOrNull()
        return Watch(next, reply.obj("voice")?.let { VoiceReply.from(reply) })
    }

    /** Loads the models on the Mac while the person is still speaking. Failures don't matter here. */
    override suspend fun warm(terminal: String): Any? = withContext(Dispatchers.IO) {
        runCatching { ModHost.call(ssh, mod, request("voice.warm", terminal, null, null), timeoutMs = WARM_TIMEOUT_MS) }
    }

    /** What to send an agent on another computer: the prompt, and where its answer starts on the screen. */
    class Heard(val transcript: String, val prompt: String, val anchor: String, val marker: String)

    /** `voice.hear`: only the hearing half of a turn ([RelayVoice]). A reply means the turn ends here. */
    override suspend fun hear(wav: ByteArray, lang: String): Any {
        val reply = runInterruptible(Dispatchers.IO) {
            ModHost.call(ssh, mod, action("voice.hear") {
                put("lang", lang)
                put("audio", Base64.getEncoder().encodeToString(wav))
            }, timeoutMs = WARM_TIMEOUT_MS)
        }
        reply.str("error")?.let { throw java.io.IOException(it) }
        val h = reply.obj("heard") ?: return VoiceReply.from(reply)
        return Heard(h.str("transcript").orEmpty(), h.str("prompt").orEmpty(), h.str("anchor").orEmpty(), h.str("marker").orEmpty())
    }

    /** `voice.answer`: the agent's [screen] there, said like a turn's answer. */
    override suspend fun answer(heard: Heard, status: String, screen: String, message: String?, lang: String): VoiceReply {
        val reply = runInterruptible(Dispatchers.IO) {
            ModHost.call(ssh, mod, action("voice.answer") {
                put("lang", lang)
                put("status", status)
                put("screen", screen)
                put("anchor", heard.anchor)
                put("marker", heard.marker)
                put("transcript", heard.transcript)
                if (message != null) put("message", message)
            }, timeoutMs = WARM_TIMEOUT_MS)
        }
        return VoiceReply.from(reply)
    }

    private fun action(name: String, args: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit): JsonObject = buildJsonObject {
        putJsonObject("action") {
            put("name", name)
            putJsonObject("args", args)
        }
    }

    private fun request(action: String, terminal: String, wav: ByteArray?, lang: String?, cursor: Long? = null): JsonObject = buildJsonObject {
        put("terminal", terminal)
        putJsonObject("action") {
            put("name", action)
            putJsonObject("args") {
                put("terminal", terminal)
                if (lang != null) put("lang", lang)
                if (cursor != null) put("cursor", cursor)
                if (wav != null) put("audio", Base64.getEncoder().encodeToString(wav))
            }
        }
    }

    companion object {
        /** The Mac waits up to 9 minutes for the agent; this covers that plus speech both ways. */
        private const val TURN_TIMEOUT_MS = 11 * 60_000L
        private const val WARM_TIMEOUT_MS = 3 * 60_000L
        private const val WATCH_TIMEOUT_MS = 90_000L

        fun of(ssh: SshLink?, mods: List<ModInfo>?): VoiceClient? {
            val mod = mods?.firstOrNull { it.voice } ?: return null
            return ssh?.let { VoiceClient(it, mod) }
        }

        /**
         * Voice for a terminal of [server]: its own voice mod, else the first connected computer's that
         * has one, relaying ([RelayVoice]). Null: no connected computer has a voice mod.
         */
        fun forServer(herd: app.rebanho.data.Herd, server: String?): VoiceTurns? {
            val here = herd.machine(server) ?: return null
            of(here.connection?.ssh, here.mods)?.let { return it }
            val api = here.connection?.api ?: return null
            val voice = voiceMachine(herd, server) ?: return null
            return of(voice.connection?.ssh, voice.mods)?.let { RelayVoice(it, api) }
        }

        /** The computer whose voice mod a terminal of [server] uses: its own, else another connected one. */
        fun voiceMachine(herd: app.rebanho.data.Herd, server: String?): app.rebanho.data.Machine? {
            fun ok(m: app.rebanho.data.Machine) = m.connection != null && m.mods.any { it.voice }
            herd.machine(server)?.takeIf(::ok)?.let { return it }
            return herd.connected.firstOrNull(::ok)
        }
    }
}
