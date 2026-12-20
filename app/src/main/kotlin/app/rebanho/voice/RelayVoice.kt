package app.rebanho.voice

import app.rebanho.protocol.HcApi
import kotlinx.coroutines.delay

/**
 * Voice for an agent on a computer without a voice mod: [voice] (another computer's mod) hears and
 * speaks, and the app does the middle over that computer's own link ([target]): it sends the prompt,
 * follows the agent's state until its turn ends, and reads the screen. The wake word and news need hc
 * where the mod is, so they're off here; one turn and calls work as usual.
 */
class RelayVoice(private val voice: VoiceHalves, private val target: HcApi) : VoiceTurns {
    override suspend fun turn(terminal: String, wav: ByteArray, lang: String): VoiceReply {
        val heard = voice.hear(wav, lang)
        if (heard is VoiceReply) return heard
        heard as VoiceClient.Heard
        val before = target.get(terminal)
        val refused = runCatching { target.send(terminal, heard.prompt) }.exceptionOrNull()
        if (refused != null) {
            // An agent asking for permission refuses what's typed to it: say so, like a turn there would.
            if (refused.message.orEmpty().contains("block", ignoreCase = true)) return voice.answer(heard, "blocked", "", refused.message, lang)
            throw refused
        }
        val (status, message) = follow(terminal, before.turn)
        val screen = runCatching { target.read(terminal, SCREEN_LINES) }.getOrDefault("")
        return voice.answer(heard, status, screen, message, lang)
    }

    /**
     * Polls the agent until the turn that the prompt started ends: done or idle once it began (its turn
     * count moved or it was seen working), blocked or error at once. Out of time: still working.
     */
    internal suspend fun follow(terminal: String, turnBefore: Long): Pair<String, String?> {
        val started = System.currentTimeMillis()
        var began = false
        while (true) {
            delay(POLL_MS)
            val t = target.get(terminal)
            val state = t.statusWord
            val waited = System.currentTimeMillis() - started
            if (t.turn != turnBefore || state == "working") began = true
            when {
                state == "blocked" || state == "error" -> return state to t.status?.msg
                began && (state == "done" || state == "idle") -> return "done" to null
                // A program that reports no state: give it a moment and read what it printed.
                state == null && waited > NO_STATE_WAIT_MS -> return "done" to null
                // It never moved (the prompt may wait behind someone's draft): read the screen anyway.
                !began && waited > START_WAIT_MS -> return "done" to null
                waited > AGENT_WAIT_MS -> return "working" to null
            }
        }
    }

    override suspend fun watch(terminal: String, cursor: Long?, lang: String): VoiceClient.Watch {
        // No news without hc where the mod is: hold like a watching mod does, so the call doesn't spin.
        delay(WATCH_HOLD_MS)
        return VoiceClient.Watch(cursor, null)
    }

    override suspend fun warm(terminal: String): Any? = voice.warm(terminal)

    private companion object {
        const val POLL_MS = 1_000L
        const val NO_STATE_WAIT_MS = 8_000L
        const val START_WAIT_MS = 60_000L
        const val AGENT_WAIT_MS = 9 * 60_000L
        const val WATCH_HOLD_MS = 25_000L
        const val SCREEN_LINES = 400
    }
}
