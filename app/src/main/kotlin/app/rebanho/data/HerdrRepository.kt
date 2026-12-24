package app.rebanho.data

import app.rebanho.L10n
import app.rebanho.R
import app.rebanho.protocol.FleetState
import app.rebanho.protocol.HcApi
import app.rebanho.protocol.SpaceView
import app.rebanho.protocol.Terminal
import app.rebanho.protocol.needsAttention
import app.rebanho.ssh.HostKeySeen
import app.rebanho.ssh.SshLink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext

sealed interface LinkState {
    data object NotConfigured : LinkState
    data object Idle : LinkState
    data class Connecting(val attempt: Int) : LinkState
    data class Connected(val coreName: String) : LinkState
    data class NeedsHostKey(val seen: HostKeySeen) : LinkState
    data class HostKeyChanged(val seen: HostKeySeen, val pinnedFingerprint: String?) : LinkState
    data class Failed(val message: String, val retryInSeconds: Int) : LinkState
    /** Gave up after a while of failing; tries again when the app comes back or on "try again". */
    data class Offline(val message: String) : LinkState
}

data class FleetUi(
    val spaces: List<SpaceView> = emptyList(),
    val terminals: List<Terminal> = emptyList(),
) {
    val attention get() = terminals.filter { it.needsAttention }
    fun find(address: String?) = terminals.firstOrNull { it.address == address }

    /** Live terminals in dashboard order, for next/previous with L1/R1. */
    val ordered get() = spaces.flatMap { it.terminals }

    /** Open agents, in the core's order: [Herd.agentRows] sorts them. */
    val agents: List<Terminal>
        get() = terminals.filter { it.isLive && it.isAgent }

    /** Where a terminal sits, as "space › tab" (the tab only when it says something). */
    fun whereOf(address: String): String? {
        for (space in spaces) for (tab in space.tabs) if (tab.terminals.any { it.address == address }) {
            val showTab = tab.id != app.rebanho.protocol.FleetLayout.OTHER_ID && (space.tabs.size > 1 && tab.name.toIntOrNull() == null)
            return if (showTab) "${space.name} › ${tab.name}" else space.name
        }
        return null
    }
}

val Terminal.isAgent: Boolean
    get() = !status?.app.isNullOrBlank() || app.rebanho.term.Profile.of(this).let {
        it == app.rebanho.term.Profile.CLAUDE || it == app.rebanho.term.Profile.CODEX || it == app.rebanho.term.Profile.AGENT
    }

private fun agentPriority(state: String?) = when (state) {
    "blocked", "error" -> 4
    "done" -> 3
    "working" -> 2
    "idle" -> 1
    else -> 0
}

/**
 * Translates the few fixed (Portuguese) messages the :protocol module's SshLink throws, which has
 * no Android resources; any other message is returned unchanged. For error text shown to the person.
 */
fun describeSshMessage(msg: String): String {
    val timedOut = Regex("""^demorou demais \((\d+)s\)$""").find(msg)
    return when {
        msg == "sem conexão" -> L10n.str(R.string.core_ssh_not_connected)
        msg == "saída grande demais" -> L10n.str(R.string.core_ssh_output_too_big)
        msg == "não deu para ler" -> L10n.str(R.string.core_ssh_read_failed)
        timedOut != null -> L10n.str(R.string.core_ssh_timed_out, timedOut.groupValues[1].toInt())
        else -> msg
    }
}

/** A connection generation: attach streams opened on it die with it. [ssh] also reads files there (images tapped in a terminal). */
class Connection(val generation: Int, val api: HcApi, val coreName: String, val ssh: SshLink)

/** An agent's state changed on [machine]: for the notifications. */
class AgentChange(val machine: Machine, val change: FleetState.Change.StatusChanged)

/**
 * A core lists the terminals of the computers it reaches as `name/t7`. When the app is also
 * connected straight to that computer, those are the same terminals twice: keep the direct ones.
 */
fun relayedTwice(machine: Machine, address: String, direct: Set<String>): Boolean {
    val name = address.substringBefore('/', "").ifEmpty { return false }
    val id = machine.remotes[name] ?: return false
    return id != machine.coreId && id in direct
}

/** Core ids of the computers connected straight now. */
fun directCores(machines: List<Machine>) =
    machines.filter { it.link is LinkState.Connected }.mapNotNullTo(HashSet()) { it.coreId }

