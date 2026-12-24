package app.rebanho.data

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * Messages that wait for an agent to finish: each goes in (herdr's `send`) once the agent is done
 * or idle after the previous one, so a list of tasks runs one after the other while the phone is
 * in a pocket. Kept on the phone (survives the app closing) and sent while a computer is connected.
 */
class SendQueue(context: Context, private val repo: HerdrRepository, private val scope: CoroutineScope) {
    private val prefs = context.getSharedPreferences("queue", Context.MODE_PRIVATE)
    private val _items = MutableStateFlow(load())
    /** What waits, by [termKey], oldest first. */
    val items: StateFlow<Map<String, List<String>>> = _items.asStateFlow()

    /** After a send: when, the agent's turn then, and whether it has started working on it since. */
    private class Sent(val at: Long, val turn: Long, var started: Boolean = false)
    private val sent = HashMap<String, Sent>()
    private val sending = HashSet<String>()

    init {
        scope.launch { repo.herd.collect { tick(it) } }
        // An agent that never reports working (or a missed event) still gets the next one in time.
        // Only while something waits: an empty queue never wakes the phone.
        scope.launch {
            _items.map { it.isNotEmpty() }.distinctUntilChanged().collectLatest { waiting ->
                while (waiting) { delay(15_000); tick(repo.herd.value) }
            }
        }
    }

    fun add(key: String, text: String) {
        val t = text.trim().ifEmpty { return }
        update { it + (key to (it[key].orEmpty() + t)) }
        tick(repo.herd.value)
    }

    fun remove(key: String, index: Int) = update { m ->
        val rest = m[key].orEmpty().filterIndexed { i, _ -> i != index }
        if (rest.isEmpty()) m - key else m + (key to rest)
    }

    private fun update(f: (Map<String, List<String>>) -> Map<String, List<String>>) {
        val next = f(_items.value)
        _items.value = next
        save(next)
    }

    private fun tick(h: Herd) {
        val now = System.currentTimeMillis()
        for ((key, list) in _items.value) {
            if (list.isEmpty() || key in sending) continue
            val (m, t) = h.find(key) ?: continue
            val api = m.connection?.api ?: continue
            val word = t.statusWord
            val last = sent[key]
            if (last != null && (word == "working" || t.turn != last.turn)) last.started = true
            val free = word == "done" || word == "idle" || word == null
            // Done after what we sent (or quiet for a while: it may never say "working").
            val ready = free && (last == null || last.started || now - last.at > SETTLE_MS)
            if (!ready) continue
            sending += key
            val text = list.first()
            // Bookkeeping stays on the main thread, like tick(); only the send goes out on IO.
            scope.launch {
                try {
                    kotlinx.coroutines.withContext(Dispatchers.IO) { api.send(t.address, text) }
                    sent[key] = Sent(System.currentTimeMillis(), t.turn)
                    update { mm ->
                        val l = mm[key] ?: return@update mm
                        if (l.firstOrNull() != text) mm else l.drop(1).let { r -> if (r.isEmpty()) mm - key else mm + (key to r) }
                    }
                } catch (e: Exception) {
                    Log.w("Rebanho", "queue send", e)
                } finally {
                    sending -= key
                }
            }
        }
        sent.keys.retainAll(_items.value.keys + sent.filterValues { now - it.at < 10 * 60_000 }.keys)
    }

    private fun load(): Map<String, List<String>> = runCatching {
        val o = JSONObject(prefs.getString("items", "{}") ?: "{}")
        o.keys().asSequence().associateWith { k -> o.getJSONArray(k).let { a -> (0 until a.length()).map { a.getString(it) } } }
            .filterValues { it.isNotEmpty() }
    }.getOrDefault(emptyMap())

    private fun save(m: Map<String, List<String>>) {
        val o = JSONObject()
        m.forEach { (k, v) -> o.put(k, JSONArray(v)) }
        prefs.edit().putString("items", o.toString()).apply()
    }

    companion object {
        /** Sent but never seen working: after this long idle, it took it (a quick answer) or never will. */
        const val SETTLE_MS = 45_000L
    }
}
