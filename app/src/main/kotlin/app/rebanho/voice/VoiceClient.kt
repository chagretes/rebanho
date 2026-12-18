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

/**
 * A voice turn is a call to the Mac's voice mod (`"voice": true` in mod.json) on the SSH link the app
 * already has: the audio goes in the mod's JSON request, the answer comes back in its reply.
 */
class VoiceClient(private val ssh: SshLink, private val mod: ModInfo) {
    /** [lang] is what the person speaks, `pt` or `en`: the Mac doesn't guess it. */
    suspend fun turn(terminal: String, wav: ByteArray, lang: String): VoiceReply {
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
    suspend fun watch(terminal: String, cursor: Long?, lang: String): Watch {
        val reply = runInterruptible(Dispatchers.IO) {
            ModHost.call(ssh, mod, request("voice.watch", terminal, null, lang, cursor), timeoutMs = WATCH_TIMEOUT_MS)
        }
        reply.str("error")?.let { throw java.io.IOException(it) }
        val next = (reply["cursor"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toLongOrNull()
        return Watch(next, reply.obj("voice")?.let { VoiceReply.from(reply) })
    }

    /** Loads the models on the Mac while the person is still speaking. Failures don't matter here. */
    suspend fun warm(terminal: String) = withContext(Dispatchers.IO) {
        runCatching { ModHost.call(ssh, mod, request("voice.warm", terminal, null, null), timeoutMs = WARM_TIMEOUT_MS) }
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
    }
}
