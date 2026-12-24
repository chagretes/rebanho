package app.rebanho.term

import android.util.Log
import app.rebanho.L10n
import app.rebanho.R
import app.rebanho.data.Connection
import app.rebanho.data.describeSshMessage
import app.rebanho.protocol.HcStream
import app.rebanho.protocol.StreamSink
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * One terminal on screen: a local emulator fed by a herdr-core attach stream. Made per
 * (terminal, connection generation): when the line drops, the screen makes a new one, and the
 * core's first paint redraws everything.
 */
class RemoteTerminal(
    val address: String,
    private val connection: Connection,
    client: TerminalSessionClient,
    private val scope: CoroutineScope,
    private val history: Int = 2000,
) {
    sealed interface State {
        data object Waiting : State
        data object Attaching : State
        data object Live : State
        data class Ended(val message: String, val lineDropped: Boolean) : State
    }

    private val _state = MutableStateFlow<State>(State.Waiting)
    val state: StateFlow<State> = _state

    @Volatile private var stream: HcStream? = null

    /** Everything sent to the core goes through one queue, so keys never overtake each other. */
    private sealed interface Out {
        class Keys(val bytes: ByteArray, val automatic: Boolean) : Out
        class Resize(val cols: Int, val rows: Int) : Out
        class Focus(val gained: Boolean) : Out
    }
    private val outbox = Channel<Out>(Channel.UNLIMITED)
    private val sender = scope.launch(Dispatchers.IO) {
        for (item in outbox) {
            val s = stream ?: continue
            runCatching {
                when (item) {
                    is Out.Keys -> if (item.automatic) s.writeAutomatic(item.bytes) else s.write(item.bytes)
                    is Out.Resize -> s.resize(item.cols, item.rows)
                    is Out.Focus -> s.focus(item.gained)
                }
            }
        }
    }
    @Volatile private var attachRequested = false
    /** Let go on purpose (see [detach]): the stream closing then isn't news. */
    @Volatile private var detached = false
    @Volatile private var lastSize: Pair<Int, Int>? = null

    val session: TerminalSession = TerminalSession(object : TerminalSession.Transport {
        override fun write(data: ByteArray, offset: Int, count: Int) {
            if (stream == null) return
            outbox.trySend(Out.Keys(data.copyOfRange(offset, offset + count), automatic = false))
        }

        override fun writeAutomatic(data: ByteArray, offset: Int, count: Int) {
            if (stream == null) return
            outbox.trySend(Out.Keys(data.copyOfRange(offset, offset + count), automatic = true))
        }

        override fun resize(columns: Int, rows: Int) {
            if (columns <= 0 || rows <= 0) return
            lastSize = columns to rows
            if (stream != null) {
                outbox.trySend(Out.Resize(columns, rows))
            } else if (!attachRequested) {
                attachRequested = true
                attach(columns, rows)
            }
        }
    }, 5000, client)

    private fun attach(cols: Int, rows: Int) {
        _state.value = State.Attaching
        scope.launch(Dispatchers.IO) {
            try {
                val s = connection.api.attach(address, cols, rows, history = history, sink = object : StreamSink {
                    override fun onData(bytes: ByteArray) {
                        session.feed(bytes, 0, bytes.size)
                    }

                    override fun onClose(reason: JsonObject?) {
                        stream = null
                        if (detached) return
                        if (reason == null) {
                            val dropped = L10n.str(R.string.core_terminal_line_dropped)
                            _state.value = State.Ended(dropped, lineDropped = true)
                            session.markClosed(0, dropped)
                        } else {
                            val why = reason["reason"]?.jsonPrimitive?.contentOrNull
                            val code = reason["exit_code"]?.jsonPrimitive?.intOrNull
                            val text = when (why) {
                                null -> L10n.str(R.string.core_terminal_disconnected)
                                "exited" -> if (code != null) L10n.str(R.string.core_terminal_exited_code, code)
                                    else L10n.str(R.string.core_terminal_exited)
                                "killed" -> L10n.str(R.string.core_terminal_killed)
                                else -> why
                            }
                            // Kept terminals restart as a shell: the screen reattaches on `restarted`.
                            _state.value = State.Ended(text, lineDropped = why == null)
                            session.markClosed(code ?: 0, text)
                        }
                    }
                })
                if (detached) { runCatching { s.close() }; return@launch }
                stream = s
                // The view may have changed size while we waited.
                lastSize?.let { (c, r) -> if (c != cols || r != rows) s.resize(c, r) }
                s.focus(true)
                _state.value = State.Live
            } catch (e: Exception) {
                Log.w("Rebanho", "attach $address failed", e)
                _state.value = State.Ended(e.message?.let(::describeSshMessage) ?: L10n.str(R.string.core_terminal_open_failed), lineDropped = false)
                session.markClosed(1, e.message?.let(::describeSshMessage) ?: L10n.str(R.string.core_terminal_error))
            }
        }
    }

    fun focus(gained: Boolean) {
        outbox.trySend(Out.Focus(gained))
    }

    /** Pastes text the way a terminal does (bracketed when the program asked for it). */
    fun paste(text: String) {
        session.emulator?.paste(text)
    }

    /**
     * Stops the stream while the app is off screen: an agent's screen keeps changing (a spinner,
     * a timer), and every change would come over the network and be drawn for nobody. The screen
     * makes a new one when the app comes back, and the core's first paint brings it up to date.
     */
    fun detach() {
        detached = true
        val s = stream
        stream = null
        if (s != null) scope.launch(Dispatchers.IO) { runCatching { s.close() } }
    }

    fun close() {
        val s = stream
        stream = null
        session.finishIfRunning()
        outbox.close()
        sender.cancel()
        if (s != null) scope.launch(Dispatchers.IO) { runCatching { s.close() } }
    }
}