/** [machines] without the terminals another saved server already shows directly. */
fun withoutRelayed(machines: List<Machine>): List<Machine> {
    val direct = directCores(machines)
    if (direct.isEmpty()) return machines
    return machines.map { m ->
        if (m.remotes.isEmpty()) return@map m
        val hide = { t: Terminal -> relayedTwice(m, t.address, direct) }
        if (m.fleet.terminals.none(hide)) return@map m
        val spaces = m.fleet.spaces.mapNotNull { s ->
            val tabs = s.tabs.mapNotNull { tab ->
                tab.terminals.filterNot(hide).takeIf { it.isNotEmpty() }?.let { tab.copy(terminals = it) }
            }
            tabs.takeIf { it.isNotEmpty() }?.let { s.copy(tabs = it) }
        }
        m.copy(fleet = m.fleet.copy(spaces = spaces, terminals = m.fleet.terminals.filterNot(hide)))
    }
}

/** Every saved computer at once: the dashboard shows all of them side by side. */
data class Herd(
    val machines: List<Machine> = emptyList(),
    /** When each agent's state last changed (by [termKey]), done and idle counting as one. */
    val since: Map<String, Long> = emptyMap(),
) {
    fun machine(id: String?) = machines.firstOrNull { it.id == id }

    /** The terminal behind a [termKey], with its computer. */
    fun find(key: String?): Pair<Machine, Terminal>? {
        key ?: return null
        val m = machine(keyServer(key)) ?: return null
        return m.fleet.find(keyAddress(key))?.let { m to it }
    }

    val connected get() = machines.filter { it.link is LinkState.Connected }
    val terminals get() = machines.flatMap { it.fleet.terminals }
    val attention get() = machines.sumOf { it.fleet.attention.size }

    /** Live terminals in dashboard order, computer by computer, for next/previous with L1/R1. */
    val ordered get() = machines.flatMap { m -> m.fleet.ordered.map { m.key(it) } }

    /** The agents list as rows, in the Herdr app's "priority" order (see [agentRowsOf]). */
    val agentRows: List<AgentRow> by lazy { agentRowsOf(this) }

    /** The agents list's terminals, top to bottom, each once. */
    val agents: List<Pair<Machine, Terminal>>
        get() = agentRows.map { it.machine to it.terminal }.distinctBy { (m, t) -> m.key(t) }
}

/** Where a row of the agents list sits: pinned on top, then by how urgent it is. */
enum class AgentSection { PINNED, NEEDS_YOU, DONE, WORKING, IDLE }

/** A row of the agents list: an agent ([depth] 0) or, under it, one of its helpers. */
data class AgentRow(val machine: Machine, val terminal: Terminal, val depth: Int, val section: AgentSection) {
    /** Unique in the list: a pinned helper also shows under its parent. */
    val rowKey get() = "${section.name}:${depth}:${machine.key(terminal)}"
}

val Terminal.isPinned get() = !labels["herdr.pinned"].isNullOrBlank()

/**
 * The Herdr app's agents list (its "priority" sort): pinned agents first; then the most urgent
 * (blocked, done, working, idle), a parent counting its helpers' states; then the one whose
 * state changed last, done and idle counting as one ([Herd.since]); then the newest. Helpers go
 * under their parent instead of in rows of their own, unless they're pinned.
 */
