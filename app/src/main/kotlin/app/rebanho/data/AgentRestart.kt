package app.rebanho.data

import app.rebanho.L10n
import app.rebanho.R
import app.rebanho.protocol.HcApi
import app.rebanho.protocol.Terminal
import app.rebanho.term.Profile
import kotlinx.coroutines.delay

/**
 * Restarts a stuck agent where it was. Plain: it comes back on the same conversation (Claude Code's
 * `--continue`, Codex's `resume --last`). With a handoff: the agent first writes what it was doing to
 * a file in its folder, then a fresh conversation starts by reading it (a long one gone sluggish).
 */
object AgentRestart {
    const val HANDOFF_FILE = ".rebanho-handoff.md"

    /** The command line that brings this agent back, or null for one the app doesn't know how to resume. */
    fun resumeLine(t: Terminal, handoff: Boolean): String? {
        val start = when (Profile.of(t)) {
            Profile.CLAUDE -> "claude"
            Profile.CODEX -> "codex"
            else -> return null
        }
        if (handoff) return "$start " + app.rebanho.ssh.SshLink.quote(L10n.str(R.string.more_restart_read_handoff, HANDOFF_FILE))
        return if (start == "claude") "claude --continue" else "codex resume --last"
    }

    /**
     * Whether the terminal ends when the agent quits: it runs the agent itself (or a `sh -c` around
     * it), not an interactive shell with the agent in front.
     */
    private fun agentIsTheTerminal(t: Terminal): Boolean {
        val argv0 = t.argv.firstOrNull()?.substringAfterLast('/')?.lowercase()?.removePrefix("-").orEmpty()
        // A shell is interactive only with options alone: `sh script.sh` and `bash -c …` end with what they run.
        val interactiveShell = t.argv.isEmpty() ||
            argv0 in setOf("sh", "bash", "zsh", "fish", "nu", "dash", "ksh", "tcsh") && t.argv.drop(1).all { it.startsWith("-") && it != "-c" }
        return !interactiveShell
    }

    /**
     * Does it; returns the address of the terminal to show (a new one when the old one ended with
     * the agent). [onStep] says what it's doing, for the person waiting.
     */
    suspend fun restart(api: HcApi, t: Terminal, handoff: Boolean, onStep: (String) -> Unit = {}): String {
        val line = resumeLine(t, handoff) ?: throw java.io.IOException(L10n.str(R.string.more_restart_unknown))
        if (handoff) {
            onStep(L10n.str(R.string.more_restart_writing_handoff))
            val before = api.get(t.address)
            api.send(t.address, L10n.str(R.string.more_restart_ask_handoff, HANDOFF_FILE))
            waitForTurn(api, t.address, before.turn)
        }
        onStep(L10n.str(R.string.more_restart_restarting))
        val cwd = t.foreground?.cwd?.ifBlank { null } ?: t.cwd
        // The terminal ends with the agent: a new one in its place (same folder, name and space), then the old one goes.
        // The old one ends first: a name is unique among live terminals.
        suspend fun replace(): String {
            runCatching { api.kill(t.address) }
            delay(500)
            val fresh = api.run(emptyList(), cwd = cwd.ifBlank { null }, name = t.name, labels = t.labels, line = line)
            runCatching { api.rm(t.address) }
            return fresh.address
        }
        if (agentIsTheTerminal(t)) return replace()
        // A shell with the agent in front: quit the agent, then start it again at the prompt.
        repeat(2) { api.keys(t.address, listOf("ctrl+c")); delay(400) }
        val agentName = t.foreground?.name?.substringAfterLast('/')
        repeat(25) {
            val now = api.get(t.address)
            if (!now.isLive) return replace() // it was the agent after all
            if (now.foreground?.name?.substringAfterLast('/') != agentName) {
                api.send(t.address, line)
                return t.address
            }
            delay(400)
        }
        throw java.io.IOException(L10n.str(R.string.more_restart_wont_quit))
    }

    /** Until the agent took the message and finished it (or five minutes went by). */
    private suspend fun waitForTurn(api: HcApi, address: String, turnBefore: Long) {
        var started = false
        val until = System.currentTimeMillis() + 5 * 60_000
        while (System.currentTimeMillis() < until) {
            delay(1_500)
            val t = api.get(address)
            val word = t.statusWord
            if (word == "working" || t.turn != turnBefore) started = true
            if (word == "blocked") throw java.io.IOException(L10n.str(R.string.more_restart_blocked))
            if (started && (word == "done" || word == "idle")) return
        }
    }
}