fun agentRowsOf(h: Herd): List<AgentRow> {
    class Top(val m: Machine, val t: Terminal, val urgency: Int, val since: Long, val kids: List<Pair<Terminal, Int>>)
    val tops = ArrayList<Top>()
    for (m in h.machines) {
        val live = m.fleet.terminals.filter { it.isLive }
        val kidsOf = live.filter { it.parent != null }.groupBy { it.parent!! }
        fun tree(addr: String, depth: Int, seen: MutableSet<String>): List<Pair<Terminal, Int>> =
            kidsOf[addr].orEmpty().filter { seen.add(it.address) }
                .flatMap { k -> listOf(k to depth) + tree(k.address, depth + 1, seen) }
        val agents = m.fleet.agents
        val trees = agents.associate { it.address to tree(it.address, 1, hashSetOf(it.address)) }
        val nested = trees.values.flatten().mapTo(HashSet()) { it.first.address }
        for (a in agents) {
            if (!a.isPinned && a.address in nested) continue
            val kids = trees[a.address].orEmpty()
            // A helper's done is news for its own row: it doesn't pull a working parent out of Working.
            val urgency = maxOf(agentPriority(a.statusWord), kids.maxOfOrNull { (k, _) -> if (k.statusWord == "done") 1 else agentPriority(k.statusWord) } ?: 0)
            tops += Top(m, a, urgency, h.since[m.key(a)] ?: a.statusMs ?: 0L, kids)
        }
    }
    val sorted = tops.sortedWith(
        compareByDescending<Top> { it.t.isPinned }.thenByDescending { it.urgency }.thenByDescending { it.since }.thenByDescending { it.t.createdMs }
    )
    return sorted.flatMap { top ->
        val section = when {
            top.t.isPinned -> AgentSection.PINNED
            top.urgency >= 4 -> AgentSection.NEEDS_YOU
            top.urgency == 3 -> AgentSection.DONE
            top.urgency == 2 -> AgentSection.WORKING
            else -> AgentSection.IDLE
        }
        listOf(AgentRow(top.m, top.t, 0, section)) + top.kids.map { (k, d) -> AgentRow(top.m, k, d, section) }
    }
}

class HerdrRepository(private val settings: Settings, private val scope: CoroutineScope) {
    private val links = MutableStateFlow<List<ServerLink>>(emptyList())

    private val _statusChanges = MutableSharedFlow<AgentChange>(extraBufferCapacity = 64)
    val statusChanges: SharedFlow<AgentChange> = _statusChanges

    /**
     * Each agent's state and when it changed: looking at a done agent turns it idle, and that isn't
     * news. Declared before [herd], whose stateIn runs [stamp] at once.
     */
    private val changed = HashMap<String, Pair<String, Long>>()

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val herd: StateFlow<Herd> = links
        .flatMapLatest { all -> if (all.isEmpty()) flowOf(Herd()) else combine(all.map { it.state }) { Herd(withoutRelayed(it.toList())) } }
        .map { stamp(it) }
        .stateIn(scope, SharingStarted.Eagerly, Herd())

    private fun stamp(h: Herd): Herd {
        val now = System.currentTimeMillis()
        val seen = HashSet<String>()
        for (m in h.machines) for (t in m.fleet.agents) {
            val k = m.key(t)
            seen += k
            val s = if (t.statusWord == "done") "idle" else t.statusWord.orEmpty()
            val old = changed[k]
            if (old?.first != s) changed[k] = s to maxOf(t.statusMs ?: now, old?.second ?: 0L)
        }
        changed.keys.retainAll(seen)
        return h.copy(since = changed.mapValues { it.value.second })
    }

    private val _servers = MutableStateFlow(settings.servers)
    /** The saved servers, in the order they were added. */
    val servers: StateFlow<List<HostConfig>> = _servers.asStateFlow()

    private val _activeServer = MutableStateFlow(settings.host.id)
    /** The server the settings screen opens on (the last one added, edited or picked). */
    val activeServer: StateFlow<String> = _activeServer.asStateFlow()

    /** The [activeServer]'s link: the settings screen follows it after Connect. */
    val link: StateFlow<LinkState> = combine(herd, _activeServer) { h, a ->
        h.machine(a)?.link ?: if (settings.servers.none { it.isComplete }) LinkState.NotConfigured else LinkState.Idle
    }.stateIn(scope, SharingStarted.Eagerly, if (settings.servers.any { it.isComplete }) LinkState.Idle else LinkState.NotConfigured)

    init { sync() }

    private fun link(id: String) = links.value.firstOrNull { it.id == id }

    /** Keeps one [ServerLink] per saved server: new ones made, removed ones stopped. */
    private fun sync() {
        val saved = settings.servers
        val old = links.value.associateBy { it.id }
        val next = saved.map { sv -> old[sv.id]?.also { it.update(sv) } ?: ServerLink(sv, settings, scope) { m, c ->
            // The same agent reached directly and through another computer notifies once.
            if (!relayedTwice(m, c.terminal.address, directCores(links.value.map { it.state.value }))) _statusChanges.tryEmit(AgentChange(m, c))
        } }
        old.values.filter { l -> next.none { it === l } }.forEach { it.stop() }
        next.forEach { it.background = background }
        links.value = next
        _servers.value = saved
        _activeServer.value = settings.host.id
    }

    val isRunning get() = links.value.any { it.isRunning }

    /** Connects every computer not connected yet; one that gave up tries again. */
    fun start() = links.value.forEach { it.start() }

    fun stop() = links.value.forEach { it.stop() }

    fun stop(id: String) = link(id)?.stop()

    /** Skips the wait now (network back, "try again"); [id] null: every computer. */
    fun retryNow(id: String? = null) = links.value.filter { id == null || it.id == id }.forEach { it.retryNow() }

    /** Drops every live connection and connects again now: the phone changed networks. */
    fun reconnect() = links.value.forEach { it.reconnect() }

    /** The app went off screen (true) or came back: the links pace their keepalives to it. */
    var background = false
        set(value) {
            field = value
            links.value.forEach { it.background = value }
        }

    fun refreshMods(id: String? = null) = links.value.filter { id == null || it.id == id }.forEach { it.refreshMods() }

    /** The server the settings screen opens on. */
    fun setActive(id: String) {
        settings.activeServer = id
        _activeServer.value = id
    }

    /** Saves a server (new or edited) and (re)connects it. [trusted]: a host key the person just confirmed. */
    fun updateHost(config: HostConfig, trusted: HostKeySeen? = null) {
        val old = settings.servers.firstOrNull { it.id == config.id }
        val sameServer = old != null && old.host == config.host && old.port == config.port
        settings.host = when {
            trusted != null -> config.copy(pinnedHostKey = trusted.base64, pinnedFingerprint = trusted.fingerprint)
            sameServer -> config.copy(pinnedHostKey = old!!.pinnedHostKey, pinnedFingerprint = old.pinnedFingerprint)
            else -> config.copy(pinnedHostKey = null, pinnedFingerprint = null)
        }
        sync()
        link(config.id)?.let { it.stop(); it.start() }
    }

    /**
     * Logs in once with the account's password and adds this device's key to its
     * authorized_keys. Throws [UnknownHostKeyException] first time round so the person can check
     * the fingerprint; returns the host key it saw, to pin.
     */
    suspend fun authorizeWithPassword(config: HostConfig, password: String): HostKeySeen = withContext(Dispatchers.IO) {
        val link = SshLink(config.target(), settings.identity, config.pinnedHostKey, password)
        try {
            link.connect()
            link.authorizeKey(settings.identity.authorizedKeysLine)
            link.hostKey ?: throw java.io.IOException("no host key")
        } finally {
            link.close()
        }
    }

    fun removeServer(id: String) {
        settings.removeServer(id)
        sync()
    }

    fun trustHostKey(id: String, seen: HostKeySeen) {
        val sv = settings.servers.firstOrNull { it.id == id } ?: return
        settings.servers = settings.servers.map { if (it.id == id) sv.copy(pinnedHostKey = seen.base64, pinnedFingerprint = seen.fingerprint) else it }
        sync()
        link(id)?.let { it.stop(); it.start() }
    }

    suspend fun newSpace(server: String, name: String, folder: String, command: String): String? =
        (link(server) ?: throw java.io.IOException(L10n.str(R.string.core_not_connected))).newSpace(name, folder, command)

    suspend fun newTab(server: String, space: SpaceView, name: String, command: String): String? =
        (link(server) ?: throw java.io.IOException(L10n.str(R.string.core_not_connected))).newTab(space, name, command)

    /** After a language change: renames the "Other" group already on screen. */
    fun relabel() = links.value.forEach { it.relabel() }
}

/** A command line as argv, with '…' and "…" quoting; null for none (the shell). */
fun splitCommand(line: String): List<String>? {
    val out = mutableListOf<String>()
    val cur = StringBuilder()
    var quote: Char? = null
    var any = false
    for (c in line.trim()) {
        when {
            quote != null && c == quote -> quote = null
            quote != null -> cur.append(c)
            c == '\'' || c == '"' -> { quote = c; any = true }
            c.isWhitespace() -> { if (cur.isNotEmpty() || any) out += cur.toString(); cur.clear(); any = false }
            else -> cur.append(c)
        }
    }
    if (cur.isNotEmpty() || any) out += cur.toString()
    return out.ifEmpty { null }
}
